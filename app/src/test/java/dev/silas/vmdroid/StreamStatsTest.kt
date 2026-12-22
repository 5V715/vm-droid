package dev.silas.vmdroid

import dev.silas.vmdroid.stream.Backlog
import dev.silas.vmdroid.stream.StatsMeter
import dev.silas.vmdroid.stream.StreamStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

class StreamStatsTest {
    /** The types that libwebrtc's Java side uses. */
    private fun members(bytes: Long, fps: Double? = 59.7) = buildMap<String, Any> {
        put("frameWidth", 1920L)
        put("frameHeight", 1080L)
        put("bytesSent", BigInteger.valueOf(bytes))
        fps?.let { put("framesPerSecond", it) }
    }

    @Test
    fun bitrateIsTheDifferenceBetweenTwoReadings() {
        val meter = StatsMeter()
        assertEquals(StreamStats(1920, 1080, 60, 0), meter.update(members(5_000_000), 1_000_000.0))
        assertEquals(StreamStats(1920, 1080, 60, 8000), meter.update(members(6_000_000), 2_000_000.0))
        assertEquals(StreamStats(1920, 1080, 60, 4000), meter.update(members(7_000_000), 4_000_000.0))
    }

    @Test
    fun missingAndOddReadingsAreZero() {
        val meter = StatsMeter()
        assertEquals(StreamStats(0, 0, 0, 0), meter.update(emptyMap(), 0.0))
        assertEquals(StreamStats(0, 0, 0, 0), meter.update(mapOf("frameWidth" to "wide"), 0.0))
        meter.update(members(1000, fps = null), 1_000_000.0)
        assertEquals("no time has passed", 0, meter.update(members(2000), 1_000_000.0).kbps)
        assertEquals("the counter went back", 0, meter.update(members(500), 2_000_000.0).kbps)
    }

    @Test
    fun backlogHasALimit() {
        val backlog = Backlog(1000)
        assertTrue(backlog.add(400))
        assertTrue(backlog.add(400))
        assertFalse(backlog.add(400))
        backlog.remove(400)
        assertTrue(backlog.add(400))
    }

    @Test
    fun emptyMessagesFillTheBacklogToo() {
        val backlog = Backlog(1000)
        assertTrue((1..1000).any { !backlog.add(0) })
    }
}
