package dev.silas.vmdroid.stream

/**
 * Keeps the phone's addresses on mobile data, a VPN and the VM's own network from the browser. libwebrtc offers
 * those of every interface, and how it sorts interfaces into kinds is not relied on here. [isLocal] gets an
 * address as text, without brackets.
 */
internal class LocalCandidates(private val isLocal: (String) -> Boolean) {
    /**
     * Whether the browser may get [candidate]. What is not understood it does not get. Neither does it get a
     * candidate with a name in place of the address, or of another kind than "host", which has a second address:
     * without servers and without an mDNS responder, libwebrtc is not expected to make any.
     */
    fun allows(candidate: String): Boolean {
        val parts = parts(candidate) ?: return false
        return parts[7] == "host" && "raddr" !in parts && isLocal(parts[4])
    }

    /** [sdp] without the candidates that are not allowed. Usually it has none: they are found later. */
    fun filter(sdp: String): String = sdp.split("\n")
        .filter { line -> !line.startsWith(ATTRIBUTE) || allows(line.removePrefix("a=").trimEnd()) }
        .joinToString("\n")

    companion object {
        private const val ATTRIBUTE = "a=candidate:"

        /** Of `candidate:… 1 udp … 192.168.1.5 46154 typ host …`: the address is the fifth. Null if it is not that. */
        fun parts(candidate: String): List<String>? =
            candidate.split(' ').takeIf { it.size >= 8 && it[0].startsWith("candidate:") && it[6] == "typ" }
    }
}
