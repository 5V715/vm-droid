package dev.silas.vmdroid

import dev.silas.vmdroid.stream.LocalCandidates
import dev.silas.vmdroid.web.Addresses
import dev.silas.vmdroid.web.LocalNetwork
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class LocalCandidatesTest {
    private fun network(name: String, vararg addresses: String) =
        Addresses.Interface(name, isUp = true, isLoopback = false, addresses.map(InetAddress::getByName))

    private val phone = listOf(
        network("wlan0", "192.168.1.5", "2001:db8::7"), network("ncm0", "10.72.1.1"),
        network("rmnet_data0", "100.64.0.9", "2001:db8:1::9"), network("tun0", "10.8.0.2"), network("avf_tap_fixed", "192.168.0.1"),
    )
    private val candidates = LocalCandidates { Addresses.isLocal(it, phone) }

    private fun udp(address: String, type: String = "typ host") =
        "candidate:842163049 1 udp 2122260223 $address 46154 $type generation 0 ufrag abcd network-id 1"

    private fun tcp(address: String) = "candidate:1 1 tcp 1518280447 $address 9 typ host tcptype active generation 0"

    @Test
    fun onlyAddressesOfTheLocalNetworkAreAllowed() {
        for (local in listOf("192.168.1.5", "2001:db8::7", "10.72.1.1")) {
            assertTrue(local, candidates.allows(udp(local)))
            assertTrue(local, candidates.allows(tcp(local)))
        }
        for (other in listOf("100.64.0.9", "2001:db8:1::9", "10.8.0.2", "192.168.0.1", "127.0.0.1", "::1", "203.0.113.1")) {
            assertFalse(other, candidates.allows(udp(other)))
            assertFalse(other, candidates.allows(tcp(other)))
        }
    }

    /** A candidate comes once: one that is dropped because the system did not answer just then is lost for good. */
    @Test
    fun interfacesThatCannotBeReadJustNowAreRememberedFromTheLastTime() {
        var now: List<Addresses.Interface>? = null
        val network = LocalNetwork { now }
        val candidates = LocalCandidates(network::isLocal)
        network.refresh()
        assertFalse("never read yet", candidates.allows(udp("192.168.1.5")))
        now = phone
        network.refresh()
        now = null
        network.refresh()
        for (local in listOf("192.168.1.5", "2001:db8::7")) assertTrue(local, candidates.allows(udp(local)))
        assertFalse(candidates.allows(udp("100.64.0.9")))
        assertNull("the log may name it too", network.hiding("192.168.1.5"))
        assertEquals("rmnet_data0", network.hiding("100.64.0.9"))
    }

    /** What the server answers on and what the stream offers never differ. */
    @Test
    fun theServersListDecidesUntilItIsReadAgain() {
        var now = phone
        val network = LocalNetwork { now }
        network.refresh()
        now = listOf(network("wlan0", "192.168.7.9"))
        val candidates = LocalCandidates(network::isLocal)
        assertTrue(candidates.allows(udp("192.168.1.5")))
        assertFalse(candidates.allows(udp("192.168.7.9")))
        network.refresh()
        assertFalse(candidates.allows(udp("192.168.1.5")))
        assertTrue(candidates.allows(udp("192.168.7.9")))
    }

    /** A name says nothing about the interface. */
    @Test
    fun namesAreNotAllowed() {
        for (name in listOf("0b6f1c6e-7a52-4d5e-9a57-0d8a3e5cb0f1.local", "phone.example")) assertFalse(candidates.allows(udp(name)))
    }

    /** These carry a second address. There are no servers that could cause them. */
    @Test
    fun onlyHostCandidatesAreAllowed() {
        for (type in listOf("srflx", "prflx", "relay")) {
            assertFalse(candidates.allows(udp("192.168.1.5", "typ $type raddr 100.64.0.9 rport 4000")))
            assertFalse(candidates.allows(udp("192.168.1.5", "typ $type")))
        }
        assertFalse(candidates.allows(udp("192.168.1.5", "typ host raddr 100.64.0.9 rport 4000")))
    }

    @Test
    fun whatIsNoCandidateIsNotAllowed() {
        for (text in listOf("", "candidate:1", "candidate:1 1 udp 5 192.168.1.5", "a b c d 192.168.1.5 f typ host")) {
            assertFalse(text, candidates.allows(text))
        }
    }

    @Test
    fun theAnswerLosesTheOthersAndNothingElse() {
        fun sdp(vararg addresses: String) = "v=0\r\nm=video 9 UDP/TLS/RTP/SAVPF 96\r\nc=IN IP4 0.0.0.0\r\n" +
            addresses.joinToString("") { "a=${udp(it)}\r\n" } + "a=ice-ufrag:abcd\r\na=sendonly\r\n"
        assertEquals(sdp("192.168.1.5"), candidates.filter(sdp("100.64.0.9", "192.168.1.5", "10.8.0.2", "x.local")))
        val without = sdp()
        assertEquals(without, candidates.filter(without))
    }
}
