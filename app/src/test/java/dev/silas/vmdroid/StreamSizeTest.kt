package dev.silas.vmdroid

import dev.silas.vmdroid.stream.StreamSize
import dev.silas.vmdroid.vm.DisplayMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamSizeTest {
    private fun clamp(width: Int, height: Int, maxWidth: Int = 1920, maxHeight: Int = 1200) =
        StreamSize.clamp(width, height, maxWidth, maxHeight)

    @Test
    fun clampKeepsNormalSizes() {
        assertEquals(DisplayMode(1920, 1080, 60), clamp(1920, 1080))
        assertEquals(DisplayMode(640, 480, 60), clamp(640, 480))
        assertEquals(DisplayMode(1920, 1200, 60), clamp(1920, 1200))
    }

    @Test
    fun clampRoundsToEven() {
        assertEquals(DisplayMode(1366, 768, 60), clamp(1367, 769))
    }

    @Test
    fun clampScalesDownKeepingAspect() {
        assertEquals(DisplayMode(1920, 1080, 60), clamp(5120, 2880))
        assertEquals(DisplayMode(674, 1200, 60), clamp(1080, 1920))
    }

    @Test
    fun clampRaisesTinyAndZero() {
        assertEquals(DisplayMode(640, 480, 60), clamp(0, 0))
        assertEquals(DisplayMode(640, 480, 60), clamp(10, 10))
        assertEquals(DisplayMode(640, 700, 60), clamp(-5, 700))
        assertEquals(DisplayMode(1920, 480, 60), clamp(1_000_000, 1))
    }

    @Test
    fun clampSurvivesEveryExtreme() {
        val values = listOf(Int.MIN_VALUE, -1, 0, 1, 641, 1919, 4097, Int.MAX_VALUE)
        for (w in values) for (h in values) for ((maxW, maxH) in listOf(1920 to 1200, 3841 to 2161, 0 to -1)) {
            val mode = clamp(w, h, maxW, maxH)
            assertTrue("$w x $h -> $mode", mode.width in 640..maxOf(maxW, 640) && mode.height in 480..maxOf(maxH, 480))
            assertTrue("$w x $h -> $mode", mode.width % 2 == 0 && mode.height % 2 == 0)
        }
    }
}
