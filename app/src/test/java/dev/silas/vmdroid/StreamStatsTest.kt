package dev.silas.vmdroid

import dev.silas.vmdroid.link.Backlog
import dev.silas.vmdroid.stream.Limitation
import dev.silas.vmdroid.stream.StatsMeter
import dev.silas.vmdroid.stream.StreamStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    private fun encoded(frames: Any?, seconds: Any?) =
        buildMap { put("framesEncoded", frames); put("totalEncodeTime", seconds) }

    @Test
    fun encodeTimeIsThatOfTheFramesSinceTheLastReading() {
        val meter = StatsMeter()
        assertNull("one reading is no difference", meter.update(encoded(100L, 1.0), 1.0).encodeMs)
        assertEquals(8f, meter.update(encoded(150L, 1.4), 2.0).encodeMs!!, 0.001f)
        assertEquals(20f, meter.update(encoded(BigInteger.valueOf(151), 1.42), 3.0).encodeMs!!, 0.001f)
    }

    @Test
    fun encodeTimeIsUnknownWithoutFramesOrAfterAReset() {
        val meter = StatsMeter()
        meter.update(encoded(100L, 1.0), 1.0)
        assertNull("no frame", meter.update(encoded(100L, 1.0), 2.0).encodeMs)
        assertNull("the counters went back", meter.update(encoded(10L, 0.1), 3.0).encodeMs)
        assertEquals("and count on from there", 10f, meter.update(encoded(20L, 0.2), 4.0).encodeMs!!, 0.001f)
        assertNull("only the time went back", meter.update(encoded(30L, 0.1), 5.0).encodeMs)
        for ((frames, seconds) in listOf(null to 9.0, 90L to null, "90" to 9.0, 90L to Double.NaN, 90L to Double.POSITIVE_INFINITY)) {
            assertNull("$frames $seconds", meter.update(encoded(frames, seconds), 6.0).encodeMs)
        }
        assertNull("nothing to compare with", meter.update(encoded(100L, 10.0), 7.0).encodeMs)
        assertEquals(10f, meter.update(encoded(110L, 10.1), 8.0).encodeMs!!, 0.001f)
    }

    @Test
    fun theReasonForALowerQualityIsRead() {
        fun limitation(reason: Any?) = StatsMeter().update(mapOf("qualityLimitationReason" to reason), 1.0).limitation
        assertEquals(
            listOf(Limitation.NONE, Limitation.CPU, Limitation.BANDWIDTH, Limitation.OTHER, Limitation.OTHER, Limitation.NONE),
            listOf("none", "cpu", "bandwidth", "other", "new", null).map(::limitation),
        )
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
