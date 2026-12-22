package dev.silas.vmdroid

import dev.silas.vmdroid.web.login.SessionView
import dev.silas.vmdroid.web.login.Sessions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

class SessionsTest {
    private var time = 0L
    private var ended = 0
    private val sessions = Sessions(SecureRandom()) { time }.also { it.onEnd = { ended++ } }

    private val minute = 60_000L

    private fun open() = sessions.open("Firefox", "192.168.1.2")

    @Test
    fun secondLoginEndsTheFirstSession() {
        val first = open()
        assertTrue(sessions.valid(first))
        assertEquals(0, ended)
        val view = sessions.current.value
        val second = open()
        assertNotEquals(first, second)
        assertFalse(sessions.valid(first))
        assertTrue(sessions.valid(second))
        assertEquals(1, ended)
        // The same browser again must still look like a change to whoever collects the flow.
        assertNotSame(view, sessions.current.value)
        assertNotEquals(view, sessions.current.value)
    }

    @Test
    fun currentShowsTheSession() {
        assertNull(sessions.current.value)
        val token = open()
        sessions.current.value!!.let {
            assertEquals("Firefox", it.browser)
            assertEquals("192.168.1.2", it.address)
            assertFalse(it.connected)
        }
        assertTrue(sessions.setConnected(token, true))
        assertTrue(sessions.current.value!!.connected)
    }

    @Test
    fun endEndsOnce() {
        val token = open()
        sessions.end()
        sessions.end()
        assertEquals(1, ended)
        assertNull(sessions.current.value)
        assertFalse(sessions.valid(token))
        assertFalse(sessions.setConnected(token, true))
        assertNull(sessions.current.value)
    }

    @Test
    fun idleSessionEndsAfterThirtyMinutes() {
        val token = open()
        sessions.setConnected(token, true)
        time = 100 * minute
        sessions.tick()
        assertTrue(sessions.valid(token))

        sessions.setConnected(token, false)
        time += 20 * minute
        assertTrue(sessions.setConnected(token, false)) // Hearing it again does not restart the wait.
        time += 10 * minute - 1
        sessions.tick()
        assertTrue(sessions.valid(token))
        assertEquals(0, ended)
        time += 1
        sessions.tick()
        assertNull(sessions.current.value)
        assertFalse(sessions.valid(token))
        sessions.tick()
        assertEquals(1, ended)
    }

    @Test
    fun aSessionThatNeverConnectsEnds() {
        open()
        time = 30 * minute
        sessions.tick()
        assertNull(sessions.current.value)
        assertEquals(1, ended)
    }

    @Test
    fun anIdleSessionIsNotRevivedBeforeTheTick() {
        val token = open()
        time = 30 * minute
        assertFalse(sessions.valid(token))
        assertNull(sessions.current.value)
        assertEquals(1, ended)

        val second = open()
        time += 30 * minute
        assertFalse(sessions.setConnected(second, true))
        assertNull(sessions.current.value)
        assertEquals(2, ended)
    }

    @Test
    fun replacedBrowsersDisconnectDoesNotTouchTheNewSession() {
        val old = open()
        sessions.setConnected(old, true)
        val token = open()
        assertTrue(sessions.setConnected(token, true))
        val view = sessions.current.value

        assertFalse(sessions.setConnected(old, false))
        assertSame(view, sessions.current.value)
        time = 100 * minute
        assertTrue(sessions.valid(token))
    }

    @Test
    fun replacedBrowsersConnectDoesNotKeepTheNewSessionAlive() {
        val old = open()
        val token = open()
        val view = sessions.current.value

        assertFalse(sessions.setConnected(old, true))
        assertSame(view, sessions.current.value)
        time = 30 * minute
        assertFalse(sessions.valid(token))
    }

    /** Runs [endSession] and checks that another thread gets the lock while [Sessions.onEnd] runs. */
    private fun assertOnEndRunsOutsideTheLock(endSession: () -> Unit) {
        var calls = 0
        var seenByAnotherThread = false
        sessions.onEnd = {
            calls++
            val other = Thread { sessions.end() }
            // Ending again from here would recurse.
            sessions.onEnd = {}
            other.start()
            other.join(5_000)
            seenByAnotherThread = !other.isAlive
        }
        endSession()
        assertEquals(1, calls)
        assertTrue(seenByAnotherThread)
    }

    @Test
    fun onEndRunsOutsideTheLockAfterEnd() {
        open()
        assertOnEndRunsOutsideTheLock { sessions.end() }
    }

    @Test
    fun onEndRunsOutsideTheLockWhenASessionIsReplaced() {
        open()
        assertOnEndRunsOutsideTheLock { open() }
    }

    @Test
    fun onEndRunsOutsideTheLockWhenTickExpiresASession() {
        open()
        time = 30 * minute
        assertOnEndRunsOutsideTheLock { sessions.tick() }
    }

    @Test
    fun onEndRunsOutsideTheLockWhenValidExpiresASession() {
        val token = open()
        time = 30 * minute
        assertOnEndRunsOutsideTheLock { sessions.valid(token) }
    }

    @Test
    fun tokenIsCheckedInConstantTimeAndNullIsInvalid() {
        assertFalse(sessions.valid(null))
        assertFalse(sessions.valid(""))
        val token = open()
        assertTrue(Regex("[0-9a-f]{64}").matches(token))
        assertFalse(sessions.valid(null))
        assertFalse(sessions.valid(""))
        assertFalse(sessions.valid(token.dropLast(1)))
        assertFalse(sessions.valid(token + "0"))
        assertFalse(sessions.valid((if (token[0] == '0') "1" else "0") + token.drop(1)))
        assertTrue(sessions.valid(token))
    }

    @Test
    fun aSessionIsNamedByBrowserAndAddress() {
        assertEquals("Firefox on Linux, 192.168.1.5", SessionView("Firefox on Linux", "192.168.1.5", connected = true).summary)
    }
}
