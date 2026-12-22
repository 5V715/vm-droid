package dev.silas.vmdroid

import dev.silas.vmdroid.web.login.CodeAnswer
import dev.silas.vmdroid.web.login.Codes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

class CodesTest {
    private var time = 0L
    private val codes = Codes(SecureRandom()) { time }

    private val code get() = codes.current.value.code

    /** A well-formed code that is not the current one. */
    private fun wrong() = ((code.toInt() + 1) % 1_000_000).toString().padStart(6, '0')

    private fun guessWrong(times: Int) = repeat(times) { assertEquals(CodeAnswer.Wrong, codes.check(wrong())) }

    @Test
    fun codeIsSixDigitsAndChangesAfterUse() {
        val first = code
        assertTrue(Regex("[0-9]{6}").matches(first))
        assertEquals(CodeAnswer.Accepted, codes.check(first))
        assertNotEquals(first, code)
        assertEquals(CodeAnswer.Wrong, codes.check(first))
    }

    @Test
    fun codeExpiresAfterSixtySeconds() {
        val old = code
        assertEquals(60_000L, codes.current.value.validUntil)
        time = 59_999
        codes.tick()
        assertEquals(old, code)
        time = 60_000
        assertEquals(CodeAnswer.Wrong, codes.check(old))
        assertNotEquals(old, code)
        assertEquals(120_000L, codes.current.value.validUntil)
    }

    @Test
    fun tickReplacesAnExpiredCode() {
        val old = code
        time = 60_000
        codes.tick()
        assertNotEquals(old, code)
        assertEquals(120_000L, codes.current.value.validUntil)
    }

    @Test
    fun threeWrongAttemptsReplaceTheCode() {
        val first = code
        guessWrong(2)
        assertEquals(first, code)
        guessWrong(1)
        assertNotEquals(first, code)
        // The new code gets three attempts of its own.
        val second = code
        guessWrong(2)
        assertEquals(second, code)
    }

    @Test
    fun tenWrongAttemptsBlockUntilAllowed() {
        guessWrong(9)
        assertFalse(codes.current.value.blocked)
        guessWrong(1)
        assertTrue(codes.current.value.blocked)
        val shown = code
        assertEquals(CodeAnswer.Blocked, codes.check(shown))
        time = 600_000
        codes.tick()
        assertTrue(codes.current.value.blocked)
        assertEquals(CodeAnswer.Blocked, codes.check(code))

        codes.allowAgain()
        assertFalse(codes.current.value.blocked)
        assertNotEquals(shown, code)
        assertEquals(660_000L, codes.current.value.validUntil)
        // The count starts again.
        guessWrong(9)
        assertEquals(CodeAnswer.Accepted, codes.check(code))
    }

    @Test
    fun acceptedCodeResetsTheCount() {
        guessWrong(9)
        assertEquals(CodeAnswer.Accepted, codes.check(code))
        guessWrong(9)
        assertFalse(codes.current.value.blocked)
    }

    @Test
    fun expiryDoesNotResetTheCount() {
        guessWrong(9)
        time = 60_000
        codes.tick()
        guessWrong(1)
        assertTrue(codes.current.value.blocked)
    }

    @Test
    fun allowAgainDoesNothingWhenNotBlocked() {
        val first = code
        guessWrong(2)
        codes.allowAgain()
        assertEquals(first, code)
        guessWrong(1)
        assertNotEquals(first, code)
    }

    @Test
    fun malformedDoesNotCount() {
        val first = code
        guessWrong(2)
        repeat(20) {
            for (typed in listOf("abc", "", "12345", "1234567", "12345a", "-12345", "１２３４５６", "123\t456")) {
                assertEquals(CodeAnswer.Malformed, codes.check(typed))
            }
        }
        assertEquals(first, code)
        assertFalse(codes.current.value.blocked)
        assertEquals(CodeAnswer.Accepted, codes.check(" ${first.chunked(2).joinToString(" ")} "))
    }

    @Test
    fun hugeInputIsMalformedWithoutCounting() {
        val first = code
        // Right but for its length, so only the length can reject it.
        val padded = first + " ".repeat(27)
        repeat(20) {
            assertEquals(CodeAnswer.Malformed, codes.check(padded))
            assertEquals(CodeAnswer.Malformed, codes.check("1".repeat(1_000_000)))
        }
        assertEquals(first, code)
        assertFalse(codes.current.value.blocked)
        assertEquals(CodeAnswer.Accepted, codes.check(first + " ".repeat(26)))
    }
}
