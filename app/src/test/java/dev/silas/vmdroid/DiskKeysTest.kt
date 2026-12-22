package dev.silas.vmdroid

import dev.silas.vmdroid.keys.DiskKeys
import dev.silas.vmdroid.keys.KeyGone
import dev.silas.vmdroid.keys.KeyStoreFailed
import dev.silas.vmdroid.keys.KeyWrapper
import dev.silas.vmdroid.keys.NotConfirmed
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.coroutines.CoroutineContext

/** Stands in for the Keystore: XOR with a mask that every [create] changes, or fails the way it is told to. */
private class FakeWrapper : KeyWrapper {
    var failure: Exception? = null
    var lastPlain: ByteArray? = null
    var creations = 0
    var createdOn: Thread? = null

    /** When set, every prompt stays open until it receives from this. */
    var answers: Channel<Unit>? = null
    var prompts = 0
    override val canCreate = true

    override fun create() {
        createdOn = Thread.currentThread()
        creations++
    }

    override suspend fun wrap(plain: ByteArray): ByteArray {
        prompt()
        check(creations > 0) { "No wrapper key" }
        lastPlain = plain
        return byteArrayOf(creations.toByte()) + mask(plain)
    }

    override suspend fun unwrap(wrapped: ByteArray): ByteArray {
        prompt()
        if (wrapped[0] != creations.toByte()) throw KeyGone()
        return mask(wrapped.copyOfRange(1, wrapped.size))
    }

    private suspend fun prompt() {
        prompts++
        answers?.receive()
        failure?.let { throw it }
    }

    private fun mask(data: ByteArray) = ByteArray(data.size) { (data[it].toInt() xor creations).toByte() }
}

class DiskKeysTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val wrapper = FakeWrapper()
    private lateinit var file: File
    private lateinit var keys: DiskKeys

    @Before
    fun setUp() {
        file = File(folder.root, "disk.key")
        keys = DiskKeys(wrapper, file)
    }

    private fun committed(): ByteArray = runBlocking { keys.createNew().also { keys.commit() } }

    private fun open() = runBlocking { keys.open() }

    @Test
    fun createdKeyOpensAgain() {
        val key = committed()
        assertEquals(64, key.size)
        assertArrayEquals(key, open())
        assertFalse(file.readBytes().contentEquals(key))
    }

    @Test
    fun pendingKeyIsNotVisibleUntilCommit() {
        val key = runBlocking { keys.createNew() }
        assertFalse(keys.hasKey)
        assertThrows(KeyGone::class.java) { open() }
        runBlocking { keys.commit() }
        assertTrue(keys.hasKey)
        assertArrayEquals(key, open())
    }

    @Test
    fun commitReplacesTheOldKey() {
        committed()
        val second = committed()
        assertArrayEquals(second, open())
    }

    @Test
    fun forgetRemovesPendingToo() {
        committed()
        runBlocking { keys.createNew() }
        keys.forget()
        assertFalse(keys.hasKey)
        assertThrows(IllegalStateException::class.java) { runBlocking { keys.commit() } }
        assertEquals(emptyList<String>(), folder.root.list()!!.toList())
    }

    @Test
    fun everyNewKeyGetsANewWrapperKey() {
        committed()
        runBlocking { keys.createNew() }
        assertEquals(2, wrapper.creations)
        // The old wrapped key went with the old wrapper key.
        assertThrows(KeyGone::class.java) { open() }
    }

    @Test
    fun newKeyIsMadeOffTheCallersThread() {
        runBlocking { keys.createNew() }
        assertNotSame(Thread.currentThread(), wrapper.createdOn)
    }

    @Test
    fun concurrentCreationsAreSerialized() = runBlocking {
        val answers = Channel<Unit>().also { wrapper.answers = it }
        // Unconfined: each call runs right here until it has to wait.
        val keys = DiskKeys(wrapper, file, dispatcher = Dispatchers.Unconfined)
        withTimeout(5_000) {
            val first = async(start = CoroutineStart.UNDISPATCHED) { keys.createNew() }
            val second = async(start = CoroutineStart.UNDISPATCHED) { keys.createNew() }
            // The wrapper key must not be replaced under the first prompt.
            assertEquals(1, wrapper.creations)
            assertEquals(1, wrapper.prompts)
            answers.send(Unit)
            first.await()
            answers.send(Unit)
            val key = second.await()
            keys.commit()
            wrapper.answers = null
            assertArrayEquals(key, keys.open())
        }
    }

    @Test
    fun openWaitsForARunningCreation() = runBlocking {
        val keys = DiskKeys(wrapper, file, dispatcher = Dispatchers.Unconfined)
        keys.createNew()
        keys.commit()
        val answers = Channel<Unit>().also { wrapper.answers = it }
        wrapper.prompts = 0
        withTimeout(5_000) {
            val first = async(start = CoroutineStart.UNDISPATCHED) { keys.open() }
            val second = async(start = CoroutineStart.UNDISPATCHED) { keys.createNew() }
            assertEquals(1, wrapper.prompts)
            assertEquals(1, wrapper.creations)
            answers.send(Unit)
            assertEquals(64, first.await().size)
            answers.send(Unit)
            assertEquals(64, second.await().size)
        }
    }

    @Test
    fun commitWaitsForARunningCreation() = runBlocking {
        val keys = DiskKeys(wrapper, file, dispatcher = Dispatchers.Unconfined)
        keys.createNew()
        val answers = Channel<Unit>().also { wrapper.answers = it }
        withTimeout(5_000) {
            val creation = async(start = CoroutineStart.UNDISPATCHED) { keys.createNew() }
            val commit = async(start = CoroutineStart.UNDISPATCHED) { keys.commit() }
            assertFalse(commit.isCompleted)
            answers.send(Unit)
            val key = creation.await()
            commit.await()
            wrapper.answers = null
            assertArrayEquals(key, keys.open())
        }
    }

    @Test
    fun commitWorksOnTheGivenDispatcher() {
        var dispatched = 0
        val counting = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                dispatched++
                Dispatchers.IO.dispatch(context, block)
            }
        }
        val keys = DiskKeys(wrapper, file, dispatcher = counting)
        runBlocking {
            keys.createNew()
            dispatched = 0
            keys.commit()
        }
        assertEquals(1, dispatched)
    }

    @Test
    fun keystoreFailureIsPassedOnAndKeepsTheKey() {
        committed()
        wrapper.failure = KeyStoreFailed(IllegalStateException())
        assertThrows(KeyStoreFailed::class.java) { open() }
        assertTrue(keys.hasKey)
    }

    @Test
    fun cancelledCreationLeavesNothingToCommit() {
        runBlocking { keys.createNew() }
        wrapper.failure = NotConfirmed()
        assertThrows(NotConfirmed::class.java) { runBlocking { keys.createNew() } }
        assertThrows(IllegalStateException::class.java) { runBlocking { keys.commit() } }
        assertFalse(keys.hasKey)
    }

    @Test
    fun failedCreationZeroesTheKey() {
        // A directory in the way makes storing fail after the key was made.
        folder.newFolder("disk.key.pending", "occupied")
        assertThrows(Exception::class.java) { runBlocking { keys.createNew() } }
        assertArrayEquals(ByteArray(64), wrapper.lastPlain)
    }

    @Test
    fun cancelledPromptKeepsTheKey() {
        committed()
        wrapper.failure = NotConfirmed()
        assertThrows(NotConfirmed::class.java) { open() }
        assertTrue(keys.hasKey)
    }

    @Test
    fun invalidatedKeyReportsKeyGone() {
        committed()
        val stored = file.readBytes()
        wrapper.failure = KeyGone()
        assertThrows(KeyGone::class.java) { open() }
        assertArrayEquals(stored, file.readBytes())
    }

    @Test
    fun damagedFileReportsKeyGone() {
        committed()
        file.writeBytes(file.readBytes().copyOf(10))
        assertThrows(KeyGone::class.java) { open() }
        file.writeBytes(ByteArray(0))
        assertThrows(KeyGone::class.java) { open() }
        file.delete()
        file.mkdir()
        assertThrows(KeyGone::class.java) { open() }
    }
}
