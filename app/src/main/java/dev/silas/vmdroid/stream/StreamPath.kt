package dev.silas.vmdroid.stream

import dev.silas.vmdroid.web.LocalNetwork

/**
 * Words for the log about which way the stream takes, for one connection. [now] is in milliseconds. Which addresses
 * the log may name is decided by [network].
 */
internal class StreamPath(private val now: () -> Long, private val network: LocalNetwork) {
    private var said: String? = null
    private var saidAt = 0L
    private var current: String? = null

    /** When the path changed lately. */
    private val changes = ArrayDeque<Long>()
    private var silentUntil: Long? = null

    /** To be asked once a second with the [pair] in use. Returns the line to log, or null. */
    fun update(pair: SelectedPair): String? {
        val now = now()
        val line = describe(pair)
        val changed = current != null && line != current
        current = line
        silentUntil?.let { if (now < it) return null }
        silentUntil = null

        if (changed) changes += now
        while (changes.isNotEmpty() && now - changes.first() > FLAP_WINDOW_MS) changes.removeFirst()
        if (changes.size >= FLAPS) {
            changes.clear()
            silentUntil = now + SILENCE_MS
            return "Stream path keeps changing"
        }
        // Compared with what was said last, so a change that had to wait is not lost, and one that was undone is not said.
        if (line == said || (said != null && now - saidAt < PAUSE_MS)) return null
        said = line
        saidAt = now
        return line
    }

    private fun describe(pair: SelectedPair) =
        listOfNotNull("Stream path:", phone(pair), pair.protocol?.lowercase(), "to", browser(pair.remoteAddress)).joinToString(" ")

    private fun phone(pair: SelectedPair): String {
        val address = pair.localAddress.orEmpty()
        val name = network.interfaceOf(address) ?: return "unknown interface"
        if (network.hiding(address) != null) return "$name (address not shown)"
        val host = if (':' in address) "[$address]" else address
        return "$name $host${pair.localPort?.let { ":$it" }.orEmpty()}"
    }

    /**
     * libwebrtc blanks the address if the browser did not tell it: Chrome gives a name in its place until the page may
     * use the microphone. That must not look like a browser in another network.
     */
    private fun browser(address: String?) =
        if (address.isNullOrEmpty()) "a browser that hides its address" else network.nameable(address) ?: "another network"

    private companion object {
        const val PAUSE_MS = 5_000L

        /** So many changes in this time are no longer a path that settles. */
        const val FLAPS = 4
        const val FLAP_WINDOW_MS = 30_000L
        const val SILENCE_MS = 60_000L
    }
}
