package dev.silas.vmdroid.vm

import android.content.Context
import android.os.Build
import android.os.StatFs
import android.system.Os
import android.system.OsConstants
import dev.silas.vmdroid.avf.Avf
import dev.silas.vmdroid.avf.GpuBackend
import dev.silas.vmdroid.avf.HUGE_PAGES_FAILED
import dev.silas.vmdroid.avf.RunningVm
import dev.silas.vmdroid.avf.VmSpec
import dev.silas.vmdroid.avf.VmSwitch
import dev.silas.vmdroid.avf.passedOnLine
import dev.silas.vmdroid.display.SharedFramebuffer
import dev.silas.vmdroid.files.AndroidTree
import dev.silas.vmdroid.files.FileServer
import dev.silas.vmdroid.link.AudioLink
import dev.silas.vmdroid.link.ClipboardSync
import dev.silas.vmdroid.link.DiskLink
import dev.silas.vmdroid.link.FileLink
import dev.silas.vmdroid.link.CancellableInput
import dev.silas.vmdroid.link.ControlLink
import dev.silas.vmdroid.link.GuestInfo
import dev.silas.vmdroid.link.GuestLines
import dev.silas.vmdroid.link.LinkLines
import dev.silas.vmdroid.link.Protocol
import dev.silas.vmdroid.link.VsockStream
import dev.silas.vmdroid.link.WaitSupport
import dev.silas.vmdroid.link.audioStream
import dev.silas.vmdroid.stream.MicIn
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

data class VmSettings(
    val graphics: GraphicsChoice, val memoryMib: Int, val keyboardLayout: String, val diskGib: Int, val cpuPriority: Boolean,
    val hugePages: Boolean,
)

/** What limits the lines that Linux can cause in the log. One for a whole run of the VM, with all its boots. */
private class RunLines(log: (String) -> Unit) {
    val guestLines = GuestLines(log)
    val soundLines = LinkLines("sound", log)
    val folderLines = LinkLines("shared folder", log)
    val waitSupport = WaitSupport(log)
}

/** Owns the one VM. Every start runs on its own thread until the VM has ended. */
class VmController(
    private val context: Context,
    private val avf: Avf,
    private val image: GuestImage,
    private val dataDisk: DataDisk,
    private val store: SettingsStore,
    clock: LogClock = PhoneClock,
) {
    private val mutableState = MutableStateFlow<VmState>(VmState.Off())
    val state: StateFlow<VmState> = mutableState

    /** Text copied on the browser's computer goes to Linux and back. */
    val clipboard = ClipboardSync { send(Protocol.CLIPBOARD, it.encodeToByteArray()) }

    /** The microphone of the browser's computer. */
    val mic = MicIn({ audioLink?.sendMic(it) }, { audioLink?.clearMic() })

    // Names the build before the first run too, for example while an image is imported.
    private val runLog = RunLog(THIS_BUILD, clock) { android.util.Log.i("VmDroid", it) }
    val log: StateFlow<List<String>> = runLog.lines

    @Volatile
    private var link: ControlLink? = null

    @Volatile
    private var audioLink: AudioLink? = null

    /** Gets what Linux plays, see [AudioLink], on the link's thread. It must not block. */
    @Volatile
    var onSound: (ByteArray) -> Unit = {}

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
            clipboard.start()
        }
        runLog.start(THIS_BUILD)
        log(DEVICE)
        log(avf.optionsLine())
        val run = RunLines(::log)
        thread(name = "vm") {
            var problem: String? = null
            try {
                dataDisk.prepare(keys.open, settings.diskGib * DataDisk.GIB, image.disk.length()) {
                    StatFs(dataDisk.file.parent).availableBytes
                }
                val sequence = StartSequence(
                    candidates, keys, dataDisk, onDiskOpened,
                    onBroken = { if (settings.graphics == GraphicsChoice.AUTO) store.markBroken(it.name) },
                    stopped = { stopRequested }, ::log,
                    onNotUp = { if (settings.hugePages) log(HUGE_PAGES_FAILED) },
                )
                problem = Temperature(::log).during(PhoneThermometer(context)) {
                    PhoneScreen(::log).during(PhoneDisplay(context)) {
                        sequence.run { bootAndLog(settings, it, keys, sequence, run) }
                    }
                }
            } catch (e: Exception) {
                problem = e.message ?: e.toString()
            } finally {
                // Also when the sequence was never reached.
                keys.clear()
                problem?.let(::log)
                // Before Off: the next start must not be undone by this.
                clipboard.forget()
                mutableFramebuffer.value?.wipe()
                synchronized(this) {
                    // Before Off, or this could stop the next run's clock.
                    runLog.end()
                    mutableState.value = VmState.Off(problem)
                }
                onEnd()
            }
        }
        return true
    }

    /** One boot, with what Android's own processes logged about it. */
    private fun bootAndLog(
        settings: VmSettings, backend: GpuBackend, keys: StartKeys, sequence: StartSequence, run: RunLines,
    ): Outcome {
        mutableState.update { if (it == VmState.Stopping) it else VmState.Booting(backend) }
        val startedAt = System.currentTimeMillis()
        try {
            return runOnce(settings, backend, keys, sequence, run)
        } finally {
            // Also after a normal end: Android logs there why GPU memory was refused, for example.
            Thread.sleep(SYSTEM_LOG_DELAY_MS)
            val switches = listOfNotNull(
                VmSwitch.CPU_PRIORITY.takeIf { settings.cpuPriority }, VmSwitch.HUGE_PAGES.takeIf { settings.hugePages },
            )
            val system = SystemLog.read(startedAt, keepArguments = switches.isNotEmpty())
            system.forEach { log("system: $it") }
            switches.forEach { switch -> passedOnLine(switch, system)?.let(::log) }
        }
    }

    /** Runs the VM until it ends, or until it is clear that Linux can't use the GPU mode. */
    private fun runOnce(
        settings: VmSettings, backend: GpuBackend, keys: StartKeys, sequence: StartSequence, run: RunLines,
    ): Outcome {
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
                settings.keyboardLayout, memory.descriptor, SharedFramebuffer.SIZE, settings.cpuPriority, settings.hugePages,
            ),
            ::log,
        )
        val end = BootEnd()
        var control: ControlLink? = null
        val audio = AudioLink(
            { guestInfo.get() != null && !rejected() }, { audioStream(running.connect(it), run.waitSupport) },
            { onSound(it) }, run.soundLines, mic::linuxListens,
        )
        val files = FileLink(
            { guestInfo.get() != null && !rejected() }, { VsockStream(running.connect(it)) }, ::fileServer, run.folderLines,
        )
        val collectors = mutableListOf<CancellableInput>()
        try {
            // Both streams must be drained, or the VM blocks when their pipes are full.
            collect("console", running.consoleOutput(), collectors, end::console)
            collect("crosvm", running.logOutput(), collectors)
            // Nothing else in the guest runs before that. A guest without its disk needs no shutdown.
            if (!openDisk(running, end, backend, keys, sequence)) return Outcome.NOT_ANSWERED.copy(byLinux = end.byLinux)
            control = ControlLink({ VsockStream(running.connect(it)) }, { guest ->
                if (guest != null) {
                    // The time first: the other threads take a guest's presence to mean that it is set.
                    if (guestInfo.get() == null) answeredAt.set(System.nanoTime())
                    guestInfo.compareAndSet(null, guest)
                    if (!rejected()) displayMode?.let(::sendDisplayMode)
                    run.guestLines.up(
                        listOfNotNull(
                            "Linux is up, renderer: ${guest.renderer}, version ${guest.version}, image ${guest.image ?: "unknown"}",
                            "The Linux image is older than the app. Import the one that came with it.".takeIf { guest.isOld },
                            "This Linux image is older than the installed system. Import the newer image again."
                                .takeIf { guest.hasOlderImage },
                        ),
                    )
                    clipboard.linuxConnected(usable = !rejected())
                }
                mutableState.update {
                    val active = it is VmState.Booting || it is VmState.Running
                    if (active && !rejected()) VmState.Running(backend, guest) else it
                }
            }, ::log, run.guestLines, clipboard::fromLinux)
            link = control
            control.start()
            files.start()
            audioLink = audio
            audio.start()
            var step: BootEnd.Step
            while (true) {
                step = end.step(running.isRunning, stopRequested || rejected(), forceOff)
                when (step) {
                    BootEnd.Step.RUN, BootEnd.Step.WAIT -> Unit
                    // Cutting the power can damage the file system. So a guest that is still booting or
                    // reconnecting gets the time too.
                    BootEnd.Step.ASK -> control.send(Protocol.SHUTDOWN)
                    BootEnd.Step.EXITED, BootEnd.Step.LINUX_ENDED -> break
                    BootEnd.Step.FORCED -> {
                        log("turned off")
                        break
                    }
                    BootEnd.Step.TIMED_OUT -> {
                        log("Linux did not shut down in time, turning it off")
                        break
                    }
                }
                sequence.tick()
                Thread.sleep(POLL_MS)
            }
            val clean = end.isClean(step, running::endedCleanly)
            if (end.byLinux) end.linux?.let { log(it.words) }
            val up = guestInfo.get()
            return Outcome(
                answered = up != null,
                accelerated = up?.accelerated == true,
                clean = clean,
                secondsUp = secondsUp(),
                byLinux = end.byLinux,
            )
        } finally {
            link = null
            control?.close()
            audioLink = null
            audio.close()
            files.close()
            running.kill()
            collectors.forEach { it.cancel() }
        }
    }

    /** Returns whether the disk is open, see [StartSequence.diskIsOpen]. */
    private fun openDisk(
        running: RunningVm, end: BootEnd, backend: GpuBackend, keys: StartKeys, sequence: StartSequence,
    ): Boolean {
        val how = keys.open
        val link = DiskLink({ port -> running.connect(port).also { showOpening(backend, null) } }, ::log)
        val alive = { running.isRunning && !stopRequested && end.linux == null }
        val result = link.open(how, dataDisk.installed, alive) { showOpening(backend, it) }
        if (!sequence.diskIsOpen(how, result)) return false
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

    fun log(line: String) = runLog.add(line)

    /** AVF keeps the writing ends of these pipes open in this process, so they never end by themselves. */
    private fun collect(
        name: String, stream: FileInputStream, collectors: MutableList<CancellableInput>, onLine: (ConsoleLine) -> Unit = {},
    ) {
        val input = CancellableInput(stream.fd).also { collectors += it }
        thread(name = "vm-$name", isDaemon = true) {
            runCatching {
                ConsoleLines(input).forEach { line ->
                    val clean = line.forLog(CONSOLE_CHARACTERS)
                    onLine(line)
                    if (clean.isNotEmpty() && "cpufreq" !in clean) log("$name: $clean")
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

        /** Crash reports reach the system log a moment after the process has died. */
        const val SYSTEM_LOG_DELAY_MS = 1000L
        val DEVICE = "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, ${Build.DISPLAY}, " +
            "${Os.sysconf(OsConstants._SC_PAGESIZE) / 1024} KB pages"
        const val CONSOLE_CHARACTERS = 500
    }
}
