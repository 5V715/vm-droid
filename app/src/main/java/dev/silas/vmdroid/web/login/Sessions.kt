package dev.silas.vmdroid.web.login

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.HexFormat

/**
 * The logged-in browser, as the phone shows it. Deliberately not a data class: a new login from the
 * same browser and address must differ from the old one, or the flow would not report it.
 */
class SessionView(val browser: String, val address: String, val connected: Boolean) {
    /** For the person. */
    val summary get() = "$browser, $address"
}

/**
 * The one session there can be. It ends with a new login, with [end], or after 30 minutes without a
 * connected browser; every way changes [current] and calls [onEnd] once.
 *
 * [now] is in milliseconds and must not jump, so not the wall clock. Safe to call from any thread.
 */
class Sessions(private val random: SecureRandom, private val now: () -> Long) {
    private class Session(val token: ByteArray, var idleSince: Long)

    private var session: Session? = null
    private val state = MutableStateFlow<SessionView?>(null)

    val current: StateFlow<SessionView?> = state.asStateFlow()

    /** Called without the lock held, on the thread that ended the session. */
    @Volatile
    var onEnd: () -> Unit = {}

    /** Ends the previous session and returns the new one's token. */
    fun open(browser: String, address: String): String {
        val token = HexFormat.of().formatHex(ByteArray(TOKEN_BYTES).also(random::nextBytes))
        val replaced = synchronized(this) {
            val replaced = session != null
            session = Session(token.toByteArray(), idleSince = now())
            state.value = SessionView(browser, address, connected = false)
            replaced
        }
        if (replaced) onEnd()
        return token
    }

    fun valid(token: String?): Boolean {
        tick()
        if (token == null) return false
        return synchronized(this) { matching(token) != null }
    }

    /**
     * Whether the session's browser is connected; while it is not, the session is idle. Returns
     * false, changing nothing, unless [token] is the current session's: a replaced browser's late
     * connect or disconnect must not touch the new one.
     */
    fun setConnected(token: String, connected: Boolean): Boolean {
        // A browser that comes back too late must not revive the session.
        tick()
        return synchronized(this) {
            val session = matching(token)
            val view = state.value
            if (session == null || view == null) return false
            if (view.connected != connected) {
                if (!connected) session.idleSince = now()
                state.value = SessionView(view.browser, view.address, connected)
            }
            true
        }
    }

    fun end() {
        if (synchronized(this) { remove() }) onEnd()
    }

    /** Call once a second. */
    fun tick() {
        val expired = synchronized(this) {
            val session = session
            val idle = session != null && state.value?.connected == false && now() - session.idleSince >= IDLE_MS
            idle && remove()
        }
        if (expired) onEnd()
    }

    /** Call with the lock held. The session, if [token] is its token. */
    private fun matching(token: String): Session? =
        session?.takeIf { MessageDigest.isEqual(token.toByteArray(), it.token) }

    /** Call with the lock held. Whether there was a session. */
    private fun remove(): Boolean {
        if (session == null) return false
        session = null
        state.value = null
        return true
    }

    private companion object {
        const val TOKEN_BYTES = 32
        const val IDLE_MS = 30 * 60_000L
    }
}
