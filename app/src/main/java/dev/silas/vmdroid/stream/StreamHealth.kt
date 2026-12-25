package dev.silas.vmdroid.stream

/**
 * Words for the log about how the stream is doing, for one connection: a line soon after it connected, and one whenever
 * something changes that can explain a bad picture. [now] is in milliseconds.
 */
internal class StreamHealth(private val now: () -> Long) {
    /** What was measured in the last second. Null is what is not known, and is left out of the lines. */
    data class Reading(
        val width: Int? = null,
        val height: Int? = null,
        val sentFps: Int? = null,
        val kbps: Int? = null,
        val limitation: Limitation? = null,
        val roundTripMs: Int? = null,
        /** What libwebrtc believes that the network can take, in kbit/s. */
        val roomKbps: Int? = null,
        val lostPercent: Int? = null,
        /** Pictures of Linux that the encoder was offered per second, without repeated ones. */
        val handedIn: Int? = null,
        /** Which pair of addresses is in use. */
        val pair: String? = null,
        /** The line that goes with "Stream" and "Stream changed", see [stagesLine]. */
        val stages: String? = null,
    )

    private var started: Long? = null

    /** The first line is out. Only then can something have changed. */
    private var described = false
    private var saidAt = 0L

    // As of the last line.
    private var saidLimitation: Limitation? = null
    private var saidRoom: Int? = null
    private var saidLong: Boolean? = null

    /** The last seconds on the present path, with null for one in which it was not known. */
    private val rooms = ArrayDeque<Int?>()
    private var pair: String? = null

    /** Whether round trips are long. In between it stays what it was. Null before the first that is clearly one or the other. */
    private var long: Boolean? = null

    private var slow = false
    private var badSeconds = 0
    private var goodSeconds = 0

    /** Also when a connection that was interrupted is back: what was measured before is then no longer in a row. */
    fun connected() {
        if (started == null) started = now()
        rooms.clear()
        badSeconds = 0
    }

    /** To be fed once a second while connected. Returns the lines to log. */
    fun update(reading: Reading): List<String> {
        if (reading.pair != null && reading.pair != pair) {
            pair = reading.pair
            rooms.clear()
        }
        rooms.addLast(reading.roomKbps)
        if (rooms.size > AVERAGED) rooms.removeFirst()
        reading.roundTripMs?.let { if (it > LONG_MS) long = true else if (it < SHORT_MS) long = false }

        val room = rooms.filterNotNull().ifEmpty { null }?.average()?.toInt()
        val fields = fields(reading, room)
        val lines = mutableListOf<String>()
        fun say(what: String, more: String? = null, stages: String? = null) {
            lines += "$what: ${(fields + listOfNotNull(more)).joinToString()}"
            stages?.let(lines::add)
            saidAt = now()
            saidLimitation = reading.limitation ?: saidLimitation
            saidRoom = room ?: saidRoom
            saidLong = long
        }

        if (!described && fields.isNotEmpty() && now() - (started ?: now()) >= FIRST_MS) {
            described = true
            say("Stream", stages = reading.stages)
        }
        when (judge(reading)) {
            true -> say("Stream is slow", reading.lostPercent?.let { "$it% lost" })
            false -> say("Stream recovered")
            null -> Unit
        }
        if (described && now() - saidAt >= PAUSE_MS && changed(reading, room)) say("Stream changed", stages = reading.stages)
        return lines
    }

    /** True when the stream has just become slow, false when it has just recovered. */
    private fun judge(reading: Reading): Boolean? {
        val offered = reading.handedIn
        val sent = reading.sentFps
        // A still desktop, or nothing known: neither good nor bad.
        if (offered == null || sent == null || offered < MOVING_FPS) {
            badSeconds = 0
            return null
        }
        if (sent * 2 < offered) {
            badSeconds++
            goodSeconds = 0
        } else {
            goodSeconds++
            badSeconds = 0
        }
        if (!slow && badSeconds >= SLOW_SECONDS) {
            slow = true
            return true
        }
        if (slow && goodSeconds >= RECOVERED_SECONDS) {
            slow = false
            return false
        }
        return null
    }

    private fun changed(reading: Reading, average: Int?): Boolean {
        // Less than that can be a single odd value, after an interruption for one.
        val room = average.takeIf { rooms.size == AVERAGED && null !in rooms }
        // What was not known at the last line is no change when it appears, but something to compare with from now on.
        saidLimitation = saidLimitation ?: reading.limitation
        saidRoom = saidRoom ?: room
        saidLong = saidLong ?: long
        val before = saidRoom
        return (reading.limitation != null && reading.limitation != saidLimitation) ||
            (room != null && before != null && (room * 2L < before || room > before * 2L)) ||
            long != saidLong
    }

    private fun fields(reading: Reading, room: Int?) = listOfNotNull(
        if (reading.width != null && reading.height != null) "${reading.width}x${reading.height}" else null,
        reading.sentFps?.let { "$it fps" },
        reading.kbps?.let { "$it kbit/s" },
        reading.limitation?.let { "limited by ${if (it == Limitation.NONE) "nothing" else it.name.lowercase()}" },
        reading.roundTripMs?.let { "round trip $it ms" },
        room?.let { "room for $it kbit/s" },
    )

    private companion object {
        const val FIRST_MS = 10_000L
        const val PAUSE_MS = 10_000L

        /** Readings, so seconds. */
        const val AVERAGED = 5
        const val LONG_MS = 150
        const val SHORT_MS = 50
        const val MOVING_FPS = 10
        const val SLOW_SECONDS = 5
        const val RECOVERED_SECONDS = 10
    }
}
