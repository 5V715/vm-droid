package dev.silas.vmdroid

import dev.silas.vmdroid.vm.BootEnd
import dev.silas.vmdroid.vm.ConsoleLine
import dev.silas.vmdroid.vm.ConsoleLines
import dev.silas.vmdroid.vm.LinuxEnd
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.SequenceInputStream

/** The guest is not trusted: what it prints must not fill the app's memory. */
class ConsoleLinesTest {
    private val powerOff = "[   12.345678] reboot: Power down"

    private fun lines(input: InputStream) = buildList { ConsoleLines(input).forEach(::add) }
    private fun lines(text: String) = lines(text.byteInputStream())
    private fun end(text: String) = BootEnd().also { ConsoleLines(text.byteInputStream()).forEach(it::console) }.linux

    /** [size] bytes that exist only while they are read. */
    private fun endless(size: Int) = object : InputStream() {
        private var left = size
        override fun read(): Int = if (left-- > 0) 'x'.code else -1
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val count = minOf(left, length)
            if (count <= 0) return -1
            buffer.fill('x'.code.toByte(), offset, offset + count)
            left -= count
            return count
        }
    }

    @Test
    fun aLineWithoutAnEndTakesNoMoreMemoryThanTheLimit() {
        val console = ConsoleLines(SequenceInputStream(endless(10 * 1024 * 1024), "tail\nnext\n".byteInputStream()))
        val found = mutableListOf<ConsoleLine>()
        console.forEach(found::add)
        assertEquals(listOf(ConsoleLine("x".repeat(4096), isCut = true), ConsoleLine("next")), found)
        assertTrue("${console.held}", console.held <= 2 * ConsoleLines.MAX_LINE)
    }

    @Test
    fun onlyWhatIsLongerThanTheLimitIsCut() {
        val full = "x".repeat(4096)
        for (lineEnd in listOf("\n", "\r\n", "")) assertEquals(listOf(ConsoleLine(full)), lines(full + lineEnd))
        assertEquals(listOf(ConsoleLine(full, isCut = true)), lines(full + "y\n"))
        assertEquals(listOf(ConsoleLine(full, isCut = true)), lines("$full\ry\n"))
        assertEquals("one more, however it ends", listOf(ConsoleLine(full, isCut = true)), lines("$full\r\r\n"))
    }

    @Test
    fun linesEndWithALineFeedAndMayHaveACarriageReturnBefore() {
        assertEquals(listOf("one", "", "two", "", "three").map { ConsoleLine(it) }, lines("one\r\n\r\ntwo\n\nthree\n"))
    }

    @Test
    fun aCarriageReturnAloneEndsNothing() {
        assertEquals(listOf("a\rb", "\rc", "d\r").map { ConsoleLine(it) }, lines("a\rb\n\rc\r\nd\r\r\n"))
    }

    @Test
    fun anUnfinishedLineComesAtTheEnd() {
        assertEquals(listOf("one", "tw").map { ConsoleLine(it) }, lines("one\ntw"))
        assertEquals(listOf(ConsoleLine("tw\r")), lines("tw\r"))
        assertEquals(listOf(ConsoleLine("x".repeat(4096), isCut = true)), lines(endless(5_000)))
        assertEquals(emptyList<ConsoleLine>(), lines(""))
    }

    /** A character may come in two reads, and what is no UTF-8 must not stop the reading. */
    @Test
    fun textIsUtf8() {
        val split = SequenceInputStream(ByteArrayInputStream(byteArrayOf(0xc3.toByte())), ByteArrayInputStream(byteArrayOf(0xa4.toByte(), 10)))
        assertEquals(listOf(ConsoleLine("ä")), lines(split))
        assertEquals(listOf(ConsoleLine("\ufffdA")), lines(ByteArrayInputStream(byteArrayOf(0xff.toByte(), 65, 10))))
    }

    @Test
    fun theKernelsLastLineIsFoundAmongTheOthers() {
        assertEquals(LinuxEnd.POWER_OFF, end("something\r\n$powerOff\r\n"))
        assertEquals(LinuxEnd.POWER_OFF, end("$powerOff\n"))
        assertEquals(LinuxEnd.POWER_OFF, end("Debian GNU/Linux 13 vm-droid ttyS0\r\n\r\nvm-droid login: $powerOff\r\n"))
        assertNull(end("$powerOff\rx\n"))
        assertNull("cut", end(powerOff + " ".repeat(5_000) + "\n"))
        assertNull("the rest of a cut line", end("x".repeat(4096) + powerOff + "\n"))
        assertEquals("after a cut line", LinuxEnd.POWER_OFF, end("x".repeat(9_000) + "\n$powerOff\n"))
    }

    @Test
    fun theLogSaysWhatWasCut() {
        assertEquals("short", ConsoleLine("short").forLog(10))
        assertEquals("abcdefghij", ConsoleLine("abcdefghij").forLog(10))
        assertEquals("abcdefghij [cut]", ConsoleLine("abcdefghijk").forLog(10))
        assertEquals("ab [cut]", ConsoleLine("ab", isCut = true).forLog(10))
        assertEquals("one line", ConsoleLine("\u001b[31mone\r line\u0000 ").forLog(10))
        assertEquals("a login:", ConsoleLine("a login: \u001b[!p\u001b]104\u0007\u001b[?7h\u001b[1G\u001b[0J").forLog(20))
        assertEquals("ab", ConsoleLine("a\u001b]0;title\u001b\\b").forLog(10))
        assertEquals("an open one hides nothing", "a]0;title", ConsoleLine("a\u001b]0;title").forLog(10))
        assertEquals("nor one without an end in sight", 10 + " [cut]".length, ConsoleLine("\u001b]" + "x".repeat(4_000) + "\u0007").forLog(10).length)
        assertEquals("nothing to show", "", ConsoleLine("\r\u001b[0m").forLog(10))
    }
}
