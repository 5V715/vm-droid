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

    @Test
    fun onlyAWholeLineCounts() {
        for (line in listOf(
            "", "reboot: Power down", "echo [  123.456789] reboot: Power down", "[  123.456789] reboot: Power down now",
            " [  123.456789] reboot: Power down", "[  123.456789] x: reboot: Power down", "[  123.456789]  reboot: Power down",
            "[  123.456789] Power down", "[123] reboot: Power down", "[  123.456789] reboot: power down",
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

    /** A program's output has a prefix in front, but it can go back to the start of the line. */
    @Test
    fun aLineWithACarriageReturnInsideDoesNotCount() {
        for (start in listOf("glassvm-session[412]: x\r", "x\r", "\r")) console("$start[   12.345678] reboot: Power down")
        console("[   12.345678] reboot: Power down\rx")
        assertNull(end.linux)
    }

    @Test
    fun aLineThatWasCutDoesNotCount() {
        end.console(ConsoleLine("[   12.345678] reboot: Power down", isCut = true))
        assertNull(end.linux)
        console("[   12.345678] reboot: Restarting system with command '" + "x".repeat(440) + "'" + "y".repeat(60))
        assertNull("nor one that would match if it were cut later", end.linux)
    }

    /** Programs may leave these before the kernel's line, without a line break. */
    @Test
    fun coloursDoNotHideTheLine() {
        console("\u001b[0m[   12.345678] reboot: Power down")
        assertEquals(LinuxEnd.POWER_OFF, end.linux)
    }
}
