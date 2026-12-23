package dev.silas.vmdroid

import android.content.SharedPreferences
import dev.silas.vmdroid.avf.cpuPriorityLine
import dev.silas.vmdroid.avf.cpuPriorityMethod
import dev.silas.vmdroid.avf.vmOptionsLine
import dev.silas.vmdroid.vm.GraphicsChoice
import dev.silas.vmdroid.vm.SettingsStore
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

    @Test
    fun `lists the matching methods of both builders, sorted, with their parameters`() {
        val line = vmOptionsLine {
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
        val line = vmOptionsLine { words.map { option("Config", "set${it.uppercase()}") } }
        for (word in words) assertTrue(word, "Config.set${word.uppercase()}()" in line)
    }

    @Test
    fun `says when there is nothing of the kind`() {
        val none = "Android's VM options: none of the kind looked for"
        assertEquals(none, vmOptionsLine { emptyList() })
        assertEquals(none, vmOptionsLine { listOf(option("Config", "setName", "String")) })
    }

    @Test
    fun `says which exception kept the classes from being read`() {
        assertEquals(
            "Android's VM options: not readable (ClassNotFoundException)",
            vmOptionsLine { throw ClassNotFoundException("android.system.virtualmachine.VirtualMachineConfig") },
        )
    }

    @Test
    fun `is at most 600 characters`() {
        val line = vmOptionsLine { (1..100).map { option("Config", "setCpu$it", "int") } }
        assertEquals(600, line.length)
        assertTrue(line.startsWith("Android's VM options: Config.setCpu1(int), "))
        assertTrue(line.endsWith("…"))
    }
}

class CpuPriorityTest {
    private var calls = 0

    @Test
    fun `asks for the priority when it is wanted and offered`() {
        assertEquals("Linux's CPUs: priority asked for", cpuPriorityLine(true) { calls++ })
        assertEquals(1, calls)
    }

    @Test
    fun `says so when Android has no switch`() {
        assertEquals("Linux's CPUs: this Android has no priority switch", cpuPriorityLine(true, null))
    }

    @Test
    fun `does nothing and says nothing when it is not wanted`() {
        assertNull(cpuPriorityLine(false) { calls++ })
        assertNull(cpuPriorityLine(false, null))
        assertNull(cpuPriorityLine(false) { throw SecurityException("no") })
        assertEquals(0, calls)
    }

    @Test
    fun `a refusal becomes a line, with what the called method threw and its first line`() {
        val refused = InvocationTargetException(SecurityException("needs a permission\n\tat somewhere"))
        assertEquals(
            "Linux's CPUs: Android refused the priority (SecurityException: needs a permission)",
            cpuPriorityLine(true) { throw refused },
        )
        assertEquals(
            "Linux's CPUs: Android refused the priority (IllegalAccessException)",
            cpuPriorityLine(true) { throw IllegalAccessException() },
        )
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
