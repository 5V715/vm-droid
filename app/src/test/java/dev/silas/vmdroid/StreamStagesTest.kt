package dev.silas.vmdroid

import dev.silas.vmdroid.display.Reads
import dev.silas.vmdroid.stream.AppCounts
import dev.silas.vmdroid.stream.SenderCounts
import dev.silas.vmdroid.stream.StageCounts
import dev.silas.vmdroid.stream.StageMeter
import dev.silas.vmdroid.stream.StatsEntry
import dev.silas.vmdroid.stream.senderCounts
import dev.silas.vmdroid.stream.stagesLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigInteger

class StreamStagesTest {
    private val before = StageCounts(
        AppCounts(10_000, linux = 1000, pickedUp = 900, toEncoder = 800),
        SenderCounts(5_000_000.0, encoded = 700.0, sent = 600.0, encodeSeconds = 7.0),
    )

    /** Two seconds later: 120, 100, 90, 80 and 70 frames, and 0.5 s spent encoding. */
    private val after = StageCounts(
        AppCounts(12_000, linux = 1120, pickedUp = 1000, toEncoder = 890),
        SenderCounts(7_000_000.0, encoded = 780.0, sent = 670.0, encodeSeconds = 7.5),
    )

    @Test
    fun `every stage is its counter's difference per second`() {
        assertEquals(
            "Stream stages: Linux 60, picked up 50, to the encoder 45, encoded 40, sent 35 fps, " +
                "encode 6.3 ms per frame, encoder asked for 60 fps",
            stagesLine(before, after, 60),
        )
    }

    @Test
    fun `the app's counters and libwebrtc's go by their own times`() {
        val later = after.copy(sender = after.sender.copy(atUs = 9_000_000.0))
        assertEquals(
            "Stream stages: Linux 60, picked up 50, to the encoder 45, encoded 20, sent 18 fps, encode 6.3 ms per frame",
            stagesLine(before, later, null),
        )
    }

    @Test
    fun `a stage that is not known is left out`() {
        val without = after.copy(app = after.app.copy(linux = null), sender = after.sender.copy(sent = null, encodeSeconds = null))
        assertEquals("Stream stages: picked up 50, to the encoder 45, encoded 40 fps", stagesLine(before, without, null))
        val unknownBefore = before.copy(app = before.app.copy(pickedUp = null, toEncoder = null))
        assertEquals("Stream stages: Linux 60 fps, encoder asked for 30 fps", stagesLine(unknownBefore, after.copy(sender = SenderCounts(7_000_000.0)), 30))
    }

    @Test
    fun `a counter that went back is left out, and one that stood still is 0`() {
        val odd = StageCounts(
            after.app.copy(linux = 3, pickedUp = 900),
            after.sender.copy(encoded = 700.0, sent = 5.0),
        )
        assertEquals("Stream stages: picked up 0, to the encoder 45, encoded 0 fps", stagesLine(before, odd, null))
    }

    /** The guest can write anything into the shared memory. */
    @Test
    fun `a negative count is none`() {
        val negative = before.copy(app = before.app.copy(linux = -5))
        assertEquals(
            "Stream stages: picked up 50, to the encoder 45, encoded 40, sent 35 fps, encode 6.3 ms per frame",
            stagesLine(negative, after, null),
        )
    }

    @Test
    fun `no time has passed, or nothing to compare with, is no line`() {
        assertNull(stagesLine(null, after, 60))
        assertNull(stagesLine(after, after, 60))
        val sameTime = StageCounts(after.app.copy(atMs = before.app.atMs), after.sender.copy(atUs = before.sender.atUs))
        assertNull(stagesLine(before, sameTime, 60))
        // Only the app's interval is empty: libwebrtc's stages are still there.
        assertEquals(
            "Stream stages: encoded 40, sent 35 fps, encode 6.3 ms per frame",
            stagesLine(before, after.copy(app = after.app.copy(atMs = before.app.atMs)), null),
        )
    }

    @Test
    fun `libwebrtc's counters are read in whatever number type they come`() {
        val video = StatsEntry(
            "outbound-rtp",
            mapOf("framesEncoded" to 780L, "framesSent" to BigInteger.valueOf(670), "totalEncodeTime" to 7.5),
        )
        assertEquals(after.sender, senderCounts(video, 7_000_000.0))
        val odd = StatsEntry("outbound-rtp", mapOf("framesEncoded" to "many", "totalEncodeTime" to Double.NaN))
        assertEquals(SenderCounts(1.0), senderCounts(odd, 1.0))
    }

    private val rates = "Stream stages: Linux 60, picked up 50, to the encoder 45, encoded 40, sent 35 fps, encode 6.3 ms per frame"

    private fun with(reads: Reads?) = after.copy(app = after.app.copy(reads = reads))

    @Test
    fun `the time that pictures were held goes at the end, with the longest split up`() {
        assertEquals(
            "$rates, encoder asked for 60 fps, read 4.2 ms per picture (longest 15 ms: waiting 12 ms, copying 3.4 ms)",
            stagesLine(before, with(Reads(100, 420_000_000, 11_600_000, 3_400_000)), 60),
        )
    }

    @Test
    fun `times have one decimal below 10 ms and none from there`() {
        assertEquals(
            "$rates, read 17 ms per picture (longest 100 ms: waiting 0.0 ms, copying 100 ms)",
            stagesLine(before, with(Reads(100, 1_670_000_000, 0, 100_000_000)), null),
        )
        assertEquals(
            "$rates, read 9.9 ms per picture (longest 10 ms: waiting 9.9 ms, copying 0.1 ms)",
            stagesLine(before, with(Reads(1, 9_940_000, 9_890_000, 80_000)), null),
        )
    }

    @Test
    fun `without a picture read there is nothing to say of reading, and reading alone is no line`() {
        assertEquals(rates, stagesLine(before, with(Reads(0, 0, 0, 0)), null))
        assertEquals(rates, stagesLine(before, with(null), null))
        val onlyReads = StageCounts(AppCounts(12_000, reads = Reads(1, 1, 1, 0)), SenderCounts(7_000_000.0))
        assertNull(stagesLine(before, onlyReads, null))
    }

    /** The guest can write anything into the shared memory. */
    @Test
    fun `a huge count from the guest is only a huge figure`() {
        val huge = after.copy(app = after.app.copy(linux = Long.MAX_VALUE))
        assertEquals(rates.replace("Linux 60", "Linux 2147483647"), stagesLine(before, huge, null))
    }

    @Test
    fun `after a new connection the first line covers only the time since then`() {
        val meter = StageMeter()
        meter.connected()
        assertNull(meter.line(before, null))
        assertEquals(rates, meter.line(after, null))
        meter.connected()
        // A minute of interruption, in which Linux drew and nothing was sent.
        val back = StageCounts(
            AppCounts(72_000, linux = 4720, pickedUp = 4600, toEncoder = 890),
            SenderCounts(67_000_000.0, encoded = 780.0, sent = 670.0),
        )
        assertNull("nothing since it is back yet", meter.line(back, null))
        val later = StageCounts(
            AppCounts(73_000, linux = 4780, pickedUp = 4660, toEncoder = 950),
            SenderCounts(68_000_000.0, encoded = 840.0, sent = 730.0),
        )
        assertEquals("Stream stages: Linux 60, picked up 60, to the encoder 60, encoded 60, sent 60 fps", meter.line(later, null))
    }
}
