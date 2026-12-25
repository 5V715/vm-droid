package dev.silas.vmdroid.ui

import android.view.KeyEvent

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
 * Whether a key pressed on the black surface also does what it always does. The volume, media and headset keys act on the
 * phone's sound, not on anything hidden under the surface.
 */
fun actsThroughBlack(keyCode: Int): Boolean = when (keyCode) {
    KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE,
    KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY,
    KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP, KeyEvent.KEYCODE_MEDIA_NEXT,
    KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
    -> true
    else -> false
}

/**
 * Holds what [screenMode] goes by, and calls [show] when the answer changes. Used on the main thread only.
 *
 * [now] is in milliseconds of the clock that [later] waits by. [later] calls [refresh] after that many milliseconds, and
 * forgets what it was asked before.
 *
 * Input that comes while the screen is black only wakes it: what is hidden under the black surface must not get it.
 * The keys of [actsThroughBlack] are the exception.
 */
class ScreenKeeper(
    private val now: () -> Long,
    private val later: (Long) -> Unit,
    private val show: (ScreenMode) -> Unit,
    /** Told when it changes whether Back is only to wake the screen, see [back]. */
    private val holdBack: (Boolean) -> Unit,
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
    private var holdsBack = false

    /** The gesture that goes on, or that Android took away from the app, began on the black surface. */
    private var waking = false

    /** The keys that are down and were pressed on the black surface. */
    private val wakingKeys = mutableSetOf<Int>()

    /**
     * To be told every touch event: [begins] is true for the first one of a gesture, [completed] for the last one of a
     * gesture that the app saw to its end. Returns whether the event is only to wake the screen.
     */
    fun touch(begins: Boolean, completed: Boolean = false): Boolean {
        if (begins) waking = shown.black
        val onlyWakes = waking
        // Not when Android took the gesture away: that can be a swipe for Back, which then follows.
        if (completed) waking = false
        wake()
        return onlyWakes
    }

    /** As [touch], for every key event. A key that only wakes does so until it is let go. */
    fun key(code: Int, down: Boolean, repeated: Boolean = false): Boolean {
        if (down && !repeated) {
            waking = false
            if (shown.black && !actsThroughBlack(code)) wakingKeys += code else wakingKeys -= code
        }
        val onlyWakes = if (down) code in wakingKeys else wakingKeys.remove(code)
        wake()
        return onlyWakes
    }

    /** Back, while [holdBack] was told that it is only to wake the screen. */
    fun back() {
        waking = false
        wake()
    }

    private fun wake() {
        brightUntil = now() + BRIGHT_MS
        refresh()
    }

    fun refresh() {
        val left = brightUntil - now()
        val mode = screenMode(keepOn, connected, inFront, left > 0)
        if (mode == ScreenMode.BRIGHT) later(left)
        if (mode != shown) {
            if (mode.keptOn != shown.keptOn) log(if (mode.keptOn) "Screen: kept on (dimmed)" else "Screen: no longer kept on")
            shown = mode
            show(mode)
        }
        val holds = mode.black || (waking && mode.keptOn)
        if (holds != holdsBack) {
            holdsBack = holds
            holdBack(holds)
        }
    }

    private companion object {
        const val BRIGHT_MS = 10_000L
    }
}
