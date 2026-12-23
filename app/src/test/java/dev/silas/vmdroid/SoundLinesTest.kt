package dev.silas.vmdroid

import dev.silas.vmdroid.avf.AvfException
import dev.silas.vmdroid.link.SoundLines
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.EOFException
import java.io.IOException

class SoundLinesTest {
    private val log = mutableListOf<String>()
    private var time = 0L
    private val lines = SoundLines(log::add) { time }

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
}
