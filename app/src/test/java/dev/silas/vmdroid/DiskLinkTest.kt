package dev.silas.vmdroid

import dev.silas.vmdroid.link.DiskLink
import dev.silas.vmdroid.link.DiskResult
import dev.silas.vmdroid.link.LinkStream
import dev.silas.vmdroid.link.Protocol
import dev.silas.vmdroid.vm.DiskOpen
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

private const val RECOVERY = "ABCD-EFGH-JKLM-NPQR-STUV-WXYZ-2345-6789"

/**
 * The app's end of the connection. Like the real one (CancellableInput), after [cancel] it still
 * reads what has arrived and fails only once it would have to wait. shutdownInput does not: it
 * drops what has arrived.
 */
private class SocketStream(private val socket: Socket) : LinkStream {
    @Volatile
    private var cancelled = false

    init {
        socket.soTimeout = 100
    }

    override val input = DataInputStream(object : InputStream() {
        private val one = ByteArray(1)

        override fun read(): Int = if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            while (true) {
                try {
                    return socket.getInputStream().read(buffer, offset, length)
                } catch (e: SocketTimeoutException) {
                    if (cancelled) throw IOException("closed")
                }
            }
        }
    })
    override val output = socket.getOutputStream()
    override fun shutdown() = error("only for the audio link")
    override fun cancel() {
        cancelled = true
    }
    override fun close() = socket.close()
}

class DiskLinkTest {
    private lateinit var server: ServerSocket
    private val key = ByteArray(64) { (it + 1).toByte() }
    private val newKey = ByteArray(64) { (it + 100).toByte() }
    private val progress = mutableListOf<Int>()
    private val log = mutableListOf<String>()

    @Volatile
    private var alive = true

    @Before
    fun setUp() {
        server = ServerSocket(0, 4, InetAddress.getLoopbackAddress())
    }

    @After
    fun tearDown() = server.close()

    private fun Socket.say(type: Int, payload: ByteArray = ByteArray(0)) = getOutputStream().write(Protocol.encode(type, payload))

    private fun Socket.say(type: Int, text: String) = say(type, text.encodeToByteArray())

    private fun Socket.hear() = Protocol.read(DataInputStream(getInputStream()))

    /** Plays the guest for one connection each, in order. The result is what the last one returned. */
    private fun <T> guests(vararg talks: (Socket) -> T): CompletableFuture<T> {
        val result = CompletableFuture<T>()
        thread(isDaemon = true) {
            try {
                val results = talks.map { talk -> server.accept().use(talk) }
                result.complete(results.last())
            } catch (e: Throwable) {
                result.completeExceptionally(e)
            }
        }
        return result
    }

    private fun <T> guest(talk: (Socket) -> T): CompletableFuture<T> = guests(talk)

    private fun link(connect: () -> LinkStream = { SocketStream(Socket(server.inetAddress, server.localPort)) }) =
        DiskLink(log::add, connect)

    private fun open(how: DiskOpen, installed: Boolean = true, link: DiskLink = link()): DiskResult =
        CompletableFuture.supplyAsync { link.open(how, installed, { alive }, progress::add) }.get(5, TimeUnit.SECONDS)

    private fun failure(result: DiskResult) = (result as DiskResult.Failed).message

    /** What the guest still gets after the app closed the stream. */
    private fun Socket.rest() = runCatching { getInputStream().readAllBytes().size }.getOrDefault(0)

    @Test
    fun installSendsFormatAndReportsProgress() {
        val guest = guest { phone ->
            phone.say(24, "blank")
            phone.hear().also {
                phone.say(27, byteArrayOf(10))
                phone.say(27, byteArrayOf(100))
                phone.say(28)
            }
        }
        assertEquals(DiskResult.Opened, open(DiskOpen.Install(key, RECOVERY), installed = false))
        val message = guest.get(5, TimeUnit.SECONDS)
        assertEquals(25, message.type)
        val payload = ByteBuffer.wrap(message.payload)
        assertEquals(64, payload.short.toInt())
        assertArrayEquals(key, ByteArray(64).also(payload::get))
        assertEquals(RECOVERY.length, payload.short.toInt())
        assertEquals(RECOVERY, ByteArray(payload.remaining()).also(payload::get).decodeToString())
        assertEquals(listOf(10, 100), progress)
    }

    @Test
    fun unlockSendsOnlyTheKey() {
        val guest = guest { phone ->
            phone.say(24, "locked")
            phone.hear().also { phone.say(28) }
        }
        assertEquals(DiskResult.Opened, open(DiskOpen.Unlock(key)))
        val message = guest.get(5, TimeUnit.SECONDS)
        assertEquals(26, message.type)
        assertArrayEquals(key, message.payload)
    }

    @Test
    fun blankButInstalledIsRefused() {
        for (how in listOf(DiskOpen.Install(key, RECOVERY), DiskOpen.Unlock(key), DiskOpen.Recover(RECOVERY, newKey))) {
            val guest = guest { phone ->
                phone.say(24, "blank")
                phone.rest()
            }
            assertEquals("The Linux disk is damaged or was replaced. Nothing was changed.", failure(open(how)))
            assertEquals(0, guest.get(5, TimeUnit.SECONDS))
        }
    }

    @Test
    fun otherPairingsSendNothing() {
        val pairings = listOf(
            "locked" to DiskOpen.Install(key, RECOVERY), "blank" to DiskOpen.Unlock(key),
            "blank" to DiskOpen.Recover(RECOVERY, null), "" to DiskOpen.Unlock(key), "open" to DiskOpen.Unlock(key),
        )
        for ((state, how) in pairings) {
            val guest = guest { phone ->
                phone.say(24, state)
                phone.rest()
            }
            assertTrue(open(how, installed = false) is DiskResult.Failed)
            assertEquals(0, guest.get(5, TimeUnit.SECONDS))
        }
    }

    private fun refusal(how: DiskOpen, text: String, installed: Boolean = true): String {
        guest { phone ->
            phone.say(24, "locked")
            phone.hear()
            phone.say(28, text)
            phone.say(24, "locked")
        }
        return failure(open(how, installed))
    }

    @Test
    fun unlockWithWrongKeyFails() {
        assertEquals(
            "The stored key does not open the Linux disk. Use the recovery key.", refusal(DiskOpen.Unlock(key), "wrong key"),
        )
        assertTrue(log.toString(), log.any { "wrong key" in it })
    }

    @Test
    fun otherRefusalsKeepTheGuestsText() {
        assertEquals("the Linux file system is damaged", refusal(DiskOpen.Unlock(key), "the Linux file system is damaged"))
        assertEquals("The recovery key does not open the Linux disk.", refusal(DiskOpen.Recover(RECOVERY, null), "wrong key"))
        assertEquals("bad? text", refusal(DiskOpen.Unlock(key), "bad\u001b text"))
    }

    @Test
    fun aDiskInUseIsNeverCalledUnfinished() {
        val text = "the install did not finish"
        for (how in listOf(DiskOpen.Unlock(key), DiskOpen.Recover(RECOVERY, null))) {
            assertEquals("The Linux disk is damaged. Nothing was changed.", refusal(how, text, installed = true))
            assertEquals(DiskLink.UNFINISHED, refusal(how, text, installed = false))
        }
        guest { phone ->
            phone.say(24, "locked")
            phone.rest()
        }
        assertEquals("Linux is installed already. Nothing was changed.", failure(open(DiskOpen.Install(key, RECOVERY))))
    }

    @Test
    fun aRefusalCountsAlsoWhenTheVmEndsRightAfterIt() {
        guest { phone ->
            phone.say(24, "locked")
            phone.hear()
            phone.say(28, "wrong key")
            alive = false
        }
        assertEquals(DiskLink.WRONG_KEY, failure(open(DiskOpen.Unlock(key))))
    }

    @Test
    fun saysHowFarItCameWhenTheVmEnds() {
        for ((sent, working) in listOf(false to false, true to false, true to true)) {
            alive = true
            guest { phone ->
                // Without the rest of its message, there is no state to answer.
                if (sent) phone.say(24, "blank") else phone.getOutputStream().write(24)
                if (sent) phone.hear()
                if (working) phone.say(27, byteArrayOf(0))
                alive = false
                phone.rest()
            }
            assertEquals(DiskResult.Ended(sent, working), open(DiskOpen.Install(key, RECOVERY), installed = false))
        }
    }

    @Test
    fun errorBeforeTheStateFails() {
        guest { phone ->
            phone.say(28, "the disk's header is damaged")
            phone.rest()
        }
        assertEquals("the disk's header is damaged", failure(open(DiskOpen.Unlock(key))))
    }

    @Test
    fun successBeforeTheStateIsNotBelieved() {
        guest { phone ->
            phone.say(28)
            phone.rest()
        }
        assertTrue(open(DiskOpen.Unlock(key)) is DiskResult.Failed)
    }

    @Test
    fun recoverSendsNewKeyWhenThereIsOne() {
        for (new in listOf(newKey, null)) {
            val guest = guest { phone ->
                phone.say(24, "locked")
                phone.hear().also { phone.say(28) }
            }
            assertEquals(DiskResult.Opened, open(DiskOpen.Recover(RECOVERY, new)))
            val message = guest.get(5, TimeUnit.SECONDS)
            assertEquals(29, message.type)
            val payload = ByteBuffer.wrap(message.payload)
            assertEquals(RECOVERY, ByteArray(payload.short.toInt()).also(payload::get).decodeToString())
            assertEquals(new?.size ?: 0, payload.short.toInt())
            assertArrayEquals(new ?: ByteArray(0), ByteArray(payload.remaining()).also(payload::get))
        }
    }

    @Test
    fun guestEndingMidwayFails() {
        guest { phone ->
            phone.say(24, "blank")
            phone.hear()
            phone.say(27, byteArrayOf(20))
            alive = false
            phone.rest()
        }
        val start = System.nanoTime()
        assertEquals(DiskResult.Ended(keySent = true, working = true), open(DiskOpen.Install(key, RECOVERY), installed = false))
        assertTrue(System.nanoTime() - start < 2_000_000_000)
    }

    @Test
    fun guestThatNeverStopsTalkingIsLeft() {
        guest { phone ->
            phone.say(24, "locked")
            phone.hear()
            alive = false
            // One byte at a time, so that no read ever blocks for long.
            val message = Protocol.encode(27, ByteArray(200))
            for (byte in message) {
                phone.getOutputStream().write(byte.toInt())
                Thread.sleep(50)
            }
        }
        val stream = { object : LinkStream by SocketStream(Socket(server.inetAddress, server.localPort)) {
            override fun cancel() = Unit
        } }
        val start = System.nanoTime()
        assertTrue(open(DiskOpen.Unlock(key), link = link(stream)) is DiskResult.Ended)
        assertTrue(System.nanoTime() - start < 2_000_000_000)
    }

    @Test
    fun waitsUntilTheGuestListens() {
        guests({ }, { phone ->
            phone.say(24, "locked")
            phone.hear()
            phone.say(28)
        })
        var refused = 2
        val link = link {
            if (refused-- > 0) throw IOException("refused")
            SocketStream(Socket(server.inetAddress, server.localPort))
        }
        assertEquals(DiskResult.Opened, open(DiskOpen.Unlock(key), link = link))
    }

    @Test
    fun givesUpWaitingWhenTheVmEnds() {
        var refused = 0
        val link = link {
            if (++refused == 3) alive = false
            throw IOException("refused")
        }
        assertEquals(DiskResult.Ended(keySent = false, working = false), open(DiskOpen.Unlock(key), link = link))
        assertEquals(3, refused)
    }

    @Test
    fun oversizedOrUnknownMessageFails() {
        val bad = listOf(
            ByteBuffer.allocate(5).put(24).putInt(9 * 1024 * 1024).array(),
            ByteBuffer.allocate(5).put(24).putInt(-1).array(),
            Protocol.encode(99),
        )
        for (bytes in bad) {
            for (afterState in listOf(false, true)) {
                guest { phone ->
                    if (afterState) {
                        phone.say(24, "locked")
                        phone.hear()
                    }
                    phone.getOutputStream().write(bytes)
                    phone.rest()
                }
                assertTrue(open(DiskOpen.Unlock(key)) is DiskResult.Failed)
            }
        }
    }

    @Test
    fun aLongMessageIsNotRead() {
        guest { phone ->
            phone.say(24, "locked")
            phone.hear()
            phone.say(28, "x".repeat(2_000))
            phone.rest()
        }
        assertFalse("xxx" in failure(open(DiskOpen.Unlock(key))))
    }

    @Test
    fun badProgressFails() {
        for (payload in listOf(byteArrayOf(), byteArrayOf(101), byteArrayOf(-1), byteArrayOf(1, 2))) {
            guest { phone ->
                phone.say(24, "locked")
                phone.hear()
                phone.say(27, payload)
                phone.rest()
            }
            assertTrue(open(DiskOpen.Unlock(key)) is DiskResult.Failed)
        }
        assertEquals(emptyList<Int>(), progress)
    }

    @Test
    fun nothingSecretIsLogged() {
        refusal(DiskOpen.Recover(RECOVERY, newKey), "wrong key")
        assertFalse(log.toString(), log.any { RECOVERY in it })
        for (how in listOf(DiskOpen.Install(key, RECOVERY), DiskOpen.Recover(RECOVERY, newKey))) assertFalse(RECOVERY in "$how")
    }
}
