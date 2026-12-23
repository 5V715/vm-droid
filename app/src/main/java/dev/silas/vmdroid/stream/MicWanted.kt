package dev.silas.vmdroid.stream

import dev.silas.vmdroid.link.Protocol

/**
 * Tells the page whether a program in Linux listens for a microphone. Linux decides how often that changes, so
 * only the latest value is kept, at most one [post] waits, and a message that was refused is tried again.
 */
internal class MicWanted(
    /** Runs the action later, on the connection's thread. Must not block. */
    private val post: (() -> Unit) -> Unit,
    /** Sends a message to the page, on the connection's thread. False if it was not taken. */
    private val deliver: (ByteArray) -> Boolean,
) {
    private var latest: Boolean? = null
    private var posted = false

    /** What the page knows. Only used on the connection's thread. */
    private var delivered: Boolean? = null

    /** From any thread. */
    fun set(wanted: Boolean) {
        synchronized(this) {
            latest = wanted
            if (posted) return
            posted = true
        }
        post(::flush)
    }

    /** To be called now and then on the connection's thread. */
    fun retry() = send(synchronized(this) { latest })

    private fun flush() = send(
        synchronized(this) {
            posted = false
            latest
        },
    )

    private fun send(wanted: Boolean?) {
        if (wanted != null && wanted != delivered && deliver(message(wanted))) delivered = wanted
    }

    companion object {
        fun message(wanted: Boolean): ByteArray = Protocol.encode(Protocol.MIC_WANTED, byteArrayOf(if (wanted) 1 else 0))
    }
}
