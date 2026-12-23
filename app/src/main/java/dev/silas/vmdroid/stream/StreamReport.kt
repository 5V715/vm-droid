package dev.silas.vmdroid.stream

import kotlin.math.roundToInt

/** One entry of libwebrtc's statistics, without its classes. */
internal class StatsEntry(val type: String, val members: Map<String, Any?>) {
    fun text(name: String): String? = members[name] as? String

    /** Numbers come as Integer, Long, BigInteger or Double. */
    fun number(name: String): Double? = (members[name] as? Number)?.toDouble()?.takeIf(Double::isFinite)
    fun positive(name: String): Int? = number(name)?.roundToInt()?.takeIf { it > 0 }
}

/** The two addresses that the stream goes between, and what is known of the way. Null is what the statistics did not say. */
internal data class SelectedPair(
    /** Its id in the statistics. */
    val id: String,
    val localAddress: String?,
    val localPort: Int?,
    val protocol: String?,
    /** Empty if libwebrtc keeps it to itself. */
    val remoteAddress: String?,
    val roundTripMs: Int?,
    /** What libwebrtc believes that the way can take, in kbit/s. */
    val roomKbps: Int?,
)

/**
 * Finds in libwebrtc's statistics, by their ids, what the log says of the stream. Any of it can be missing or be of
 * another type than expected. For one connection, as it compares with the last reading.
 */
internal class StreamReport {
    private var lastFrames: Double? = null
    private var lastUs = 0.0

    /** Null while the connection uses none. */
    fun selectedPair(stats: Map<String, StatsEntry>): SelectedPair? {
        val (id, pair) = stats.values.filter { it.type == "transport" }.firstNotNullOfOrNull { transport ->
            transport.text("selectedCandidatePairId")?.let { id -> stats[id]?.let { id to it } }
        } ?: return null
        val local = stats[pair.text("localCandidateId")]
        val remote = stats[pair.text("remoteCandidateId")]
        return SelectedPair(
            id,
            local?.text("address"),
            local?.positive("port"),
            local?.text("protocol"),
            remote?.text("address"),
            pair.number("currentRoundTripTime")?.let { (it * 1000).roundToInt() },
            pair.number("availableOutgoingBitrate")?.let { (it / 1000).roundToInt() },
        )
    }

    /** [kbps] is what [StatsMeter] made of the same statistics, [handedIn] what [HandedIn] counted. */
    fun reading(stats: Map<String, StatsEntry>, timestampUs: Double, kbps: Int, handedIn: Int?): StreamHealth.Reading {
        fun video(type: String) = stats.values.firstOrNull { it.type == type && it.text("kind") == "video" }
        val sent = video("outbound-rtp")
        val pair = selectedPair(stats)
        return StreamHealth.Reading(
            width = sent?.positive("frameWidth"),
            height = sent?.positive("frameHeight"),
            sentFps = sent?.let { sentFps(it, timestampUs) },
            kbps = kbps.takeIf { sent?.number("bytesSent") != null },
            limitation = sent?.text("qualityLimitationReason")?.let(::limitation),
            roundTripMs = pair?.roundTripMs,
            roomKbps = pair?.roomKbps,
            lostPercent = video("remote-inbound-rtp")?.number("fractionLost")?.let { (it * 100).roundToInt() },
            handedIn = handedIn,
            pair = pair?.id,
        )
    }

    /** Counted, because libwebrtc leaves its own `framesPerSecond` out when it is 0. That one is for the first reading. */
    private fun sentFps(sent: StatsEntry, timestampUs: Double): Int? {
        val frames = sent.number("framesSent")
        val counted = lastFrames?.let { last ->
            if (frames != null && frames >= last && timestampUs > lastUs) (frames - last) * 1_000_000 / (timestampUs - lastUs) else null
        }
        lastFrames = frames
        lastUs = timestampUs
        return (counted ?: sent.number("framesPerSecond"))?.roundToInt()
    }
}

/** How many pictures of Linux the encoder is offered per second. */
internal class HandedIn {
    private var last: Long? = null
    private var lastAt = 0L

    /** [posted] is how many there were by [now], in milliseconds. Null if there is nothing to compare it with. */
    fun perSecond(posted: Long, now: Long): Int? {
        val rate = last?.let { last ->
            // Fewer than before: a new presenter counts from 0.
            if (posted >= last && now > lastAt) ((posted - last) * 1000.0 / (now - lastAt)).roundToInt() else null
        }
        last = posted
        lastAt = now
        return rate
    }
}
