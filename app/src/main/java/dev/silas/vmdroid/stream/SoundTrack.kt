package dev.silas.vmdroid.stream

import org.webrtc.AudioTrack
import org.webrtc.AudioTrackSink
import org.webrtc.MediaConstraints
import org.webrtc.RtpSender
import org.webrtc.RtpTransceiver

/**
 * Linux's sound on one connection, as Opus. The sound itself comes from [GuestAudio], through the
 * recording that [StreamEngine] replaces. In the other direction the same transceiver brings the browser's
 * microphone, which goes to [mic] and is never played here, see [Connection.accept].
 *
 * Everything runs on the connection's thread.
 */
internal class SoundTrack(
    engine: StreamEngine,
    private val audio: GuestAudio,
    private val mic: AudioTrackSink,
    private val onThread: (() -> Unit) -> Unit,
    private val log: (String) -> Unit,
) : AutoCloseable {
    private val source = engine.factory.createAudioSource(UNCHANGED)
    private val track = engine.factory.createAudioTrack("sound", source)
    private var sender: RtpSender? = null

    /** The browser's. Belongs to the connection. */
    private var received: AudioTrack? = null
    private var complained = false

    /** Before the answer is made. */
    fun attach(transceiver: RtpTransceiver) {
        val sender = transceiver.sender
        sender.setTrack(track, false)
        // Must differ from the picture's, or browsers hold the picture back to match it, see StreamIds.
        sender.streams = listOf(StreamIds.SOUND)
        transceiver.direction = RtpTransceiver.RtpTransceiverDirection.SEND_RECV
        this.sender = sender
        received = (transceiver.receiver.track() as? AudioTrack)?.also { it.addSink(mic) }
    }

    /** Once the answer is applied: before, there are no encodings to set anything on. */
    fun start() {
        if (sender == null) return
        send(false)
        audio.listen { playing -> onThread { send(playing) } }
    }

    /**
     * While Linux is silent nothing is encoded or sent. This relies on libwebrtc to stop the recording when
     * the only sound is inactive, which is not proven for this build. If it goes on, [GuestAudio.read] still
     * keeps the pace.
     */
    private fun send(active: Boolean) {
        val sender = sender ?: return
        val parameters = sender.parameters
        for (encoding in parameters.encodings) {
            encoding.active = active
            encoding.maxBitrateBps = BITRATE
        }
        if (parameters.encodings.isNotEmpty() && sender.setParameters(parameters)) return
        if (!complained) log("libwebrtc did not take the sound's settings")
        complained = true
    }

    /** Before the connection is disposed, which disposes the sender. */
    fun stop() {
        if (sender != null) audio.listen(null)
        sender = null
        received?.removeSink(mic)
        received = null
    }

    /** After the connection is disposed. */
    override fun close() {
        track.dispose()
        source.dispose()
    }

    private companion object {
        const val BITRATE = 96_000

        /** libwebrtc takes the sound for a voice in a room, and would filter music away. */
        val UNCHANGED = MediaConstraints().apply {
            for (filter in listOf("EchoCancellation", "AutoGainControl", "NoiseSuppression", "HighpassFilter")) {
                mandatory += MediaConstraints.KeyValuePair("goog$filter", "false")
            }
        }
    }
}
