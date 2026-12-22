package dev.silas.vmdroid.stream

import java.nio.ByteBuffer
import java.util.concurrent.locks.Condition
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * What Linux plays, on its way from the sound link's thread to libwebrtc's: 48 kHz, 16-bit stereo.
 *
 * The buffer holds 200 ms and drops the oldest when full, but is normally empty: a [read] waits for the
 * next sound instead of keeping some in reserve, because the browser has a jitter buffer already.
 */
internal class GuestAudio(
    private val now: () -> Long = System::nanoTime,
    /** Waits for the condition, at most that many nanoseconds. */
    private val pause: (Condition, Long) -> Unit = { condition, nanos -> condition.awaitNanos(nanos) },
) {
    private val lock = ReentrantLock()
    private val arrived = lock.newCondition()
    private val ring = ByteArray(CAPACITY)
    private var start = 0
    private var size = 0

    /** Bytes of silence since the last sound. */
    private var silence = 0
    private var playing = false
    private var listener: ((Boolean) -> Unit)? = null

    /** When the sound read so far has been played, if it is played at once. */
    private var playedUntil = now()

    /**
     * [listener] is told when Linux starts to play, and when it has been silent for 200 ms. It starts
     * from silence, without what was played before. It is called on [feed]'s thread and must not block.
     */
    fun listen(listener: ((Boolean) -> Unit)?) = lock.withLock {
        this.listener = listener
        playing = false
        size = 0
    }

    /** Takes one payload of the guest, of any size. Empty means silence. Never blocks. */
    fun feed(pcm: ByteArray) {
        val whole = pcm.size - pcm.size % FRAME
        if (whole == 0 && pcm.isNotEmpty()) return
        val silent = (0 until whole).all { pcm[it] == ZERO }
        val change = lock.withLock {
            if (silent && !playing) return
            // After an empty payload no more comes until the next sound.
            silence = if (!silent) 0 else if (whole == 0) HOLD else minOf(silence + whole, HOLD)
            val before = playing
            playing = silence < HOLD
            // What nobody read before the silence would only delay the new sound.
            if (playing && !before) size = 0
            store(pcm, whole)
            arrived.signal()
            if (playing != before) listener else null
        }
        change?.invoke(!silent)
    }

    private fun store(pcm: ByteArray, length: Int) {
        val kept = minOf(length, CAPACITY)
        val dropped = maxOf(0, size + kept - CAPACITY)
        start = (start + dropped) % CAPACITY
        size -= dropped
        val end = (start + size) % CAPACITY
        val first = minOf(kept, CAPACITY - end)
        pcm.copyInto(ring, end, length - kept, length - kept + first)
        pcm.copyInto(ring, 0, length - kept + first, length)
        size += kept
    }

    /**
     * Fills [into], which holds at most 200 ms. Sound that is there is given at once, so that a delay is
     * caught up with. Otherwise this waits a moment, and then gives silence at the speed of time.
     */
    fun read(into: ByteBuffer) = lock.withLock {
        into.clear()
        val wanted = into.remaining()
        playedUntil = playedUntil.coerceIn(now() - LATE_NS, now() + AHEAD_NS)
        while (size < wanted) {
            val left = playedUntil + LATE_NS - now()
            if (left <= 0) break
            pause(arrived, left)
        }
        playedUntil += wanted * NS_PER_SECOND / BYTES_PER_SECOND
        val taken = minOf(size, wanted)
        val first = minOf(taken, CAPACITY - start)
        into.put(ring, start, first).put(ring, 0, taken - first)
        start = (start + taken) % CAPACITY
        size -= taken
        while (into.hasRemaining()) into.put(ZERO)
    }

    companion object {
        const val SAMPLE_RATE = 48_000

        /** Two channels of 16 bits. */
        private const val FRAME = 4
        private const val BYTES_PER_SECOND = SAMPLE_RATE * FRAME
        private const val CAPACITY = BYTES_PER_SECOND / 5
        private const val HOLD = BYTES_PER_SECOND / 5
        private const val NS_PER_SECOND = 1_000_000_000L

        /** Linux sends 20 ms at a time; this is one such piece that is a whole piece late. */
        private const val LATE_NS = 40_000_000L
        private const val AHEAD_NS = 200_000_000L
        private const val ZERO: Byte = 0
    }
}
