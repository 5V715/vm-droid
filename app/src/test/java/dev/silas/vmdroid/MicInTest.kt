package dev.silas.vmdroid

import dev.silas.vmdroid.link.Protocol
import dev.silas.vmdroid.stream.MicIn
import dev.silas.vmdroid.stream.MicWanted
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer

class MicInTest {
    private val sent = mutableListOf<ByteArray>()
    private val toBrowser = mutableListOf<List<Byte>>()
    private val mic = MicIn { sent += it }

    private fun wanted(value: Int) = listOf<Byte>(39, 0, 0, 0, 1, value.toByte())

    /** How many pieces go on of 20 ms from the browser. */
    private fun hear(value: Byte = 1, ms: Int = 20): Int {
        val before = sent.size
        repeat(ms / 10) { mic.onData(ByteBuffer.wrap(ByteArray(960) { value }), 16, 48_000, 1, 480, 0) }
        return sent.size - before
    }

    @Test
    fun theMessageIsOneByte() {
        assertEquals(wanted(1), MicWanted.message(true).toList())
        assertEquals(wanted(0), MicWanted.message(false).toList())
        assertEquals(39, Protocol.MIC_WANTED)
        assertEquals(40, Protocol.MIC_STATE)
    }

    @Test
    fun soundGoesOnOnlyWhileLinuxListensAndTheBrowserSends() {
        assertEquals(0, hear())
        mic.linuxListens(true)
        assertEquals("nobody is connected", 0, hear())
        mic.browserSends(true)
        assertEquals("nobody is connected, so nobody can send", 0, hear())
        mic.connect {}
        assertEquals(0, hear())
        mic.browserSends(true)
        assertEquals(1, hear())
        mic.browserSends(false)
        assertEquals(0, hear())
        mic.browserSends(true)
        mic.linuxListens(false)
        assertEquals(0, hear())
        mic.linuxListens(true)
        assertEquals("the browser still sends", 1, hear())
    }

    @Test
    fun theEndOfAConnectionSwitchesTheBrowsersMicrophoneOff() {
        mic.linuxListens(true)
        mic.connect {}
        mic.browserSends(true)
        assertEquals(1, hear())
        mic.disconnect()
        assertEquals(0, hear())
        mic.connect {}
        assertEquals("the next browser has not switched it on", 0, hear())
    }

    @Test
    fun nothingOfAnEarlierTimeIsLeftOver() {
        mic.linuxListens(true)
        mic.connect {}
        mic.browserSends(true)
        assertEquals(0, hear(value = 5, ms = 10))
        mic.browserSends(false)
        mic.browserSends(true)
        assertEquals(1, hear(value = 1))
        assertEquals(ByteArray(1920) { 1 }.toList(), sent.single().toList())
    }

    @Test
    fun theBrowserLearnsWhetherLinuxListensAtOnceAndOnEachChange() {
        mic.linuxListens(true)
        mic.connect { toBrowser += it.toList() }
        assertEquals(listOf(wanted(1)), toBrowser)
        mic.linuxListens(true)
        mic.linuxListens(false)
        mic.linuxListens(false)
        mic.linuxListens(true)
        assertEquals(listOf(wanted(1), wanted(0), wanted(1)), toBrowser)
        mic.disconnect()
        mic.linuxListens(false)
        assertEquals(3, toBrowser.size)
        mic.connect { toBrowser += it.toList() }
        assertEquals(wanted(0), toBrowser.last())
    }
}
