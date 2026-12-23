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

    /** False from a guest that is about to be shut down until the next one. */
    private var usable = true
    private var last: String? = null

    /** Sends a text to the browser, without waiting, see [connect]. Null while there is none. */
    private var browser: ((String?) -> Unit)? = null

    /** Linux's last text while no browser was there to get it. */
    private var forBrowser: String? = null

    /** The browser's last text while Linux did not take it. */
    private var forLinux: String? = null

    /** The VM starts, with all the boots that the start may take. */
    @Synchronized
    fun start() {
        forget()
        active = true
        usable = true
    }

    /** [toBrowser] gets each text for the browser, and null when one that it may still hold is outdated. */
    @Synchronized
    fun connect(toBrowser: (String?) -> Unit) {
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
        browser?.invoke(null)
        forLinux = null
        if (text == last) return
        if (usable && toLinux(text)) last = text else forLinux = text
    }

    @Synchronized
    fun fromLinux(text: String) {
        if (!usable || !takes(text) || text == last) return
        last = text
        forLinux = null
        val send = browser
        if (send != null) send(text) else forBrowser = text
    }

    /**
     * Linux forgot what it had, for example after a restart, so the same text goes again. A guest that
     * is not [usable], because another boot replaces it, gets nothing and is not listened to.
     */
    @Synchronized
    fun linuxConnected(usable: Boolean) {
        this.usable = usable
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
