package dev.silas.vmdroid

import android.content.SharedPreferences
import dev.silas.vmdroid.avf.askRawConfig
import dev.silas.vmdroid.avf.cpuPriorityLines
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
    private val asked = listOf("Linux's CPUs: priority asked for")
    private val none = listOf("Linux's CPUs: this Android has no priority switch")

    @Test
    fun `asked for when the raw field was set`() {
        for (builder in listOf(null, accepted)) assertEquals(asked, cpuPriorityLines(true, builder, set))
        assertEquals(2, calls)
    }

    @Test
    fun `a builder that refused is said too when the raw field was set`() {
        assertEquals(
            asked + "Linux's CPUs: the builder refused (SecurityException: needs a permission)",
            cpuPriorityLines(true, refused, set),
        )
    }

    @Test
    fun `no switch when there is neither the field nor the method`() {
        assertEquals(none, cpuPriorityLines(true, null, null))
    }

    @Test
    fun `without the raw field, what the builder did decides`() {
        assertEquals(asked, cpuPriorityLines(true, accepted, null))
        assertEquals(
            listOf("Linux's CPUs: Android refused the priority (SecurityException: needs a permission)"),
            cpuPriorityLines(true, refused, null),
        )
    }

    @Test
    fun `a raw field that cannot be set is a refusal, also when the builder accepted`() {
        for (builder in listOf(null, accepted, refused)) {
            assertEquals(
                listOf("Linux's CPUs: Android refused the priority (IllegalAccessException)"),
                cpuPriorityLines(true, builder) { throw IllegalAccessException() },
            )
        }
    }

    @Test
    fun `does nothing and says nothing when it is not wanted`() {
        for (builder in listOf(null, accepted, refused)) {
            assertEquals(emptyList<String>(), cpuPriorityLines(false, builder, set))
            assertEquals(emptyList<String>(), cpuPriorityLines(false, builder, null))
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
    private val unknown = "Linux's CPUs: could not tell whether Android passed the priority on"

    /** As the app's Log showed it on a Pixel 9a with Android 17. */
    private val logged = """system: I virtmgr: virtualizationmanager::crosvm::runner: Running crosvm with args: ["--extended-status", "--log-level", "debug,disk=warn", "run", "--disable-sandbox", "--cid", "2076", "--name", "crosvm_vmdroid", "/proc/self/fd/30 (/data/data/dev.silas.vmdroid/files/vm/vmlinuz)", "--params", "root=/dev/mapper/vmdroid glassvm.data=/dev/vdb rw console=ttyS0 quiet loglevel=4 systemd.show_status=false mem=2996M glassvm.fb=0x13b400000 glassvm.fbsize=0x4800000 drm_kms_helper.fbdev_emulation=0 glassvm.gpu=gfxstream-apps glassvm.vk=safe printk.devkmsg=on glassvm.xkb=de", "--params", "hostname=vmdroid", "--initrd", "/proc/self/fd/31 (/data/data/dev.silas.vmdroid/files/vm/initrd.img)", "--host-cpu-topology", "--virt-cpufreq-upstream", "--cpus", "sve=[auto=true]", "--pci", "mem=[start=0x2c000000,size=0x2000000],cam=[start=0x2e000000,size=0x1000000]", "--no-pmu", "--irqchip=kernel[allow-vgic-its=true]", "--mem", "3072", "--force-disable-readonly-mem", "--params", "coherent_pool=16384", "--no-balloon", "--serial=type=file,path=/proc/self/fd/32 (pipe:[6369652]),hardware=serial,num=1", "--serial=type=file,path=/proc/self/fd/32 (pipe:[6369652]),hardware=virtio-console,num=1,max-queue-sizes=[2,32]", "--serial=type=file,path=/proc/self/fd/33 (pipe:[6369653]),hardware=virtio-console,num=3,max-queue-sizes=[2,32]", "--serial=type=file,path=/proc/self/fd/35 (pipe:[6362987]),hardware=serial,num=2", "--serial=type=sink,hardware=virtio-console,num=2,max-queue-sizes=[2,32]", "--block", "path=/proc/self/fd/36 (/data/data/dev.silas.vmdroid/files/vm/rootfs.img),ro=true,lock=false,dontcache=true", "--block", "path=/proc/self/fd/37 (/data/data/dev.silas.vmdroid/files/vm/data.img),ro=false,lock=false,dontcache=true", "--gpu=backend=gfxstream,context-types=gfxstream-vulkan:gfxstream-composer,renderer-features=VulkanAllocateHostVisibleAsUdmabuf:enabled;ExternalBlob:enabled,fixed-blob-mapping=true,surfaceless=true,vulkan=true", "--no-usb", "--net", "tap-fd=38", "--file-backed-mapping", "/proc/self/fd/40 (/dev/ashmemb8db74a8-e662-491d-87de-8bfa850edb6f),addr=0x13b400000,size=0x4800000,rw,ram", "--device-tree-overlay", "/proc/self/fd/27 (/data/misc/virtualizationservice/2076/vm_dt_overlay.dtbo)", "--socket", "/proc/self/fd/13 (socket:[6369659])"]"""
    private val real = logged.removePrefix("system: ")
    private val withFlag = real.replace(""""--socket"""", """"--boost-uclamp", "--socket"""")
    private fun args(vararg values: String) =
        "I virtmgr: virtualizationmanager::crosvm::runner: Running crosvm with args: [${values.joinToString { "\"$it\"" }}]"

    private fun logcat(line: String) = "I/virtmgr ( 12): " + line.removePrefix("I virtmgr: ")

    @Test
    fun `the real line is complete and lacks the flag`() {
        assertEquals(dropped, cpuPriorityPassedLine(listOf(real)))
        assertEquals(dropped, cpuPriorityPassedLine(SystemLog.select(listOf(logcat(real)), true)))
    }

    @Test
    fun `the flag as its own element of the list counts`() {
        assertTrue(withFlag != real)
        assertEquals(passed, cpuPriorityPassedLine(listOf(withFlag)))
        assertEquals(passed, cpuPriorityPassedLine(listOf(args("--boost-uclamp", "run"))))
        assertEquals(passed, cpuPriorityPassedLine(listOf(args("run", "--boost-uclamp=true"))))
    }

    @Test
    fun `the flag as part of another word or element does not count`() {
        for (word in listOf("--boost-uclamp-not", "--no-boost-uclamp", "x--boost-uclamp", "a --boost-uclamp")) {
            assertEquals(word, dropped, cpuPriorityPassedLine(listOf(args("run", word))))
        }
        // An element that itself holds quotes is printed with them escaped.
        assertEquals(dropped, cpuPriorityPassedLine(listOf(args("--params", """x=[\"--boost-uclamp\", y"""))))
    }

    @Test
    fun `a cut line does not say that the flag is missing`() {
        for (end in listOf(""""--socket"""", """"--no-pmu", """, "max-queue-sizes=[2,32]", "cam=[start=0x2e000000,size=0x1000000]")) {
            val cut = real.substring(0, real.indexOf(end) + end.length)
            assertEquals(cut.takeLast(40), unknown, cpuPriorityPassedLine(listOf(cut)))
        }
        for (inside in listOf("--boost-ucla", "--boost-uclamp")) {
            assertEquals(inside, unknown, cpuPriorityPassedLine(listOf(withFlag.substringBefore("--boost-uclamp") + inside)))
        }
        // What is there counts, also when the rest is gone.
        assertEquals(passed, cpuPriorityPassedLine(listOf(withFlag.substringBefore(""""--socket""""))))
    }

    @Test
    fun `says nothing without the crosvm line`() {
        assertNull(cpuPriorityPassedLine(emptyList()))
        val others = listOf(
            """I virtmgr: virtualizationmanager::crosvm: Non-protected virtual machine "vmdroid" (owner: u0_a434, cid: 2076) started""",
            "W virtmgr: virtualizationmanager::crosvm::runner: Failed to get guest RSS: can't find VmHWM in the status file",
            "I virtmgr: --boost-uclamp",
            // Only the manager's own message counts. Linux can print anything, and others log what it printed.
            """I virtmgr: virtmgr::aidl: Console(7): Running crosvm with args: ["--boost-uclamp"]""",
            """I virtmgr: Console(7): Running crosvm with args: ["--boost-uclamp"]""",
            """I crosvm: virtmgr: Running crosvm with args: ["--boost-uclamp"]""",
            "no entries from the VM monitor (3 lines read)",
        )
        assertNull(cpuPriorityPassedLine(others))
    }

    private val many = listOf(logcat(args("--boost-uclamp"))) + (1..200).map { "I/crosvm  ( 13): line $it" }

    @Test
    fun `with the switch on, the crosvm line stays also when many lines follow it`() {
        val selected = SystemLog.select(many, true)
        assertEquals(passed, cpuPriorityPassedLine(selected))
        assertEquals("I crosvm: line 200", selected.last())
        assertEquals(71, selected.size)
        assertEquals(70, SystemLog.select(many.drop(1), true).size)
    }

    @Test
    fun `with the switch off, the last 70 lines are all that is kept`() {
        assertEquals((131..200).map { "I crosvm: line $it" }, SystemLog.select(many, false))
        assertEquals(SystemLog.select(many, false), SystemLog.select(many))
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
