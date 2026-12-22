package dev.silas.vmdroid.link

/**
 * Keeps the clipboards of the browser's computer and Linux the same, for text. The phone's own
 * clipboard has no part in it.
 *
 * Both sides report every change, also the ones that came from the other side. Remembering the
 * last text stops it from going back and forth forever.
 */
class ClipboardSync(
    /** Sends a text to Linux without waiting; false when Linux did not take it. */
    private val toLinux: (String) -> Boolean,
) {
    /** Only while the VM runs: what comes before or after is refused, not kept for another run. */
    private var active = false
    private var last: String? = null

    /** Sends a text to the browser, without waiting. Null while there is none. */
    private var browser: ((String) -> Unit)? = null

    /** Linux's last text while no browser was there to get it. */
    private var forBrowser: String? = null

    /** The browser's last text while Linux did not take it. */
    private var forLinux: String? = null

    /** The VM starts, with all the boots that the start may take. */
    @Synchronized
    fun start() {
        forget()
        active = true
    }

    @Synchronized
    fun connect(toBrowser: (String) -> Unit) {
        browser = toBrowser
        forBrowser?.let(toBrowser)
        forBrowser = null
    }

    @Synchronized
    fun disconnect() {
        browser = null
    }

    @Synchronized
    fun fromBrowser(text: String) {
        if (!takes(text)) return
        // Either way it is newer than what waits for either side.
        forBrowser = null
        forLinux = null
        if (text == last) return
        if (toLinux(text)) last = text else forLinux = text
    }

    @Synchronized
    fun fromLinux(text: String) {
        if (!takes(text) || text == last) return
        last = text
        forLinux = null
        val send = browser
        if (send != null) send(text) else forBrowser = text
    }

    /** Linux forgot what it had, for example after a restart, so the same text goes again. */
    @Synchronized
    fun linuxConnected() {
        last = null
        forLinux?.let(::fromBrowser)
    }

    /** The VM ended: its texts are not kept for the next run. */
    @Synchronized
    fun forget() {
        active = false
        last = null
        forBrowser = null
        forLinux = null
    }

    private fun takes(text: String) =
        active && text.isNotEmpty() && text.length <= Protocol.CLIPBOARD_LIMIT && text.encodeToByteArray().size <= Protocol.CLIPBOARD_LIMIT
}
