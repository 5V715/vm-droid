package dev.silas.vmdroid

import dev.silas.vmdroid.link.Protocol
import dev.silas.vmdroid.link.SendQueue
import dev.silas.vmdroid.link.guestClipboard
import dev.silas.vmdroid.stream.channelTakes
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class ClipboardLimitsTest {
    private val queue = SendQueue()
    private fun next() = queue.poll(0, TimeUnit.MILLISECONDS)

    @Test
    fun largeMessagesAreLimitedByTheirBytes() {
        val text = ByteArray(Protocol.CLIPBOARD_LIMIT)
        assertEquals(3, (1..10).count { queue.offer(text) })
        assertTrue("small ones still go", queue.offer(byteArrayOf(1)))
        assertArrayEquals(text, next())
        assertTrue("taking one makes room", queue.offer(text))
        assertFalse(queue.offer(text))
        queue.clear()
        assertNull(next())
        assertEquals(3, (1..10).count { queue.offer(text) })
    }

    @Test
    fun theQueueIsLimitedByItsLengthToo() {
        assertEquals(4096, (1..5000).count { queue.offer(byteArrayOf(1)) })
        // A refused large one leaves its room free.
        repeat(10) { assertFalse(queue.offer(ByteArray(Protocol.CLIPBOARD_LIMIT))) }
        queue.clear()
        assertEquals(3, (1..10).count { queue.offer(ByteArray(Protocol.CLIPBOARD_LIMIT)) })
    }

    @Test
    fun onlyUtf8OfAClipboardsSizeComesFromLinux() {
        assertEquals("Grüße", guestClipboard("Grüße".toByteArray()))
        assertEquals(Protocol.CLIPBOARD_LIMIT, guestClipboard(ByteArray(Protocol.CLIPBOARD_LIMIT) { 97 })?.length)
        assertNull(guestClipboard(ByteArray(Protocol.CLIPBOARD_LIMIT + 1) { 97 }))
        assertNull(guestClipboard(byteArrayOf(0xc3.toByte(), 0x28)))
    }

    @Test
    fun theChannelTakesUpToEightMebibytes() {
        val limit = 8L * 1024 * 1024
        assertTrue(channelTakes(limit - 10, 10))
        assertFalse(channelTakes(limit - 10, 11))
    }
}
