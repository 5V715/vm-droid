package dev.silas.vmdroid.vm

import dev.silas.vmdroid.stream.ControlBridge

/**
 * Lets only the newest of several holders act. The [VmController] is shared by all runs, and a stream that hung at
 * the end of one run is left behind: when it wakes up, it must not switch off the display of the next.
 */
internal class Turns {
    @Volatile
    private var current: Turn? = null

    /** From now on the earlier ones are ignored. */
    @Synchronized
    fun take(): Turn = Turn().also { current = it }

    inner class Turn {
        /** Whether there is no newer one. That can change at once, see [act]. */
        val isCurrent get() = current === this

        /** Runs [action], or returns [otherwise] if there is a newer one, which cannot begin meanwhile. [action] must not wait. */
        fun <T> act(otherwise: T, action: () -> T): T = synchronized(this@Turns) { if (isCurrent) action() else otherwise }
    }
}

/**
 * Passes on to [bridge] while it is the [turn]'s. Not with [Turns.Turn.act]: the bridge has a lock of its own, under
 * which it calls things that use that.
 */
internal class TurnBridge(private val turn: Turns.Turn, private val bridge: ControlBridge) : ControlBridge {
    override fun onOpen(micWanted: (Boolean) -> Unit, guestText: (String?) -> Unit) {
        if (turn.isCurrent) bridge.onOpen(micWanted, guestText)
    }

    override fun onMessage(data: ByteArray) {
        if (turn.isCurrent) bridge.onMessage(data)
    }

    override fun onClose() {
        if (turn.isCurrent) bridge.onClose()
    }
}
