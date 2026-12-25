package dev.silas.vmdroid.stream

/**
 * Passes messages between the browser's `control` data channel and Linux.
 *
 * The calls never overlap. They come on [Peer]'s own thread, which also runs everything else about
 * the connection: they must not block, and must not wait for another thread that calls [Peer.close].
 */
interface ControlBridge {
    /**
     * The channel is open. [guestText] gives the browser a text copied in Linux, or with null takes back one that
     * is still on its way here. [micWanted] tells it whether Linux listens for a microphone. Both are safe from any
     * thread and do nothing once this connection is gone, and of both only the latest value is sure to arrive.
     */
    fun onOpen(micWanted: (Boolean) -> Unit, guestText: (String?) -> Unit)

    /** [data] is whatever the browser sent, at most 64 KiB. Not to be trusted. */
    fun onMessage(data: ByteArray)

    /** Comes once at the end of every connection, also of one that failed before [onOpen]. */
    fun onClose()
}

/** Ignores everything. */
object NoControl : ControlBridge {
    override fun onOpen(micWanted: (Boolean) -> Unit, guestText: (String?) -> Unit) = Unit
    override fun onMessage(data: ByteArray) = Unit
    override fun onClose() = Unit
}
