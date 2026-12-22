package dev.silas.vmdroid.link

import android.os.ParcelFileDescriptor
import dev.silas.vmdroid.vm.DiskOpen
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import kotlin.concurrent.thread

sealed interface DiskResult {
    data object Opened : DiskResult

    /** [message] is for the person. */
    data class Failed(val message: String) : DiskResult

    /**
     * The VM ended, or is no longer wanted, before the guest gave an answer. After [keySent] the disk
     * may have been changed; [working] means that an install or update had reported progress.
     */
    data class Ended(val keySent: Boolean, val working: Boolean) : DiskResult
}

/**
 * Gives the guest the key of its encrypted disk, early in its boot. The other side is
 * guest/disk/vmdroid-disk.c. The guest is not trusted: it gets a key only for a state that fits.
 */
class DiskLink internal constructor(private val log: (String) -> Unit, private val connect: () -> LinkStream) {
    constructor(connect: (Long) -> ParcelFileDescriptor, log: (String) -> Unit) :
        this(log, { VsockStream(connect(Protocol.DISK_PORT)) })

    /**
     * Blocks until the guest has opened the disk or refused, or until [alive] says that the VM is
     * gone or no longer wanted. [onProgress] gets 0..100 during an install or update.
     *
     * [installed] is whether the app knows Linux to be on the disk.
     */
    fun open(how: DiskOpen, installed: Boolean, alive: () -> Boolean, onProgress: (Int) -> Unit): DiskResult {
        while (alive()) {
            // Expected to fail until the guest has booted far enough to listen.
            val stream = runCatching(connect).getOrNull()
            if (stream != null) talk(stream, how, installed, alive, onProgress)?.let { return it }
            Thread.sleep(RETRY_MS)
        }
        return DiskResult.Ended(keySent = false, working = false)
    }

    /** Returns null if the guest hung up without a word, which is worth another try. */
    private fun talk(
        stream: LinkStream, how: DiskOpen, installed: Boolean, alive: () -> Boolean, onProgress: (Int) -> Unit,
    ): DiskResult? = stream.use {
        val source = Source(stream.input)
        val stage = Stage()
        // Reading blocks for minutes during an install, so another thread watches the VM.
        val watcher = thread(name = "disk-link-watcher", isDaemon = true) {
            try {
                while (alive()) Thread.sleep(WATCH_MS)
                // What the guest has sent already still counts, but it can't go on for ever.
                stream.cancel()
                Thread.sleep(DRAIN_MS)
                source.expired = true
            } catch (_: InterruptedException) {
                // The talk is over.
            }
        }
        try {
            converse(DataInputStream(source), stream, how, installed, stage, onProgress)
        } catch (e: IOException) {
            if (!source.used && alive()) null else lost(e, stage, alive)
        } finally {
            watcher.interrupt()
            watcher.join()
        }
    }

    private fun converse(
        input: DataInputStream, stream: LinkStream, how: DiskOpen, installed: Boolean, stage: Stage,
        onProgress: (Int) -> Unit,
    ): DiskResult {
        val first = Protocol.read(input, MESSAGE_LIMIT)
        if (first.type == Protocol.DISK_RESULT && first.payload.isNotEmpty()) return refused(how, installed, first)
        if (first.type != Protocol.DISK_STATE) return unexpected(first)
        val state = printable(first)
        log("the Linux disk is $state")
        mismatch(state, how, installed)?.let { return DiskResult.Failed(it) }
        // Set first: also a key that was sent only in part counts.
        stage.keySent = true
        send(stream, how)
        while (true) {
            val message = Protocol.read(input, MESSAGE_LIMIT)
            when (message.type) {
                Protocol.DISK_PROGRESS -> {
                    val percent = message.payload.singleOrNull()?.toInt()?.takeIf { it in 0..100 } ?: return unexpected(message)
                    stage.working = true
                    onProgress(percent)
                }
                Protocol.DISK_RESULT -> {
                    if (message.payload.isNotEmpty()) return refused(how, installed, message)
                    log("the Linux disk is open")
                    return DiskResult.Opened
                }
                else -> return unexpected(message)
            }
        }
    }

    /** Says why nothing may be sent for this state, or null if [how] fits. */
    private fun mismatch(state: String, how: DiskOpen, installed: Boolean): String? = when (state) {
        "blank" -> when {
            installed -> "The Linux disk is damaged or was replaced. Nothing was changed."
            how is DiskOpen.Install -> null
            else -> "The Linux disk is empty. Linux has to be installed first."
        }
        "locked" -> when {
            how !is DiskOpen.Install -> null
            installed -> "Linux is installed already. Nothing was changed."
            else -> UNFINISHED
        }
        else -> "The Linux image reported an unknown state of its disk. Nothing was changed."
    }

    private fun send(stream: LinkStream, how: DiskOpen) {
        val (type, payload) = when (how) {
            is DiskOpen.Install -> Protocol.DISK_FORMAT to withRecovery(how.recovery) { recovery -> pair(how.key, recovery) }
            is DiskOpen.Unlock -> Protocol.DISK_UNLOCK to how.key.copyOf()
            is DiskOpen.Recover -> Protocol.DISK_RECOVER to
                withRecovery(how.recovery) { recovery -> pair(recovery, how.newKey ?: ByteArray(0)) }
        }
        val message = Protocol.encode(type, payload)
        try {
            stream.output.write(message)
            stream.output.flush()
        } finally {
            payload.fill(0)
            message.fill(0)
        }
    }

    private fun withRecovery(recovery: String, build: (ByteArray) -> ByteArray): ByteArray {
        val bytes = recovery.encodeToByteArray()
        return build(bytes).also { bytes.fill(0) }
    }

    /** Two keys, each as `u16 length, bytes`. */
    private fun pair(first: ByteArray, second: ByteArray): ByteArray =
        ByteBuffer.allocate(4 + first.size + second.size)
            .putShort(first.size.toShort()).put(first).putShort(second.size.toShort()).put(second).array()

    private fun refused(how: DiskOpen, installed: Boolean, message: Protocol.Message): DiskResult {
        val text = printable(message)
        log("the Linux disk stays closed: $text")
        return DiskResult.Failed(
            when (text) {
                "wrong key" -> if (how is DiskOpen.Recover) WRONG_RECOVERY_KEY else WRONG_KEY
                "the disk key was removed, the recovery key is needed" -> WRONG_KEY
                // The guest also says so when the file system or its version file is gone.
                "the install did not finish" -> if (installed) DAMAGED else UNFINISHED
                else -> text
            },
        )
    }

    private fun unexpected(message: Protocol.Message): DiskResult =
        DiskResult.Failed("The Linux image sent an unexpected message (${message.type}) instead of opening its disk.")

    /** When the VM ends, the stream may break a moment before that is known. */
    private fun lost(problem: IOException, stage: Stage, alive: () -> Boolean): DiskResult {
        val deadline = System.nanoTime() + END_NOTICED_NS
        while (alive() && System.nanoTime() < deadline) Thread.sleep(WATCH_MS)
        if (!alive()) return DiskResult.Ended(stage.keySent, stage.working)
        return DiskResult.Failed("The connection for opening the Linux disk broke: ${problem.message ?: "it was closed"}")
    }

    private fun printable(message: Protocol.Message) =
        message.payload.decodeToString().map { if (it in ' '..'~') it else '?' }.joinToString("")

    /** How far the talk came. */
    private class Stage {
        var keySent = false
        var working = false
    }

    /** Notes whether anything arrived, and stops a guest that keeps sending after its time is up. */
    private class Source(private val input: InputStream) : InputStream() {
        @Volatile
        var expired = false
        var used = false
            private set
        private val one = ByteArray(1)

        override fun read(): Int = if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (expired) throw IOException("closed")
            return input.read(buffer, offset, length).also { if (it > 0) used = true }
        }
    }

    companion object {
        /** The disk is fine, but only the recovery key opens it. */
        const val WRONG_KEY = "The stored key does not open the Linux disk. Use the recovery key."
        const val WRONG_RECOVERY_KEY = "The recovery key does not open the Linux disk."

        /** The person's files may still be on it, so this must not lead to a new install by itself. */
        const val DAMAGED = "The Linux disk is damaged. Nothing was changed."

        /** Only for a disk that is not known as installed: nothing of the person's is on it, and only a new one helps. */
        const val UNFINISHED = "The installation of Linux did not finish. Linux has to be installed again."

        /** The guest's longest message is an error text of 199 bytes. */
        private const val MESSAGE_LIMIT = 1024
        private const val RETRY_MS = 250L
        private const val WATCH_MS = 100L
        private const val DRAIN_MS = 500L
        private const val END_NOTICED_NS = 1_000_000_000L
    }
}
