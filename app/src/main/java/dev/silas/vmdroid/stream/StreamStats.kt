package dev.silas.vmdroid.stream

import kotlin.math.roundToInt

/** What the browser is being sent. */
data class StreamStats(val width: Int, val height: Int, val fps: Int, val kbps: Int)

/** Makes [StreamStats] out of the counters that libwebrtc keeps for a video stream it sends. */
internal class StatsMeter {
    private var lastBytes = 0L
    private var lastUs = Double.NaN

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
        )
    }

    // Counters come as Long, BigInteger or Double, and are missing before the first picture.
    private fun Map<String, Any?>.number(name: String) = this[name] as? Number ?: 0
}
