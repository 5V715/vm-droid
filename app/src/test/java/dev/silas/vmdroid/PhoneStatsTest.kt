package dev.silas.vmdroid

import dev.silas.vmdroid.stream.Limitation
import dev.silas.vmdroid.stream.PhoneStats
import dev.silas.vmdroid.stream.StreamIds
import dev.silas.vmdroid.stream.StreamStats
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class PhoneStatsTest {
    private fun message(fps: Int = 60, kbps: Int = 8000, encodeMs: Float? = 8.3f, limitation: Limitation = Limitation.NONE) =
        PhoneStats.message(StreamStats(1920, 1080, fps, kbps, encodeMs, limitation))

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    /** The same bytes as in latency.test.ts. */
    @Test
    fun theBrowserGetsEncodeTimeFramesBitrateAndLimitation() {
        assertArrayEquals(
            bytes(38, 0, 0, 0, 9, 0, 83, 0, 60, 0, 0, 0x1f, 0x40, 2),
            message(limitation = Limitation.BANDWIDTH),
        )
        assertEquals(listOf(0, 1, 2, 3), Limitation.entries.map { message(limitation = it).last().toInt() })
    }

    @Test
    fun anUnknownEncodeTimeIsZero() {
        assertArrayEquals(bytes(38, 0, 0, 0, 9, 0, 0, 0, 0, 0, 0, 0, 0, 0), message(0, 0, null))
    }

    /** The page drops a message with more than these. */
    @Test
    fun whatDoesNotFitIsTheLargestThatDoes() {
        assertArrayEquals(
            bytes(38, 0, 0, 0, 9, 0xff, 0xff, 0, 240, 0, 0x0f, 0x42, 0x40, 0),
            message(fps = 100_000, kbps = Int.MAX_VALUE, encodeMs = 1e9f),
        )
        assertArrayEquals(message(0, 0, null), message(fps = -1, kbps = -1, encodeMs = -1f))
    }

    /** A browser delays the picture to match the sound of the same stream. */
    @Test
    fun pictureAndSoundAreDifferentStreams() {
        assertNotEquals(StreamIds.PICTURE, StreamIds.SOUND)
    }
}
