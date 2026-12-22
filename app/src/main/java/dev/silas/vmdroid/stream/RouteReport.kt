package dev.silas.vmdroid.stream

/**
 * Words for the log about whether browser and phone find a way to each other, for one connection. Each
 * method returns the line to log, or null. [now] is in milliseconds. [hiding] gets an address and returns
 * what to write instead, or null if the log may name it.
 */
internal class RouteReport(private val now: () -> Long, private val hiding: (String) -> String?) {
    private val started = now()
    private var offered = 0
    private var hadRoute = false
    private var wasConnected = false
    private var reported = false

    /** [candidate] is an address of this phone, as `candidate:… 1 udp … 192.168.1.5 46154 typ host …`. */
    fun offered(candidate: String): String? {
        val parts = candidate.split(' ')
        if (parts.size < 8 || !parts[0].startsWith("candidate:") || parts[6] != "typ") return null
        if (++offered > MAX_ADDRESSES) return null
        hiding(parts[4])?.let { return "Stream address offered: $it (address not shown)" }
        val address = if (':' in parts[4]) "[${parts[4]}]" else parts[4]
        return "Stream address offered: $address:${parts[5]} ${parts[2].lowercase()}"
    }

    /** ICE found a pair of addresses that works. The connection over it may still fail, in DTLS for one. */
    fun iceConnected() {
        hadRoute = true
    }

    fun connected() {
        wasConnected = true
    }

    /** libwebrtc has no pair of addresses left to try or keep. */
    fun failed(): String? {
        if (reported) return null
        reported = true
        return when {
            wasConnected -> "Stream connection failed: the browser cannot be reached any more"
            hadRoute -> "Stream connection failed after the route was found"
            else -> "Stream connection failed: no route between browser and phone"
        }
    }

    /** The page gives up after 15 s, which is before libwebrtc does. One that is reloaded sooner is no failure. */
    fun closed(): String? = if (wasConnected || now() - started < GIVE_UP_MS) null else failed()

    private companion object {
        const val MAX_ADDRESSES = 16
        const val GIVE_UP_MS = 10_000L
    }
}
