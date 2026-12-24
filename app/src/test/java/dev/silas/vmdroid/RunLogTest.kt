package dev.silas.vmdroid

import dev.silas.vmdroid.vm.LogClock
import dev.silas.vmdroid.vm.RunLog
import dev.silas.vmdroid.vm.stamped
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalTime

class StampedTest {
    private val wall = LocalTime.of(9, 5, 7, 900_000_000)

    private fun after(milliseconds: Long) = stamped("a line", 5_000 + milliseconds, 5_000, wall)

    @Test
    fun `before a run a line has the time of day`() {
        assertEquals("09:05:07 a line", stamped("a line", 123_456, null, wall))
    }

    @Test
    fun `in a run it has the minutes and seconds since the run's first line`() {
        assertEquals("00:00 a line", after(0))
        assertEquals("00:00 a line", after(999))
        assertEquals("00:59 a line", after(59_000))
        assertEquals("01:00 a line", after(60_000))
        assertEquals("59:59 a line", after(3_599_999))
        assertEquals("125:07 a line", after(7_507_000))
    }

    @Test
    fun `a text of several lines gets one prefix`() {
        assertEquals("00:01 first\nsecond", stamped("first\nsecond", 1_000, 0, wall))
    }
}

class RunLogTest {
    private class Fixed : LogClock {
        override var elapsed = 1_000_000L
        override var wall: LocalTime = LocalTime.of(14, 30)
    }

    private val clock = Fixed()
    private val system = mutableListOf<String>()
    private val log = RunLog("build", clock) { system += it }

    @Test
    fun `lines get the run's time from the start of a run and the time of day after it`() {
        clock.elapsed += 30_000
        log.start("build")
        clock.elapsed += 61_000
        log.add("starting")
        log.end()
        clock.wall = LocalTime.of(14, 32, 1)
        log.add("Imported the Linux image")
        assertEquals(listOf("00:00 build", "01:01 starting", "14:32:01 Imported the Linux image"), log.lines.value)
    }

    @Test
    fun `the seeded line and what follows it before the first run have the time of day`() {
        log.add("Imported the Linux image")
        assertEquals(listOf("14:30:00 build", "14:30:00 Imported the Linux image"), log.lines.value)
    }

    @Test
    fun `the system log gets the lines without the time`() {
        log.start("build")
        log.add("starting")
        assertEquals(listOf("build", "starting"), system)
    }

    @Test
    fun `keeps the last 5000 lines`() {
        log.start("build")
        repeat(5_000) { log.add("line $it") }
        assertEquals(5_000, log.lines.value.size)
        assertEquals("00:00 line 0", log.lines.value.first())
        assertEquals("00:00 line 4999", log.lines.value.last())
    }
}
