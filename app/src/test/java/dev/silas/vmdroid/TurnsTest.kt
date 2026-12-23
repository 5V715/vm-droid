package dev.silas.vmdroid

import dev.silas.vmdroid.stream.ControlBridge
import dev.silas.vmdroid.vm.TurnBridge
import dev.silas.vmdroid.vm.Turns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnsTest {
    private val turns = Turns()
    private val calls = mutableListOf<String>()

    private fun bridge(name: String) = object : ControlBridge {
        override fun onOpen(micWanted: (Boolean) -> Unit, guestText: (String?) -> Unit) {
            calls += "$name open"
        }

        override fun onMessage(data: ByteArray) {
            calls += "$name message"
        }

        override fun onClose() {
            calls += "$name close"
        }
    }

    /** As when a stream that hung at the end of one run wakes up in the next. */
    @Test
    fun onlyTheNewestActs() {
        val old = turns.take()
        assertTrue(old.act(false) { calls.add("old display") })
        val new = turns.take()
        assertFalse("ignored", old.act(false) { calls.add("old display again") })
        assertTrue(new.act(false) { calls.add("new display") })
        assertEquals(listOf("old display", "new display"), calls)
    }

    @Test
    fun aLateCloseDoesNotReachTheNextRunsBridge() {
        val old = TurnBridge(turns.take(), bridge("old"))
        old.onOpen({}, {})
        old.onMessage(ByteArray(1))
        val new = TurnBridge(turns.take(), bridge("new"))
        new.onOpen({}, {})
        old.onMessage(ByteArray(1))
        old.onClose()
        old.onOpen({}, {})
        new.onClose()
        assertEquals(listOf("old open", "old message", "new open", "new close"), calls)
    }

    /** The end of a run that no other has followed yet must still release keys and switch the display off. */
    @Test
    fun theLastOneActsUntilThereIsAnother() {
        val bridge = TurnBridge(turns.take(), bridge("only"))
        bridge.onClose()
        assertEquals(listOf("only close"), calls)
    }
}
