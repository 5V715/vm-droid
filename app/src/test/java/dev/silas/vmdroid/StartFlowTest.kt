package dev.silas.vmdroid

import dev.silas.vmdroid.keys.DiskKeys
import dev.silas.vmdroid.keys.KeyGone
import dev.silas.vmdroid.keys.KeyStoreFailed
import dev.silas.vmdroid.keys.NotConfirmed
import dev.silas.vmdroid.keys.RecoveryKey
import dev.silas.vmdroid.vm.DataDisk
import dev.silas.vmdroid.vm.DiskOpen
import dev.silas.vmdroid.vm.StartFlow
import dev.silas.vmdroid.vm.StartKeys
import dev.silas.vmdroid.vm.StartStep
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.SecureRandom

class StartFlowTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val wrapper = FakePhoneKeys()
    private lateinit var keyFile: File
    private lateinit var keys: DiskKeys
    private lateinit var disk: DataDisk
    private lateinit var flow: StartFlow
    private var spaceProblem: String? = null
    private val recovery = RecoveryKey.generate(SecureRandom())

    @Before
    fun setUp() {
        keyFile = File(folder.newFolder("keys"), "disk.key")
        keys = DiskKeys(wrapper, keyFile)
        disk = DataDisk(folder.newFolder("vm"))
        flow = StartFlow(keys, disk, { wrapper.canCreate }, SecureRandom()) { spaceProblem }
    }

    private fun begin() = runBlocking { flow.begin() }
    private fun recover(typed: String, tryStoredKey: Boolean = false) = runBlocking { flow.withRecoveryKey(typed, tryStoredKey) }

    /** Linux is installed and the phone holds the key, which is returned. */
    private fun installed(): ByteArray = runBlocking {
        disk.create(1 shl 20)
        disk.markInstalled()
        keys.createNew().also { keys.commit() }
    }

    private fun assertFailed(message: String?, result: Pair<StartStep, StartKeys?>) {
        assertNull(result.second)
        val failed = result.first as StartStep.Failed
        if (message != null) assertEquals(message, failed.message) else assertTrue(failed.message.isNotBlank())
    }

    @Test
    fun firstStartCreatesKeysAndShowsTheRecoveryKey() {
        val (step, start) = begin()
        val shown = (step as StartStep.ShowRecoveryKey).key
        val open = start!!.open as DiskOpen.Install
        assertEquals(shown, open.recovery)
        assertEquals(shown, RecoveryKey.normalize(shown))
        assertEquals(64, open.key.size)
        assertTrue("the key gets stored once the disk is open", start.hasNewKey)
        assertFalse("not stored before that", keys.hasKey)
        assertFalse("the controller makes the disk", disk.file.exists())
        val expected = open.key.copyOf()
        runBlocking { keys.commit() }
        assertArrayEquals(expected, runBlocking { keys.open() })
    }

    @Test
    fun everyFirstStartHasItsOwnRecoveryKey() {
        val first = (begin().first as StartStep.ShowRecoveryKey).key
        assertNotEquals(first, (begin().first as StartStep.ShowRecoveryKey).key)
    }

    @Test
    fun firstStartWithoutFingerprintAsksToSetOneUp() {
        wrapper.canCreate = false
        val (step, start) = begin()
        assertEquals(StartStep.NeedFingerprintSetup, step)
        assertNull(start)
        assertEquals(0, wrapper.creations)
        assertFalse(disk.file.exists() || keys.hasKey)
    }

    @Test
    fun normalStartUnlocks() {
        val key = installed()
        val (step, start) = begin()
        assertEquals(StartStep.Starting, step)
        assertArrayEquals(key, (start!!.open as DiskOpen.Unlock).key)
        assertFalse(start.hasNewKey)
    }

    @Test
    fun cancelledPromptStartsNothing() {
        wrapper.failure = NotConfirmed()
        assertFailed("Not confirmed.", begin())
        wrapper.failure = null
        installed()
        wrapper.failure = NotConfirmed()
        assertFailed("Not confirmed.", begin())
        assertTrue(keys.hasKey)
        wrapper.failure = null
        assertEquals("nothing changed", StartStep.Starting, begin().first)
    }

    @Test
    fun invalidatedKeyAsksForTheRecoveryKey() {
        installed()
        val before = wrapper.creations
        wrapper.failure = KeyGone()
        val (step, start) = begin()
        assertEquals("The fingerprint key is no longer valid.", (step as StartStep.NeedRecoveryKey).reason)
        assertNull(start)
        assertTrue(disk.installed && disk.file.exists())
        assertTrue("nothing is forgotten yet", keys.hasKey)
        assertEquals(before, wrapper.creations)
    }

    @Test
    fun aMissingKeyFileAsksForTheRecoveryKey() {
        installed()
        keys.forget()
        assertTrue(begin().first is StartStep.NeedRecoveryKey)
    }

    /** With a broken sensor the prompt can only fail, and nothing would lead to the recovery key. */
    @Test
    fun anInstalledSystemWithoutAUsableFingerprintAsksForTheRecoveryKey() {
        installed()
        wrapper.canCreate = false
        val prompts = wrapper.prompts
        assertTrue(begin().first is StartStep.NeedRecoveryKey)
        assertEquals(prompts, wrapper.prompts)
        assertTrue(keys.hasKey)
    }

    @Test
    fun recoveryWithFingerprintMakesANewKey() {
        installed()
        wrapper.creations++ // Android replaced the key
        assertTrue(begin().first is StartStep.NeedRecoveryKey)
        val (step, start) = recover(recovery.lowercase().replace("-", " "))
        assertEquals(StartStep.Starting, step)
        val open = start!!.open as DiskOpen.Recover
        assertEquals(recovery, open.recovery)
        assertEquals(64, open.newKey!!.size)
        assertTrue(start.hasNewKey)
        assertTrue("only once the VM says so", begin().first is StartStep.NeedRecoveryKey)
        val again = recover(recovery).second!!.open as DiskOpen.Recover
        val key = again.newKey!!.copyOf()
        runBlocking { keys.commit() }
        assertArrayEquals(key, (begin().second!!.open as DiskOpen.Unlock).key)
    }

    @Test
    fun recoveryWithoutFingerprintIsOneStartOnly() {
        installed()
        keys.forget()
        wrapper.canCreate = false
        val before = wrapper.creations
        val (step, start) = recover(recovery)
        assertEquals(StartStep.Starting, step)
        val open = start!!.open as DiskOpen.Recover
        assertEquals(recovery, open.recovery)
        assertNull(open.newKey)
        assertFalse(start.hasNewKey)
        assertEquals(before, wrapper.creations)
        assertFalse(keys.hasKey)
    }

    @Test
    fun mistypedRecoveryKeyIsRejectedLocally() {
        installed()
        val before = wrapper.creations
        for (typed in listOf("", "ABCD", recovery.dropLast(1), recovery.dropLast(1) + "0")) {
            val (step, start) = recover(typed)
            assertEquals("That is not a recovery key.", (step as StartStep.NeedRecoveryKey).reason)
            assertNull(start)
        }
        assertEquals(before, wrapper.creations)
    }

    @Test
    fun aFailingKeystoreIsShown() {
        wrapper.failure = KeyStoreFailed(RuntimeException("internal"))
        assertFailed(null, begin())
        wrapper.failure = null
        installed()
        wrapper.failure = KeyStoreFailed(RuntimeException("internal"))
        assertFailed(null, begin())
        assertFailed(null, recover(recovery))
        assertTrue(keys.hasKey)
    }

    @Test
    fun aKeyThatIsGoneWhileItIsMadeIsAFailure() {
        wrapper.failure = KeyGone()
        assertFailed(null, begin())
        assertFailed(null, recover(recovery))
    }

    @Test
    fun aKeyThatCannotBeStoredIsShown() {
        // A file where the directory should be.
        keyFile.parentFile!!.delete()
        keyFile.parentFile!!.writeText("")
        assertFailed(null, begin())
        assertFailed(null, recover(recovery))
    }

    @Test
    fun aFullPhoneIsNoticedBeforeAnyKeyIsMade() {
        spaceProblem = "Installing Linux needs more space."
        assertFailed("Installing Linux needs more space.", begin())
        assertEquals(0, wrapper.creations)
        installed()
        assertEquals("only an install needs it", StartStep.Starting, begin().first)
    }

    /** The sensor was away only for a moment: the stored key must survive. */
    @Test
    fun aFingerprintThatIsBackOpensTheStoredKey() {
        val key = installed()
        wrapper.canCreate = false
        val asked = begin().first as StartStep.NeedRecoveryKey
        assertTrue(asked.tryStoredKey)
        wrapper.canCreate = true
        val before = wrapper.creations
        wrapper.failure = NotConfirmed()
        val (step, none) = recover(recovery, asked.tryStoredKey)
        assertNull(none)
        assertEquals("Not confirmed.", (step as StartStep.NeedRecoveryKey).reason)
        assertTrue(step.tryStoredKey)
        wrapper.failure = null
        assertArrayEquals(key, (recover(recovery, step.tryStoredKey).second!!.open as DiskOpen.Unlock).key)
        assertEquals("the stored key was not replaced", before, wrapper.creations)
    }

    @Test
    fun aStoredKeyThatIsReallyGoneIsReplaced() {
        installed()
        wrapper.creations++
        assertEquals(64, (recover(recovery, tryStoredKey = true).second!!.open as DiskOpen.Recover).newKey!!.size)
        // The key made there has replaced the stored one, so a second prompt for that would be in vain.
        val prompts = wrapper.prompts
        assertTrue(recover(recovery, tryStoredKey = true).second!!.open is DiskOpen.Recover)
        assertEquals(prompts + 1, wrapper.prompts)
    }

    /** It opens for the fingerprint, but not the disk: trying it would lead back here for ever. */
    @Test
    fun aStoredKeyThatTheDiskRefusedIsNotTried() {
        installed()
        assertTrue(recover(recovery).second!!.open is DiskOpen.Recover)
    }

    @Test
    fun aCancelledPromptAsksForTheRecoveryKeyAgain() {
        installed()
        keys.forget()
        wrapper.failure = NotConfirmed()
        val (step, start) = recover(recovery, tryStoredKey = true)
        assertNull(start)
        assertEquals("Not confirmed.", (step as StartStep.NeedRecoveryKey).reason)
        assertFalse(step.tryStoredKey)
    }
}
