package dev.silas.vmdroid.ui

/**
 * What the app's window does with the phone's screen. [keptOn] keeps it on, [dimmed] sets the lowest brightness, and
 * [black] covers the app with a black surface, which costs an OLED panel least.
 */
enum class ScreenMode(val keptOn: Boolean, val dimmed: Boolean, val black: Boolean) {
    SYSTEM(keptOn = false, dimmed = false, black = false),
    BRIGHT(keptOn = true, dimmed = false, black = false),
    DIMMED(keptOn = true, dimmed = true, black = true),
}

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
    private var waking = false

    /**
     * To be told every touch event; [begins] is true for the first one of a gesture. Returns whether the event is only
     * to wake the screen: a gesture that starts on the black surface must not reach what is hidden under it.
     */
    fun touch(begins: Boolean): Boolean {
        if (begins) waking = shown.black
        brightUntil = now() + BRIGHT_MS
        refresh()
        return waking
    }

    fun refresh() {
        val left = brightUntil - now()
        val mode = screenMode(keepOn, connected, inFront, left > 0)
        if (mode == ScreenMode.BRIGHT) later(left)
        if (mode == shown) return
        if (mode.keptOn != shown.keptOn) log(if (mode.keptOn) "Screen: kept on (dimmed)" else "Screen: no longer kept on")
        shown = mode
        show(mode)
    }

    private companion object {
        const val BRIGHT_MS = 10_000L
    }
}
