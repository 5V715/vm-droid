package dev.silas.vmdroid

import dev.silas.vmdroid.link.AudioLink
import dev.silas.vmdroid.link.LinkStream
import dev.silas.vmdroid.link.Protocol
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AudioLinkTest {
    private class Stream(bytes: ByteArray) : LinkStream {
        override val input = DataInputStream(ByteArrayInputStream(bytes))
        override val output = ByteArrayOutputStream()
        override fun cancel() = Unit
        override fun close() = Unit
    }

    private val pcm = CopyOnWriteArrayList<ByteArray>()
    private val log = CopyOnWriteArrayList<String>()

    /** What the link makes of one connection on which the guest sends [bytes]. */
    private fun receive(bytes: ByteArray) {
        val ended = CountDownLatch(1)
        var connected = false
        val link = AudioLink({ true }, { port ->
            assertEquals(Protocol.AUDIO_PORT, port)
            if (connected) throw IOException("once is enough")
            connected = true
            Stream(bytes)
        }, pcm::add, {
            log += it
            // Every connection here ends with a problem, at the latest because nothing more comes.
            if (it.startsWith("no sound: ")) ended.countDown()
        })
        link.start()
        assertTrue(ended.await(5, TimeUnit.SECONDS))
        link.close()
    }

    @Test
    fun soundGoesOnAndTheMicrophonesMessagesAreIgnored() {
        val sound = ByteArray(3840) { it.toByte() }
        receive(
            Protocol.encode(Protocol.MIC_ON) + Protocol.encode(Protocol.AUDIO, sound) +
                Protocol.encode(Protocol.MIC_OFF) + Protocol.encode(Protocol.AUDIO),
        )
        assertEquals(2, pcm.size)
        assertArrayEquals(sound, pcm[0])
        assertEquals("an empty payload is passed on as silence", 0, pcm[1].size)
        assertEquals(1, log.count { it == "sound is connected" })
    }

    @Test
    fun anythingElseEndsTheConnection() {
        receive(Protocol.encode(Protocol.HELLO) + Protocol.encode(Protocol.AUDIO, ByteArray(4)))
        assertEquals(0, pcm.size)
        assertTrue(log.any { it.startsWith("no sound: ") })
    }
}
