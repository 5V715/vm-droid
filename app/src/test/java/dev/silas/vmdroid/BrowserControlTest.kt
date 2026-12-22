package dev.silas.vmdroid

import dev.silas.vmdroid.link.InputEvent
import dev.silas.vmdroid.link.InputEvent.Companion.EV_ABS
import dev.silas.vmdroid.link.InputEvent.Companion.EV_KEY
import dev.silas.vmdroid.link.InputEvent.Companion.EV_REL
import dev.silas.vmdroid.link.Protocol
import dev.silas.vmdroid.stream.BrowserControl
import dev.silas.vmdroid.vm.DisplayMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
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

    private val control = BrowserControl(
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
    fun open() = control.onOpen {}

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
        for (type in (0..255) - listOf(Protocol.INPUT, Protocol.ABS_INPUT, Protocol.TEXT, Protocol.SIZE)) {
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
            control.onMessage(Protocol.encode(it % 200 + 40))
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
