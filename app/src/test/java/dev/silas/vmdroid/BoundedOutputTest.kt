package dev.silas.vmdroid

import dev.silas.vmdroid.link.BoundedOutput
import dev.silas.vmdroid.link.WaitFailedException
import dev.silas.vmdroid.link.WaitSupport
import dev.silas.vmdroid.link.WritePort
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException

/** A connection on a clock of its own: waiting in vain takes the whole timeout, everything else no time. */
class FakePort : WritePort {
    val written = ByteArrayOutputStream()
    val waits = mutableListOf<Int>()
    var writes = 0
    var blockingWrites = 0
    var blocking = true

    @Volatile
    var time = 0L

    /** How many bytes there is room for, asked before each wait. */
    @Volatile
    var room: () -> Int = { Int.MAX_VALUE }
    var onWait: () -> Unit = {}

    /** The error numbers that the calls fail with. */
    var waitError: Int? = null
    var stopBlockingError: Int? = null

    override fun waitWritable(timeoutMs: Int): Boolean {
        check(waits.size < 10_000) { "it spins" }
        waits += timeoutMs
        waitError?.let { throw WaitFailedException(it, "poll failed: error $it") }
        onWait()
        if (room() > 0) return true
        time += timeoutMs
        return false
    }

    override fun stopBlocking() {
        stopBlockingError?.let { throw WaitFailedException(it, "fcntl failed: error $it") }
        blocking = false
    }

    override fun writeSome(bytes: ByteArray, offset: Int, length: Int): Int {
        check(!blocking) { "this could wait for ever" }
        writes++
        return minOf(room(), length).also { written.write(bytes, offset, it) }
    }

    override fun writeBlocking(bytes: ByteArray, offset: Int, length: Int) {
        check(blocking) { "this needs a blocking descriptor" }
        blockingWrites++
        written.write(bytes, offset, length)
    }

    override fun now() = time
}

class BoundedOutputTest {
    private val log = mutableListOf<String>()
    private val support = WaitSupport(log::add)
    private val port = FakePort()
    private val output = BoundedOutput(port, support)
    private val message = ByteArray(1925) { it.toByte() }

    @Test
    fun aPeerWithRoomGetsTheMessageAfterOneWait() {
        output.write(message)
        assertArrayEquals(message, port.written.toByteArray())
        assertEquals(1, port.waits.size)
        assertEquals(1, port.writes)
        assertEquals(0L, port.time)
        assertEquals(emptyList<String>(), log)
    }

    @Test
    fun aPeerThatNeverHasRoomIsGivenUpAfterTwoSeconds() {
        port.room = { 0 }
        val problem = assertThrows(IOException::class.java) { output.write(message) }
        assertEquals("Linux did not take the microphone's sound for 2 s", problem.message)
        assertEquals(2000L, port.time)
        assertTrue(port.waits.toString(), port.waits.all { it in 1..250 })
        assertEquals(0, port.writes)
        assertEquals(emptyList<String>(), log)
    }

    @Test
    fun partsAreContinuedInOrder() {
        var asked = 0
        // Room for 700 bytes each second time.
        port.room = { if (asked++ / 2 % 2 == 0) 700 else 0 }
        output.write(message)
        assertArrayEquals(message, port.written.toByteArray())
        assertEquals(3, port.writes)
    }

    @Test
    fun theTwoSecondsAreForTheWholeMessage() {
        // A byte now and then does not buy more time.
        port.onWait = { port.time += 100 }
        port.room = { 1 }
        assertThrows(IOException::class.java) { output.write(message) }
        assertEquals(2000L, port.time)
        assertEquals(20, port.written.size())
    }

    @Test
    fun aPortThatSaysItHasRoomButTakesNothingIsGivenUpToo() {
        var asked = 0
        port.room = { if (asked++ % 2 == 0) 1 else 0 }
        port.onWait = { port.time += 100 }
        assertThrows(IOException::class.java) { output.write(message) }
        assertEquals(2000L, port.time)
        assertEquals(0, port.written.size())
    }

    @Test
    fun nothingIsWrittenAfterItWasClosedWhileItWaited() {
        port.room = { if (port.waits.size < 3) 0 else Int.MAX_VALUE }
        port.onWait = { if (port.waits.size == 3) output.cancel() }
        assertThrows(IOException::class.java) { output.write(message) }
        assertEquals(3, port.waits.size)
        assertEquals(0, port.written.size())
        assertThrows(IOException::class.java) { output.write(message) }
        assertEquals("not even asked", 3, port.waits.size)
    }

    @Test
    fun ifWaitingIsRefusedItIsSaidOnceForTheRunAndWritingGoesOnAsBefore() {
        port.waitError = EACCES
        output.write(message)
        output.write(message)
        assertArrayEquals(message + message, port.written.toByteArray())
        assertEquals(2, port.blockingWrites)
        assertEquals("not asked again", 1, port.waits.size)

        val next = FakePort().also { it.waitError = EACCES }
        BoundedOutput(next, support).write(message)
        assertEquals(1, next.blockingWrites)
        assertEquals("nor on the next connection", 0, next.waits.size)
        assertEquals(log.toString(), 1, log.size)
        assertTrue(log[0], "poll failed: error 13" in log[0] && '\n' !in log[0])
    }

    @Test
    fun aDescriptorThatHasToStayBlockingIsWrittenToAsBefore() {
        port.stopBlockingError = EACCES
        output.write(message)
        output.write(message)
        assertEquals(2, port.blockingWrites)
        assertEquals(1, log.size)
    }

    @Test
    fun onlySomeErrorsMeanThatTheSystemRefuses() {
        fun refused(port: FakePort): Boolean {
            val support = WaitSupport {}
            val wrote = runCatching { BoundedOutput(port, support).write(message) }.isSuccess
            assertEquals("it either writes as before or fails", wrote, support.refused)
            assertEquals(if (wrote) 1 else 0, port.blockingWrites)
            return support.refused
        }
        val refusals = (1..133).filter { error -> refused(FakePort().also { it.waitError = error }) }
        assertEquals(refusals, (1..133).filter { error -> refused(FakePort().also { it.stopBlockingError = error }) })
        assertEquals(listOf(EPERM, EACCES, EINVAL, ENOSYS), refusals)
    }

    @Test
    fun anErrorOfOneConnectionLeavesTheNextOneBounded() {
        port.waitError = ENOMEM
        assertThrows(IOException::class.java) { output.write(message) }
        assertEquals(emptyList<String>(), log)
        val next = FakePort()
        BoundedOutput(next, support).write(message)
        assertEquals(1, next.writes)
        assertEquals(0, next.blockingWrites)
    }

    /** By then the descriptor does not block any more, so the old way would not work. */
    @Test
    fun aRefusalLaterEndsTheConnection() {
        output.write(message)
        port.waitError = EACCES
        assertThrows(IOException::class.java) { output.write(message) }
        assertEquals(0, port.blockingWrites)
        assertFalse(support.refused)
    }

    /** Linux's numbers. Android's constants are all 0 in these tests. */
    private companion object {
        const val EPERM = 1
        const val ENOMEM = 12
        const val EACCES = 13
        const val EINVAL = 22
        const val ENOSYS = 38
    }
}
