package dev.silas.vmdroid.web

/**
 * The other end of the `/signal` socket: the WebRTC peer. There is at most one socket, so
 * [onOpen] and [onClose] alternate, and [onMessage] only comes between an [onOpen] and its
 * [onClose].
 *
 * The calls never overlap, but come on any thread and with [WebServer]'s lock held: they must
 * return soon, must not wait for another thread that calls into the server, and must not call
 * [WebServer.stop].
 */
interface Signalling {
    /** A browser is connected. [send] is safe from any thread and does nothing once the socket is gone. */
    fun onOpen(send: (String) -> Unit)

    /** [text] is whatever the browser sent, at most 64 KiB. Not to be trusted. */
    fun onMessage(text: String)

    fun onClose()
}
