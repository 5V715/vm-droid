package dev.silas.vmdroid.web.login

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.MessageDigest
import java.security.SecureRandom

/** What the phone shows. [validUntil] is on the clock of [Codes]; a [blocked] code is not accepted. */
data class CodeView(val code: String, val validUntil: Long, val blocked: Boolean)

enum class CodeAnswer { Accepted, Wrong, Malformed, Blocked }

/**
 * The one-time code a browser logs in with. Six digits are only safe because guessing is limited:
 * a code lasts 60 seconds, one login or 3 wrong attempts, and 10 wrong attempts in a row stop all
 * logins until someone holding the phone calls [allowAgain].
 *
 * [now] is in milliseconds and must not jump, so not the wall clock. Safe to call from any thread.
 */
class Codes(private val random: SecureRandom, private val now: () -> Long) {
    private var wrongForCode = 0
    private var wrongInRow = 0
    private val state = MutableStateFlow(CodeView(newCode(), now() + LIFETIME_MS, blocked = false))

    val current: StateFlow<CodeView> = state.asStateFlow()

    /** Spaces in [typed] are ignored. The attempt that causes the block still answers [CodeAnswer.Wrong]. */
    fun check(typed: String): CodeAnswer {
        // It comes from the browser at any length, so it is not worked through, let alone under the lock.
        if (typed.length > MAX_TYPED) return CodeAnswer.Malformed
        return checkShort(typed)
    }

    private fun checkShort(typed: String): CodeAnswer = synchronized(this) {
        if (state.value.blocked) return CodeAnswer.Blocked
        val digits = typed.replace(" ", "")
        if (digits.length != DIGITS || digits.any { it !in '0'..'9' }) return CodeAnswer.Malformed
        // The tick may be late.
        replaceIfExpired()
        if (MessageDigest.isEqual(digits.toByteArray(), state.value.code.toByteArray())) {
            wrongInRow = 0
            replace()
            return CodeAnswer.Accepted
        }
        wrongForCode++
        wrongInRow++
        if (wrongInRow >= MAX_WRONG_IN_ROW) {
            state.value = state.value.copy(blocked = true)
        } else if (wrongForCode >= MAX_WRONG_PER_CODE) {
            replace()
        }
        CodeAnswer.Wrong
    }

    /** Lifts the block and makes a new code. Does nothing when not blocked. */
    fun allowAgain() = synchronized(this) {
        if (!state.value.blocked) return
        wrongInRow = 0
        replace()
    }

    /** Call once a second. */
    fun tick() = synchronized(this) {
        if (!state.value.blocked) replaceIfExpired()
    }

    private fun replaceIfExpired() {
        if (now() >= state.value.validUntil) replace()
    }

    private fun replace() {
        wrongForCode = 0
        val old = state.value.code
        var code = newCode()
        // A used or guessed-at code must not come straight back.
        while (code == old) code = newCode()
        state.value = CodeView(code, now() + LIFETIME_MS, blocked = false)
    }

    private fun newCode() = random.nextInt(1_000_000).toString().padStart(DIGITS, '0')

    private companion object {
        const val DIGITS = 6
        const val MAX_TYPED = 32
        const val LIFETIME_MS = 60_000L
        const val MAX_WRONG_PER_CODE = 3
        const val MAX_WRONG_IN_ROW = 10
    }
}
