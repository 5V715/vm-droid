package dev.silas.vmdroid.stream

/**
 * Passes messages between the browser's `control` data channel and Linux.
 *
 * The calls never overlap. They come on [Peer]'s own thread, which also runs everything else about
 * the connection: they must not block, and must not wait for another thread that calls [Peer.close].
 */
interface ControlBridge {
    /**
     * The channel is open. [sendToBrowser] is safe from any thread, sends one binary message, and does
     * nothing once this connection is gone. [micWanted] tells the browser whether Linux listens for a microphone; it
     * is safe from any thread too, and only the latest value is sure to arrive.
     */
    fun onOpen(micWanted: (Boolean) -> Unit, sendToBrowser: (ByteArray) -> Unit)

    /** [data] is whatever the browser sent, at most 64 KiB. Not to be trusted. */
    fun onMessage(data: ByteArray)

    /** Comes once at the end of every connection, also of one that failed before [onOpen]. */
    fun onClose()
}

/** Ignores everything. */
object NoControl : ControlBridge {
    override fun onOpen(micWanted: (Boolean) -> Unit, sendToBrowser: (ByteArray) -> Unit) = Unit
    override fun onMessage(data: ByteArray) = Unit
    override fun onClose() = Unit
}
