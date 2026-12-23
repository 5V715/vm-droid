package dev.silas.vmdroid

import dev.silas.vmdroid.avf.AvfException
import dev.silas.vmdroid.link.LinkLines
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.EOFException
import java.io.IOException

class LinkLinesTest {
    private val log = mutableListOf<String>()
    private var time = 0L
    private val lines = LinkLines("sound", log::add) { time }

    private fun fail(message: String) = lines.failed(IOException(message))

    @Test
    fun aProblemIsOneLine() {
        // As Android 17 says it.
        fail("connectVsock failed: android.os.ServiceSpecificException: Failed to connect\n\nCaused by:\n    Connection reset (code -1)")
        assertEquals(listOf("no sound: connectVsock failed: android.os.ServiceSpecificException: Failed to connect"), log)
    }

    @Test
    fun aProblemWithoutAMessageIsNamedByItsClass() {
        lines.failed(EOFException())
        time += 30_000
        lines.failed(IOException("\n"))
        assertEquals(listOf("no sound: java.io.EOFException", "no sound: java.io.IOException"), log)
    }

    @Test
    fun aProblemThatNobodyExpectedIsNamedByItsClassToo() {
        lines.failed(IllegalStateException("x\ny"))
        time += 30_000
        lines.failed(AvfException("connectVsock failed: y"))
        assertEquals(listOf("no sound: IllegalStateException: x", "no sound: connectVsock failed: y"), log)
    }

    @Test
    fun afterTheFirstProblemThereIsAtMostOneLineIn30Seconds() {
        for (second in 0..89) {
            time = second * 1000L
            fail("problem $second")
        }
        assertEquals(listOf("no sound: problem 0", "no sound: problem 30", "no sound: problem 60"), log)
    }

    @Test
    fun theSameProblemIsNotRepeated() {
        for (second in 0..89) {
            time = second * 1000L
            fail("nobody there")
        }
        assertEquals(listOf("no sound: nobody there"), log)
    }

    @Test
    fun aNewConnectionStartsAgain() {
        lines.connected()
        lines.connected()
        fail("one")
        fail("two")
        lines.connected()
        fail("two")
        assertEquals(listOf("sound is connected", "no sound: one", "sound is connected", "no sound: two"), log)
    }

    @Test
    fun aGuestThatKeepsReconnectingDoesNotFillTheLog() {
        repeat(20) {
            // Another boot does not begin a new count.
            if (it % 3 == 0) lines.begin()
            lines.connected()
            time += 1000
            fail("the guest closed it")
            time += 60_000
            fail("nobody there")
        }
        val round = listOf("sound is connected", "no sound: the guest closed it", "no sound: nobody there")
        val more = "Linux keeps losing the sound's connection; further lines of this kind are left out"
        assertEquals(List(5) { round }.flatten().dropLast(1) + more, log)
    }

    @Test
    fun onlyLostConnectionsCount() {
        repeat(20) {
            fail("problem $it")
            time += 30_000
        }
        lines.connected()
        assertEquals(List(20) { "no sound: problem $it" } + "sound is connected", log)
    }

    @Test
    fun theSharedFolderHasLinesOfItsOwn() {
        val folder = LinkLines("shared folder", log::add) { time }
        repeat(6) {
            lines.connected()
            folder.connected()
            folder.failed(IOException("the guest closed it\nCaused by: x"))
            time += 30_000
        }
        val round = listOf("shared folder is connected", "no shared folder: the guest closed it")
        val more = "Linux keeps losing the shared folder's connection; further lines of this kind are left out"
        assertEquals(listOf("sound is connected") + List(5) { round }.flatten() + more, log)
        fail("only the shared folder's lines are used up")
        assertEquals("no sound: only the shared folder's lines are used up", log.last())
    }
}
