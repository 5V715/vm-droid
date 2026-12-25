package dev.silas.vmdroid

import dev.silas.vmdroid.avf.GpuBackend
import dev.silas.vmdroid.avf.VmSpec
import dev.silas.vmdroid.avf.askBuilder
import dev.silas.vmdroid.avf.asks
import dev.silas.vmdroid.vm.logSystemLines
import dev.silas.vmdroid.vm.notUpLine
import dev.silas.vmdroid.avf.VmSwitch
import dev.silas.vmdroid.avf.askRawConfig
import dev.silas.vmdroid.avf.passedOnLine
import dev.silas.vmdroid.avf.rawSwitchField
import dev.silas.vmdroid.avf.switchLines
import dev.silas.vmdroid.avf.switchMethod
import dev.silas.vmdroid.link.DiskResult
import dev.silas.vmdroid.vm.DataDisk
import dev.silas.vmdroid.vm.DiskOpen
import dev.silas.vmdroid.vm.Outcome
import dev.silas.vmdroid.vm.SettingsStore
import dev.silas.vmdroid.vm.StartKeys
import dev.silas.vmdroid.vm.StartSequence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.lang.reflect.InvocationTargetException

private val HUGE = VmSwitch.HUGE_PAGES

class HugePagesSwitchTest {
    private val asked = listOf("Linux's memory: huge pages asked for")

    @Suppress("unused", "UNUSED_PARAMETER")
    class Builder {
        fun setShouldUseHugepages(value: Boolean) = this
    }

    class Raw {
        @JvmField var hugePages = false
        @JvmField var boostUclamp = false
    }

    @Test
    fun `the switches are setShouldUseHugepages and the raw field hugePages`() {
        assertNotNull(switchMethod(HUGE, Builder::class.java))
        assertNull(switchMethod(HUGE, Any::class.java))
        assertNull(switchMethod(VmSwitch.CPU_PRIORITY, Builder::class.java))
        assertNotNull(rawSwitchField(HUGE, Raw::class.java))
        assertNull(rawSwitchField(HUGE, Any::class.java))
    }

    @Test
    fun `sets the raw field, and no other, only when asked for`() {
        val lines = mutableListOf<String>()
        val raw = Raw()
        askRawConfig(raw, HUGE, false, null) { lines += it }
        assertFalse(raw.hugePages)
        assertEquals(emptyList<String>(), lines)
        askRawConfig(raw, HUGE, true, null) { lines += it }
        assertTrue(raw.hugePages)
        assertFalse(raw.boostUclamp)
        assertEquals(asked, lines)
    }

    @Test
    fun `says what came of asking`() {
        val refused = Result.failure<Unit>(InvocationTargetException(UnsupportedOperationException("no huge pages\nat x")))
        assertEquals(asked, switchLines(HUGE, true, Result.success(Unit), null))
        assertEquals(listOf("Linux's memory: this Android has no huge-pages switch"), switchLines(HUGE, true, null, null))
        assertEquals(
            listOf("Linux's memory: Android refused huge pages (UnsupportedOperationException: no huge pages)"),
            switchLines(HUGE, true, refused, null),
        )
        assertEquals(emptyList<String>(), switchLines(HUGE, false, refused, null))
    }
}

class HugePagesPassedOnTest {
    private fun args(vararg values: String) =
        "I virtmgr: virtualizationmanager::crosvm::runner: Running crosvm with args: [${values.joinToString { "\"$it\"" }}]"

    @Test
    fun `says whether crosvm got the flag`() {
        val passed = "Linux's memory: Android passed huge pages on"
        val dropped = "Linux's memory: Android did not pass huge pages on"
        val unknown = "Linux's memory: could not tell whether Android passed huge pages on"
        assertEquals(passed, passedOnLine(HUGE, listOf(args("run", "--hugepages"))))
        assertEquals(passed, passedOnLine(HUGE, listOf(args("run", "--hugepages=true", "--mem"))))
        assertEquals(dropped, passedOnLine(HUGE, listOf(args("run", "--no-hugepages", "a --hugepages", "--hugepages-not"))))
        assertEquals(unknown, passedOnLine(HUGE, listOf(args("run", "--mem").dropLast(3))))
        assertNull(passedOnLine(HUGE, listOf("I crosvm: --hugepages")))
    }
}

class StoredHugePagesTest {
    @Test
    fun `settings stored before the switch existed are read, with it off`() {
        val settings = SettingsStore.read(preferences(mapOf("memory" to 4096)))
        assertFalse(settings.hugePages)
        assertFalse(settings.vm.hugePages)
    }

    @Test
    fun `the stored switch reaches the VM's settings`() {
        assertTrue(SettingsStore.read(preferences(mapOf("huge pages" to true))).vm.hugePages)
    }
}

/** When the Log is told that a start failed, which it says something about when huge pages are on. */
class FailedStartTest {
    @get:Rule
    val folder = TemporaryFolder()
    private var notUp = 0
    private var stopped = false

    private val good = Outcome(answered = true, accelerated = true, clean = true, secondsUp = 5)

    private lateinit var sequence: StartSequence

    private fun run(
        disk: DiskResult = DiskResult.Opened, modes: List<GpuBackend> = listOf(GpuBackend.SOFTWARE),
        linux: () -> Outcome = { good },
    ) {
        val data = DataDisk(folder.root)
        val keys = StartKeys(DiskOpen.Unlock(ByteArray(64)))
        sequence = StartSequence(
            modes, keys, data, onDiskOpened = {}, onBroken = {}, stopped = { stopped }, log = {},
            now = { 0L }, onNotUp = { notUp++ },
        )
        sequence.run { if (sequence.diskIsOpen(keys.open, disk)) linux() else Outcome.NOT_ANSWERED }
    }

    @Test
    fun `a start that throws, or ends before Linux is up, has failed`() {
        run { error("createVm failed") }
        run { Outcome.NOT_ANSWERED }
        run(DiskResult.Ended(keySent = false, working = false))
        run(DiskResult.Ended(keySent = true, working = true))
        assertEquals(4, notUp)
    }

    @Test
    fun `not when something goes wrong after Linux was up`() {
        run {
            sequence.linuxIsUp()
            error("the link broke")
        }
        assertEquals(0, notUp)
    }

    @Test
    fun `each boot has to get Linux up anew`() {
        var boots = 0
        run(modes = listOf(GpuBackend.VIRGL, GpuBackend.SOFTWARE)) {
            if (boots++ == 0) sequence.linuxIsUp()
            error("broken")
        }
        assertEquals(2, boots)
        assertEquals(1, notUp)
    }

    @Test
    fun `not when Linux was up, the person stopped it, or the disk refused the key`() {
        run()
        run { good.copy(clean = false) }
        run(DiskResult.Failed("wrong key"))
        stopped = true
        run { Outcome.NOT_ANSWERED }
        run { error("stopped") }
        run(DiskResult.Ended(keySent = true, working = true))
        assertEquals(0, notUp)
    }
}

/** From the stored setting to what Android is asked and what the Log says, as far as that needs no Android. */
class HugePagesPathTest {
    @Suppress("unused")
    class Builder {
        var huge: Boolean? = null
        var boost: Boolean? = null
        fun setShouldUseHugepages(value: Boolean) {
            huge = value
        }
        fun setShouldBoostUclamp(value: Boolean) {
            boost = value
        }
    }

    class Raw {
        @JvmField var hugePages = false
    }

    private fun settings(huge: Boolean) = SettingsStore.read(preferences(mapOf("huge pages" to huge))).vm

    private fun spec(huge: Boolean): VmSpec {
        val file = File("unused")
        return VmSpec(file, file, file, file, 3072, GpuBackend.SOFTWARE, "de", descriptor(), 32L shl 20, hugePages = huge)
    }

    @Test
    fun `the builder and the raw config are asked when the setting is on, and only then`() {
        for (huge in listOf(false, true)) {
            val builder = Builder()
            val raw = Raw()
            val lines = mutableListOf<String>()
            val byBuilder = askBuilder(builder, spec(huge)::asks)
            VmSwitch.entries.forEach { askRawConfig(raw, it, spec(huge).asks(it), byBuilder[it]) { line -> lines += line } }
            assertEquals(true.takeIf { huge }, builder.huge)
            assertNull(builder.boost)
            assertEquals(huge, raw.hugePages)
            assertEquals(listOfNotNull("Linux's memory: huge pages asked for".takeIf { huge }), lines)
        }
    }

    @Test
    fun `after a boot the Log has the system's lines, and with the setting on whether crosvm got the flag`() {
        val crosvm = "I virtmgr: Running crosvm with args: [\"run\", \"--hugepages\"]"
        for (huge in listOf(false, true)) {
            val lines = mutableListOf<String>()
            var kept: Boolean? = null
            logSystemLines(settings(huge), { keepArguments -> listOf(crosvm).also { kept = keepArguments } }) { lines += it }
            assertEquals(huge, kept)
            assertEquals(
                listOfNotNull("system: $crosvm", "Linux's memory: Android passed huge pages on".takeIf { huge }), lines,
            )
        }
    }

    @Test
    fun `a failed start is put down to huge pages only when they are on`() {
        assertNull(notUpLine(settings(false)))
        assertEquals(
            "Linux's memory: the start failed with huge pages on — turn the setting off if this repeats",
            notUpLine(settings(true)),
        )
    }
}
