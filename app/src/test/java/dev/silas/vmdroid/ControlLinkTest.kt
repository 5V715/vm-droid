package dev.silas.vmdroid

import dev.silas.vmdroid.link.ControlLink
import dev.silas.vmdroid.link.GuestInfo
import dev.silas.vmdroid.link.GuestLines
import dev.silas.vmdroid.link.LinkStream
import dev.silas.vmdroid.link.Protocol
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** The guest is not trusted: what it says must not end the app, fill its memory or forge lines in its log. */
class ControlLinkTest {
    private class Guest : LinkStream {
        val speak = PipedOutputStream()
        override val input = DataInputStream(PipedInputStream(speak, 4 * 1024 * 1024))
        override val output = ByteArrayOutputStream()
        val closed = LinkedBlockingQueue<Unit>()
        override fun cancel() = speak.close()
        override fun shutdown() = Unit
        override fun close() = closed.put(Unit)

        fun say(type: Int, payload: ByteArray) {
            speak.write(Protocol.encode(type, payload))
            speak.flush()
        }

        fun say(type: Int, text: String) = say(type, text.encodeToByteArray())
    }

    private val guests = LinkedBlockingQueue<Guest>()
    private val greeted = LinkedBlockingQueue<List<GuestInfo?>>()
    private val clipboard = LinkedBlockingQueue<String>()
    private val log = CopyOnWriteArrayList<String>()

    @Volatile
    private var time = 0L

    /** One for the whole run of the VM. */
    private val lines = GuestLines(log::add) { time }
    private var link = boot()

    /** Whether the owner of the link logs each connection, as the app does. */
    @Volatile
    private var saysMore = false

    private fun boot() = ControlLink(
        connect = { guests.poll() ?: throw IOException("nobody there") },
        onGuest = {
            if (it != null && saysMore) lines.up(listOf("Linux is up", "The Linux image is older"))
            greeted.put(listOf(it))
        },
        log = log::add, lines = lines, onClipboard = clipboard::put,
    )

    @After
    fun close() = link.close()

    private fun hello(renderer: String = "llvmpipe") =
        """{"renderer": "$renderer", "accelerated": true, "version": 28, "image": 28}"""

    private fun guest() = Guest().also(guests::put)
    private fun greeting(): GuestInfo? = greeted.poll(5, TimeUnit.SECONDS)!!.single()

    /** A connected guest, and nothing of the greeting left to look at. */
    private fun connected(): Guest {
        val guest = guest()
        guest.say(Protocol.HELLO, hello())
        link.start()
        assertEquals(GuestInfo("llvmpipe", accelerated = true, version = 28, image = 28), greeting())
        return guest
    }

    /** Everything said before has been handled once this arrives. */
    private fun Guest.settle() {
        say(Protocol.GUEST_CLIPBOARD, "settled")
        while (clipboard.poll(5, TimeUnit.SECONDS)!! != "settled") Unit
    }

    /** The link gives up [bad], and goes on with the next one. */
    private fun assertRefused(bad: Guest) {
        link.start()
        assertEquals(Unit, bad.closed.poll(5, TimeUnit.SECONDS))
        assertNull(greeted.poll())
        guest().say(Protocol.HELLO, hello())
        assertEquals("llvmpipe", greeting()?.renderer)
    }

    @Test
    fun aGreetingThatIsTooLongIsRefusedFromItsLengthAlone() {
        // The rest never comes: nobody may wait for it.
        val bad = guest().also { it.speak.write(byteArrayOf(16, 0, 0, 0x10, 1)) }
        assertRefused(bad)
        assertEquals(log.toString(), 1, log.count { it == "Linux's greeting was refused: bad message length 4097" })
    }

    @Test
    fun aDeeplyNestedGreetingEndsOnlyTheConnection() {
        assertRefused(guest().also { it.say(Protocol.HELLO, """{"renderer": """ + "[".repeat(4_000)) })
        assertTrue(log.toString(), "Linux's greeting was refused: it is malformed" in log)
    }

    /** Turning such a value back into text calls itself for every bracket, as reading it does. */
    @Test
    fun aRendererThatIsNoTextIsUnknown() {
        val nested = "[".repeat(400) + "]".repeat(400)
        for (renderer in listOf(nested, """{"name": "Mali"}""", "[]", "7", "true", "null")) {
            val info = GuestInfo.parse("""{"renderer": $renderer, "accelerated": true, "version": 28}""".encodeToByteArray())
            assertEquals(renderer, GuestInfo("unknown", accelerated = true, version = 28), info)
        }
    }

    /** As deep as a greeting can be. Whether the parser takes that is up to it, but nothing else may fail. */
    @Test
    fun theDeepestRendererIsRefusedOrUnknown() {
        val nested = "[".repeat(2_000) + "]".repeat(2_000)
        val hello = """{"renderer": $nested, "version": 28}""".encodeToByteArray()
        assertTrue("${hello.size}", hello.size <= GuestInfo.MAX_HELLO)
        try {
            assertEquals("unknown", GuestInfo.parse(hello).renderer)
        } catch (e: IOException) {
            assertEquals("it is malformed", e.message)
        }
    }

    @Test
    fun aFieldOfTheWrongTypeCountsAsMissing() {
        fun parse(fields: String) = GuestInfo.parse("{$fields}".encodeToByteArray())
        val nothing = GuestInfo("unknown", accelerated = false, version = 0, image = null)
        assertEquals(nothing, parse(""))
        assertEquals(nothing, parse(""""image": "28""""))
        assertEquals(nothing, parse(""""version": "28""""))
        assertEquals(nothing, parse(""""version": [28]"""))
        assertEquals(nothing, parse(""""version": 28.9"""))
        assertEquals(nothing, parse(""""accelerated": "true""""))
        assertEquals(nothing, parse(""""accelerated": 1"""))
    }

    /** The parser's messages quote what they could not read. */
    @Test
    fun aMalformedGreetingIsNotQuotedAndLoggedOnce() {
        val bad = List(3) { guest().also { it.say(Protocol.HELLO, """{"renderer": secret stuff""") } }
        assertRefused(bad[0])
        for (other in bad.drop(1)) assertEquals(Unit, other.closed.poll(5, TimeUnit.SECONDS))
        assertEquals(log.toString(), 1, log.count { "greeting" in it })
        assertTrue(log.none { "secret" in it })
    }

    @Test
    fun theRenderersNameIsOneShortLine() {
        val guest = guest()
        guest.say(Protocol.HELLO, hello("Mali\\nWeb certificate SHA-256: 00\\u2028\\u001b[31m" + "x".repeat(2_000)))
        link.start()
        val renderer = greeting()!!.renderer
        assertEquals("MaliWeb certificate SHA-256: 00" + "x".repeat(69), renderer)
    }

    @Test
    fun anErrorIsOneShortLine() {
        val guest = connected()
        guest.say(Protocol.ERROR, "first\nWeb certificate SHA-256: 00\r\u001b[2K\u0085\u202e\u0000end")
        guest.say(Protocol.ERROR, "y".repeat(1_000_000))
        guest.say(Protocol.ERROR, byteArrayOf(0xff.toByte(), 65))
        guest.settle()
        assertEquals(listOf("Linux: firstWeb certificate SHA-256: 00end", "Linux: " + "y".repeat(500), "Linux: \ufffdA"), log)
    }

    @Test
    fun aFloodOfErrorsIsCutShortUntilAMinuteHasPassed() {
        val guest = connected()
        repeat(1_000) { guest.say(Protocol.ERROR, "error $it") }
        guest.settle()
        val expected = (0..9).map { "Linux: error $it" } + "Linux: more errors are left out for a minute"
        assertEquals(expected, log)
        time += 59_999
        guest.say(Protocol.ERROR, "still")
        guest.settle()
        assertEquals(expected, log)
        time += 1
        guest.say(Protocol.ERROR, "again")
        guest.settle()
        assertEquals(expected + "Linux: again", log)
    }

    /** Linux can end the connection as often as it likes. */
    @Test
    fun aNewConnectionBringsNoNewErrorLines() {
        val expected = (0..9).map { "Linux: error $it" } + "Linux: more errors are left out for a minute"
        val first = connected()
        repeat(6) { first.say(Protocol.ERROR, "error $it") }
        first.settle()
        fun reconnected(old: Guest): Guest {
            old.cancel()
            assertNull(greeting())
            return guest().also {
                it.say(Protocol.HELLO, hello())
                assertEquals("llvmpipe", greeting()?.renderer)
            }
        }
        val second = reconnected(first)
        repeat(6) { second.say(Protocol.ERROR, "error ${6 + it}") }
        second.settle()
        val third = reconnected(second)
        repeat(6) { third.say(Protocol.ERROR, "left out") }
        third.settle()
        fun errors() = log.filter { it.startsWith("Linux: ") }
        assertEquals(expected, errors())
        time += 60_000
        third.say(Protocol.ERROR, "again")
        third.settle()
        assertEquals(expected + "Linux: again", errors())
    }

    /** Automatic boots Linux again for each graphics mode that it tries. */
    @Test
    fun theNextBootOfTheSameRunBringsNoNewErrorLines() {
        val first = connected()
        repeat(20) { first.say(Protocol.ERROR, "error $it") }
        first.settle()
        link.close()
        link = boot()
        val second = connected()
        second.say(Protocol.ERROR, "left out")
        second.settle()
        fun errors() = log.filter { it.startsWith("Linux: ") }
        assertEquals(11, errors().size)
        time += 60_000
        second.say(Protocol.ERROR, "again")
        second.settle()
        assertEquals("Linux: again", errors().drop(11).single())
    }

    /** What the app shows still follows each of the connections. */
    @Test
    fun aGuestThatKeepsReconnectingDoesNotFillTheLog() {
        fun tooLong(guest: Guest) {
            guest.say(Protocol.GUEST_CLIPBOARD, ByteArray(Protocol.CLIPBOARD_LIMIT + 1) { 97 })
            guest.settle()
        }
        val round = listOf(
            "Linux is up", "The Linux image is older", "Dropped from Linux: a clipboard text that is too long or not UTF-8",
            "guest connection lost: the guest closed it",
        )
        val expected = List(5) { round }.flatten() + "Linux keeps reconnecting; further lines of this kind are left out"
        saysMore = true
        repeat(4) {
            // Two connections in each boot.
            val first = connected()
            tooLong(first)
            first.cancel()
            assertNull(greeting())
            val second = guest()
            second.say(Protocol.HELLO, hello())
            assertEquals("llvmpipe", greeting()?.renderer)
            tooLong(second)
            second.cancel()
            assertNull(greeting())
            link.close()
            link = boot()
        }
        assertEquals(expected, log)
        connected().run {
            say(Protocol.ERROR, "has a limit of its own")
            settle()
        }
        assertEquals(expected + "Linux: has a limit of its own", log)
    }

    @Test
    fun aClipboardTextThatIsTooLongIsDroppedAndLoggedOnce() {
        val guest = connected()
        repeat(5) { guest.say(Protocol.GUEST_CLIPBOARD, ByteArray(Protocol.CLIPBOARD_LIMIT + 1) { 97 }) }
        guest.settle()
        assertEquals(listOf("Dropped from Linux: a clipboard text that is too long or not UTF-8"), log)
    }

    @Test
    fun aLostConnectionIsReported() {
        val guest = connected()
        guest.speak.write(byteArrayOf(17, 0x7f, 0, 0, 0))
        guest.speak.flush()
        assertNull(greeting())
        assertEquals(Unit, guest.closed.poll(5, TimeUnit.SECONDS))
        assertEquals(listOf("guest connection lost: the guest closed it"), log)
        assertFalse(link.send(Protocol.STOP))
    }
}
