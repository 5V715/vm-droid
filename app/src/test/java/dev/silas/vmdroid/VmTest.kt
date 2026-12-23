package dev.silas.vmdroid

import android.os.ParcelFileDescriptor
import dev.silas.vmdroid.avf.GpuBackend
import dev.silas.vmdroid.avf.VmSpec
import dev.silas.vmdroid.link.GuestInfo
import dev.silas.vmdroid.vm.DataDisk
import dev.silas.vmdroid.vm.DiskOpen
import dev.silas.vmdroid.vm.Fallback
import dev.silas.vmdroid.vm.GraphicsChoice
import dev.silas.vmdroid.vm.GuestImage
import dev.silas.vmdroid.vm.Outcome
import dev.silas.vmdroid.vm.Settings
import dev.silas.vmdroid.vm.SettingsStore
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class FallbackTest {
    private val dead = Outcome(answered = false, accelerated = false, clean = false, secondsUp = 0)
    private val software = Outcome(answered = true, accelerated = false, clean = true, secondsUp = 5)
    private val all = GpuBackend.entries.toList()

    private fun tried(choice: GraphicsChoice, outcome: Outcome): List<GpuBackend> {
        val candidates = Fallback.candidates(choice, emptySet())
        return generateSequence(candidates.first()) { Fallback.next(candidates, it, outcome) }.toList()
    }

    @Test
    fun `automatic tries everything and ends with the mode that needs the least`() {
        assertEquals(all, tried(GraphicsChoice.AUTO, dead))
        assertEquals(GpuBackend.MINIMAL, all.last())
    }

    @Test
    fun `a GPU mode without acceleration is not accepted, software is`() {
        assertEquals(all - GpuBackend.MINIMAL, tried(GraphicsChoice.AUTO, software))
    }

    @Test
    fun `modes that failed before are skipped, but software never is`() {
        val broken = all.map { it.name }.toSet()
        assertEquals(listOf(GpuBackend.SOFTWARE, GpuBackend.MINIMAL), Fallback.candidates(GraphicsChoice.AUTO, broken))
        assertEquals(4, Fallback.candidates(GraphicsChoice.GFXSTREAM_ONLY, broken).size)
    }

    @Test
    fun `a working mode stays, an early crash moves on, a late crash only marks it`() {
        val gpu = GpuBackend.GFXSTREAM_APPS
        val good = Outcome(answered = true, accelerated = true, clean = true, secondsUp = 5)
        assertFalse(Fallback.isBroken(gpu, good))
        assertNull(Fallback.next(all, gpu, good))
        assertEquals(GpuBackend.GFXSTREAM_APPS_BASIC, Fallback.next(all, gpu, good.copy(clean = false)))
        val late = good.copy(clean = false, secondsUp = 600)
        assertTrue(Fallback.isBroken(gpu, late))
        assertNull(Fallback.next(all, gpu, late))
    }

    @Test
    fun `the app asks for the Linux image it was built with`() {
        val image = java.io.File("../guest/overlay/etc/glassvm/version").readText().trim().toInt()
        assertEquals(dev.silas.vmdroid.link.GuestInfo.NEEDED_VERSION, image)
        assertTrue(dev.silas.vmdroid.link.GuestInfo("", true, image - 1).isOld)
    }

    @Test
    fun `an unknown largest size becomes the default`() {
        val default = Settings(GraphicsChoice.AUTO, 3072, "de")
        assertEquals(1920 to 1200, default.maxWidth to default.maxHeight)
        for (choice in listOf(1920 to 1200, 2560 to 1440, 3840 to 2160)) {
            assertEquals(choice, SettingsStore.sizeChoice(choice.first, choice.second))
        }
        for (bad in listOf(0 to 0, 1920 to 1440, 7680 to 4320, -1 to -1)) {
            assertEquals(1920 to 1200, SettingsStore.sizeChoice(bad.first, bad.second))
        }
    }

    @Test
    fun `reads which image the guest was started with, if it says so`() {
        assertEquals(28, GuestInfo.imageVersion(28))
        assertEquals(1, GuestInfo.imageVersion(1))
        for (bad in listOf(null, 0, -1, 100_001, 28L shl 32, 28.0, "28", true)) assertNull("$bad", GuestInfo.imageVersion(bad))
    }

    @Test
    fun `an image older than the installed system is noticed`() {
        assertTrue(GuestInfo("", true, version = 29, image = 28).hasOlderImage)
        assertFalse(GuestInfo("", true, version = 28, image = 28).hasOlderImage)
        assertFalse(GuestInfo("", true, version = 28, image = 29).hasOlderImage)
        assertFalse(GuestInfo("", true, version = 28).hasOlderImage)
    }

    @Test
    fun `only the mode without a GPU device gives up the network`() {
        // crosvm on the Pixel 9a rejects --net unless the config has a GPU device.
        assertEquals(listOf(GpuBackend.MINIMAL), all.filter { !it.hasNetwork })
    }
}

class GuestImageTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val disk = ByteArray(300_000).also { it[0] = 1; it[200_000] = 2 }

    private fun zip(vararg files: Pair<String, ByteArray>): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            files.forEach { (name, data) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
            }
        }
        return output.toByteArray()
    }

    private val good get() = zip("vmlinuz" to byteArrayOf(1), "initrd.img" to byteArrayOf(2), "rootfs.img" to disk)

    @Test
    fun `installs the files and leaves the disk at its size`() {
        val image = GuestImage(folder.root)
        assertFalse(image.isInstalled)
        image.install(good.inputStream())
        assertTrue(image.isInstalled)
        assertArrayEquals(disk, image.disk.readBytes())
        assertEquals(3, folder.root.list()!!.size)
    }

    /** What `sha256sum` says of the zip, so that a person can compare them. */
    @Test
    fun `an import returns the checksum of the whole zip`() {
        val zip = good + ByteArray(100_000) { 7 }
        val expected = java.security.MessageDigest.getInstance("SHA-256").digest(zip).joinToString("") { "%02x".format(it) }
        assertEquals(expected, GuestImage(folder.root).install(zip.inputStream()))
    }

    @Test
    fun `a wrong, incomplete or damaged zip leaves the installed image alone`() {
        val image = GuestImage(folder.root)
        image.install(good.inputStream())
        val damaged = good.also { it[good.size / 4] = (it[good.size / 4] + 1).toByte() }
        val bad = listOf(
            zip("../rootfs.img" to byteArrayOf(9)),
            zip("vmlinuz" to byteArrayOf(9), "initrd.img" to byteArrayOf(9)),
            good.copyOf(good.size / 3),
            damaged,
            byteArrayOf(1, 2, 3),
        )
        for (data in bad) {
            assertThrows(IOException::class.java) { image.install(data.inputStream()) }
            assertArrayEquals(byteArrayOf(1), image.kernel.readBytes())
            assertArrayEquals(disk, image.disk.readBytes())
            assertEquals(3, folder.root.list()!!.size)
        }
    }

    @Test
    fun `importing does not touch the data disk`() {
        val data = DataDisk(folder.root)
        data.create(1_000)
        data.file.writeBytes(byteArrayOf(5))
        data.markInstalled()
        GuestImage(folder.root).install(good.inputStream())
        assertArrayEquals(byteArrayOf(5), data.file.readBytes())
        assertTrue(data.installed)
    }
}

class DataDiskTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val disk by lazy { DataDisk(folder.root) }
    private val key = ByteArray(64)
    private val install = DiskOpen.Install(key, "recovery")
    private val gib = 1L shl 30

    @Test
    fun `is created sparse, never over an existing one, and erased with its mark`() {
        disk.create(16 * gib)
        assertEquals(16 * gib, disk.file.length())
        assertFalse(disk.installed)
        assertThrows(IOException::class.java) { disk.create(8 * gib) }
        assertEquals(16 * gib, disk.file.length())
        disk.markInstalled()
        assertTrue(DataDisk(folder.root).installed)
        disk.erase()
        assertFalse(disk.installed)
        assertFalse(disk.file.exists())
        disk.erase()
    }

    @Test
    fun `an install needs the size of the image and 1 GiB more`() {
        val problem = assertThrows(IOException::class.java) { disk.prepare(install, 8 * gib, 3 * gib) { 4 * gib - 1 } }
        assertEquals("Installing Linux needs 4.0 GiB of free space on the phone, and only 3.9 GiB are free.", problem.message)
        assertFalse(disk.file.exists())
        assertEquals("the same can be asked before", problem.message, disk.spaceProblem(3 * gib, 4 * gib - 1))
        assertEquals(null, disk.spaceProblem(3 * gib, 4 * gib))
        disk.prepare(install, 8 * gib, 3 * gib) { 4 * gib }
        assertEquals(8 * gib, disk.file.length())
    }

    @Test
    fun `what a failed install left is replaced, with the size chosen now`() {
        disk.create(8 * gib)
        disk.file.outputStream().use { it.write(5) }
        disk.prepare(install, 16 * gib, 3 * gib) { 4 * gib }
        assertEquals(16 * gib, disk.file.length())
        assertEquals(0, disk.file.inputStream().use { it.read() })
        assertThrows(IOException::class.java) { disk.prepare(install, 32 * gib, 3 * gib) { 0 } }
    }

    @Test
    fun `a missing disk is never replaced for a stored or a recovery key`() {
        for (how in listOf(DiskOpen.Unlock(key), DiskOpen.Recover("recovery", key))) {
            val problem = assertThrows(IOException::class.java) { disk.prepare(how, 8 * gib, gib) { 100 * gib } }
            assertEquals("The Linux disk is missing. Nothing was started.", problem.message)
        }
        assertFalse(disk.file.exists())
    }

    @Test
    fun `an installed disk is not installed again, even when it is missing`() {
        disk.markInstalled()
        assertThrows(IOException::class.java) { disk.prepare(install, 8 * gib, gib) { 100 * gib } }
        assertFalse(disk.file.exists())
        disk.file.writeBytes(byteArrayOf(5))
        assertThrows(IOException::class.java) { disk.prepare(install, 8 * gib, gib) { 100 * gib } }
        assertArrayEquals(byteArrayOf(5), disk.file.readBytes())
    }
}

class VmSpecTest {
    /** Android's classes have no working constructors here, and the boot parameters don't use this one. */
    private fun descriptor(): ParcelFileDescriptor {
        val type = Class.forName("sun.misc.Unsafe")
        val unsafe = type.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        return type.getMethod("allocateInstance", Class::class.java)
            .invoke(unsafe, ParcelFileDescriptor::class.java) as ParcelFileDescriptor
    }

    @Test
    fun bootParamsUseTheMapper() {
        val file = File("unused")
        val params = VmSpec(file, file, file, file, 3072, GpuBackend.SOFTWARE, "de", descriptor(), 32L shl 20).bootParams
        assertTrue("root=/dev/mapper/vmdroid" in params)
        assertTrue("glassvm.data=/dev/vdb" in params)
        assertFalse(params.any { it.startsWith("root=/dev/vda") })
    }
}
