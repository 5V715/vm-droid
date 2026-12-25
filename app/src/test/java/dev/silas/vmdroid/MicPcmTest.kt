package dev.silas.vmdroid

import dev.silas.vmdroid.stream.MicPcm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class MicPcmTest {
    private val pieces = mutableListOf<ByteArray>()
    private val pcm = MicPcm { pieces += it }

    /** What came out, as samples. */
    private fun samples() = pieces.flatMap { piece ->
        val shorts = ByteBuffer.wrap(piece).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        List(shorts.remaining()) { shorts.get(it).toInt() }
    }

    /** A direct buffer in Java's own byte order, as libwebrtc hands it over. */
    private fun buffer(samples: List<Int>): ByteBuffer {
        val buffer = ByteBuffer.allocateDirect(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { buffer.putShort(it.toShort()) }
        buffer.flip()
        return buffer.order(ByteOrder.BIG_ENDIAN)
    }

    private fun add(samples: List<Int>, rate: Int = 48_000, channels: Int = 1) =
        pcm.add(buffer(samples), 16, rate, channels, samples.size / channels)

    @Test
    fun twoTimes10MsMakeOnePieceOf20Ms() {
        val input = List(960) { it * 30 - 14_000 }
        add(input.take(480))
        assertEquals(0, pieces.size)
        add(input.drop(480))
        assertEquals(listOf(1920), pieces.map { it.size })
        assertEquals(input, samples())
    }

    @Test
    fun stereoBecomesTheAverageOfItsChannels() {
        repeat(2) { add(List(480) { listOf(1000, -400) }.flatten(), channels = 2) }
        assertEquals(List(960) { 300 }, samples())
        pieces.clear()
        // The sum does not fit into 16 bits.
        repeat(2) { add(List(960) { 32_767 }, channels = 2) }
        assertEquals(List(960) { 32_767 }, samples())
        pieces.clear()
        repeat(2) { add(List(960) { -32_768 }, channels = 2) }
        assertEquals(List(960) { -32_768 }, samples())
    }

    @Test
    fun aSecondOfAnyRateIsFiftyPieces() {
        for (rate in listOf(48_000, 44_100, 16_000, 8_000, 96_000)) {
            pieces.clear()
            pcm.reset()
            val block = rate / 100
            repeat(101) { number ->
                add(List(block) { (20_000 * sin(2 * PI * 200 * (number * block + it) / rate)).toInt() }, rate)
            }
            assertEquals("$rate", 50, pieces.size)
            // Also at the borders of the blocks the tone goes on.
            samples().forEachIndexed { at, sample ->
                val expected = 20_000 * sin(2 * PI * 200 * at / 48_000)
                assertTrue("$rate: sample $at is $sample, not $expected", abs(sample - expected) < 70)
            }
        }
    }

    @Test
    fun blocksOfOddLengthsAreJoined() {
        val input = List(960 * 3) { it }
        var at = 0
        for (length in generateSequence(1) { it + 2 }) {
            if (at >= input.size) break
            add(input.subList(at, minOf(at + length, input.size)))
            at += length
        }
        assertEquals(3, pieces.size)
        assertEquals(input, samples())
    }

    @Test
    fun aBlockShorterThanAnnouncedIsReadOnlyAsFarAsItGoes() {
        val odd = ByteBuffer.allocateDirect(960 * 2 + 1)
        pcm.add(odd, 16, 48_000, 1, 5_000_000)
        assertEquals(1, pieces.size)
        pcm.add(ByteBuffer.allocateDirect(3), 16, 48_000, 2, 1)
        assertEquals(1, pieces.size)
    }

    @Test
    fun ofAnEndlessBlockOnlyTheLast100MsAreKept() {
        add(List(100) { 7 })
        val input = List(48_000) { it % 30_000 }
        add(input)
        assertEquals("the oldest is dropped, also what was carried", input.takeLast(4_800), samples())
    }

    @Test
    fun aFormatThatIsNotUnderstoodIsDropped() {
        val data = buffer(List(960) { 1 })
        pcm.add(data, 32, 48_000, 1, 480)
        pcm.add(data, 8, 48_000, 1, 960)
        for (rate in listOf(0, -1, 7_999, 192_001, Int.MAX_VALUE)) pcm.add(data, 16, rate, 1, 960)
        for (channels in listOf(0, -1, 9, Int.MAX_VALUE)) pcm.add(data, 16, 48_000, channels, 960)
        for (frames in listOf(0, -1, Int.MIN_VALUE)) pcm.add(data, 16, 48_000, 1, frames)
        assertEquals(0, pieces.size)
        pcm.add(data, 16, 48_000, 1, 960)
        assertEquals("none of it was carried", listOf(1920), pieces.map { it.size })
    }

    @Test
    fun aResetForgetsWhatWasCarried() {
        add(List(480) { 9 })
        pcm.reset()
        add(List(960) { 1 })
        assertEquals(List(960) { 1 }, samples())
    }
}
