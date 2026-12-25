package dev.silas.vmdroid.stream

import dev.silas.vmdroid.link.Protocol
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/** What keeps the encoder from a better picture. In the order of their numbers in PHONE_STATS. */
enum class Limitation { NONE, CPU, BANDWIDTH, OTHER }

/** What libwebrtc's `qualityLimitationReason` means. */
internal fun limitation(reason: Any?) = when (reason) {
    null, "none" -> Limitation.NONE
    "cpu" -> Limitation.CPU
    "bandwidth" -> Limitation.BANDWIDTH
    else -> Limitation.OTHER
}

/** What the browser is being sent. */
data class StreamStats(
    val width: Int,
    val height: Int,
    val fps: Int,
    val kbps: Int,
    /** The average for a frame since the last reading. Null if there was no frame. */
    val encodeMs: Float? = null,
    val limitation: Limitation = Limitation.NONE,
)

/** Makes [StreamStats] out of the counters that libwebrtc keeps for a video stream it sends. */
internal class StatsMeter {
    private var lastBytes = 0L
    private var lastUs = Double.NaN
    private var lastFrames: Long? = null
    private var lastEncodeSeconds: Double? = null

    /** [members] are the fields of an `outbound-rtp` report made at [timestampUs]. */
    fun update(members: Map<String, Any?>, timestampUs: Double): StreamStats {
        val bytes = members.number("bytesSent").toLong()
        // False for the first reading too.
        val kbps = if (timestampUs > lastUs && bytes > lastBytes) (bytes - lastBytes) * 8_000 / (timestampUs - lastUs) else 0.0
        lastBytes = bytes
        lastUs = timestampUs
        return StreamStats(
            members.number("frameWidth").toInt(),
            members.number("frameHeight").toInt(),
            members.number("framesPerSecond").toDouble().roundToInt(),
            kbps.roundToInt(),
            encodeMs((members["framesEncoded"] as? Number)?.toLong(), (members["totalEncodeTime"] as? Number)?.toDouble()),
            limitation(members["qualityLimitationReason"]),
        )
    }

    private fun encodeMs(frames: Long?, seconds: Double?): Float? {
        val newFrames = lastFrames?.let { last -> frames?.minus(last) }
        val spent = lastEncodeSeconds?.let { last -> seconds?.minus(last) }
        lastFrames = frames
        lastEncodeSeconds = seconds?.takeIf(Double::isFinite)
        // Smaller than before: the counters started again.
        if (newFrames == null || spent == null || newFrames <= 0 || !spent.isFinite() || spent < 0) return null
        return (spent * 1000 / newFrames).toFloat()
    }

    // Counters come as Long, BigInteger or Double, and are missing before the first picture.
    private fun Map<String, Any?>.number(name: String) = this[name] as? Number ?: 0
}

/**
 * The PHONE_STATS message, for the statistics in the page: u16 encode time in tenths of a millisecond, u16
 * frames encoded per second, u32 kbit/s, u8 [Limitation]. An encode time of 0 is an unknown one.
 */
internal object PhoneStats {
    private const val SIZE = 9
    private const val MAX_TENTHS = 0xffff

    /** The page drops a message with more, see web/src/latency.ts. */
    private const val MAX_FPS = 240
    private const val MAX_KBPS = 1_000_000

    fun message(stats: StreamStats): ByteArray = Protocol.encode(
        Protocol.PHONE_STATS,
        ByteBuffer.allocate(SIZE)
            .putShort(((stats.encodeMs ?: 0f) * 10).roundToInt().coerceIn(0, MAX_TENTHS).toShort())
            .putShort(stats.fps.coerceIn(0, MAX_FPS).toShort())
            .putInt(stats.kbps.coerceIn(0, MAX_KBPS))
            .put(stats.limitation.ordinal.toByte())
            .array(),
    )
}
