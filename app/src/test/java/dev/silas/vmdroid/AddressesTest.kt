package dev.silas.vmdroid

import dev.silas.vmdroid.web.Addresses
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.InetAddress
import java.net.NetworkInterface

class AddressesTest {
    private fun network(name: String, vararg addresses: String, up: Boolean = true, loopback: Boolean = false) =
        Addresses.Interface(name, up, loopback, addresses.map(InetAddress::getByName))

    @Test
    fun addressesFollowTheInterfaces() {
        val lo = network("lo", "127.0.0.1", "::1", loopback = true)
        val down = network("rmnet0", "10.1.2.3", up = false)
        val hotspot = network("ap0", "192.168.43.1")
        assertEquals(
            listOf("192.168.1.5", "192.168.43.1"),
            Addresses.usable(listOf(lo, down, network("wlan0", "192.168.1.5"), hotspot)),
        )
        assertEquals(
            listOf("192.168.7.9", "192.168.43.1"),
            Addresses.usable(listOf(lo, down, network("wlan0", "192.168.7.9"), hotspot)),
        )
    }

    @Test
    fun privateIpv4ComesFirstAndLinkLocalIpv6Never() {
        val all = network(
            "wlan0",
            "fe80::1", "2001:db8::7", "8.8.4.4", "fd00::2", "172.32.0.1",
            "100.64.0.1", "172.31.255.1", "10.0.0.2", "100.128.0.1",
        )
        assertEquals(
            listOf(
                "100.64.0.1", "172.31.255.1", "10.0.0.2",
                "8.8.4.4", "172.32.0.1", "100.128.0.1",
                "[2001:db8::7]", "[fd00::2]",
            ),
            Addresses.usable(listOf(all)),
        )
    }

    @Test
    fun theScopeOfAnIpv6AddressIsNotShown() {
        val scoped = java.net.Inet6Address.getByAddress(null, InetAddress.getByName("fd00::2").address, 3)
        assertEquals(
            listOf("[fd00::2]"),
            Addresses.usable(listOf(Addresses.Interface("wlan0", isUp = true, isLoopback = false, listOf(scoped)))),
        )
    }

    @Test
    fun ipv6IsShownAsRfc5952WritesIt() {
        for ((full, short) in listOf(
            "2001:0DB8:0000:0000:0000:0000:0000:0001" to "2001:db8::1",
            // A single zero group stays.
            "2001:db8:0:1:1:1:1:1" to "2001:db8:0:1:1:1:1:1",
            // The longest run goes, and of equally long ones the first.
            "2001:0:0:1:0:0:0:1" to "2001:0:0:1::1",
            "2001:db8:0:0:1:0:0:1" to "2001:db8::1:0:0:1",
            "fd00:1:0:0:0:0:0:0" to "fd00:1::",
            "fd00:a:b:c:d:e:f:1234" to "fd00:a:b:c:d:e:f:1234",
        )) {
            assertEquals(listOf("[$short]"), Addresses.usable(listOf(network("wlan0", full))))
        }
    }

    @Test
    fun loopbackAddressesAreNeverListed() {
        assertEquals(emptyList<String>(), Addresses.usable(listOf(network("odd", "127.0.0.2", "::1", "0.0.0.0"))))
    }

    @Test
    fun realInterfacesAreAdapted() {
        val real: List<NetworkInterface> = NetworkInterface.getNetworkInterfaces().toList()
        val shown = Addresses.usable(real)
        assertEquals(emptyList<String>(), shown.filter { it.startsWith("127.") || it.startsWith("[fe80") })
    }
}
