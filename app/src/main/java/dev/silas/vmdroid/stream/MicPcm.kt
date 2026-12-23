package dev.silas.vmdroid.stream

import dev.silas.vmdroid.link.Protocol
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Turns whatever libwebrtc delivers into what the guest takes: 48 kHz, 16-bit mono, little endian, in pieces
 * of 20 ms. What does not fill a piece waits for the next call, so never more than one piece is kept.
 */
internal class MicPcm(private val onPiece: (ByteArray) -> Unit) {
    private val piece = ByteBuffer.allocate(PIECE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
    private var rate = 0

    /** The last sample of the block before, which is number -1 of the next one. */
    private var last = 0

    /** Where in the next block the next sample to make lies, in 1/48000 of its samples. Not below -1 sample. */
    private var position = 0L

    /** Takes [frames] samples of each of [channels]. A format that makes no sense is dropped. */
    fun add(data: ByteBuffer, bits: Int, rate: Int, channels: Int, frames: Int) {
        if (bits != 16 || rate !in RATES || channels !in CHANNELS) return
        val samples = data.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val all = minOf(frames, samples.remaining() / (2 * channels))
        if (all <= 0) return
        // Of a longer block only the newest 100 ms.
        val skipped = maxOf(0, all - rate / 10)
        if (skipped > 0) reset()
        if (rate != this.rate) {
            this.rate = rate
            last = 0
            position = 0
        }
        val start = samples.position()
        fun sample(index: Int): Int {
            if (index < 0) return last
            var sum = 0
            for (channel in 0 until channels) sum += samples.getShort(start + 2 * ((skipped + index) * channels + channel))
            return sum / channels
        }

        val count = all - skipped
        while (true) {
            val index = Math.floorDiv(position, OUT_RATE).toInt()
            val part = Math.floorMod(position, OUT_RATE)
            // Between two samples, the second one is needed too.
            if (index >= count || (part > 0 && index + 1 >= count)) break
            val value = sample(index)
            put(if (part == 0L) value else value + ((sample(index + 1) - value) * part / OUT_RATE).toInt())
            position += rate
        }
        position -= count * OUT_RATE
        last = sample(count - 1)
    }

    private fun put(sample: Int) {
        piece.putShort(sample.toShort())
        if (piece.hasRemaining()) return
        onPiece(piece.array().copyOf())
        piece.clear()
    }

    /** What comes next has nothing to do with what came before. */
    fun reset() {
        piece.clear()
        rate = 0
    }

    private companion object {
        const val OUT_RATE = 48_000L
        const val PIECE_BYTES = 1920
        val RATES = 8_000..192_000
        val CHANNELS = 1..8
    }
}

/** The MIC_WANTED message. */
internal object MicWanted {
    fun message(wanted: Boolean): ByteArray = Protocol.encode(Protocol.MIC_WANTED, byteArrayOf(if (wanted) 1 else 0))
}
