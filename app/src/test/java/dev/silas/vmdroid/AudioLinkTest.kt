package dev.silas.vmdroid

import dev.silas.vmdroid.link.AudioLink
import dev.silas.vmdroid.link.LinkStream
import dev.silas.vmdroid.link.Protocol
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class AudioLinkTest {
    private class Stream(bytes: ByteArray) : LinkStream {
        override val input = DataInputStream(ByteArrayInputStream(bytes))
        override val output = ByteArrayOutputStream()
        override fun cancel() = Unit
        override fun shutdown() = Unit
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
    fun soundGoesOnBetweenTheMicrophonesMessages() {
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

    /** A guest that stays connected. What the link writes waits while [stalled] is held. */
    private class Guest : LinkStream {
        val speak = PipedOutputStream()
        private val pipe = PipedInputStream(speak, 1024 * 1024)
        override val input = DataInputStream(pipe)
        val received = LinkedBlockingQueue<Protocol.Message>()
        val writing = CountDownLatch(1)

        @Volatile
        var stalled: CountDownLatch? = null

        override val output = object : java.io.OutputStream() {
            override fun write(b: Int) = error("one write for each message")
            override fun write(b: ByteArray) {
                writing.countDown()
                stalled?.awaitLikeASocket()
                if (broken) {
                    end += "write failed"
                    throw IOException("broken pipe")
                }
                received += Protocol.read(DataInputStream(ByteArrayInputStream(b)))
            }
        }

        /** An interrupt does not end a write to a socket. */
        private fun CountDownLatch.awaitLikeASocket() {
            var interrupted = false
            while (count > 0) try {
                await()
            } catch (_: InterruptedException) {
                interrupted = true
            }
            if (interrupted) Thread.currentThread().interrupt()
        }

        fun say(type: Int, payload: ByteArray = ByteArray(0)) {
            speak.write(Protocol.encode(type, payload))
            speak.flush()
        }

        /** In order: "shutdown", "write failed", "close". */
        val end = LinkedBlockingQueue<String>()

        @Volatile
        var refusesShutdown = false

        override fun cancel() = speak.close()

        /** As the system does it: a write that waits fails. */
        override fun shutdown() {
            if (refusesShutdown) throw IOException("not allowed")
            end += "shutdown"
            broken = true
            stalled?.countDown()
        }

        @Volatile
        private var broken = false

        override fun close() {
            end += "close"
        }
    }

    private val listening = LinkedBlockingQueue<Boolean>()

    private fun connected(guest: Guest, test: (AudioLink) -> Unit) {
        var used = false
        val link = AudioLink({ true }, {
            if (used) throw IOException("once is enough")
            used = true
            guest
        }, pcm::add, log::add, listening::add)
        assertFalse("not connected", link.sendMic(ByteArray(1920)))
        link.start()
        guest.say(Protocol.MIC_ON)
        assertEquals(true, listening.poll(5, TimeUnit.SECONDS))
        try {
            test(link)
        } finally {
            guest.stalled?.countDown()
            link.close()
        }
    }

    private fun piece(number: Int) = ByteArray(1920) { number.toByte() }

    @Test
    fun theMicrophoneGoesToTheGuest() = connected(Guest().also { guest = it }) { link ->
        assertTrue(link.sendMic(piece(1)))
        assertTrue(link.sendMic(piece(2)))
        for (number in 1..2) {
            val message = guest.received.poll(5, TimeUnit.SECONDS)!!
            assertEquals(Protocol.MIC, message.type)
            assertArrayEquals(piece(number), message.payload)
        }
        assertFalse("empty", link.sendMic(ByteArray(0)))
        assertFalse("more than 20 ms", link.sendMic(ByteArray(1922)))
    }

    @Test
    fun whetherLinuxListensIsReportedAndEndsWithTheConnection() = connected(Guest().also { guest = it }) {
        guest.say(Protocol.MIC_OFF)
        assertEquals(false, listening.poll(5, TimeUnit.SECONDS))
        guest.say(Protocol.MIC_ON)
        assertEquals(true, listening.poll(5, TimeUnit.SECONDS))
        guest.speak.close()
        assertEquals(false, listening.poll(5, TimeUnit.SECONDS))
        assertFalse(it.sendMic(piece(1)))
    }

    @Test
    fun aGuestThatDoesNotReadGetsTheLast200Ms() {
        val stalled = CountDownLatch(1)
        connected(Guest().also { guest = it; it.stalled = stalled }) { link ->
            link.sendMic(piece(0))
            assertTrue(guest.writing.await(5, TimeUnit.SECONDS))
            // None of these waits, although nothing is being written.
            for (number in 1..50) assertTrue(link.sendMic(piece(number)))
            stalled.countDown()
            val numbers = List(11) { guest.received.poll(5, TimeUnit.SECONDS)!!.payload[0].toInt() }
            assertEquals(listOf(0) + (41..50), numbers)
            assertEquals(null, guest.received.poll(300, TimeUnit.MILLISECONDS))
        }
    }

    @Test
    fun whatWaitsCanBeCleared() {
        val stalled = CountDownLatch(1)
        connected(Guest().also { guest = it; it.stalled = stalled }) { link ->
            link.sendMic(piece(0))
            assertTrue(guest.writing.await(5, TimeUnit.SECONDS))
            for (number in 1..5) link.sendMic(piece(number))
            link.clearMic()
            link.sendMic(piece(6))
            stalled.countDown()
            // The first was being written already.
            assertEquals(listOf(0, 6), List(2) { guest.received.poll(5, TimeUnit.SECONDS)!!.payload[0].toInt() })
            assertEquals(null, guest.received.poll(300, TimeUnit.MILLISECONDS))
        }
    }

    @Test
    fun aGuestThatHangsAndBreaksTheProtocolLeavesNoWriterBehind() =
        connected(Guest().also { guest = it; it.stalled = CountDownLatch(1) }) { link ->
            link.sendMic(piece(1))
            assertTrue(guest.writing.await(5, TimeUnit.SECONDS))
            guest.say(Protocol.HELLO)
            assertEquals(
                listOf("shutdown", "write failed", "close"), List(3) { guest.end.poll(5, TimeUnit.SECONDS) },
            )
        }

    @Test
    fun aShutdownThatTheSystemRefusesIsLoggedOnceForAllConnectionsAndTheStreamsStillClose() {
        val guests = List(2) { Guest().also { it.refusesShutdown = true } }
        val left = LinkedBlockingQueue(guests)
        val link = AudioLink({ true }, { left.poll() ?: throw IOException("no more") }, pcm::add, log::add, listening::add)
        link.start()
        try {
            for (guest in guests) {
                guest.say(Protocol.MIC_ON)
                assertEquals("connected", true, listening.poll(5, TimeUnit.SECONDS))
                guest.say(Protocol.HELLO)
                assertEquals(false, listening.poll(5, TimeUnit.SECONDS))
                assertEquals("close", guest.end.poll(5, TimeUnit.SECONDS))
            }
        } finally {
            link.close()
        }
        assertEquals(log.toString(), 1, log.count { "shut down" in it })
    }

    @Test
    fun aMicrophoneMessageWithContentEndsTheConnection() {
        for (type in listOf(Protocol.MIC_ON, Protocol.MIC_OFF)) {
            log.clear()
            listening.clear()
            connected(Guest().also { guest = it }) {
                guest.say(type, byteArrayOf(1))
                assertEquals(false, listening.poll(5, TimeUnit.SECONDS))
                assertEquals("$type", "close", generateSequence { guest.end.poll(5, TimeUnit.SECONDS) }.first { it == "close" })
            }
        }
    }

    private lateinit var guest: Guest
}
