package dev.silas.vmdroid.vm

import android.os.SystemClock
import java.time.LocalTime

/** The phone's clocks. */
object PhoneClock : LogClock {
    override val elapsed: Long get() = SystemClock.elapsedRealtime()
    override val wall: LocalTime get() = LocalTime.now()
}
