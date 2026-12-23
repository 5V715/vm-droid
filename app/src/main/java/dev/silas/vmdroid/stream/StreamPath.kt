package dev.silas.vmdroid.stream

import dev.silas.vmdroid.web.Addresses

/**
 * Words for the log about which way the stream takes, for one connection. [now] is in milliseconds. [interfaces] gives
 * those of the phone, by which [Addresses] decides which addresses the log may name.
 */
internal class StreamPath(private val now: () -> Long, private val interfaces: () -> List<Addresses.Interface>) {
    private var said: String? = null
    private var saidAt = 0L
    private var current: String? = null

    /** When the path changed lately. */
    private val changes = ArrayDeque<Long>()
    private var silentUntil: Long? = null

    /** To be asked once a second with the [pair] in use. Returns the line to log, or null. */
    fun update(pair: SelectedPair): String? {
        val now = now()
        // Read once, so that all of the line goes by the same.
        val line = describe(pair, interfaces())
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

    private fun describe(pair: SelectedPair, all: List<Addresses.Interface>): String {
        // Through a VPN, for one, an address like those on the Wi-Fi is another browser's.
        val elsewhere = !Addresses.isLocal(pair.localAddress.orEmpty(), all)
        val browser = if (elsewhere) ELSEWHERE else browser(pair, all)
        return listOfNotNull("Stream path:", phone(pair, elsewhere, all), pair.protocol?.lowercase(), "to", browser).joinToString(" ")
    }

    private fun phone(pair: SelectedPair, elsewhere: Boolean, all: List<Addresses.Interface>): String {
        val address = pair.localAddress.orEmpty()
        val name = Addresses.interfaceOf(address, all) ?: return "unknown interface"
        if (elsewhere || Addresses.hiding(address, all) != null) return "$name (address not shown)"
        if (!Addresses.isPrivate(address)) return "$name (public address)"
        val host = if (':' in address) "[$address]" else address
        return "$name $host${pair.localPort?.let { ":$it" }.orEmpty()}"
    }

    /**
     * libwebrtc blanks the address if the browser did not tell it: Chrome gives a name in its place until the page may
     * use the microphone. That must not look like a browser in another network.
     */
    private fun browser(pair: SelectedPair, all: List<Addresses.Interface>): String {
        val address = pair.remoteAddress
        if (address.isNullOrEmpty()) return "a browser that hides its address"
        val through = Addresses.interfaceOf(pair.localAddress.orEmpty(), all).orEmpty()
        return Addresses.nameable(address, through, all) ?: ELSEWHERE
    }

    private companion object {
        const val ELSEWHERE = "another network"
        const val PAUSE_MS = 5_000L

        /** So many changes in this time are no longer a path that settles. */
        const val FLAPS = 4
        const val FLAP_WINDOW_MS = 30_000L
        const val SILENCE_MS = 60_000L
    }
}
