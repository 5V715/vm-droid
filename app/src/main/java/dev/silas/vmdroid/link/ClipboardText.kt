package dev.silas.vmdroid.link

import java.nio.charset.CharacterCodingException

/** The text, or null if [bytes] are not UTF-8. */
fun utf8(bytes: ByteArray): String? = try {
    bytes.decodeToString(throwOnInvalidSequence = true)
} catch (_: CharacterCodingException) {
    null
}

/** Linux is not trusted: null unless its clipboard text is UTF-8 of a size that a clipboard may have. */
fun guestClipboard(payload: ByteArray): String? = payload.takeIf { it.size <= Protocol.CLIPBOARD_LIMIT }?.let(::utf8)
