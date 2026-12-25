package dev.silas.vmdroid.stream

import dev.silas.vmdroid.web.Signalling

internal const val STREAM_NOT_STARTED = "The phone cannot start the video stream."

/** Stands in for [Peer] when there is none: a browser that asks for the stream learns that it won't come. */
internal class NoStream : Signalling {
    private var send: ((String) -> Unit)? = null

    override fun onOpen(send: (String) -> Unit) {
        this.send = send
    }

    override fun onMessage(text: String) {
        send?.invoke(SignalMessages.error(STREAM_NOT_STARTED))
        // Once is enough.
        send = null
    }

    override fun onClose() {
        send = null
    }
}
