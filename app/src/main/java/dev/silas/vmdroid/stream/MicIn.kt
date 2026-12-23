package dev.silas.vmdroid.stream

import org.webrtc.AudioTrackSink
import java.nio.ByteBuffer

/**
 * The microphone of the browser's computer, on its way to Linux. It is the sink of the track that the browser
 * sends, see [SoundTrack]; the phone's own microphone has no part in this.
 *
 * Sound goes on only while a program in Linux listens and the browser says that its microphone is on.
 * Everything else is dropped here, and nothing of it is kept.
 *
 * Safe from any thread.
 */
class MicIn(
    /** Takes 20 ms, see [MicPcm]. Must not block. */
    private val send: (ByteArray) -> Unit,
) : AudioTrackSink {
    private val pcm = MicPcm { send(it) }
    private var listens = false
    private var browserSends = false

    /** Set while a browser is connected. */
    private var toBrowser: ((ByteArray) -> Unit)? = null

    /** Whether a program in Linux listens. */
    @Synchronized
    fun linuxListens(listens: Boolean) {
        if (listens == this.listens) return
        this.listens = listens
        pcm.reset()
        toBrowser?.invoke(MicWanted.message(listens))
    }

    /** [sendToBrowser] gets whether Linux listens, now and on each change. It must not block. */
    @Synchronized
    fun connect(sendToBrowser: (ByteArray) -> Unit) {
        toBrowser = sendToBrowser
        browserSends = false
        sendToBrowser(MicWanted.message(listens))
    }

    /** What the browser says about its microphone. */
    @Synchronized
    fun browserSends(on: Boolean) {
        browserSends = on && toBrowser != null
        pcm.reset()
    }

    @Synchronized
    fun disconnect() {
        toBrowser = null
        browserSends = false
    }

    /** On a thread of libwebrtc, every 10 ms. [data] is only valid during the call. */
    @Synchronized
    override fun onData(data: ByteBuffer, bits: Int, rate: Int, channels: Int, frames: Int, timestampMs: Long) {
        if (listens && browserSends) pcm.add(data, bits, rate, channels, frames)
    }
}
