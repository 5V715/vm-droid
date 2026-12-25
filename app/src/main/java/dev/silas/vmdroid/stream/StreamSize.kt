package dev.silas.vmdroid.stream

import dev.silas.vmdroid.vm.DisplayMode

/** Turns the size of the browser's window, which can be anything, into one that Linux and the encoder take. */
object StreamSize {
    private const val MIN_WIDTH = 640
    private const val MIN_HEIGHT = 480
    private const val FPS = 60

    /**
     * Even numbers, because H.264 halves the colour resolution. Too large a window is scaled down with
     * its aspect kept, unless that would go below the minimum, which also wins over the maximum.
     */
    fun clamp(width: Int, height: Int, maxWidth: Int, maxHeight: Int): DisplayMode {
        val limitWidth = maxWidth.coerceAtLeast(MIN_WIDTH).toLong()
        val limitHeight = maxHeight.coerceAtLeast(MIN_HEIGHT).toLong()
        var w = width.coerceAtLeast(MIN_WIDTH).toLong()
        var h = height.coerceAtLeast(MIN_HEIGHT).toLong()
        if (w > limitWidth) {
            h = h * limitWidth / w
            w = limitWidth
        }
        if (h > limitHeight) {
            w = w * limitHeight / h
            h = limitHeight
        }
        return DisplayMode(even(w, MIN_WIDTH), even(h, MIN_HEIGHT), FPS)
    }

    private fun even(value: Long, min: Int) = value.toInt().coerceAtLeast(min) / 2 * 2
}
