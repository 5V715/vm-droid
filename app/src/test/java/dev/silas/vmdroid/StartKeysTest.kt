package dev.silas.vmdroid

import dev.silas.vmdroid.vm.DiskOpen
import dev.silas.vmdroid.vm.StartKeys
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class StartKeysTest {
    private val key = ByteArray(64) { 7 }
    private val zeros = ByteArray(64)

    private fun all() = listOf(
        DiskOpen.Install(key, "recovery"), DiskOpen.Unlock(key), DiskOpen.Recover("recovery", key), DiskOpen.Recover("recovery", null),
    )

    @Test
    fun keysAreZeroedAfterClear() {
        for (how in all()) {
            key.fill(7)
            val keys = StartKeys(how)
            assertFalse(keys.cleared)
            keys.clear()
            keys.clear()
            assertTrue(keys.cleared)
            if (how !is DiskOpen.Recover || how.newKey != null) assertArrayEquals(zeros, key)
            // The recovery key is a String, which can only be let go.
            assertFalse(keys.open is DiskOpen.Install || keys.open is DiskOpen.Recover)
        }
    }

    @Test
    fun keysAreZeroedAlsoAfterTheDiskWasOpened() {
        for (how in all().take(3)) {
            key.fill(7)
            StartKeys(how).run {
                opened()
                clear()
            }
            assertArrayEquals(zeros, key)
        }
    }

    @Test
    fun laterBootsUnlockAnInstalledDisk() {
        val keys = StartKeys(DiskOpen.Install(key, "recovery"))
        assertTrue(keys.opened())
        assertSame(key, (keys.open as DiskOpen.Unlock).key)
        assertFalse(keys.opened())
        assertSame(key, (keys.open as DiskOpen.Unlock).key)
    }

    @Test
    fun laterBootsAfterARecoveryUseTheNewKeyIfThereIsOne() {
        val renewed = StartKeys(DiskOpen.Recover("recovery", key))
        assertTrue(renewed.opened())
        assertSame(key, (renewed.open as DiskOpen.Unlock).key)

        val once = DiskOpen.Recover("recovery", null)
        val keys = StartKeys(once)
        assertTrue(keys.opened())
        assertSame(once, keys.open)
        assertFalse(keys.opened())
    }

    @Test
    fun openedAfterClearIsAMistake() {
        val keys = StartKeys(DiskOpen.Unlock(key))
        keys.clear()
        assertThrows(IllegalStateException::class.java) { keys.opened() }
    }
}
