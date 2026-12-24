package dev.silas.vmdroid.ui

/** What the app's window does with the phone's screen. */
enum class ScreenMode { SYSTEM, BRIGHT, DIMMED }

/** [BRIGHT][ScreenMode.BRIGHT] and [DIMMED][ScreenMode.DIMMED] keep the screen on. */
fun screenMode(keepOn: Boolean, browserConnected: Boolean, inFront: Boolean, touchedLately: Boolean): ScreenMode = when {
    !(keepOn && browserConnected && inFront) -> ScreenMode.SYSTEM
    touchedLately -> ScreenMode.BRIGHT
    else -> ScreenMode.DIMMED
}

/**
 * Holds what [screenMode] goes by, and calls [show] when the answer changes. Used on the main thread only.
 *
 * [now] is in milliseconds of the clock that [later] waits by. [later] calls [refresh] after that many milliseconds, and
 * forgets what it was asked before.
 */
class ScreenKeeper(
    private val now: () -> Long,
    private val later: (Long) -> Unit,
    private val show: (ScreenMode) -> Unit,
    private val log: (String) -> Unit,
) {
    var keepOn = false
        set(value) {
            field = value
            refresh()
        }
    var connected = false
        set(value) {
            field = value
            refresh()
        }
    var inFront = false
        set(value) {
            field = value
            refresh()
        }
    private var brightUntil = 0L
    private var shown = ScreenMode.SYSTEM

    fun touched() {
        brightUntil = now() + BRIGHT_MS
        refresh()
    }

    fun refresh() {
        val left = brightUntil - now()
        val mode = screenMode(keepOn, connected, inFront, left > 0)
        if (mode == ScreenMode.BRIGHT) later(left)
        if (mode == shown) return
        val kept = mode != ScreenMode.SYSTEM
        if (kept != (shown != ScreenMode.SYSTEM)) log(if (kept) "Screen: kept on (dimmed)" else "Screen: no longer kept on")
        shown = mode
        show(mode)
    }

    private companion object {
        const val BRIGHT_MS = 10_000L
    }
}
