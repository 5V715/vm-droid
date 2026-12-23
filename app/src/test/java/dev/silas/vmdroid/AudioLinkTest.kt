package dev.silas.vmdroid

import dev.silas.vmdroid.link.AudioLink
import dev.silas.vmdroid.link.AudioStream
import dev.silas.vmdroid.link.LinkLines
import dev.silas.vmdroid.link.LinkStream
import dev.silas.vmdroid.link.Protocol
import dev.silas.vmdroid.link.WaitSupport
import dev.silas.vmdroid.link.WritePort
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
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.LockSupport

class AudioLinkTest {
    private class Stream(bytes: ByteArray) : LinkStream {
        override val input = DataInputStream(ByteArrayInputStream(bytes))
        override val output = ByteArrayOutputStream()
        override fun cancel() = Unit
        override fun close() = Unit
    }

    private val pcm = CopyOnWriteArrayList<ByteArray>()
    private val log = CopyOnWriteArrayList<String>()
    private val lines = LinkLines("sound", log::add)

    /** What the link makes of one connection on which the guest sends [bytes]. */
    private fun receive(bytes: ByteArray) {
        val ended = CountDownLatch(1)
        var connected = false
        val link = AudioLink({ true }, { port ->
            assertEquals(Protocol.AUDIO_PORT, port)
            if (connected) throw IOException("once is enough")
            connected = true
            Stream(bytes)
        }, pcm::add, LinkLines("sound", {
            log += it
            // Every connection here ends with a problem, at the latest because nothing more comes.
            if (it.startsWith("no sound: ")) ended.countDown()
        }))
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

        val closed = CountDownLatch(1)

        override fun cancel() = speak.close()
        override fun close() = closed.countDown()
    }

    private val listening = LinkedBlockingQueue<Boolean>()

    private fun connected(guest: Guest, test: (AudioLink) -> Unit) {
        var used = false
        val link = AudioLink({ true }, {
            if (used) throw IOException("once is enough")
            used = true
            guest
        }, pcm::add, lines, listening::add)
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

    /** Never reads, and its connection takes nothing. Waiting really takes time, but [now] runs faster. */
    private class HangingPort(private val speed: Int) : WritePort {
        val writer = CompletableFuture<Thread>()
        private val start = System.nanoTime()

        override fun waitWritable(timeoutMs: Int): Boolean {
            writer.complete(Thread.currentThread())
            // Like the system's, which an interrupt does not end.
            val end = System.nanoTime() + timeoutMs * 1_000_000L / speed
            while (System.nanoTime() < end) LockSupport.parkNanos(1_000_000)
            return false
        }

        override fun stopBlocking() = Unit
        override fun writeSome(bytes: ByteArray, offset: Int, length: Int) = error("there is no room")
        override fun writeBlocking(bytes: ByteArray, offset: Int, length: Int) = error("this would never end")
        override fun now() = (System.nanoTime() - start) / 1_000_000 * speed
    }

    /** The guest's side as [Guest], the app's writes as on the phone. */
    private inner class HangingGuest(val port: HangingPort, private val guest: Guest = Guest()) :
        LinkStream by AudioStream(Uncancelled(guest), port, WaitSupport(log::add)) {
        val speak get() = guest.speak
        val closed get() = guest.closed
        fun say(type: Int, payload: ByteArray = ByteArray(0)) = guest.say(type, payload)
    }

    /** Like the phone's connection as long as something comes: that it was cancelled is not noticed. */
    private class Uncancelled(guest: Guest) : LinkStream by guest {
        override fun cancel() = Unit
    }

    private fun hanging(guest: HangingGuest, test: (AudioLink) -> Unit) {
        val left = LinkedBlockingQueue(listOf(guest))
        val link = AudioLink({ true }, { left.poll() ?: throw IOException("no more") }, pcm::add, lines, listening::add)
        link.start()
        guest.say(Protocol.MIC_ON)
        assertEquals(true, listening.poll(5, TimeUnit.SECONDS))
        try {
            test(link)
        } finally {
            guest.speak.close()
            link.close()
        }
    }

    @Test
    fun aGuestThatHangsAndBreaksTheProtocolLeavesNoWriterBehind() {
        val guest = HangingGuest(HangingPort(speed = 1))
        hanging(guest) { link ->
            link.sendMic(piece(1))
            val writer = guest.port.writer.get(5, TimeUnit.SECONDS)
            guest.say(Protocol.HELLO)
            assertTrue(guest.closed.await(1, TimeUnit.SECONDS))
            writer.join(1000)
            assertFalse(writer.isAlive)
        }
    }

    @Test
    fun closingTheLinkEndsAWriterThatWaits() {
        val guest = HangingGuest(HangingPort(speed = 1))
        hanging(guest) { link ->
            link.sendMic(piece(1))
            val writer = guest.port.writer.get(5, TimeUnit.SECONDS)
            guest.speak.close()
            link.close()
            writer.join(1000)
            assertFalse(writer.isAlive)
        }
    }

    /** It still sends sound, so that the reading side alone would never notice. */
    @Test
    fun aGuestThatDoesNotTakeTheMicrophoneForTwoSecondsLosesTheConnection() {
        val guest = HangingGuest(HangingPort(speed = 20))
        hanging(guest) { link ->
            link.sendMic(piece(1))
            val deadline = System.nanoTime() + 5_000_000_000
            while (!guest.closed.await(20, TimeUnit.MILLISECONDS) && System.nanoTime() < deadline) guest.say(Protocol.AUDIO)
            assertEquals("closed", 0, guest.closed.count)
            assertFalse(guest.port.writer.get().isAlive)
            // Logged after closing, and not any more once the link itself is closed.
            val line = "no sound: Linux did not take the microphone's sound for 2 s"
            while (line !in log && System.nanoTime() < deadline) Thread.sleep(10)
            assertTrue(log.toString(), line in log)
        }
    }

    @Test
    fun aGuestThatTricklesOneLargeMessageLosesTheConnectionToo() {
        val guest = HangingGuest(HangingPort(speed = 20))
        hanging(guest) { link ->
            link.sendMic(piece(1))
            guest.speak.write(Protocol.encode(Protocol.AUDIO, ByteArray(1024 * 1024)), 0, 5)
            val deadline = System.nanoTime() + 5_000_000_000
            while (!guest.closed.await(20, TimeUnit.MILLISECONDS) && System.nanoTime() < deadline) {
                guest.speak.write(0)
                guest.speak.flush()
            }
            assertEquals("closed", 0, guest.closed.count)
        }
        assertEquals("the message never came", 0, pcm.size)
    }

    @Test
    fun eachBootSaysThatSoundIsConnected() {
        repeat(2) {
            pcm.clear()
            listening.clear()
            connected(Guest().also { guest = it }) {
                guest.say(Protocol.AUDIO)
                val deadline = System.nanoTime() + 5_000_000_000
                while (pcm.isEmpty() && System.nanoTime() < deadline) Thread.sleep(10)
            }
        }
        assertEquals(log.toString(), 2, log.count { it == "sound is connected" })
    }

    @Test
    fun aMicrophoneMessageWithContentEndsTheConnection() {
        for (type in listOf(Protocol.MIC_ON, Protocol.MIC_OFF)) {
            log.clear()
            listening.clear()
            connected(Guest().also { guest = it }) {
                guest.say(type, byteArrayOf(1))
                assertEquals(false, listening.poll(5, TimeUnit.SECONDS))
                assertTrue("$type", guest.closed.await(5, TimeUnit.SECONDS))
            }
        }
    }

    private lateinit var guest: Guest
}
