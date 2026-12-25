package dev.silas.vmdroid.link

/**
 * The lines in the log about the connection of one link, such as that for sound. One for a whole run of the VM, with all
 * its boots, like [GuestLines]: Linux can connect and hang up as often as it likes. Safe from any thread.
 */
class LinkLines(
    /** What the link brings, as the log calls it. */
    private val name: String,
    private val log: (String) -> Unit,
    /** Milliseconds of a clock that never goes back. */
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    /** The last line's problem. Empty if the last line said that the link is connected. */
    private var last: String? = null

    /** When a problem was logged. Null if none was since the link was connected. */
    private var since: Long? = null

    /** How many connections were lost that had worked. From [MAX_LOST] on, nothing more is said until the run ends. */
    private var lost = 0

    /** A new boot of the VM, with a link of its own. */
    @Synchronized
    fun begin() {
        last = null
        since = null
    }

    /** The link works. */
    @Synchronized
    fun connected() {
        if (last != "" && lost < MAX_LOST) log("$name is connected")
        last = ""
        since = null
    }

    /**
     * The link tries again each second, also while Linux shuts down. So only the first problem is logged at once, then
     * at most one in [WINDOW_MS], and never the same twice in a row.
     */
    @Synchronized
    fun failed(problem: Exception) {
        if (lost >= MAX_LOST) return
        val wasConnected = last == ""
        val line = firstLine(problem)
        if (line == last || since?.let { now() - it < WINDOW_MS } == true) return
        log("no $name: $line")
        last = line
        since = now()
        if (wasConnected && ++lost == MAX_LOST) {
            log("Linux keeps losing the $name's connection; further lines of this kind are left out")
        }
    }

    private companion object {
        const val MAX_LOST = 5
        const val WINDOW_MS = 30_000L
    }
}
