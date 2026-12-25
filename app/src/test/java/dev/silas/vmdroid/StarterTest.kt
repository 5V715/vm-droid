package dev.silas.vmdroid

import dev.silas.vmdroid.keys.DiskKeys
import dev.silas.vmdroid.keys.NotConfirmed
import dev.silas.vmdroid.link.DiskLink
import dev.silas.vmdroid.vm.DataDisk
import dev.silas.vmdroid.vm.DiskOpen
import dev.silas.vmdroid.vm.StartFlow
import dev.silas.vmdroid.vm.StartHandover
import dev.silas.vmdroid.vm.StartKeys
import dev.silas.vmdroid.vm.StartStep
import dev.silas.vmdroid.vm.Starter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.SecureRandom

class StarterTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val wrapper = FakePhoneKeys()
    private val given = mutableListOf<StartKeys>()
    private var off = true
    private var image = true
    private var refusal: RuntimeException? = null
    private lateinit var keys: DiskKeys
    private lateinit var disk: DataDisk
    private lateinit var starter: Starter

    @Before
    fun setUp() {
        keys = DiskKeys(wrapper, File(folder.root, "disk.key"), dispatcher = Dispatchers.Unconfined)
        disk = DataDisk(folder.newFolder("vm"))
        val flow = StartFlow(keys, disk, { wrapper.canCreate }, SecureRandom())
        starter = Starter(flow, { off }, { image }) {
            refusal?.let { throw it }
            given += it
        }
    }

    private fun start() = runBlocking { starter.start() }

    private fun install() = runBlocking {
        disk.create(1 shl 20)
        disk.markInstalled()
        keys.createNew().fill(0)
        keys.commit()
    }

    @Test
    fun theVmStartsOnlyAfterTheRecoveryKeyWasSaved() {
        start()
        val shown = (starter.step.value as StartStep.ShowRecoveryKey).key
        assertTrue(given.isEmpty())
        starter.recoveryKeySaved()
        assertEquals(shown, (given.single().open as DiskOpen.Install).recovery)
        assertFalse(given.single().cleared)
        assertNull(starter.step.value)
        starter.recoveryKeySaved()
        assertEquals("a double tap", 1, given.size)
    }

    @Test
    fun leavingTheRecoveryKeyStoresNothing() {
        start()
        val shown = (starter.step.value as StartStep.ShowRecoveryKey).key
        starter.leave()
        assertNull(starter.step.value)
        starter.recoveryKeySaved()
        assertTrue(given.isEmpty())
        assertFalse(keys.hasKey || disk.file.exists() || disk.installed)
        start()
        assertNotEquals(shown, (starter.step.value as StartStep.ShowRecoveryKey).key)
    }

    @Test
    fun aSecondTapShowsNoSecondPrompt() {
        install()
        val before = wrapper.prompts
        val answer = CompletableDeferred<Unit>().also { wrapper.answer = it }
        runBlocking {
            val first = launch(start = CoroutineStart.UNDISPATCHED) { starter.start() }
            assertEquals(StartStep.Starting, starter.step.value)
            starter.start()
            starter.recover("anything")
            answer.complete(Unit)
            first.join()
        }
        assertEquals(before + 1, wrapper.prompts)
        assertEquals(1, given.size)
    }

    @Test
    fun aTapWhileTheRecoveryKeyShowsChangesNothing() {
        start()
        val step = starter.step.value
        start()
        assertSame(step, starter.step.value)
        assertEquals(1, wrapper.creations)
    }

    @Test
    fun nothingStartsWhileTheVmIsNotOffOrWithoutAnImage() {
        off = false
        start()
        assertNull(starter.step.value)
        off = true
        image = false
        start()
        assertEquals(StartStep.NeedImage, starter.step.value)
        assertEquals(0, wrapper.creations)
    }

    @Test
    fun aCancelledStartIsOver() {
        install()
        wrapper.answer = CompletableDeferred()
        runBlocking { launch(start = CoroutineStart.UNDISPATCHED) { starter.start() }.cancelAndJoin() }
        assertNull(starter.step.value)
        wrapper.answer = null
        start()
        assertEquals(1, given.size)
    }

    @Test
    fun aFailureIsShownAndTheNextStartIsFree() {
        install()
        wrapper.failure = NotConfirmed()
        start()
        assertEquals("Not confirmed.", (starter.step.value as StartStep.Failed).message)
        wrapper.failure = null
        start()
        assertEquals(1, given.size)
    }

    @Test
    fun aRefusedHandOverClearsTheKeys() {
        install()
        val handover = StartHandover()
        val flow = StartFlow(keys, disk, { true }, SecureRandom())
        var offered: StartKeys? = null
        val refused = Starter(flow, { true }, { true }) {
            offered = it
            handover.offer(it)
            throw IllegalStateException("in the background")
        }
        runBlocking { refused.start() }
        assertTrue(refused.step.value is StartStep.Failed)
        assertTrue(offered!!.cleared)
    }

    @Test
    fun theRecoveryKeyCanBeAskedForAfterAFailedStart() {
        starter.askForRecoveryKey(DiskLink.WRONG_KEY)
        val refused = starter.step.value as StartStep.NeedRecoveryKey
        assertEquals(DiskLink.WRONG_KEY, refused.reason)
        assertFalse("the disk refused the stored key", refused.tryStoredKey)
        starter.leave()
        assertNull(starter.step.value)
        starter.askForRecoveryKey(DiskLink.WRONG_RECOVERY_KEY)
        assertTrue((starter.step.value as StartStep.NeedRecoveryKey).tryStoredKey)
    }

    @Test
    fun aCancelledRecoveryKeepsWhatWasTyped() {
        install()
        keys.forget()
        start()
        val typed = "abcd efgh jkmn pqrs tuvw xyz2 3456 789a"
        wrapper.failure = NotConfirmed()
        runBlocking { starter.recover(typed) }
        assertEquals("Not confirmed.", (starter.step.value as StartStep.NeedRecoveryKey).reason)
        assertEquals(typed, starter.typed)
        wrapper.failure = null
        runBlocking { starter.recover(typed) }
        assertTrue(given.single().open is DiskOpen.Recover)
        assertEquals("not kept longer than needed", "", starter.typed)
    }

    @Test
    fun leavingForgetsWhatWasTyped() {
        install()
        keys.forget()
        start()
        runBlocking { starter.recover("ABCD") }
        assertEquals("ABCD", starter.typed)
        starter.leave()
        assertEquals("", starter.typed)
    }

    @Test
    fun aStartThatNeverCameIsShown() {
        starter.notStarted()
        assertEquals("Linux did not start. Try again.", (starter.step.value as StartStep.Failed).message)
        assertTrue(starter.idle)
    }
}

class StartHandoverTest {
    private fun keys() = StartKeys(DiskOpen.Unlock(ByteArray(64) { 7 }))

    @Test
    fun keysAreTakenOnce() {
        val handover = StartHandover()
        assertNull(handover.take())
        val keys = keys()
        handover.offer(keys)
        assertTrue(handover.waiting.value)
        assertSame(keys, handover.take())
        assertFalse(handover.waiting.value)
        assertNull(handover.take())
        assertFalse("they belong to the one who took them", keys.cleared)
    }

    @Test
    fun keysThatNobodyTookAreCleared() {
        val handover = StartHandover()
        val first = keys()
        val second = keys()
        handover.offer(first)
        handover.offer(second)
        assertTrue(first.cleared)
        assertFalse(second.cleared)
        handover.clear()
        assertTrue(second.cleared)
        assertNull(handover.take())
    }

    @Test
    fun keysThatExpiredAreClearedAndFreeTheNextStart() {
        val handover = StartHandover()
        val old = keys()
        val new = keys()
        handover.offer(old)
        assertTrue(handover.expire(old))
        assertTrue(old.cleared)
        assertFalse(handover.waiting.value)
        assertFalse("already gone", handover.expire(old))
        handover.offer(new)
        assertFalse("not those of a later start", handover.expire(old))
        assertTrue(handover.waiting.value)
        assertSame(new, handover.take())
        assertFalse("the VM uses them now", handover.expire(new))
        assertFalse(new.cleared)
    }
}
