package dev.silas.vmdroid.link

/** The audio link's lines in the log about its connection. Only used on one thread. */
class SoundLines(
    private val log: (String) -> Unit,
    /** Milliseconds of a clock that never goes back. */
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    /** The last line's problem. Empty if the last line said that sound is connected. */
    private var last: String? = null

    /** When a problem was logged. Null if none was since sound was connected. */
    private var since: Long? = null

    /** Sound arrived. */
    fun connected() {
        if (last != "") log("sound is connected")
        last = ""
        since = null
    }

    /**
     * The link tries again each second, also while Linux shuts down. So only the first problem is logged at once, then
     * at most one in [WINDOW_MS], and never the same twice in a row.
     */
    fun failed(problem: Exception) {
        val line = firstLine(problem)
        if (line == last || since?.let { now() - it < WINDOW_MS } == true) return
        log("no sound: $line")
        last = line
        since = now()
    }

    private companion object {
        const val WINDOW_MS = 30_000L
    }
}

/** What [problem] says, or its class if it says nothing. AVF's messages go on with a "Caused by:" on lines of their own. */
internal fun firstLine(problem: Exception): String =
    problem.message?.lineSequence()?.firstOrNull()?.trim()?.ifEmpty { null } ?: problem.javaClass.name
