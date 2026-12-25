package dev.silas.vmdroid

import dev.silas.vmdroid.stream.NoStream
import dev.silas.vmdroid.stream.SignalMessages
import org.junit.Assert.assertEquals
import org.junit.Test

class NoStreamTest {
    private val sent = mutableListOf<String>()
    private val told = SignalMessages.error("The phone cannot start the video stream.")

    @Test
    fun aBrowserThatAsksForTheStreamIsToldOncePerConnection() {
        val stream = NoStream()
        stream.onOpen { sent += it }
        assertEquals("it has not asked yet", emptyList<String>(), sent)
        stream.onMessage("""{"type":"offer"}""")
        stream.onMessage("""{"type":"candidate"}""")
        assertEquals(listOf(told), sent)
        stream.onClose()
        stream.onOpen { sent += it }
        stream.onMessage("anything")
        assertEquals(listOf(told, told), sent)
    }
}
