package dev.silas.vmdroid.link

import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** Receives the sound of Linux and sends it a microphone's. Reconnects between [start] and [close]. */
class AudioLink(
    /** Whether Linux is far enough to be asked. */
    private val ready: () -> Boolean,
    private val connect: (Long) -> LinkStream,
    /** Gets each piece of sound, see [Protocol.AUDIO]. Empty means silence. */
    private val onPcm: (ByteArray) -> Unit,
    log: (String) -> Unit,
    /** Whether a program in Linux listens for a microphone. False again when the connection ends. */
    private val onListening: (Boolean) -> Unit = {},
) {
    @Volatile
    private var closed = false

    @Volatile
    private var current: LinkStream? = null

    @Volatile
    private var connected = false

    /** Only used on [worker]. */
    private val lines = SoundLines(log)
    private val mic = ArrayBlockingQueue<ByteArray>(MIC_PIECES)

    private val worker = thread(start = false, name = "audio-link", isDaemon = true) { run() }

    fun start() = worker.start()

    /**
     * Takes at most 20 ms for Linux's microphone, see [Protocol.MIC]. Never waits: if the guest does not keep up,
     * the oldest are dropped. False if there is no guest or [pcm] is too long.
     */
    fun sendMic(pcm: ByteArray): Boolean {
        if (!connected || pcm.size !in 1..MIC_PIECE_BYTES) return false
        while (!mic.offer(pcm)) mic.poll()
        return true
    }

    /** Drops what [sendMic] took. At most the piece that is just being written still goes out. */
    fun clearMic() = mic.clear()

    fun close() {
        closed = true
        current?.cancel()
        worker.interrupt()
        worker.join(CLOSE_TIMEOUT_MS)
    }

    private fun run() {
        while (!closed) {
            try {
                if (ready()) {
                    connect(Protocol.AUDIO_PORT).use { stream ->
                        current = stream
                        serve(stream)
                    }
                }
            } catch (_: InterruptedException) {
                break
            } catch (e: Exception) {
                // Sound is optional, so a problem never stops the VM.
                if (!closed) lines.failed(e)
            }
            try {
                if (!closed) Thread.sleep(RETRY_MS)
            } catch (_: InterruptedException) {
                break
            }
        }
    }

    /** Until the connection ends, which throws. */
    private fun serve(stream: LinkStream) {
        mic.clear()
        connected = true
        val writeProblem = AtomicReference<IOException>()
        val writer = thread(name = "audio-link-mic", isDaemon = true) { writeMic(stream, writeProblem) }
        try {
            while (!closed) {
                val message = read(stream, writeProblem)
                if (message.type in MIC_SWITCHES && message.payload.isNotEmpty()) {
                    throw IOException("message ${message.type} with ${message.payload.size} bytes, expected none")
                }
                when (message.type) {
                    Protocol.AUDIO -> {
                        lines.connected()
                        onPcm(message.payload)
                    }
                    Protocol.MIC_ON -> onListening(true)
                    Protocol.MIC_OFF -> onListening(false)
                    else -> throw IOException("unexpected message ${message.type}")
                }
            }
        } finally {
            connected = false
            onListening(false)
            // The interrupt ends the writer while it waits for the microphone, this while it waits for the guest.
            stream.cancel()
            writer.interrupt()
            writer.join(WRITER_TIMEOUT_MS)
        }
    }

    /** Also fails if writing did: a guest that goes on sending would keep a cancelled stream readable. */
    private fun read(stream: LinkStream, writeProblem: AtomicReference<IOException>): Protocol.Message {
        val message = try {
            Protocol.read(stream.input)
        } catch (e: IOException) {
            throw writeProblem.get() ?: e
        }
        writeProblem.get()?.let { throw it }
        return message
    }

    private fun writeMic(stream: LinkStream, problem: AtomicReference<IOException>) {
        try {
            while (connected) {
                val pcm = mic.poll(MIC_POLL_MS, TimeUnit.MILLISECONDS) ?: continue
                stream.output.write(Protocol.encode(Protocol.MIC, pcm))
            }
        } catch (_: InterruptedException) {
            // The connection has ended.
        } catch (e: IOException) {
            // The reading side ends the connection and reports it.
            problem.set(e)
            stream.cancel()
        }
    }

    private companion object {
        val MIC_SWITCHES = setOf(Protocol.MIC_ON, Protocol.MIC_OFF)
        const val MIC_PIECE_BYTES = 1920

        /** 200 ms. */
        const val MIC_PIECES = 10
        const val MIC_POLL_MS = 200L
        const val WRITER_TIMEOUT_MS = 500L
        const val RETRY_MS = 1000L
        const val CLOSE_TIMEOUT_MS = 3000L
    }
}
