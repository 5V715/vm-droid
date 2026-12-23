package dev.silas.vmdroid.stream

/**
 * Brings the text last copied in Linux to the page. Linux decides how often and how much it copies, so only one text
 * waits: a newer one replaces it, because a clipboard holds only the last anyway, and dropping the newer one would
 * leave the browser with a text that Linux has no longer. At most one [post] waits, as in [MicWanted].
 */
internal class GuestText(
    /** Runs the action later, on the connection's thread. Must not block. */
    private val post: (() -> Unit) -> Unit,
    /** Sends the text to the page, on the connection's thread. False if there is no room for all of it. */
    private val deliver: (String) -> Boolean,
) {
    private var waiting: String? = null
    private var posted = false

    /** From any thread. Null if the browser has sent a newer text: the one that waits must not replace that. */
    fun set(text: String?) {
        synchronized(this) {
            waiting = text
            if (text == null || posted) return
            posted = true
        }
        post(::flush)
    }

    /** To be called now and then on the connection's thread. */
    fun retry() {
        val text = synchronized(this) { waiting } ?: return
        if (!deliver(text)) return
        synchronized(this) { if (waiting === text) waiting = null }
    }

    private fun flush() {
        synchronized(this) { posted = false }
        retry()
    }
}
