package dev.silas.vmdroid.stream

import dev.silas.vmdroid.link.Protocol
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

/**
 * A clipboard text can be larger than one message on the data channel should be, so it then goes in
 * parts: BEGIN with the length of the whole text in bytes, the PARTs, END. web/src/clipboard.ts does the
 * same for the page.
 */
object ClipboardParts {
    /** The text, or null if [bytes] are not UTF-8. */
    fun utf8(bytes: ByteArray): String? = try {
        bytes.decodeToString(throwOnInvalidSequence = true)
    } catch (_: CharacterCodingException) {
        null
    }

    /** Linux's text as messages for the browser. */
    fun forBrowser(text: String): List<ByteArray> {
        val bytes = text.encodeToByteArray()
        if (bytes.size <= Protocol.CLIPBOARD_PART_SIZE) return listOf(Protocol.encode(Protocol.GUEST_CLIPBOARD, bytes))
        val begin = Protocol.encode(Protocol.GUEST_CLIPBOARD_BEGIN, ByteBuffer.allocate(4).putInt(bytes.size).array())
        val parts = (bytes.indices step Protocol.CLIPBOARD_PART_SIZE).map {
            val end = minOf(it + Protocol.CLIPBOARD_PART_SIZE, bytes.size)
            Protocol.encode(Protocol.GUEST_CLIPBOARD_PART, bytes.copyOfRange(it, end))
        }
        return listOf(begin) + parts + Protocol.encode(Protocol.GUEST_CLIPBOARD_END)
    }
}

/**
 * Puts the browser's parts together. It trusts none of them: the announced length is checked before
 * anything is allocated, and a text with something wrong in it is dropped as a whole.
 *
 * The results say why something was dropped, or null.
 */
class ClipboardAssembly {
    private var buffer: ByteArray? = null
    private var filled = 0

    /** The rest of a dropped text is ignored without a further word. */
    private var dropped = false

    /** Also discards an unfinished text. */
    fun begin(payload: ByteArray): String? {
        reset()
        if (payload.size != 4) return drop("a malformed clipboard announcement")
        val length = ByteBuffer.wrap(payload).int
        if (length !in 1..Protocol.CLIPBOARD_LIMIT) return drop("a clipboard text that is empty or too long")
        buffer = ByteArray(length)
        return null
    }

    fun part(payload: ByteArray): String? {
        if (dropped) return null
        val target = buffer ?: return drop(NOT_BEGUN)
        if (payload.size > Protocol.CLIPBOARD_PART_SIZE || payload.size > target.size - filled) {
            return drop("a clipboard part that does not fit")
        }
        payload.copyInto(target, filled)
        filled += payload.size
        return null
    }

    /** [onText] gets the whole text. */
    fun end(payload: ByteArray, onText: (String) -> Unit): String? {
        val ignored = dropped
        val target = buffer
        val complete = payload.isEmpty() && filled == target?.size
        reset()
        if (ignored) return null
        if (target == null) return NOT_BEGUN
        if (!complete) return "an incomplete clipboard text"
        onText(ClipboardParts.utf8(target) ?: return "a clipboard text that is not UTF-8")
        return null
    }

    private fun reset() {
        buffer = null
        filled = 0
        dropped = false
    }

    private fun drop(problem: String): String {
        reset()
        dropped = true
        return problem
    }

    private companion object {
        const val NOT_BEGUN = "clipboard parts without a beginning"
    }
}
