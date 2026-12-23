package dev.silas.vmdroid

import dev.silas.vmdroid.vm.BootEnd
import dev.silas.vmdroid.vm.BootEnd.Step
import dev.silas.vmdroid.vm.ConsoleLine
import dev.silas.vmdroid.vm.LinuxEnd
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BootEndTest {
    private var time = 1_000L
    private val end = BootEnd { time }
    private fun console(line: String) = end.console(ConsoleLine(line))
    private fun step(running: Boolean = true, wanted: Boolean = false, forceOff: Boolean = false) = end.step(running, wanted, forceOff)

    @Test
    fun theKernelsLastLineIsRecognised() {
        assertEquals(LinuxEnd.POWER_OFF, LinuxEnd.from("[  123.456789] reboot: Power down"))
        assertEquals(LinuxEnd.POWER_OFF, LinuxEnd.from("[12345.000001] reboot: Power down"))
        assertEquals(LinuxEnd.RESTART, LinuxEnd.from("[    9.100200] reboot: Restarting system"))
        assertEquals(LinuxEnd.RESTART, LinuxEnd.from("[    9.100200] reboot: Restarting system with command 'x'"))
        assertEquals(LinuxEnd.HALT, LinuxEnd.from("[    9.100200] reboot: System halted"))
        assertEquals("with the caller", LinuxEnd.POWER_OFF, LinuxEnd.from("[  123.456789][    T1] reboot: Power down"))
    }

    private val phrases = mapOf(
        "Power down" to LinuxEnd.POWER_OFF, "Restarting system" to LinuxEnd.RESTART, "System halted" to LinuxEnd.HALT,
    )

    /** Programs may leave a line unfinished before the kernel prints its last one. */
    @Test
    fun theLineCountsWhateverIsBeforeIt() {
        val reset = "\u001b[!p\u001b]104\u0007\u001b[?7h"
        for ((phrase, end) in phrases) {
            for (line in listOf(
                "[  123.456789] reboot: $phrase", "[  123.456789] reboot: $phrase\r", "[    1.234567][    T1] reboot: $phrase",
                "vm-droid login: [  123.456789] reboot: $phrase", "$reset[  123.456789] reboot: $phrase",
                "x\r[  123.456789] reboot: $phrase", "\r[  123.456789] reboot: $phrase", "\u001b[0m[  123.456789] reboot: $phrase",
            )) {
                assertEquals(line, end, LinuxEnd.from(line))
                assertEquals(line, end, BootEnd().also { it.console(ConsoleLine(line)) }.linux)
            }
        }
    }

    @Test
    fun otherLinesWithTheWordsDoNotCount() {
        for (phrase in phrases.keys) {
            for (line in listOf(
                "reboot: $phrase", "[123] reboot: $phrase", "[  123.456789] $phrase", "[  123.456789] x: reboot: $phrase",
                "[  123.456789] reboot: $phrase now", "[  123.456789] reboot: $phrase\rx", "[  123.456789] reboot: ${phrase.lowercase()}",
            )) {
                assertNull(line, LinuxEnd.from(line))
            }
            end.console(ConsoleLine("[  123.456789] reboot: $phrase", isCut = true))
            assertNull("cut", end.linux)
        }
        for (line in listOf(
            "", "[  123.456789] reboot: Power off not available: System halted instead", "Power off not available: System halted instead",
            "[  123.456789] systemd-shutdown[1]: Powering off.", "[  123.456789] reboot: Restarting systemd",
        )) {
            assertNull(line, LinuxEnd.from(line))
        }
    }

    @Test
    fun itRunsUntilSomethingEndsIt() {
        repeat(5) {
            time += 100_000
            assertEquals(Step.RUN, step())
        }
        assertEquals(Step.EXITED, step(running = false))
        assertFalse("whether that was clean is for Android to say", end.isClean(Step.EXITED) { false })
        assertTrue(end.isClean(Step.EXITED) { true })
        assertFalse(end.byLinux)
    }

    /** Power-off from inside Linux: nobody asked. */
    @Test
    fun aVmThatDoesNotExitAfterThePowerOffIsEndedQuietly() {
        console("[   12.000000] something else")
        assertEquals(Step.RUN, step())
        console("[   12.345678] reboot: Power down")
        assertEquals("it gets a moment to exit by itself", Step.WAIT, step())
        time += 1_999
        assertEquals(Step.WAIT, step())
        time += 1
        assertEquals(Step.LINUX_ENDED, step())
        assertTrue(end.isClean(Step.LINUX_ENDED) { false })
        assertTrue(end.byLinux)
    }

    @Test
    fun aVmThatExitsInThatMomentHasEndedCleanlyHoweverItExited() {
        console("[   12.345678] reboot: Restarting system")
        assertEquals(Step.WAIT, step())
        assertEquals(Step.EXITED, step(running = false))
        assertTrue(end.isClean(Step.EXITED) { false })
        assertEquals(LinuxEnd.RESTART, end.linux)
        assertTrue(end.byLinux)
    }

    @Test
    fun aShutdownThatWasAskedForEndsWithTheLineToo() {
        assertEquals(Step.ASK, step(wanted = true))
        time += 4_000
        assertEquals("again, until it arrives", Step.ASK, step(wanted = true))
        console("[   12.345678] reboot: Power down")
        assertEquals(Step.WAIT, step(wanted = true))
        time += 2_000
        assertEquals(Step.LINUX_ENDED, step(wanted = true))
        assertFalse("the app wanted it", end.byLinux)
    }

    @Test
    fun aGuestThatHangsBeforeTheLineGets30Seconds() {
        assertEquals(Step.ASK, step(wanted = true))
        time += 29_999
        assertEquals(Step.ASK, step(wanted = true))
        time += 1
        assertEquals(Step.TIMED_OUT, step(wanted = true))
        assertTrue("the GPU mode is not to blame", end.isClean(Step.TIMED_OUT) { false })
    }

    @Test
    fun theLineCountsUpToTheLastMoment() {
        step(wanted = true)
        time += 29_900
        console("[   42.345678] reboot: Power down")
        time += 200
        assertEquals(Step.WAIT, step(wanted = true))
    }

    @Test
    fun forceOffWaitsForNothing() {
        assertEquals(Step.ASK, step(wanted = true))
        assertEquals(Step.FORCED, step(wanted = true, forceOff = true))
        console("[   12.345678] reboot: Power down")
        assertEquals(Step.FORCED, step(wanted = true, forceOff = true))
    }

    /** A guest may repeat it: that must not put the end off. */
    @Test
    fun theFirstLineDecides() {
        console("[   12.345678] reboot: Power down")
        time += 1_500
        console("[   13.345678] reboot: Restarting system")
        time += 500
        assertEquals(Step.LINUX_ENDED, step())
        assertEquals(LinuxEnd.POWER_OFF, end.linux)
    }
}
