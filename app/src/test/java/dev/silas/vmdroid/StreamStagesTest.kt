package dev.silas.vmdroid

import dev.silas.vmdroid.stream.AppCounts
import dev.silas.vmdroid.stream.SenderCounts
import dev.silas.vmdroid.stream.StageCounts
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
}
