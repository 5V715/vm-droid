package dev.silas.vmdroid

import dev.silas.vmdroid.avf.GpuBackend
import dev.silas.vmdroid.link.DiskResult
import dev.silas.vmdroid.vm.DataDisk
import dev.silas.vmdroid.vm.DiskOpen
import dev.silas.vmdroid.vm.Outcome
import dev.silas.vmdroid.vm.StartKeys
import dev.silas.vmdroid.vm.StartSequence
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class StartSequenceTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val key = ByteArray(64) { 7 }
    private val disk by lazy { DataDisk(folder.root) }
    private val broken = mutableListOf<GpuBackend>()
    private val booted = mutableListOf<GpuBackend>()
    private val ways = mutableListOf<DiskOpen>()
    private var stopped = false
    private var opened = 0
    private var time = 0L
    private var onOpened: () -> Unit = {}
    private lateinit var keys: StartKeys

    private val good = Outcome(answered = true, accelerated = true, clean = true, secondsUp = 5)
    private val install get() = DiskOpen.Install(key, "recovery")

    /** Boots with one disk result after the other, and then with [linux] when the disk was open. */
    private fun run(how: DiskOpen, vararg results: DiskResult, linux: (StartSequence) -> Outcome = { good }): String? {
        keys = StartKeys(how)
        val sequence = StartSequence(
            GpuBackend.entries, keys, disk,
            onDiskOpened = {
                opened++
                onOpened()
            },
            onBroken = broken::add, stopped = { stopped }, log = {}, now = { time },
        )
        val left = results.toMutableList()
        val problem = sequence.run { backend ->
            booted += backend
            val way = keys.open.also(ways::add)
            if (sequence.diskIsOpen(way, left.removeAt(0))) linux(sequence) else Outcome.NOT_ANSWERED
        }
        assertTrue(keys.cleared)
        assertArrayEquals(ByteArray(64), key)
        return problem
    }

    @Test
    fun anInstallThatEndsWithTheKeySentIsNotTheGpusFault() {
        val problem = run(install, DiskResult.Ended(keySent = true, working = false))
        assertEquals("The VM stopped while it installed Linux. Linux has to be installed again. See the log.", problem)
        assertEquals(emptyList<GpuBackend>(), broken)
        assertEquals(1, booted.size)
        assertFalse(disk.installed)
        assertEquals(0, opened)
    }

    @Test
    fun aVmThatEndsBeforeTheKeyWasSentLeadsToTheNextMode() {
        assertNull(run(install, DiskResult.Ended(keySent = false, working = false), DiskResult.Opened))
        assertEquals(GpuBackend.entries.take(2), booted)
        assertEquals(GpuBackend.entries.take(1), broken)
        assertTrue(ways.all { it is DiskOpen.Install })
        assertEquals(1, opened)
    }

    @Test
    fun anUnlockMayBeRepeatedUntilAnUpdateRuns() {
        disk.markInstalled()
        assertNull(run(DiskOpen.Unlock(key), DiskResult.Ended(keySent = true, working = false), DiskResult.Opened))
        assertEquals(1, broken.size)
        broken.clear()
        val problem = run(DiskOpen.Unlock(key), DiskResult.Ended(keySent = true, working = true))
        assertEquals("The VM stopped before the Linux disk was open. See the log.", problem)
        assertEquals(emptyList<GpuBackend>(), broken)
    }

    @Test
    fun aRefusalEndsTheStartAndBlamesNoMode() {
        assertEquals("no", run(DiskOpen.Unlock(key), DiskResult.Failed("no")))
        assertEquals(emptyList<GpuBackend>(), broken)
        assertEquals(1, booted.size)
        assertEquals(0, opened)
    }

    @Test
    fun stoppingIsNoProblem() {
        for (result in listOf(DiskResult.Ended(keySent = true, working = true), DiskResult.Failed("no"))) {
            stopped = true
            assertNull(run(install, result))
        }
        assertEquals(emptyList<GpuBackend>(), broken)
    }

    @Test
    fun theDiskIsMarkedBeforeTheKeyIsStoredAndOnlyOnce() {
        onOpened = { assertTrue(disk.installed) }
        val crashed = good.copy(clean = false)
        val outcomes = mutableListOf(crashed, good)
        assertNull(run(install, DiskResult.Opened, DiskResult.Opened) { outcomes.removeAt(0) })
        assertEquals(1, opened)
        assertTrue(ways[0] is DiskOpen.Install && ways[1] is DiskOpen.Unlock)
    }

    @Test
    fun aKeyThatCannotBeStoredEndsTheStart() {
        onOpened = { throw IOException("disk full") }
        val problem = run(install, DiskResult.Opened)
        assertEquals("The Linux disk is open, but the phone could not store its key: disk full", problem)
        assertTrue(disk.installed)
        assertEquals(emptyList<GpuBackend>(), broken)
        assertEquals(1, booted.size)
    }

    @Test
    fun aMarkThatCannotBeStoredIsNotCalledAKeyProblem() {
        // Without its directory, the mark cannot be written.
        disk
        folder.root.deleteRecursively()
        val problem = run(install, DiskResult.Opened)!!
        assertTrue(problem, problem.startsWith("Linux is installed, but the phone could not record that: "))
        assertEquals(0, opened)
        assertEquals(1, booted.size)
    }

    /** The guest is not asked: it could keep silent for ever. */
    @Test
    fun keysAreCleared60SecondsAfterTheDiskOpened() {
        time = 500_000
        assertNull(
            run(DiskOpen.Unlock(key), DiskResult.Opened) { sequence ->
                sequence.tick()
                time += 59_999
                sequence.tick()
                assertFalse(keys.cleared)
                time += 1
                sequence.tick()
                assertTrue(keys.cleared)
                assertArrayEquals(ByteArray(64), key)
                good.copy(secondsUp = 40)
            },
        )
    }

    /** Automatic may need several boots, and each needs the key until its own trial is over. */
    @Test
    fun theTimeStartsAnewWithEachBootThatOpensTheDisk() {
        val outcomes = mutableListOf(good.copy(clean = false), good)
        assertNull(
            run(DiskOpen.Unlock(key), DiskResult.Opened, DiskResult.Opened) { sequence ->
                sequence.tick()
                assertFalse(keys.cleared)
                time += 50_000
                sequence.tick()
                assertFalse(keys.cleared)
                outcomes.removeAt(0)
            },
        )
        assertEquals(2, booted.size)
    }

    @Test
    fun nothingIsBootedWithoutKeys() {
        val problem = run(DiskOpen.Unlock(key), DiskResult.Opened) { sequence ->
            time += 60_000
            sequence.tick()
            // The desktop took a while to come up, so Linux itself was not up for that long.
            good.copy(clean = false, secondsUp = 40)
        }
        assertEquals("Linux stopped. Tap Start to unlock and start it again.", problem)
        assertEquals(1, booted.size)
        assertEquals("the next start leaves it out", GpuBackend.entries.take(1), broken)
    }

    /** A restart from inside Linux needs the person again, also while the keys are still there. */
    @Test
    fun aBootThatLinuxEndedItselfIsNeverFollowedByAnother() {
        assertNull(run(DiskOpen.Unlock(key), DiskResult.Opened) { good.copy(byLinux = true) })
        assertNull(run(DiskOpen.Unlock(key), DiskResult.Opened) { good.copy(accelerated = false, byLinux = true) })
        assertEquals(
            "The VM stopped before Linux was up. See the log.",
            run(DiskOpen.Unlock(key), DiskResult.Opened) { Outcome.NOT_ANSWERED.copy(clean = true, byLinux = true) },
        )
        assertEquals(3, booted.size)
        assertEquals("and says nothing about the GPU mode", emptyList<GpuBackend>(), broken)
    }

    @Test
    fun anErrorOfTheAppClearsTheKeysAndBlamesNoMode() {
        assertEquals("AVF", run(DiskOpen.Unlock(key), *Array(GpuBackend.entries.size) { DiskResult.Opened }) { throw IOException("AVF") })
        assertEquals(emptyList<GpuBackend>(), broken)
    }
}
