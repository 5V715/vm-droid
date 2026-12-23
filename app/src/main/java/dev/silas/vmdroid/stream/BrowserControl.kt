package dev.silas.vmdroid.stream

import dev.silas.vmdroid.link.ClipboardSync
import dev.silas.vmdroid.link.InputEvent
import dev.silas.vmdroid.link.InputEvent.Companion.EV_ABS
import dev.silas.vmdroid.link.InputEvent.Companion.EV_KEY
import dev.silas.vmdroid.link.InputEvent.Companion.EV_REL
import dev.silas.vmdroid.link.Protocol
import dev.silas.vmdroid.link.utf8
import dev.silas.vmdroid.vm.DisplayMode
import java.nio.ByteBuffer

/**
 * What the browser may do to Linux: type, move the pointer, say how large its window is and whether its
 * microphone is on, and share the clipboard.
 *
 * The browser is not trusted. A message is checked completely before any of it is used, and only the
 * types in [onMessage] get through at all, so the page cannot shut Linux down, for example.
 *
 * Safe from any thread, since [schedule] may use another one than the connection.
 */
class BrowserControl(
    private val clipboard: ClipboardSync,
    private val mic: MicIn,
    /** Hands a message to the guest without waiting. False if it did not take it. */
    private val send: (Int, ByteArray) -> Boolean,
    private val setDisplay: (DisplayMode) -> Unit,
    /** The largest width and height that the settings allow. */
    private val limits: () -> Pair<Int, Int>,
    /** Milliseconds of a clock that never goes back. */
    private val now: () -> Long,
    private val schedule: (delayMs: Long, action: () -> Unit) -> Unit,
    private val log: (String) -> Unit,
) : ControlBridge {
    /** A key or button that is down, on the device that messages of [type] go to. */
    private data class Held(val type: Int, val code: Int)

    private class WindowSize(val width: Int, val height: Int)

    /** Everything about one connection. A timer of an earlier one finds that it is not [current]. */
    private class Session {
        var held: Set<Held> = emptySet()
        var sizeAppliedAt: Long? = null

        /** Waits for its turn. There is a timer exactly while this is set. */
        var pendingSize: WindowSize? = null
        val drops = mutableMapOf<String, Int>()
        val assembly = ClipboardAssembly()
    }

    private var current: Session? = null

    @Synchronized
    override fun onOpen(micWanted: (Boolean) -> Unit, sendToBrowser: (ByteArray) -> Unit) {
        current = Session()
        clipboard.connect { text -> ClipboardParts.forBrowser(text).forEach(sendToBrowser) }
        mic.connect(micWanted)
    }

    @Synchronized
    override fun onMessage(data: ByteArray) {
        val session = current ?: return
        val problem = when (val payload = BrowserMessages.payload(data)) {
            null -> "a wrong length"
            else -> when (val type = data[0].toInt()) {
                Protocol.INPUT, Protocol.ABS_INPUT -> input(session, type, payload)
                Protocol.TEXT -> text(payload)
                Protocol.SIZE -> size(session, payload)
                Protocol.CLIPBOARD -> clipboardText(payload)
                Protocol.CLIPBOARD_BEGIN -> session.assembly.begin(payload)
                Protocol.CLIPBOARD_PART -> session.assembly.part(payload)
                Protocol.CLIPBOARD_END -> session.assembly.end(payload, clipboard::fromBrowser)
                Protocol.MIC_STATE -> micState(payload)
                else -> "a type that is not allowed"
            }
        }
        // Counted, and logged at the end: a line for each would let the page fill the log.
        if (problem != null) session.drops.merge(problem, 1, Int::plus)
    }

    @Synchronized
    override fun onClose() {
        val session = current ?: return
        current = null
        clipboard.disconnect()
        mic.disconnect()
        // Otherwise a key that was down when the browser vanished would repeat forever.
        val refused = letGo(session.held)
        if (refused.isNotEmpty()) {
            log("Linux did not take the release of ${refused.size} held keys, trying again")
            letGoLater(refused, RELEASE_TRIES)
        }
        session.drops.forEach { (problem, count) -> log("Dropped from the browser: $count with $problem") }
    }

    /** Returns what the guest did not take. */
    private fun letGo(held: Set<Held>): Set<Held> = held.groupBy { it.type }
        .filterNot { (type, keys) -> send(type, Protocol.input(keys.map { InputEvent(EV_KEY, it.code, 0) })) }
        .values.flatten().toSet()

    private fun letGoLater(held: Set<Held>, tries: Int) {
        if (held.isNotEmpty() && tries > 0) schedule(RELEASE_INTERVAL_MS) { letGoAgain(held, tries - 1) }
    }

    @Synchronized
    private fun letGoAgain(held: Set<Held>, tries: Int) {
        // What a newer connection holds down is its own to release.
        letGoLater(letGo(held - current?.held.orEmpty()), tries)
    }

    // Each of these returns why the message, or a part of it, was dropped.

    private fun input(session: Session, type: Int, payload: ByteArray): String? {
        val events = BrowserMessages.events(type, payload) ?: return "input that is not allowed"
        val held = session.held.toMutableSet()
        val kept = events.filter { event ->
            val key = Held(type, event.code)
            when {
                event.type != EV_KEY -> true
                event.value == 0 -> true.also { held -= key }
                key in held -> true
                held.size >= MAX_HELD -> false
                else -> held.add(key)
            }
        }
        // What did not go out did not happen in Linux either: a key that was to be let go is still down.
        if (kept.isNotEmpty() && send(type, Protocol.input(kept))) session.held = held
        return if (kept.size < events.size) "too many keys down" else null
    }

    private fun text(payload: ByteArray): String? {
        if (!BrowserMessages.isText(payload)) return "text that is too long or not UTF-8"
        send(Protocol.TEXT, payload)
        return null
    }

    private fun clipboardText(payload: ByteArray): String? {
        if (payload.size !in 1..Protocol.CLIPBOARD_LIMIT) return "a clipboard text that is empty or too long"
        clipboard.fromBrowser(utf8(payload) ?: return "a clipboard text that is not UTF-8")
        return null
    }

    /** Only what the browser says: [MicIn] still drops its sound while Linux does not want any. */
    private fun micState(payload: ByteArray): String? {
        if (payload.size != 1 || payload[0] !in 0..1) return "a malformed microphone state"
        mic.browserSends(payload[0].toInt() == 1)
        return null
    }

    /**
     * Linux changes its resolution and starts the presenter again for each size, so while a window is
     * dragged only some are used. The last one always is.
     */
    private fun size(session: Session, payload: ByteArray): String? {
        if (payload.size != 4) return "a malformed size"
        val buffer = ByteBuffer.wrap(payload)
        val size = WindowSize(buffer.short.toInt() and 0xffff, buffer.short.toInt() and 0xffff)
        val timerRuns = session.pendingSize != null
        val wait = session.sizeAppliedAt?.let { it + SIZE_INTERVAL_MS - now() } ?: 0
        when {
            timerRuns -> session.pendingSize = size
            wait <= 0 -> apply(session, size)
            else -> {
                session.pendingSize = size
                schedule(wait) { applyPending(session) }
            }
        }
        return null
    }

    @Synchronized
    private fun applyPending(session: Session) {
        if (session !== current) return
        // Cleared first: if applying fails, a size left here would keep later ones waiting for ever.
        val size = session.pendingSize ?: return
        session.pendingSize = null
        apply(session, size)
    }

    private fun apply(session: Session, size: WindowSize) {
        session.sizeAppliedAt = now()
        val (maxWidth, maxHeight) = limits()
        setDisplay(StreamSize.clamp(size.width, size.height, maxWidth, maxHeight))
    }

    private companion object {
        /** More cannot be pressed by hands. */
        const val MAX_HELD = 64

        /** Two per second. */
        const val SIZE_INTERVAL_MS = 500L

        /** The link to the guest is usually back within a second. */
        const val RELEASE_TRIES = 5
        const val RELEASE_INTERVAL_MS = 200L
    }
}

/** The rules for what the browser may send, see [BrowserControl]. */
private object BrowserMessages {
    private const val HEADER = 5
    private const val EVENT = 8
    private const val MAX_EVENTS = 64
    private const val MAX_TEXT = 4096

    private val KEYS = 1..248
    private val BUTTONS = 0x110..0x112 // left, right, middle
    private val MOVES = setOf(0, 1) // x, y
    private val WHEELS = setOf(8, 6, 11, 12) // vertical, horizontal, and both in 1/120 of a step
    private val AXES = setOf(0, 1) // x, y
    private val POSITIONS = 0..65535

    /** For the guest's keyboard and its mouse that is told how far to move. */
    private fun isRelative(event: InputEvent) = when (event.type) {
        EV_KEY -> (event.code in KEYS || event.code in BUTTONS) && event.value in 0..1
        EV_REL -> event.code in MOVES || event.code in WHEELS
        else -> false
    }

    /** For the guest's pointer that is told where to be. */
    private fun isAbsolute(event: InputEvent) = when (event.type) {
        EV_ABS -> event.code in AXES && event.value in POSITIONS
        EV_KEY -> event.code in BUTTONS && event.value in 0..1
        EV_REL -> event.code in WHEELS
        else -> false
    }

    /** A message is exactly one frame: u8 type, u32 length, and that many bytes. Null if it is not. */
    fun payload(data: ByteArray): ByteArray? {
        if (data.size < HEADER || ByteBuffer.wrap(data).getInt(1) != data.size - HEADER) return null
        return data.copyOfRange(HEADER, data.size)
    }

    /** Null if there are too many or a single one is not allowed. */
    fun events(type: Int, payload: ByteArray): List<InputEvent>? {
        if (payload.size % EVENT != 0 || payload.size > MAX_EVENTS * EVENT) return null
        val buffer = ByteBuffer.wrap(payload)
        val events = List(payload.size / EVENT) {
            InputEvent(buffer.short.toInt() and 0xffff, buffer.short.toInt() and 0xffff, buffer.int)
        }
        return events.takeIf { it.all(if (type == Protocol.ABS_INPUT) ::isAbsolute else ::isRelative) }
    }

    fun isText(payload: ByteArray) = payload.size <= MAX_TEXT && utf8(payload) != null
}
