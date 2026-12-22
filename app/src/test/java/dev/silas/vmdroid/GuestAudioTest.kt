package dev.silas.vmdroid

import dev.silas.vmdroid.stream.GuestAudio
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer

class GuestAudioTest {
    /** Nanoseconds. Only waiting makes it pass. */
    private var clock = 0L

    /** Runs while a read waits, instead of the sound link's thread. */
    private var meanwhile: () -> Unit = {}
    private val changes = mutableListOf<Boolean>()
    private val audio = GuestAudio({ clock }) { _, nanos ->
        clock += nanos
        meanwhile()
    }.also { it.listen(changes::add) }

    /** [ms] of sound in which every byte is [value]. */
    private fun sound(ms: Int, value: Int) = ByteArray(ms * BYTES_PER_MS) { value.toByte() }
    private fun read(ms: Int = 10): ByteArray {
        val into = ByteBuffer.allocateDirect(ms * BYTES_PER_MS)
        audio.read(into)
        return ByteArray(into.capacity()).also { into.duplicate().apply { clear() }.get(it) }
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
        audio.feed(sound(10, 1))
        read()
        meanwhile = { audio.feed(sound(10, 2)) }
        assertArrayEquals(sound(10, 2), read())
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
        // Less what it may lag behind.
        assertEquals(990L, (clock - start) / 1_000_000)
    }

    private companion object {
        const val BYTES_PER_MS = 48 * 4
    }
}
