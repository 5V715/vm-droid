package dev.silas.vmdroid.vm

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.time.LocalTime
import java.util.Locale

/** The times that the Log's lines are stamped with. */
interface LogClock {
    /** Milliseconds of a clock that never goes back, and that goes on while the phone sleeps. */
    val elapsed: Long

    /** The time of day. */
    val wall: LocalTime
}

/**
 * [line] as the app's Log shows it: in a run that started at [runStart], with the minutes and seconds since then,
 * otherwise with the time of day. [now] and [runStart] are [LogClock.elapsed] times.
 */
internal fun stamped(line: String, now: Long, runStart: Long?, wall: LocalTime): String {
    if (runStart == null) return "%02d:%02d:%02d %s".format(Locale.ROOT, wall.hour, wall.minute, wall.second, line)
    val seconds = (now - runStart) / 1000
    return "%02d:%02d %s".format(Locale.ROOT, seconds / 60, seconds % 60, line)
}

/**
 * The app's Log: the last lines, each stamped, see [stamped]. It begins with [first]. [system] gets every line as it
 * is, since Android's system log has times of its own. Safe from any thread.
 */
class RunLog(first: String, private val clock: LogClock, private val system: (String) -> Unit) {
    @Volatile
    private var runStart: Long? = null

    private val mutable = MutableStateFlow(listOf(stamp(first)))
    val lines: StateFlow<List<String>> = mutable

    /** A run begins: empties the Log, and counts the time from [first], the run's first line. */
    fun start(first: String) {
        runStart = clock.elapsed
        mutable.value = emptyList()
        add(first)
    }

    /** The run is over. */
    fun end() {
        runStart = null
    }

    fun add(line: String) {
        system(line)
        val stamped = stamp(line)
        mutable.update { (it + stamped).takeLast(KEPT) }
    }

    private fun stamp(line: String) = stamped(line, clock.elapsed, runStart, clock.wall)

    private companion object {
        const val KEPT = 5000
    }
}
