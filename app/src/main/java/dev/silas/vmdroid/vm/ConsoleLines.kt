package dev.silas.vmdroid.vm

import dev.silas.vmdroid.link.plainLine
import java.io.InputStream

/** A line as the guest printed it, without its line break. If it [isCut], there was more of it. */
data class ConsoleLine(val text: String, val isCut: Boolean = false) {
    /** One printable line of at most [limit] characters, with a mark behind it if something is missing. */
    fun forLog(limit: Int): String {
        val clean = plainLine(text, ConsoleLines.MAX_LINE)
        return if (clean.isNotEmpty() && (isCut || clean.length > limit)) "${clean.take(limit)} [cut]" else clean
    }
}

/**
 * Reads what the VM prints, line by line. The guest decides what that is, so a line that never ends takes no more
 * memory than any other: what is beyond [MAX_LINE] characters is dropped up to the next line feed.
 *
 * Only a line feed ends a line, with or without a carriage return before it. A carriage return alone stays a part
 * of the line: otherwise a program whose output has a prefix could print a line that seems to have none.
 */
class ConsoleLines(input: InputStream) {
    // Has a small buffer of its own, of a fixed size.
    private val reader = input.reader()
    private val chunk = CharArray(MAX_LINE)
    private val line = CharArray(MAX_LINE)
    private var length = 0
    private var isCut = false

    /** A carriage return that may belong to the line break. */
    private var isReturnOpen = false

    /** How many characters this can hold at once. */
    internal val held get() = chunk.size + line.size

    /** Returns at the end of the stream. A line that is not finished then comes all the same. */
    fun forEach(onLine: (ConsoleLine) -> Unit) {
        while (true) {
            val count = reader.read(chunk)
            if (count < 0) break
            for (index in 0 until count) {
                val character = chunk[index]
                if (character == '\n') {
                    onLine(take())
                    continue
                }
                if (isReturnOpen) keep('\r')
                isReturnOpen = character == '\r'
                if (!isReturnOpen) keep(character)
            }
        }
        if (isReturnOpen) keep('\r')
        if (length > 0) onLine(take())
    }

    private fun keep(character: Char) {
        if (length < line.size) line[length++] = character else isCut = true
    }

    private fun take() = ConsoleLine(line.concatToString(0, length), isCut).also {
        length = 0
        isCut = false
        isReturnOpen = false
    }

    companion object {
        const val MAX_LINE = 4096
    }
}
