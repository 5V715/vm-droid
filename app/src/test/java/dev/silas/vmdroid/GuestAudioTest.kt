package dev.silas.vmdroid

import dev.silas.vmdroid.stream.GuestAudio
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.random.Random

class GuestAudioTest {
    /** Nanoseconds. Only waiting makes it pass. */
    private var clock = 0L

    /** When pieces of 20 ms come. They come while a read waits, as from the sound link's thread. */
    private val arrivals = ArrayDeque<Long>()
    private val changes = mutableListOf<Boolean>()
    private val audio = GuestAudio({ clock }) { _, nanos ->
        val until = clock + nanos
        clock = maxOf(clock, minOf(until, arrivals.firstOrNull() ?: until))
        deliver()
    }.also { it.listen(changes::add) }

    /** [ms] of sound in which every byte is [value]. */
    private fun sound(ms: Int, value: Int) = ByteArray(ms * BYTES_PER_MS) { value.toByte() }
    private fun read(ms: Int = 10): ByteArray {
        val into = ByteBuffer.allocateDirect(ms * BYTES_PER_MS)
        audio.read(into)
        return ByteArray(into.capacity()).also { into.duplicate().apply { clear() }.get(it) }
    }

    private fun deliver() {
        while (arrivals.isNotEmpty() && arrivals.first() <= clock) {
            arrivals.removeFirst()
            audio.feed(sound(20, 1))
        }
    }

    /** Reads until every piece has come, and returns how many reads gave silence and the longest wait in ms. */
    private fun play(): Pair<Int, Long> {
        var gaps = 0
        var longest = 0L
        deliver()
        while (arrivals.isNotEmpty()) {
            val before = clock
            if (read().all { it == 0.toByte() }) gaps++
            longest = maxOf(longest, clock - before)
        }
        return gaps to longest / MS
    }

    @Test
    fun emptyBufferReadsSilence() = assertArrayEquals(sound(10, 0), read())

    @Test
    fun fedAudioComesOutInOrder() {
        audio.feed(sound(20, 1))
        audio.feed(sound(20, 2))
        assertArrayEquals(sound(20, 1) + sound(20, 2), read() + read() + read() + read())
        assertEquals("sound that is there is not waited for", 0L, clock)
        assertArrayEquals(sound(10, 0), read())
    }

    @Test
    fun overflowDropsTheOldest() {
        for (i in 1..20) audio.feed(sound(20, i))
        for (i in 11..20) assertArrayEquals(sound(20, i), read(20))
        assertArrayEquals(sound(10, 0), read())
    }

    @Test
    fun onePayloadLargerThanTheBufferKeepsItsEnd() {
        audio.feed(sound(20, 9))
        audio.feed(sound(300, 1) + sound(200, 2))
        assertArrayEquals(sound(200, 2), read(200))
        assertArrayEquals(sound(10, 0), read())
    }

    @Test
    fun emptyPayloadMeansSilenceNotAnError() {
        audio.feed(ByteArray(0))
        assertEquals(emptyList<Boolean>(), changes)
        audio.feed(sound(20, 1))
        audio.feed(ByteArray(0))
        assertEquals(listOf(true, false), changes)
        assertArrayEquals(sound(20, 1), read(20))
        assertArrayEquals(sound(10, 0), read())
    }

    @Test
    fun aPieceOfASampleIsCutOff() {
        audio.feed(byteArrayOf(5, 5, 5))
        assertEquals(emptyList<Boolean>(), changes)
        audio.feed(sound(10, 1) + byteArrayOf(5, 5, 5))
        audio.feed(sound(10, 2))
        assertArrayEquals(sound(10, 1) + sound(10, 2), read(20))
    }

    @Test
    fun silenceIsReportedAfter200Ms() {
        audio.feed(sound(20, 1))
        repeat(9) { audio.feed(sound(20, 0)) }
        assertEquals(listOf(true), changes)
        audio.feed(sound(20, 0))
        assertEquals(listOf(true, false), changes)
        repeat(50) { audio.feed(sound(20, 0)) }
        assertEquals(listOf(true, false), changes)
    }

    @Test
    fun aShortPauseIsNoSilence() {
        repeat(5) {
            audio.feed(sound(20, 1))
            repeat(9) { audio.feed(sound(20, 0)) }
        }
        assertEquals(listOf(true), changes)
    }

    @Test
    fun afterSilenceOnlyTheNewSoundIsRead() {
        audio.feed(sound(20, 1))
        repeat(20) { audio.feed(sound(20, 0)) }
        audio.feed(sound(20, 2))
        assertEquals(listOf(true, false, true), changes)
        assertArrayEquals(sound(20, 2), read(20))
    }

    @Test
    fun aNewListenerHearsOfSoundThatIsPlayingAndGetsNoneOfTheOld() {
        audio.feed(sound(20, 1))
        val later = mutableListOf<Boolean>()
        audio.listen(later::add)
        audio.feed(sound(20, 2))
        assertEquals(listOf(true), later)
        assertEquals(listOf(true), changes)
        assertArrayEquals(sound(20, 2), read(20))
    }

    @Test
    fun soundThatIsALittleLateIsWaitedFor() {
        arrivals += listOf(0L, 40 * MS)
        assertEquals(0 to 40L, play())
    }

    @Test
    fun aNewSoundAfterSilenceHasTheSamePatience() {
        read()
        // Nobody reads while Linux is silent.
        clock += 5_000 * MS
        // The second piece comes 15 ms late.
        for (at in listOf(0L, 35L, 40L, 75L, 80L)) arrivals += clock + at * MS
        assertEquals(0, play().first)
    }

    @Test
    fun aSlightlySlowerGuestLeavesNoGaps() {
        clock = 5_000 * MS
        read()
        // An hour, at 100 millionths less than the phone's speed.
        for (i in 0L until 180_000L) arrivals += clock + i * 20_002_000L
        assertEquals(0, play().first)
    }

    @Test
    fun aStallAfterABurstIsNotWaitedForLongerThanAnyOther() {
        repeat(10) { arrivals += clock }
        arrivals += clock + 300 * MS
        val (gaps, longest) = play()
        assertEquals(40L, longest)
        // Silence from 40 ms on, every 10 ms, until the sound is back.
        assertEquals(26, gaps)
    }

    @Test
    fun noReadWaitsLongerThan40Ms() {
        val random = Random(1)
        var at = 0L
        repeat(5_000) {
            at += random.nextLong(0, 90) * MS
            arrivals += at
        }
        assertEquals(40L, play().second)
    }

    @Test
    fun missingSoundIsFilledAtTheSpeedOfTime() {
        read()
        val start = clock
        repeat(100) { read() }
        assertEquals(1000L, (clock - start) / 1_000_000)
    }

    @Test
    fun aPauseInTheReadingIsNotMadeUpFor() {
        read()
        clock += 5_000_000_000
        val start = clock
        repeat(100) { read() }
        // The first one waits as for any sound that is late.
        assertEquals(40 + 990L, (clock - start) / 1_000_000)
    }

    private companion object {
        const val BYTES_PER_MS = 48 * 4
        const val MS = 1_000_000L
    }
}
