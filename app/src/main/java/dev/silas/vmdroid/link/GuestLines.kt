package dev.silas.vmdroid.link

/**
 * The lines in the log that Linux can cause as often as it likes, so that they cannot fill it. One for a whole run of
 * the VM, with all its boots: Linux could reconnect or restart to begin a new count. Safe from any thread.
 */
class GuestLines(
    private val log: (String) -> Unit,
    /** Milliseconds of a clock that never goes back. */
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private var since = 0L
    private var count = 0

    /** How many connections were lost. From [MAX_LOST] on, nothing more is said about connections until the run ends. */
    private var lost = 0

    /** Linux's own error message: one short line, and only some in a minute. */
    @Synchronized
    fun error(payload: ByteArray) {
        if (count > 0 && now() - since >= WINDOW_MS) count = 0
        if (count == 0) since = now()
        // Stops counting there, so that it cannot overflow.
        if (count > MAX_LINES) return
        if (count++ == MAX_LINES) return log("Linux: more errors are left out for a minute")
        log("Linux: ${plainLine(payload.decodeToString(endIndex = minOf(payload.size, MAX_BYTES)), MAX_LENGTH)}")
    }

    /** Linux answers, on a new connection. [about] is what there is to say of it. */
    @Synchronized
    fun up(about: List<String>) {
        if (lost < MAX_LOST) about.forEach(log)
    }

    /** A connection that was [up] is gone. */
    @Synchronized
    fun lost(reason: String?) {
        if (lost >= MAX_LOST) return
        log("guest connection lost: $reason")
        if (++lost == MAX_LOST) log("Linux keeps reconnecting; further lines of this kind are left out")
    }

    /** Something that Linux sent was not taken. */
    @Synchronized
    fun dropped(what: String) {
        if (lost < MAX_LOST) log("Dropped from Linux: $what")
    }

    private companion object {
        const val MAX_LOST = 5
        const val WINDOW_MS = 60_000L
        const val MAX_LINES = 10
        const val MAX_LENGTH = 500

        /** The rest would not be shown. */
        const val MAX_BYTES = 4 * 1024
    }
}
