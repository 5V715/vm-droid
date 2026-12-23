package dev.silas.vmdroid.link

import dev.silas.vmdroid.avf.AvfException
import java.io.IOException

/**
 * The audio link's lines in the log about its connection. One for a whole run of the VM, with all its boots, like
 * [GuestLines]: Linux can connect and hang up as often as it likes. Safe from any thread.
 */
class SoundLines(
    private val log: (String) -> Unit,
    /** Milliseconds of a clock that never goes back. */
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    /** The last line's problem. Empty if the last line said that sound is connected. */
    private var last: String? = null

    /** When a problem was logged. Null if none was since sound was connected. */
    private var since: Long? = null

    /** How many connections were lost that had brought sound. From [MAX_LOST] on, nothing more is said until the run ends. */
    private var lost = 0

    /** A new boot of the VM, with a link of its own. */
    @Synchronized
    fun begin() {
        last = null
        since = null
    }

    /** Sound arrived. */
    @Synchronized
    fun connected() {
        if (last != "" && lost < MAX_LOST) log("sound is connected")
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
        log("no sound: $line")
        last = line
        since = now()
        if (wasConnected && ++lost == MAX_LOST) {
            log("Linux keeps losing the sound's connection; further lines of this kind are left out")
        }
    }

    private companion object {
        const val MAX_LOST = 5
        const val WINDOW_MS = 30_000L
    }
}

/**
 * What [problem] says, or its class if it says nothing. An exception that is not expected of a connection is named too,
 * as its message alone may mean little. AVF's messages go on with a "Caused by:" on lines of their own.
 */
internal fun firstLine(problem: Exception): String {
    val said = problem.message?.lineSequence()?.firstOrNull()?.trim()?.ifEmpty { null } ?: return problem.javaClass.name
    return if (problem is IOException || problem is AvfException) said else "${problem.javaClass.simpleName}: $said"
}
