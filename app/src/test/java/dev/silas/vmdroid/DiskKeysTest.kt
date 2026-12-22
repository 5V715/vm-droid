package dev.silas.vmdroid

import dev.silas.vmdroid.keys.DiskKeys
import dev.silas.vmdroid.keys.KeyGone
import dev.silas.vmdroid.keys.KeyWrapper
import dev.silas.vmdroid.keys.NotConfirmed
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Stands in for the Keystore: flips every bit, or fails the way it is told to. */
private class FakeWrapper : KeyWrapper {
    var failure: Exception? = null
    var lastPlain: ByteArray? = null
    override val canCreate = true
    override fun create() = Unit
    override suspend fun wrap(plain: ByteArray): ByteArray {
        lastPlain = plain
        return flip(plain)
    }
    override suspend fun unwrap(wrapped: ByteArray) = flip(wrapped)
    private fun flip(data: ByteArray): ByteArray {
        failure?.let { throw it }
        return ByteArray(data.size) { (data[it].toInt() xor 0xff).toByte() }
    }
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

    private fun committed(): ByteArray = runBlocking { keys.createNew() }.also { keys.commit() }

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
        keys.commit()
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
        assertThrows(IllegalStateException::class.java) { keys.commit() }
        assertEquals(emptyList<String>(), folder.root.list()!!.toList())
    }

    @Test
    fun cancelledCreationLeavesNothingToCommit() {
        runBlocking { keys.createNew() }
        wrapper.failure = NotConfirmed()
        assertThrows(NotConfirmed::class.java) { runBlocking { keys.createNew() } }
        assertThrows(IllegalStateException::class.java) { keys.commit() }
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
