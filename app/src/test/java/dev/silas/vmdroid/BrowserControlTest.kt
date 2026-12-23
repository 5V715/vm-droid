package dev.silas.vmdroid

import dev.silas.vmdroid.link.ClipboardSync
import dev.silas.vmdroid.link.InputEvent
import dev.silas.vmdroid.link.InputEvent.Companion.EV_ABS
import dev.silas.vmdroid.link.InputEvent.Companion.EV_KEY
import dev.silas.vmdroid.link.InputEvent.Companion.EV_REL
import dev.silas.vmdroid.link.Protocol
import dev.silas.vmdroid.stream.BrowserControl
import dev.silas.vmdroid.stream.MicIn
import dev.silas.vmdroid.vm.DisplayMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.DataInputStream
import java.nio.ByteBuffer

class BrowserControlTest {
    /** What reached the guest: the type and the payload in hex, or the events. */
    private val sent = mutableListOf<Pair<Int, List<Byte>>>()
    private val modes = mutableListOf<Pair<Long, DisplayMode>>()
    private val timers = mutableListOf<Pair<Long, () -> Unit>>()
    private val lines = mutableListOf<String>()
    private var time = 10_000L
    private var linked = true
    private var limits = 1920 to 1200

    private var displayFails = false

    private val clipboard = ClipboardSync { if (linked) sent += Protocol.CLIPBOARD to it.encodeToByteArray().toList(); linked }
    private val toBrowser = mutableListOf<ByteArray>()
    private val heard = mutableListOf<ByteArray>()
    private val mic = MicIn { heard += it }

    private val control = BrowserControl(
        clipboard = clipboard,
        mic = mic,
        send = { type, payload -> if (linked) sent += type to payload.toList(); linked },
        setDisplay = {
            check(!displayFails) { "no display" }
            modes += time to it
        },
        limits = { limits },
        now = { time },
        schedule = { delay, action -> timers += time + delay to action },
        log = { lines += it },
    )

    @Before
    fun open() {
        clipboard.start()
        control.onOpen { toBrowser += it }
        // It starts with whether Linux listens for a microphone, which has a test of its own.
        toBrowser.clear()
    }

    /** Whether the browser's microphone is on: Linux listens, and 20 ms are heard. */
    private fun micIsOn(): Boolean {
        mic.linuxListens(true)
        heard.clear()
        mic.onData(ByteBuffer.wrap(ByteArray(1920)), 16, 48_000, 1, 960, 0)
        return heard.isNotEmpty()
    }
    private fun micState(vararg payload: Byte) = control.onMessage(Protocol.encode(Protocol.MIC_STATE, payload))

    @Test
    fun theBrowserSaysWhetherItsMicrophoneIsOn() {
        assertEquals(false, micIsOn())
        micState(1)
        assertEquals(true, micIsOn())
        micState(0)
        assertEquals(false, micIsOn())
        micState(1)
        control.onClose()
        assertEquals("ends with the connection", false, micIsOn())
        assertEquals("nothing of it is a message for the guest", emptyList<Any>(), sent)
    }

    @Test
    fun anythingButOneByteOfZeroOrOneIsNoMicrophoneState() {
        for (bad in listOf(byteArrayOf(), byteArrayOf(2), byteArrayOf(-1), byteArrayOf(1, 1), byteArrayOf(1, 0), ByteArray(4096) { 1 })) micState(*bad)
        assertEquals(false, micIsOn())
        micState(1)
        for (bad in listOf(byteArrayOf(), byteArrayOf(2), byteArrayOf(-128), byteArrayOf(0, 0))) micState(*bad)
        assertEquals(true, micIsOn())
        // It is only for the other direction.
        control.onMessage(Protocol.encode(Protocol.MIC_WANTED, byteArrayOf(0)))
        assertEquals(true, micIsOn())
        control.onClose()
        assertEquals(lines.toString(), 2, lines.size)
    }

    @Test
    fun theBrowserLearnsWhetherLinuxListens() {
        fun wanted(value: Byte) = Protocol.encode(Protocol.MIC_WANTED, byteArrayOf(value)).toList()
        control.onClose()
        control.onOpen { toBrowser += it }
        mic.linuxListens(true)
        assertEquals("when it opens, and on a change", listOf(wanted(0), wanted(1)), toBrowser.map { it.toList() })
        control.onClose()
        mic.linuxListens(false)
        assertEquals(2, toBrowser.size)
    }

    private fun paste(text: String) = control.onMessage(Protocol.encode(Protocol.CLIPBOARD, text.toByteArray()))
    private fun begin(total: Int) =
        control.onMessage(Protocol.encode(Protocol.CLIPBOARD_BEGIN, ByteBuffer.allocate(4).putInt(total).array()))
    private fun part(bytes: ByteArray) = control.onMessage(Protocol.encode(Protocol.CLIPBOARD_PART, bytes))
    private fun end() = control.onMessage(Protocol.encode(Protocol.CLIPBOARD_END))
    private fun chunked(bytes: ByteArray) {
        begin(bytes.size)
        bytes.asList().chunked(Protocol.CLIPBOARD_PART_SIZE).forEach { part(it.toByteArray()) }
        end()
    }
    private fun clipped(text: String) = Protocol.CLIPBOARD to text.toByteArray().toList()

    @Test
    fun clipboardFromBrowserReachesTheGuest() {
        paste("Grüße 👋\r\n")
        // Split inside a character: only the whole text has to be UTF-8.
        val long = "é".repeat(Protocol.CLIPBOARD_LIMIT / 2)
        val bytes = long.toByteArray()
        begin(bytes.size)
        part(bytes.copyOfRange(0, 1))
        bytes.copyOfRange(1, bytes.size).asList().chunked(Protocol.CLIPBOARD_PART_SIZE).forEach { part(it.toByteArray()) }
        end()
        assertEquals(listOf(clipped("Grüße 👋\r\n"), clipped(long)), sent)
    }

    @Test
    fun oversizedClipboardIsDropped() { // 1 MiB + 1
        val tooLong = "a".repeat(Protocol.CLIPBOARD_LIMIT + 1)
        paste(tooLong)
        chunked(tooLong.toByteArray())
        for (total in listOf(0, -1, Int.MIN_VALUE, Int.MAX_VALUE)) {
            begin(total)
            part(byteArrayOf(97))
            end()
        }
        assertEquals(emptyList<Any>(), sent)
        control.onClose()
        assertEquals(lines.toString(), 1, lines.size)
    }

    @Test
    fun brokenClipboardTextsAreDroppedWhole() {
        paste("")
        control.onMessage(Protocol.encode(Protocol.CLIPBOARD, byteArrayOf(0xc3.toByte(), 0x28)))
        // No beginning.
        part(byteArrayOf(97))
        end()
        end()
        // More than announced, and what follows of it.
        begin(2)
        part(byteArrayOf(97, 98, 99))
        part(byteArrayOf(97, 98))
        end()
        // Less than announced.
        begin(3)
        part(byteArrayOf(97))
        end()
        // A part that is larger than parts may be.
        begin(60_000)
        part(ByteArray(Protocol.CLIPBOARD_PART_SIZE + 1) { 97 })
        part(ByteArray(60_000 - Protocol.CLIPBOARD_PART_SIZE - 1) { 97 })
        end()
        chunked(byteArrayOf(97, 0xe2.toByte(), 0x82.toByte()))
        // An END is empty, a BEGIN is four bytes.
        begin(1)
        part(byteArrayOf(97))
        control.onMessage(Protocol.encode(Protocol.CLIPBOARD_END, byteArrayOf(1)))
        control.onMessage(Protocol.encode(Protocol.CLIPBOARD_BEGIN, byteArrayOf(0, 0, 1)))
        part(byteArrayOf(97))
        end()
        assertEquals(emptyList<Any>(), sent)
    }

    @Test
    fun aNewBeginningOrConnectionDiscardsAnUnfinishedClipboardText() {
        begin(10)
        part("old".toByteArray())
        chunked("new".toByteArray())
        begin(6)
        part("old".toByteArray())
        control.onClose()
        control.onOpen {}
        part("old".toByteArray())
        end()
        assertEquals(listOf(clipped("new")), sent)
    }

    @Test
    fun guestClipboardReachesTheBrowser() {
        clipboard.fromLinux("aus Linux")
        assertEquals(listOf(Protocol.encode(Protocol.GUEST_CLIPBOARD, "aus Linux".toByteArray()).toList()), toBrowser.map { it.toList() })
        toBrowser.clear()
        val long = "ü".repeat(Protocol.CLIPBOARD_PART_SIZE)
        clipboard.fromLinux(long)
        val frames = toBrowser.map { Protocol.read(DataInputStream(it.inputStream())) }
        assertEquals(
            listOf(Protocol.GUEST_CLIPBOARD_BEGIN, Protocol.GUEST_CLIPBOARD_PART, Protocol.GUEST_CLIPBOARD_PART, Protocol.GUEST_CLIPBOARD_END),
            frames.map { it.type },
        )
        assertEquals(long.toByteArray().size, ByteBuffer.wrap(frames.first().payload).int)
        assertTrue(frames.all { it.payload.size <= Protocol.CLIPBOARD_PART_SIZE })
        assertEquals(long, (frames[1].payload + frames[2].payload).decodeToString())
        toBrowser.clear()
        control.onClose()
        clipboard.fromLinux("nobody there")
        assertEquals(0, toBrowser.size)
        control.onOpen { toBrowser += it }
        assertEquals(
            listOf(Protocol.encode(Protocol.GUEST_CLIPBOARD, "nobody there".toByteArray()).toList()),
            toBrowser.filter { it[0].toInt() != Protocol.MIC_WANTED }.map { it.toList() },
        )
    }

    @Test
    fun sameTextIsNotSentBack() {
        paste("from the browser")
        clipboard.fromLinux("from the browser")
        assertEquals(0, toBrowser.size)
        clipboard.fromLinux("from Linux")
        paste("from Linux")
        assertEquals(1, toBrowser.size)
        assertEquals(listOf(clipped("from the browser")), sent)
    }

    /** Lets time pass and runs the timers that are due, in order. */
    private fun pass(ms: Long) {
        val end = time + ms
        while (true) {
            val next = timers.filter { it.first <= end }.minByOrNull { it.first } ?: break
            timers -= next
            time = maxOf(time, next.first)
            next.second()
        }
        time = end
    }

    private fun event(type: Int, code: Int, value: Int) = InputEvent(type, code, value)
    private fun send(type: Int, vararg events: InputEvent) = control.onMessage(Protocol.encode(type, Protocol.input(events.toList())))
    private fun expected(type: Int, vararg events: InputEvent) = type to Protocol.input(events.toList()).toList()
    private fun size(width: Int, height: Int) = control.onMessage(
        Protocol.encode(Protocol.SIZE, ByteBuffer.allocate(4).putShort(width.toShort()).putShort(height.toShort()).array()),
    )

    @Test
    fun validInputIsForwardedUnchanged() {
        val relative = listOf(
            event(EV_KEY, 1, 1), event(EV_KEY, 248, 0), event(EV_KEY, 0x110, 1), event(EV_KEY, 0x112, 0),
        ) + listOf(0, 1, 8, 6, 11, 12).map { event(EV_REL, it, -120) }
        val absolute = listOf(
            event(EV_ABS, 0, 0), event(EV_ABS, 1, 65535), event(EV_KEY, 0x110, 1), event(EV_KEY, 0x111, 1), event(EV_KEY, 0x112, 0),
        ) + listOf(8, 6, 11, 12).map { event(EV_REL, it, 1) }
        val full = List(64) { event(EV_REL, 0, it) }
        val text = "Grüße 👋\n".toByteArray()
        send(Protocol.INPUT, *relative.toTypedArray())
        send(Protocol.ABS_INPUT, *absolute.toTypedArray())
        send(Protocol.INPUT, *full.toTypedArray())
        control.onMessage(Protocol.encode(Protocol.TEXT, text))
        control.onMessage(Protocol.encode(Protocol.TEXT, ByteArray(4096) { 'a'.code.toByte() }))
        assertEquals(
            listOf(
                expected(Protocol.INPUT, *relative.toTypedArray()), expected(Protocol.ABS_INPUT, *absolute.toTypedArray()),
                expected(Protocol.INPUT, *full.toTypedArray()), Protocol.TEXT to text.toList(), Protocol.TEXT to List(4096) { 'a'.code.toByte() },
            ),
            sent,
        )
    }

    @Test
    fun unknownTypesAreDropped() {
        // Valid payloads for some of them, so that only the type can be the reason.
        for (type in (0..255) - listOf(
            Protocol.INPUT, Protocol.ABS_INPUT, Protocol.TEXT, Protocol.SIZE,
            Protocol.CLIPBOARD, Protocol.CLIPBOARD_BEGIN, Protocol.CLIPBOARD_PART, Protocol.CLIPBOARD_END,
            Protocol.MIC_STATE,
        )) {
            control.onMessage(Protocol.encode(type))
            control.onMessage(Protocol.encode(type, "text".toByteArray()))
            control.onMessage(Protocol.encode(type, Protocol.start(1280, 720, 60)))
            control.onMessage(Protocol.encode(type, Protocol.input(listOf(event(EV_KEY, 30, 1)))))
        }
        pass(5_000)
        assertEquals(emptyList<Any>(), sent + modes)
    }

    @Test
    fun badPayloadsAreDropped() {
        val good = event(EV_KEY, 30, 1)
        control.onMessage(Protocol.encode(Protocol.INPUT, ByteArray(7)))
        send(Protocol.INPUT, *Array(65) { event(EV_REL, 0, 1) })
        val badForBoth = listOf(
            event(EV_KEY, 0, 1), event(EV_KEY, 249, 1), event(EV_KEY, 600, 1), event(EV_KEY, 0x10f, 1), event(EV_KEY, 0x113, 1),
            event(EV_KEY, 0x110, 2), event(EV_KEY, 0x110, -1), event(EV_REL, 2, 1), event(EV_REL, 9, 1), event(0, 0, 0), event(4, 4, 1),
            event(EV_ABS, 2, 1), event(17, 0, 1), event(0x101, 30, 1), event(EV_KEY, 0x1001e, 2),
        )
        for (bad in badForBoth) for (type in listOf(Protocol.INPUT, Protocol.ABS_INPUT)) send(type, bad)
        for (bad in listOf(event(EV_ABS, 0, 5), event(EV_KEY, 30, 2))) send(Protocol.INPUT, good, bad)
        for (bad in listOf(event(EV_ABS, 0, 70_000), event(EV_ABS, 1, 65_536), event(EV_ABS, 1, -1), event(EV_REL, 0, 1), event(EV_REL, 1, 1), good)) {
            send(Protocol.ABS_INPUT, bad)
        }
        control.onMessage(Protocol.encode(Protocol.TEXT, byteArrayOf(0xc3.toByte(), 0x28)))
        control.onMessage(Protocol.encode(Protocol.TEXT, byteArrayOf(0x61, 0xe2.toByte(), 0x82.toByte())))
        control.onMessage(Protocol.encode(Protocol.TEXT, ByteArray(4097) { 'a'.code.toByte() }))
        for (length in listOf(0, 3, 5)) control.onMessage(Protocol.encode(Protocol.SIZE, ByteArray(length) { 5 }))

        val frame = Protocol.encode(Protocol.INPUT, Protocol.input(listOf(good)))
        for (length in 0 until frame.size) control.onMessage(frame.copyOf(length))
        control.onMessage(frame + 0)
        control.onMessage(frame + frame)
        control.onMessage(ByteBuffer.wrap(frame.clone()).putInt(1, -1).array())
        control.onMessage(ByteBuffer.wrap(frame.clone()).putInt(1, Int.MIN_VALUE).array())
        control.onMessage(ByteArray(64 * 1024) { -1 })
        pass(5_000)
        control.onClose()
        assertEquals("nothing is sent, and nothing counts as held", emptyList<Any>(), sent + modes)
    }

    @Test
    fun heldKeysAndButtonsAreReleasedOnClose() {
        send(Protocol.INPUT, event(EV_KEY, 30, 1), event(EV_KEY, 42, 1), event(EV_KEY, 0x111, 1))
        send(Protocol.ABS_INPUT, event(EV_KEY, 0x110, 1), event(EV_KEY, 0x111, 1))
        send(Protocol.INPUT, event(EV_KEY, 42, 0))
        send(Protocol.ABS_INPUT, event(EV_KEY, 0x111, 0))
        sent.clear()
        control.onClose()
        assertEquals(
            listOf(expected(Protocol.INPUT, event(EV_KEY, 30, 0), event(EV_KEY, 0x111, 0)), expected(Protocol.ABS_INPUT, event(EV_KEY, 0x110, 0))),
            sent,
        )
        sent.clear()
        control.onClose()
        send(Protocol.INPUT, event(EV_KEY, 30, 1))
        assertEquals("closed", emptyList<Any>(), sent)
        control.onOpen {}
        control.onClose()
        assertEquals("the next connection starts with nothing held", emptyList<Any>(), sent)
    }

    @Test
    fun repeatedDownsAndLoneUpsAreForwarded() {
        val a = event(EV_KEY, 30, 1)
        send(Protocol.INPUT, a)
        send(Protocol.INPUT, a)
        send(Protocol.INPUT, event(EV_KEY, 31, 0))
        assertEquals(listOf(expected(Protocol.INPUT, a), expected(Protocol.INPUT, a), expected(Protocol.INPUT, event(EV_KEY, 31, 0))), sent)
        sent.clear()
        control.onClose()
        assertEquals(listOf(expected(Protocol.INPUT, event(EV_KEY, 30, 0))), sent)
    }

    @Test
    fun atMost64AreHeld() {
        send(Protocol.ABS_INPUT, event(EV_KEY, 0x110, 1))
        send(Protocol.INPUT, *Array(63) { event(EV_KEY, it + 1, 1) })
        sent.clear()
        // Only the further downs are dropped, not what comes with them.
        send(Protocol.INPUT, event(EV_KEY, 100, 1), event(EV_REL, 0, 5), event(EV_KEY, 1, 1))
        send(Protocol.ABS_INPUT, event(EV_KEY, 0x111, 1))
        assertEquals(listOf(expected(Protocol.INPUT, event(EV_REL, 0, 5), event(EV_KEY, 1, 1))), sent)
        sent.clear()
        send(Protocol.INPUT, event(EV_KEY, 1, 0), event(EV_KEY, 100, 1))
        assertEquals("one was let go", listOf(expected(Protocol.INPUT, event(EV_KEY, 1, 0), event(EV_KEY, 100, 1))), sent)
        sent.clear()
        control.onClose()
        assertEquals(64, sent.sumOf { it.second.size / 8 })
    }

    @Test
    fun aReleaseThatDidNotGoOutIsSentOnClose() {
        send(Protocol.INPUT, event(EV_KEY, 30, 1))
        linked = false
        send(Protocol.INPUT, event(EV_KEY, 30, 0), event(EV_KEY, 31, 1))
        linked = true
        sent.clear()
        control.onClose()
        assertEquals(listOf(expected(Protocol.INPUT, event(EV_KEY, 30, 0))), sent)
    }

    @Test
    fun sizeIsClampedAndRateLimited() {
        val start = time
        for (width in listOf(5000, 700, 800, 900, 1001)) {
            size(width, 601)
            pass(20)
        }
        assertEquals("the first is applied at once", listOf(start to DisplayMode(1920, 480, 60)), modes)
        pass(5_000)
        assertEquals(listOf(start to DisplayMode(1920, 480, 60), start + 500 to DisplayMode(1000, 600, 60)), modes)
        assertEquals("sizes are not for the guest", emptyList<Any>(), sent)
        size(0, 0)
        assertEquals(DisplayMode(640, 480, 60), modes.last().second)
        limits = 3840 to 2160
        size(65535, 65535)
        pass(500)
        assertEquals(DisplayMode(2160, 2160, 60), modes.last().second)
    }

    @Test
    fun aFloodOfSizesStaysAtTwoPerSecondAndTheLastWins() {
        repeat(3_000) {
            size(700 + it % 100, 600)
            pass(1)
            assertTrue("one timer at most", timers.size <= 1)
        }
        size(1234, 700)
        pass(1_000)
        assertEquals(DisplayMode(1234, 700, 60), modes.last().second)
        for ((at, _) in modes) assertTrue(modes.count { it.first in at until at + 1_000 } <= 2)
        assertTrue(modes.size in 6..8)
    }

    @Test
    fun aPendingSizeEndsWithItsConnection() {
        size(800, 600)
        size(900, 600)
        control.onClose()
        control.onOpen {}
        pass(100)
        size(1000, 700)
        size(1100, 700)
        assertEquals(listOf(800, 1000), modes.map { it.second.width })
        // The old connection's timer comes first and must not touch the new one's size.
        pass(450)
        assertEquals(listOf(800, 1000), modes.map { it.second.width })
        pass(100)
        assertEquals(listOf(800, 1000, 1100), modes.map { it.second.width })
        size(1200, 700)
        control.onClose()
        pass(5_000)
        assertEquals(3, modes.size)
    }

    @Test
    fun dropsAreLoggedOncePerReasonWithTheirNumber() {
        repeat(1_000) {
            control.onMessage(byteArrayOf(1, 2, 3))
            control.onMessage(Protocol.encode(it % 200 + 41))
            send(Protocol.INPUT, event(EV_KEY, 600, 1))
        }
        control.onClose()
        assertEquals(lines.toString(), 3, lines.size)
        assertTrue(lines.toString(), lines.all { "1000" in it })
        lines.clear()
        control.onOpen {}
        control.onClose()
        assertEquals(emptyList<String>(), lines)
    }

    @Test
    fun aRefusedReleaseOnCloseIsTriedAgain() {
        send(Protocol.INPUT, event(EV_KEY, 30, 1), event(EV_KEY, 31, 1))
        send(Protocol.ABS_INPUT, event(EV_KEY, 0x110, 1))
        sent.clear()
        linked = false
        control.onClose()
        pass(500)
        assertEquals(emptyList<Any>(), sent)
        linked = true
        pass(200)
        assertEquals(
            listOf(expected(Protocol.INPUT, event(EV_KEY, 30, 0), event(EV_KEY, 31, 0)), expected(Protocol.ABS_INPUT, event(EV_KEY, 0x110, 0))),
            sent,
        )
        pass(5_000)
        assertEquals("only once", 2, sent.size)
        assertEquals("logged once: $lines", 1, lines.size)
    }

    @Test
    fun aRefusedReleaseIsGivenUpAfterFiveMoreTries() {
        send(Protocol.INPUT, event(EV_KEY, 30, 1))
        sent.clear()
        linked = false
        control.onClose()
        pass(1_000)
        assertEquals(emptyList<Any>(), timers)
        linked = true
        pass(5_000)
        assertEquals(emptyList<Any>(), sent)
        assertEquals("logged once: $lines", 1, lines.size)
    }

    @Test
    fun aLateReleaseLeavesOutWhatTheNextConnectionPressed() {
        send(Protocol.INPUT, event(EV_KEY, 30, 1), event(EV_KEY, 31, 1))
        linked = false
        control.onClose()
        linked = true
        control.onOpen {}
        send(Protocol.INPUT, event(EV_KEY, 30, 1))
        sent.clear()
        pass(1_000)
        assertEquals(listOf(expected(Protocol.INPUT, event(EV_KEY, 31, 0))), sent)
    }

    @Test
    fun aFailingDisplayDoesNotStopLaterSizes() {
        size(800, 600)
        size(900, 600)
        displayFails = true
        assertThrows(IllegalStateException::class.java) { pass(500) }
        displayFails = false
        pass(500)
        size(1000, 700)
        pass(500)
        assertEquals(listOf(800, 1000), modes.map { it.second.width })
    }
}
