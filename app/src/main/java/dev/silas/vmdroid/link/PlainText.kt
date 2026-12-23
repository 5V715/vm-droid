package dev.silas.vmdroid.link

private val ANSI = Regex("\u001b\\[[0-9;?]*[A-Za-z]")

/** Besides letters and signs these can break a line, hide a part of it or turn its direction round. */
private val INVISIBLE = setOf(
    CharCategory.CONTROL, CharCategory.FORMAT, CharCategory.LINE_SEPARATOR, CharCategory.PARAGRAPH_SEPARATOR,
)

/** One printable line of at most [limit] characters, for the screen and the log, which the guest must not be able to forge. */
fun plainLine(text: String, limit: Int): String =
    text.replace(ANSI, "").filter { it == '\t' || it.category !in INVISIBLE }.trimEnd().take(limit)
