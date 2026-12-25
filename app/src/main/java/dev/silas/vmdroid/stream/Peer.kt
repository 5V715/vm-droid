package dev.silas.vmdroid.stream

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import dev.silas.vmdroid.display.SharedFramebuffer
import dev.silas.vmdroid.link.Backlog
import dev.silas.vmdroid.web.LocalNetwork
import dev.silas.vmdroid.web.Signalling
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.webrtc.AudioTrackSink
import org.webrtc.ThreadUtils
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The phone's end of the WebRTC connection: sends the VM's screen, from the [framebuffer], and its sound, and joins
 * the browser's data channel with [bridge]. The browser's microphone goes to [mic]. [stopDisplay] tells Linux that
 * nobody looks any more. One browser at a time. A new offer replaces the previous connection.
 *
 * Whatever arrives is handed to one thread, "stream", which owns every object of libwebrtc.
 */
class Peer(
    context: Context,
    private val framebuffer: StateFlow<SharedFramebuffer?>,
    private val mic: AudioTrackSink,
    private val stopDisplay: () -> Unit,
    private val bridge: ControlBridge,
    /** The one by which the web server answers, so that both go by the same addresses. */
    private val network: LocalNetwork,
    /** The codec that the settings ask for, read for each connection. */
    private val videoCodec: () -> VideoCodec,
    private val log: (String) -> Unit,
) : Signalling {
    private val context = context.applicationContext
    private val thread = HandlerThread("stream").apply { start() }
    private val handler = Handler(thread.looper)
    private val closed = AtomicBoolean()
    private val backlog = Backlog(MAX_BACKLOG)

    private val sound = GuestAudio()

    private val mutableStats = MutableStateFlow<StreamStats?>(null)

    /** Null while no browser is connected. */
    val stats: StateFlow<StreamStats?> = mutableStats

    /** Whether this socket's lost messages were logged. Only used in the calls from the server. */
    private var overflowed = false

    // The rest is only used on the thread.
    private var send: (String) -> Unit = {}
    private var complained = false
    private var startProblem: String? = null
    private var engine: StreamEngine? = null
    private var connection: Connection? = null

    /** Takes what Linux plays, see [GuestAudio.feed]. From any thread; heard only while a browser is connected. */
    fun play(pcm: ByteArray) = sound.feed(pcm)

    override fun onOpen(send: (String) -> Unit) {
        overflowed = false
        handler.post {
            this.send = send
            complained = false
        }
    }

    override fun onMessage(text: String) {
        // Two bytes per character.
        val size = 2 * text.length
        if (!backlog.add(size)) {
            if (!overflowed) log("Ignored signalling messages: the browser sends too many at once")
            overflowed = true
            return
        }
        handler.post {
            backlog.remove(size)
            if (!closed.get()) handle(text)
        }
    }

    override fun onClose() {
        handler.post {
            disconnect()
            send = {}
        }
    }

    /**
     * Ends the connection and releases everything. Returns when that is done, which can take seconds if
     * the encoder hangs, so not for the main thread. On the stream's own thread it returns at once.
     */
    fun close() {
        if (closed.compareAndSet(false, true)) {
            handler.post {
                disconnect()
                send = {}
                // Behind the events that the connection had already handed over: a data channel
                // among them must be disposed while the factory exists.
                handler.post {
                    engine?.close()
                    engine = null
                    thread.quitSafely()
                }
            }
        }
        if (Thread.currentThread() !== thread) ThreadUtils.joinUninterruptibly(thread)
    }

    private fun handle(text: String) {
        when (val signal = SignalMessages.parse(text)) {
            is Signal.Offer -> connect(signal.sdp)
            is Signal.Candidate -> connection?.add(signal)
            is Signal.Answer, null -> {
                if (!complained) log("Ignored a signalling message of ${text.length} characters")
                complained = true
            }
        }
    }

    private fun connect(offer: String) {
        disconnect()
        val choice: CodecChoice
        try {
            val engine = engine ?: StreamEngine(context, sound, log).also { engine = it }
            val chosen = videoCodec()
            choice = chooseCodec(chosen, HardwareEncoders.available, VideoSdp.offered(offer))
            // Without its encoder there is nothing to set up. What the browser lacks, its answer is left to show.
            if (choice.codec !in HardwareEncoders.available) return fail(checkNotNull(choice.error))
            choice.notice?.let { log("Video codec: this browser does not offer ${it.label}, using ${choice.codec.label}") }
            if (choice.error == null) log("Video codec: ${choice.codec.label}")
            connection = Connection(
                engine, framebuffer, mic, stopDisplay, sound, bridge, network, handler, send, log, { mutableStats.value = it }, ::ended,
            )
        } catch (e: RuntimeException) {
            return notStarted(e)
        } catch (e: LinkageError) {
            // Its native library does not load on this phone.
            return notStarted(e)
        }
        connection?.accept(offer, choice)
    }

    private fun notStarted(problem: Throwable) {
        val line = "libwebrtc did not start: ${problem.javaClass.simpleName}: ${problem.message}"
        // Once: the page may keep trying.
        if (line != startProblem) log(line)
        startProblem = line
        fail(STREAM_NOT_STARTED)
    }

    private fun ended(ended: Connection, message: String?) {
        if (ended !== connection) return
        if (message != null) fail(message)
        disconnect()
    }

    private fun fail(message: String) {
        log("Told the browser: $message")
        send(SignalMessages.error(message))
    }

    private fun disconnect() {
        val old = connection ?: return
        connection = null
        old.close()
    }

    private companion object {
        const val MAX_BACKLOG = 1024L * 1024
    }
}
