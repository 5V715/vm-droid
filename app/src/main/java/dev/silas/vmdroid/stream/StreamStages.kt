package dev.silas.vmdroid.stream

import java.util.Locale
import kotlin.math.roundToInt

/**
 * The frames that the app itself counted, as they were at [atMs]. All are counts since some start. Null is what
 * cannot be known.
 */
internal data class AppCounts(
    val atMs: Long,
    /** Pictures that Linux put into the shared memory, see `frame_seq` in guest/present/scfb.h. */
    val linux: Long? = null,
    /** Those that the presenter copied out and posted to the capturer's surface. */
    val pickedUp: Long? = null,
    /** Frames handed to libwebrtc, repeated ones too. */
    val toEncoder: Long? = null,
)

/** libwebrtc's counters for the video that it sends, from statistics made at [atUs]. */
internal data class SenderCounts(
    val atUs: Double,
    val encoded: Double? = null,
    val sent: Double? = null,
    val encodeSeconds: Double? = null,
)

/** [video] is the `outbound-rtp` entry of the picture. */
internal fun senderCounts(video: StatsEntry, atUs: Double) = SenderCounts(
    atUs,
    video.number("framesEncoded"),
    video.number("framesSent"),
    video.number("totalEncodeTime"),
)

internal data class StageCounts(val app: AppCounts, val sender: SenderCounts)

/**
 * The log's line with the frame rate at each stage between Linux and the network, from the counts at two moments.
 * [askedFps] is what libwebrtc last told the encoder. Whatever cannot be said is left out; null if no stage can be.
 */
internal fun stagesLine(before: StageCounts?, after: StageCounts, askedFps: Int?): String? {
    if (before == null) return null
    val appSeconds = (after.app.atMs - before.app.atMs) / 1e3
    val senderSeconds = (after.sender.atUs - before.sender.atUs) / 1e6
    fun app(count: AppCounts.() -> Long?) = gained(before.app.count()?.toDouble(), after.app.count()?.toDouble())
    fun sender(count: SenderCounts.() -> Double?) = gained(before.sender.count(), after.sender.count())
    fun rate(name: String, frames: Double?, seconds: Double) =
        if (frames == null || seconds <= 0) null else "$name ${(frames / seconds).roundToInt()}"

    val encoded = sender { encoded }
    val stages = listOfNotNull(
        rate("Linux", app { linux }, appSeconds),
        rate("picked up", app { pickedUp }, appSeconds),
        rate("to the encoder", app { toEncoder }, appSeconds),
        rate("encoded", encoded, senderSeconds),
        rate("sent", sender { sent }, senderSeconds),
    )
    if (stages.isEmpty()) return null
    val spent = sender { encodeSeconds }
    val encodeTime = if (spent == null || encoded == null || encoded <= 0) {
        null
    } else {
        "encode ${String.format(Locale.ROOT, "%.1f", spent * 1000 / encoded)} ms per frame"
    }
    val more = listOfNotNull(encodeTime, askedFps?.let { "encoder asked for $it fps" })
    return "Stream stages: " + (listOf(stages.joinToString() + " fps") + more).joinToString()
}

/** Null if either is unknown or negative, or if the counter went back: then it started again in between. */
private fun gained(before: Double?, after: Double?): Double? =
    if (before == null || after == null || before < 0 || after < before) null else after - before
