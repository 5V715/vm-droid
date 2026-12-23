package dev.silas.vmdroid.link

/**
 * What a terminal takes as a command: `ESC [` with parameters and one letter or sign, such as a colour, and `ESC ]`
 * with a text up to BEL or `ESC \`, such as a window title. Both only up to a length that real ones do not reach.
 */
private val ANSI = Regex("\u001b\\[[0-?]{0,64}[ -/]{0,8}[@-~]|\u001b\\][^\u0007\u001b]{0,1024}(?:\u0007|\u001b\\\\)")

/** Besides letters and signs these can break a line, hide a part of it or turn its direction round. */
private val INVISIBLE = setOf(
    CharCategory.CONTROL, CharCategory.FORMAT, CharCategory.LINE_SEPARATOR, CharCategory.PARAGRAPH_SEPARATOR,
)

/** One printable line of at most [limit] characters, for the screen and the log, which the guest must not be able to forge. */
fun plainLine(text: String, limit: Int): String =
    text.replace(ANSI, "").filter { it == '\t' || it.category !in INVISIBLE }.trimEnd().take(limit)
