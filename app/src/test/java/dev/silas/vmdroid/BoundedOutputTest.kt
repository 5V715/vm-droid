package dev.silas.vmdroid

import dev.silas.vmdroid.link.BoundedOutput
import dev.silas.vmdroid.link.WaitRefusedException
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
    var refusesToWait = false
    var refusesToStopBlocking = false

    override fun waitWritable(timeoutMs: Int): Boolean {
        check(waits.size < 10_000) { "it spins" }
        waits += timeoutMs
        if (refusesToWait) throw WaitRefusedException("poll failed: EACCES (Permission denied)")
        onWait()
        if (room() > 0) return true
        time += timeoutMs
        return false
    }

    override fun stopBlocking() {
        if (refusesToStopBlocking) throw WaitRefusedException("fcntl failed: EACCES (Permission denied)")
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
        port.refusesToWait = true
        output.write(message)
        output.write(message)
        assertArrayEquals(message + message, port.written.toByteArray())
        assertEquals(2, port.blockingWrites)
        assertEquals("not asked again", 1, port.waits.size)

        val next = FakePort().also { it.refusesToWait = true }
        BoundedOutput(next, support).write(message)
        assertEquals(1, next.blockingWrites)
        assertEquals("nor on the next connection", 0, next.waits.size)
        assertEquals(log.toString(), 1, log.size)
        assertTrue(log[0], "EACCES" in log[0] && '\n' !in log[0])
    }

    @Test
    fun aDescriptorThatHasToStayBlockingIsWrittenToAsBefore() {
        port.refusesToStopBlocking = true
        output.write(message)
        output.write(message)
        assertEquals(2, port.blockingWrites)
        assertEquals(1, log.size)
    }

    /** By then the descriptor does not block any more, so the old way would not work. */
    @Test
    fun aRefusalLaterEndsTheConnection() {
        output.write(message)
        port.refusesToWait = true
        assertThrows(IOException::class.java) { output.write(message) }
        assertEquals(0, port.blockingWrites)
        assertFalse(support.refused)
    }
}
