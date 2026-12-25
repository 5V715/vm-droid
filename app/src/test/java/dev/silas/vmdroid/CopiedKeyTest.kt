package dev.silas.vmdroid

import dev.silas.vmdroid.keys.CopiedKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CopiedKeyTest {
    /** As Android's: it reads as empty to an app that is not in front. */
    private class Clipboard : CopiedKey.Clipboard {
        var content: String? = "before"
        var inFront = true
        var reads = 0
        override val readable get() = inFront
        override fun put(key: String) {
            content = key
        }

        override fun get(): String? {
            reads++
            return content.takeIf { inFront }
        }

        override fun clear() {
            content = null
        }
    }

    private val clipboard = Clipboard()
    private val timers = mutableListOf<Pair<Long, () -> Unit>>()
    private val copied = CopiedKey(clipboard) { delay, action -> timers += delay to action }

    private fun timeIsUp(timer: Int = 0) {
        assertEquals(60_000L, timers[timer].first)
        timers[timer].second()
    }

    @Test
    fun theKeyIsRemovedAfterAMinute() {
        copied.copy("KEY")
        assertEquals("KEY", clipboard.content)
        timeIsUp()
        assertNull(clipboard.content)
    }

    @Test
    fun theKeyIsRemovedWhenItsScreenIsLeft() {
        copied.copy("KEY")
        copied.leave()
        assertNull(clipboard.content)
        clipboard.content = "something newer"
        timeIsUp()
        assertEquals("something newer", clipboard.content)
    }

    @Test
    fun whatWasCopiedSinceStays() {
        copied.copy("KEY")
        clipboard.content = "something newer"
        copied.leave()
        timeIsUp()
        copied.inFront()
        assertEquals("something newer", clipboard.content)
    }

    /** The person is in the password manager when the minute ends. */
    @Test
    fun withoutFocusItIsRemovedOnTheReturn() {
        copied.copy("KEY")
        clipboard.inFront = false
        timeIsUp()
        assertEquals("KEY", clipboard.content)
        clipboard.inFront = true
        copied.inFront()
        assertNull(clipboard.content)
    }

    @Test
    fun comingBackBeforeTheMinuteIsOverLeavesIt() {
        copied.copy("KEY")
        copied.inFront()
        assertEquals("KEY", clipboard.content)
        assertEquals("not even looked at", 0, clipboard.reads)
        timeIsUp()
        assertNull(clipboard.content)
    }

    @Test
    fun copyingAgainStartsAnotherMinute() {
        copied.copy("KEY")
        copied.copy("KEY")
        timeIsUp(0)
        assertEquals("KEY", clipboard.content)
        timeIsUp(1)
        assertNull(clipboard.content)
    }

    @Test
    fun withoutACopyTheClipboardIsNeverRead() {
        copied.leave()
        copied.inFront()
        assertEquals("before", clipboard.content)
        assertEquals(0, clipboard.reads)
    }
}
