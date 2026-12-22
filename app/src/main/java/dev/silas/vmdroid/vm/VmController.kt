package dev.silas.vmdroid.vm

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Build
import android.os.StatFs
import android.system.Os
import android.system.OsConstants
import dev.silas.vmdroid.avf.Avf
import dev.silas.vmdroid.avf.GpuBackend
import dev.silas.vmdroid.avf.RunningVm
import dev.silas.vmdroid.avf.VmSpec
import dev.silas.vmdroid.display.SharedFramebuffer
import dev.silas.vmdroid.files.AndroidTree
import dev.silas.vmdroid.files.FileServer
import dev.silas.vmdroid.link.AudioLink
import dev.silas.vmdroid.link.ClipboardSync
import dev.silas.vmdroid.link.DiskLink
import dev.silas.vmdroid.link.DiskResult
import dev.silas.vmdroid.link.FileLink
import dev.silas.vmdroid.link.CancellableInput
import dev.silas.vmdroid.link.ControlLink
import dev.silas.vmdroid.link.GuestInfo
import dev.silas.vmdroid.link.Protocol
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.FileInputStream
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

sealed interface VmState {
    data class Off(val problem: String? = null) : VmState
    data class Booting(val gpu: GpuBackend) : VmState

    /** The guest opens its disk. [progress] is a percentage while it installs or updates Linux. */
    data class Opening(val gpu: GpuBackend, val progress: Int?) : VmState

    /** [guest] is null while the link to the guest is down. */
    data class Running(val gpu: GpuBackend, val guest: GuestInfo?) : VmState
    data object Stopping : VmState
}

data class DisplayMode(val width: Int, val height: Int, val fps: Int)

data class VmSettings(val graphics: GraphicsChoice, val memoryMib: Int, val keyboardLayout: String, val diskGib: Int)

/** The disk could not be opened. That is no fault of the GPU mode, so no other one is tried. */
private class DiskProblem(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Owns the one VM. Every start runs on its own thread until the VM has ended. */
class VmController(
    private val context: Context,
    private val avf: Avf,
    private val image: GuestImage,
    private val dataDisk: DataDisk,
    private val store: SettingsStore,
) {
    private val mutableState = MutableStateFlow<VmState>(VmState.Off())
    val state: StateFlow<VmState> = mutableState

    private val clipboardManager = context.getSystemService(ClipboardManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())

    /** Text copied on the phone goes to Linux and back. */
    private val clipboard = ClipboardSync({ send(Protocol.CLIPBOARD, it.encodeToByteArray()) }) { text ->
        mainHandler.post { clipboardManager.setPrimaryClip(ClipData.newPlainText("Linux", text)) }
    }

    @Volatile
    private var lastClipTime = -1L

    init {
        clipboardManager.addPrimaryClipChangedListener { checkPhoneClipboard() }
    }

    /**
     * Android lets only the app in focus read the clipboard, and says so each time with a message.
     * So it is read only when the clip is new, and also when the app gets the focus back.
     */
    fun checkPhoneClipboard(force: Boolean = false) {
        mainHandler.post {
            val description = clipboardManager.primaryClipDescription ?: return@post
            if (!force && description.timestamp == lastClipTime) return@post
            val clip = runCatching { clipboardManager.primaryClip }.getOrNull() ?: return@post
            lastClipTime = description.timestamp
            val text = if (clip.itemCount > 0) clip.getItemAt(0).coerceToText(context)?.toString() else null
            clipboard.fromPhone(text)
        }
    }

    private val mutableLog = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = mutableLog

    @Volatile
    private var link: ControlLink? = null

    @Volatile
    private var stopRequested = false

    @Volatile
    private var forceOff = false

    /** The screen Linux draws for. It only draws while there is one. */
    @Volatile
    private var displayMode: DisplayMode? = null

    /** The memory Linux draws into. Created with the first VM. */
    private val mutableFramebuffer = MutableStateFlow<SharedFramebuffer?>(null)
    val framebuffer: StateFlow<SharedFramebuffer?> = mutableFramebuffer

    /**
     * Returns false if a VM is already active. [onEnd] runs when it is off again.
     *
     * Takes over [keys] and clears them in every case, at the latest when the VM is off.
     * [onDiskOpened] runs once, on the VM's thread, when the guest has first opened the disk with them:
     * only then is a new key worth storing. If it throws, the start fails.
     */
    fun start(settings: VmSettings, keys: StartKeys, onDiskOpened: () -> Unit, onEnd: () -> Unit): Boolean {
        val candidates = Fallback.candidates(settings.graphics, store.brokenGpuModes.value)
        val backend = candidates.first()
        synchronized(this) {
            if (mutableState.value !is VmState.Off) {
                keys.clear()
                return false
            }
            stopRequested = false
            forceOff = false
            mutableState.value = VmState.Booting(backend)
        }
        mutableLog.value = emptyList()
        log(DEVICE)
        thread(name = "vm") {
            var problem: String? = null
            try {
                dataDisk.prepare(keys.open, settings.diskGib * DataDisk.GIB, image.disk.length()) {
                    StatFs(dataDisk.file.parent).availableBytes
                }
                problem = runUntilOff(settings, candidates, keys, onDiskOpened)
            } catch (e: Exception) {
                problem = e.message ?: e.toString()
            } finally {
                keys.clear()
                problem?.let(::log)
                synchronized(this) { mutableState.value = VmState.Off(problem) }
                onEnd()
            }
        }
        return true
    }

    private fun runUntilOff(
        settings: VmSettings, candidates: List<GpuBackend>, keys: StartKeys, onDiskOpened: () -> Unit,
    ): String? {
        var backend = candidates.first()
        while (true) {
            log("starting with ${backend.label} graphics")
            mutableState.update { if (it == VmState.Stopping) it else VmState.Booting(backend) }
            var failure: String? = null
            var diskFailed = false
            val startedAt = System.currentTimeMillis()
            val outcome = try {
                runOnce(settings, backend, keys, onDiskOpened)
            } catch (e: DiskProblem) {
                failure = e.message
                diskFailed = true
                NOT_ANSWERED
            } catch (e: Exception) {
                failure = e.message ?: e.toString()
                log("start failed: $failure")
                NOT_ANSWERED
            }
            // Also after a normal end: Android logs there why GPU memory was refused, for example.
            Thread.sleep(SYSTEM_LOG_DELAY_MS)
            SystemLog.read(startedAt).forEach { log("system: $it") }
            if (stopRequested) return null
            if (diskFailed) return failure

            val broken = Fallback.isBroken(backend, outcome)
            // An exception comes from the app or Android, and says nothing about the GPU mode.
            if (broken && failure == null && settings.graphics == GraphicsChoice.AUTO) store.markBroken(backend.name)
            val next = Fallback.next(candidates, backend, outcome)
            if (next == null) {
                return when {
                    failure != null -> failure
                    !outcome.answered -> "The VM stopped before Linux was up. See the log."
                    broken && !outcome.accelerated -> "No GPU mode worked. See the log."
                    broken -> "The GPU mode \"${backend.label}\" crashed. The next start tries another one."
                    else -> null
                }
            }
            if (keys.cleared) return "Linux stopped. Starting it again needs the fingerprint again."
            log("${backend.label} does not work here, trying ${next.label}")
            backend = next
        }
    }

    /** Runs the VM until it ends, or until it is clear that Linux can't use the GPU mode. */
    private fun runOnce(settings: VmSettings, backend: GpuBackend, keys: StartKeys, onDiskOpened: () -> Unit): Outcome {
        val guestInfo = AtomicReference<GuestInfo>()
        val answeredAt = AtomicLong()
        // The first answer decides. Later ones may come from a desktop that restarted in software.
        fun rejected() = backend.isGpu && guestInfo.get()?.accelerated == false
        fun secondsUp() = if (guestInfo.get() == null) 0 else (System.nanoTime() - answeredAt.get()) / 1_000_000_000
        val memory = mutableFramebuffer.value ?: SharedFramebuffer.create().also { mutableFramebuffer.value = it }
        memory.reset()
        val running = avf.start(
            VmSpec(
                image.kernel, image.initrd, image.disk, dataDisk.file, settings.memoryMib, backend,
                settings.keyboardLayout, memory.descriptor, SharedFramebuffer.SIZE,
            ),
            ::log,
        )
        var control: ControlLink? = null
        // Nothing takes the sound yet, so the link is not started.
        val audio = AudioLink({ guestInfo.get() != null && !rejected() }, running::connect, {}, ::log)
        val files = FileLink({ guestInfo.get() != null && !rejected() }, running::connect, ::fileServer, ::log)
        val collectors = mutableListOf<CancellableInput>()
        try {
            // Both streams must be drained, or the VM blocks when their pipes are full.
            collect("console", running.consoleOutput(), collectors)
            collect("crosvm", running.logOutput(), collectors)
            // Nothing else in the guest runs before that. A guest without its disk needs no shutdown.
            if (!openDisk(running, backend, keys, onDiskOpened)) return NOT_ANSWERED
            control = ControlLink(running::connect, { guest ->
                if (guest != null) {
                    // The time first: the other threads take a guest's presence to mean that it is set.
                    if (guestInfo.get() == null) answeredAt.set(System.nanoTime())
                    val first = guestInfo.compareAndSet(null, guest)
                    if (!rejected()) displayMode?.let(::sendDisplayMode)
                    log("Linux is up, renderer: ${guest.renderer}, image ${guest.version}")
                    if (guest.isOld) log("The Linux image is older than the app. Import the one that came with it.")
                    if (first && store.isOlderImage(guest.version)) {
                        log("This Linux image is older than the installed system. Import the newer image again.")
                    }
                    clipboard.reset()
                    checkPhoneClipboard(force = true)
                }
                mutableState.update {
                    val active = it is VmState.Booting || it is VmState.Running
                    if (active && !rejected()) VmState.Running(backend, guest) else it
                }
            }, ::log, clipboard::fromLinux)
            link = control
            control.start()
            files.start()
            while (running.isRunning && !stopRequested && !rejected()) {
                // From here on the VM is not restarted unasked, so the keys have done their work.
                if (!keys.cleared && secondsUp() >= Fallback.TRIAL_SECONDS) keys.clear()
                Thread.sleep(POLL_MS)
            }
            if (stopRequested || rejected()) {
                // Cutting the power can damage the file system. So a guest that is still booting or
                // reconnecting gets the time too, and the request is repeated until it arrives.
                val deadline = System.nanoTime() + SHUTDOWN_TIMEOUT_NS
                while (running.isRunning && !forceOff && System.nanoTime() < deadline) {
                    control.send(Protocol.SHUTDOWN)
                    Thread.sleep(POLL_MS)
                }
                if (running.isRunning) log(if (forceOff) "turned off" else "Linux did not shut down in time, turning it off")
            }
            val up = guestInfo.get()
            return Outcome(
                answered = up != null,
                accelerated = up?.accelerated == true,
                clean = running.isRunning || running.endedCleanly(),
                secondsUp = secondsUp(),
            )
        } finally {
            link = null
            control?.close()
            audio.close()
            files.close()
            running.kill()
            collectors.forEach { it.cancel() }
        }
    }

    /**
     * Returns whether the disk is open. If not, the VM has ended or is to be turned off; a guest that
     * refuses is a [DiskProblem].
     */
    private fun openDisk(running: RunningVm, backend: GpuBackend, keys: StartKeys, onDiskOpened: () -> Unit): Boolean {
        val how = keys.open
        var working = false
        val link = DiskLink({ port -> running.connect(port).also { showOpening(backend, null) } }, ::log)
        val result = link.open(how, dataDisk.installed, { running.isRunning && !stopRequested }) { percent ->
            working = true
            showOpening(backend, percent)
        }
        if (result is DiskResult.Failed) {
            if (stopRequested) return false
            // A VM that ends this early may have failed because of the GPU mode, as at any time before
            // Linux is up. But not one that was already busy installing or updating.
            if (!running.isRunning && !working) return false
            throw DiskProblem(result.message)
        }
        try {
            // Before the key is stored: a disk that is not known as installed could be formatted.
            if (how is DiskOpen.Install) {
                dataDisk.markInstalled()
                store.forgetImageVersion()
            }
            if (keys.opened()) onDiskOpened()
        } catch (e: Exception) {
            throw DiskProblem("The Linux disk is open, but the phone could not store its key: ${e.message ?: e}", e)
        }
        // The desktop takes a while to come up, and "100 %" would look stuck.
        mutableState.update { if (it is VmState.Opening) VmState.Booting(backend) else it }
        return true
    }

    private fun showOpening(backend: GpuBackend, progress: Int?) {
        mutableState.update { if (it is VmState.Booting || it is VmState.Opening) VmState.Opening(backend, progress) else it }
    }

    fun stop() {
        synchronized(this) {
            if (mutableState.value is VmState.Off) return
            stopRequested = true
            mutableState.value = VmState.Stopping
        }
    }

    /** Like pulling the plug, for when Linux hangs while it shuts down. */
    fun forceOff() {
        stop()
        forceOff = true
    }

    fun send(type: Int, payload: ByteArray): Boolean = link?.send(type, payload) ?: false

    /** Tells Linux about the screen, now and whenever it (re)connects. Null when there is none. */
    fun setDisplay(mode: DisplayMode?) {
        displayMode = mode
        if (mode == null) send(Protocol.STOP, ByteArray(0)) else sendDisplayMode(mode)
    }

    private fun sendDisplayMode(mode: DisplayMode) {
        send(Protocol.START, Protocol.start(mode.width, mode.height, mode.fps))
    }

    fun log(line: String) {
        android.util.Log.i("VmDroid", line)
        mutableLog.update { (it + line).takeLast(LOG_LINES) }
    }

    /** AVF keeps the writing ends of these pipes open in this process, so they never end by themselves. */
    private fun collect(name: String, stream: FileInputStream, collectors: MutableList<CancellableInput>) {
        val input = CancellableInput(stream.fd).also { collectors += it }
        thread(name = "vm-$name", isDaemon = true) {
            runCatching {
                input.bufferedReader().forEachLine { line ->
                    val clean = line.replace(ANSI, "").filter { it >= ' ' || it == '\t' }.trimEnd()
                    if (clean.isNotEmpty() && "cpufreq" !in clean) log("$name: ${clean.take(500)}")
                }
            }
        }
    }

    private var sharedServer: Pair<String, FileServer>? = null

    /** The server for the folder chosen in the settings, made again when the choice changes. */
    private fun fileServer(): FileServer? {
        val folder = store.current.value.sharedFolder ?: return null
        sharedServer?.let { (uri, server) -> if (uri == folder) return server }
        return FileServer(AndroidTree(context.contentResolver, android.net.Uri.parse(folder))).also { sharedServer = folder to it }
    }

    private companion object {
        const val POLL_MS = 300L
        val NOT_ANSWERED = Outcome(answered = false, accelerated = false, clean = false, secondsUp = 0)

        /** Crash reports reach the system log a moment after the process has died. */
        const val SYSTEM_LOG_DELAY_MS = 1000L
        val DEVICE = "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, ${Build.DISPLAY}, " +
            "${Os.sysconf(OsConstants._SC_PAGESIZE) / 1024} KB pages"
        const val SHUTDOWN_TIMEOUT_NS = 30_000_000_000L
        const val LOG_LINES = 5000
        val ANSI = Regex("\u001b\\[[0-9;?]*[A-Za-z]")
    }
}
