package dev.silas.vmdroid

import android.content.SharedPreferences
import dev.silas.vmdroid.avf.askRawConfig
import dev.silas.vmdroid.avf.cpuPriorityLine
import dev.silas.vmdroid.avf.cpuPriorityMethod
import dev.silas.vmdroid.avf.cpuPriorityPassedLine
import dev.silas.vmdroid.avf.rawPriorityField
import dev.silas.vmdroid.avf.vmOptionsLine
import dev.silas.vmdroid.vm.GraphicsChoice
import dev.silas.vmdroid.vm.SettingsStore
import dev.silas.vmdroid.vm.SystemLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy

class VmOptionsLineTest {
    private fun option(owner: String, name: String, vararg parameters: String) = Triple(owner, name, parameters.toList())

    private fun line(
        fields: () -> List<Triple<String, String, String>> = { emptyList() },
        methods: () -> List<Triple<String, String, List<String>>>,
    ) = vmOptionsLine(methods, fields)

    @Test
    fun `lists the matching methods of both builders, sorted, with their parameters`() {
        val line = line {
            listOf(
                option("Image", "useAutoMemoryBalloon", "boolean"),
                option("Config", "setShouldBoostUclamp", "boolean"),
                option("Config", "setName", "String"),
                option("Config", "setCpuTopology", "int"),
                option("Config", "build"),
                option("Image", "setHugePages", "boolean", "int"),
            )
        }
        assertEquals(
            "Android's VM options: Config.setCpuTopology(int), Config.setShouldBoostUclamp(boolean), " +
                "Image.setHugePages(boolean, int), Image.useAutoMemoryBalloon(boolean)",
            line,
        )
    }

    @Test
    fun `every word looked for matches, in any case`() {
        val words = "boost uclamp hugepage cpu balloon affinity priorit perform sched latency thread power idle vcpu".split(" ")
        val line = line { words.map { option("Config", "set${it.uppercase()}") } }
        for (word in words) assertTrue(word, "Config.set${word.uppercase()}()" in line)
    }

    @Test
    fun `says when there is nothing of the kind`() {
        val none = "Android's VM options: none of the kind looked for"
        assertEquals(none, line { emptyList() })
        assertEquals(none, line { listOf(option("Config", "setName", "String")) })
    }

    @Test
    fun `says which exception kept the classes from being read`() {
        assertEquals(
            "Android's VM options: not readable (ClassNotFoundException)",
            line { throw ClassNotFoundException("android.system.virtualmachine.VirtualMachineConfig") },
        )
    }

    @Test
    fun `lists the matching fields of the raw config among the methods`() {
        val line = line(
            fields = {
                listOf(
                    Triple("Raw", "boostUclamp", "boolean"),
                    Triple("Raw", "name", "String"),
                    Triple("Raw", "cpuOptions", "CpuOptions"),
                )
            },
        ) { listOf(option("Image", "setHugePages", "boolean"), option("Config", "setCpuTopology", "int")) }
        assertEquals(
            "Android's VM options: Config.setCpuTopology(int), Image.setHugePages(boolean), " +
                "Raw.boostUclamp:boolean, Raw.cpuOptions:CpuOptions",
            line,
        )
    }

    @Test
    fun `a raw config that cannot be read does not hide the builders`() {
        assertEquals(
            "Android's VM options: Config.setCpuTopology(int), Raw not readable (ClassNotFoundException)",
            line(fields = { throw ClassNotFoundException() }) { listOf(option("Config", "setCpuTopology", "int")) },
        )
    }

    @Test
    fun `is at most 900 characters`() {
        val line = line { (1..100).map { option("Config", "setCpu$it", "int") } }
        assertEquals(900, line.length)
        assertTrue(line.startsWith("Android's VM options: Config.setCpu1(int), "))
        assertTrue(line.endsWith("…"))
    }
}

class CpuPriorityTest {
    private var calls = 0
    private val set: () -> Unit = { calls++ }
    private val accepted = Result.success(Unit)
    private val refused = Result.failure<Unit>(InvocationTargetException(SecurityException("needs a permission\n\tat x")))
    private val asked = "Linux's CPUs: priority asked for"
    private val none = "Linux's CPUs: this Android has no priority switch"

    @Test
    fun `asked for when the raw field was set, whatever the builder did`() {
        for (builder in listOf(null, accepted, refused)) assertEquals(asked, cpuPriorityLine(true, builder, set))
        assertEquals(3, calls)
    }

    @Test
    fun `no switch when there is neither the field nor the method`() {
        assertEquals(none, cpuPriorityLine(true, null, null))
    }

    @Test
    fun `without the raw field, what the builder did decides`() {
        assertEquals(asked, cpuPriorityLine(true, accepted, null))
        assertEquals(
            "Linux's CPUs: Android refused the priority (SecurityException: needs a permission)",
            cpuPriorityLine(true, refused, null),
        )
    }

    @Test
    fun `a raw field that cannot be set is a refusal, also when the builder accepted`() {
        for (builder in listOf(null, accepted, refused)) {
            assertEquals(
                "Linux's CPUs: Android refused the priority (IllegalAccessException)",
                cpuPriorityLine(true, builder) { throw IllegalAccessException() },
            )
        }
    }

    @Test
    fun `does nothing and says nothing when it is not wanted`() {
        for (builder in listOf(null, accepted, refused)) {
            assertNull(cpuPriorityLine(false, builder, set))
            assertNull(cpuPriorityLine(false, builder, null))
        }
        assertEquals(0, calls)
    }

    @Suppress("unused", "UNUSED_PARAMETER")
    class With {
        fun setShouldBoostUclamp(value: Boolean) = this
    }

    @Suppress("unused", "UNUSED_PARAMETER")
    class OtherType {
        fun setShouldBoostUclamp(value: Int) = this
        fun setShouldBoostUclamp() = this
    }

    @Test
    fun `the switch is a method of that name that takes one boolean`() {
        assertNotNull(cpuPriorityMethod(With::class.java))
        assertNull(cpuPriorityMethod(OtherType::class.java))
        assertNull(cpuPriorityMethod(Any::class.java))
    }
}

class RawConfigPriorityTest {
    class Raw {
        @JvmField var boostUclamp = false
    }

    class Fixed {
        @JvmField val boostUclamp = false
    }

    class OtherType {
        @JvmField var boostUclamp = 0
    }

    private val lines = mutableListOf<String>()

    private fun ask(raw: Any, asked: Boolean = true) = askRawConfig(raw, asked, null) { lines += it }

    @Test
    fun `sets the field and says so`() {
        val raw = Raw()
        ask(raw)
        assertTrue(raw.boostUclamp)
        assertEquals(listOf("Linux's CPUs: priority asked for"), lines)
    }

    @Test
    fun `leaves the field alone when not asked for`() {
        val raw = Raw()
        ask(raw, asked = false)
        assertFalse(raw.boostUclamp)
        assertEquals(emptyList<String>(), lines)
    }

    @Test
    fun `only a boolean field of that name is the switch`() {
        assertNotNull(rawPriorityField(Raw::class.java))
        assertNull(rawPriorityField(OtherType::class.java))
        assertNull(rawPriorityField(Any::class.java))
        ask(OtherType())
        assertEquals(listOf("Linux's CPUs: this Android has no priority switch"), lines)
    }

    @Test
    fun `a field that cannot be written is logged and does not throw`() {
        ask(Fixed())
        assertTrue(lines.single(), lines.single().startsWith("Linux's CPUs: Android refused the priority (IllegalAccessException"))
    }

    @Test
    fun `nothing that goes wrong here gets out`() {
        askRawConfig(Raw(), true, null) { throw IllegalStateException("no log") }
    }
}

class PriorityPassedOnTest {
    private val passed = "Linux's CPUs: Android passed the priority on"
    private val dropped = "Linux's CPUs: Android did not pass the priority on"
    private fun args(vararg values: String) = "I virtmgr: Running crosvm with args: [${values.joinToString { "\"$it\"" }}]"

    @Test
    fun `says whether crosvm got the flag`() {
        assertEquals(passed, cpuPriorityPassedLine(listOf("I virtmgr: other", args("run", "--boost-uclamp", "--mem"))))
        assertEquals(dropped, cpuPriorityPassedLine(listOf(args("run", "--mem", "3072"))))
    }

    @Test
    fun `the flag as part of another word does not count`() {
        for (word in listOf("--boost-uclamp-more", "x--boost-uclamp", "---boost-uclamp", "--boost-uclamped")) {
            assertEquals(word, dropped, cpuPriorityPassedLine(listOf(args("run", word))))
        }
    }

    @Test
    fun `says nothing without the crosvm line`() {
        assertNull(cpuPriorityPassedLine(emptyList()))
        assertNull(cpuPriorityPassedLine(listOf("I virtmgr: --boost-uclamp", "no entries from the VM monitor (3 lines read)")))
        // Only the VM's manager says what crosvm got. Linux can print anything, and others log what it printed.
        assertNull(cpuPriorityPassedLine(listOf("I crosvm: virtmgr: Running crosvm with args: [\"--boost-uclamp\"]")))
    }

    @Test
    fun `the crosvm line stays also when many lines follow it`() {
        val logcat = listOf("I/virtmgr ( 12): Running crosvm with args: [\"--boost-uclamp\"]") +
            (1..200).map { "I/crosvm  ( 13): line $it" }
        val selected = SystemLog.select(logcat)
        assertEquals(passed, cpuPriorityPassedLine(selected))
        assertEquals("I crosvm: line 200", selected.last())
        assertEquals(71, selected.size)
        assertEquals(70, SystemLog.select(logcat.drop(1)).size)
    }
}

class StoredCpuPriorityTest {
    private fun preferences(values: Map<String, Any>) = Proxy.newProxyInstance(
        SharedPreferences::class.java.classLoader, arrayOf(SharedPreferences::class.java),
    ) { _, method, args ->
        check(method.name in setOf("getString", "getInt", "getBoolean")) { method.name }
        values[args[0]] ?: args[1]
    } as SharedPreferences

    private val before = mapOf("graphics" to "GFXSTREAM_ONLY", "memory" to 4096, "layout" to "ch", "disk" to 32)

    @Test
    fun `settings stored before the switch existed are read, with it off`() {
        val settings = SettingsStore.read(preferences(before))
        assertFalse(settings.cpuPriority)
        assertFalse(settings.vm.cpuPriority)
        assertEquals(GraphicsChoice.GFXSTREAM_ONLY, settings.graphics)
        assertEquals(4096, settings.memoryMib)
        assertEquals("ch", settings.layout)
        assertEquals(32, settings.diskGib)
    }

    @Test
    fun `the stored switch reaches the VM's settings`() {
        assertTrue(SettingsStore.read(preferences(before + ("cpu priority" to true))).vm.cpuPriority)
    }
}
