package dev.silas.vmdroid

import dev.silas.vmdroid.web.Addresses
import dev.silas.vmdroid.web.LocalNetwork
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
        assertEquals(emptyList<String>(), Addresses.usable(listOf(network("wlan0", "127.0.0.2", "::1", "0.0.0.0"))))
    }

    @Test
    fun realInterfacesAreAdapted() {
        val real: List<NetworkInterface> = NetworkInterface.getNetworkInterfaces().toList()
        val shown = Addresses.usable(Addresses.read(real))
        assertEquals(emptyList<String>(), shown.filter { it.startsWith("127.") || it.startsWith("[fe80") })
        val loopback = Addresses.read(real).single { it.isLoopback }
        assertTrue(loopback.subnets.any { InetAddress.getByName("127.9.9.9") in it })
        assertTrue(loopback.subnets.none { InetAddress.getByName("128.0.0.1") in it })
        assertEquals(real.single { it.isLoopback }.index, loopback.index)
    }

    @Test
    fun onlyInterfacesOfTheLocalNetworkAreListed() {
        val local = listOf(
            "wlan0", "wlan1", "ap0", "swlan0", "softap0", "eth0", "rndis0", "usb0", "ncm0", "bt-pan", "bnep0", "p2p-wlan0-0",
        ).mapIndexed { index, name -> network(name, "192.168.$index.1") }
        val others = listOf(
            "rmnet_data0", "ccmni0", "pdp0", "v4-rmnet_data0", "tun0", "tap0", "ipsec1", "wg0", "avf_tap_fixed", "crosvm_tap",
            "vmnic0", "dummy0", "odd0",
        ).mapIndexed { index, name -> network(name, "10.0.$index.1") }
        assertEquals(List(local.size) { "192.168.$it.1" }, Addresses.usable(others + local))
    }

    @Test
    fun everyAddressSaysWhatItIsOf() {
        val names = listOf(
            "wlan0" to "Wi-Fi", "wlan1" to "Wi-Fi", "ap0" to "Hotspot", "ap_br_wlan0" to "Hotspot", "swlan0" to "Hotspot",
            "softap0" to "Hotspot", "p2p-wlan0-0" to "Wi-Fi Direct", "eth0" to "Ethernet", "rndis0" to "USB", "usb0" to "USB",
            "ncm0" to "USB", "bt-pan" to "Bluetooth", "bnep0" to "Bluetooth",
        )
        val interfaces = names.mapIndexed { index, (name, _) -> network(name, "192.168.$index.1") }
        val labelled = Addresses.labelled(interfaces)
        assertEquals(names.map { it.second }, labelled.map { it.kind.label })
        assertEquals(Addresses.usable(interfaces), labelled.map { it.host })
    }

    @Test
    fun labelsFollowTheirAddressesThroughTheSorting() {
        val labelled = Addresses.labelled(listOf(network("wlan0", "2001:db8::7", "192.168.1.5"), network("ncm0", "10.72.1.1", "192.168.1.5")))
        assertEquals(
            listOf("192.168.1.5" to "Wi-Fi", "10.72.1.1" to "USB", "[2001:db8::7]" to "Wi-Fi"),
            labelled.map { it.host to it.kind.label },
        )
    }

    @Test
    fun withoutALocalNetworkNothingIsListed() {
        val others = listOf(network("rmnet_data0", "10.1.2.3"), network("tun0", "100.64.0.9"), network("odd0", "10.0.0.1"))
        assertEquals(emptyList<String>(), Addresses.usable(others))
        val wifi = network("wlan0", "fe80::1")
        assertEquals("Wi-Fi without a usable address", emptyList<String>(), Addresses.usable(others + wifi))
    }

    private val phone = listOf(
        network("lo", "127.0.0.1", "::1", loopback = true),
        network("wlan0", "192.168.1.5", "2001:db8::7"), network("ap0", "192.168.43.1"), network("ncm0", "10.72.1.1"),
        network("rmnet_data0", "10.1.2.3", "2001:db8:1::9"), network("tun0", "10.8.0.2"), network("odd0", "10.9.9.1"),
        network("avf_tap_fixed", "192.168.0.1"), network("crosvm_tap", "192.168.2.1"), network("vmnic0", "192.168.3.1"),
        network("usb0", "192.168.42.1", up = false),
    )

    @Test
    fun whatIsServedIsWhatIsShown() {
        fun served(address: String) = Addresses.isLocal(InetAddress.getByName(address), phone)
        val local = listOf("192.168.1.5", "2001:db8::7", "192.168.43.1", "10.72.1.1")
        for (address in local) assertTrue(address, served(address))
        assertEquals(local.toSet(), Addresses.usable(phone).map { it.trim('[', ']') }.toSet())
        for (mobileOrVpn in listOf("10.1.2.3", "2001:db8:1::9", "10.8.0.2", "10.9.9.1")) assertFalse(mobileOrVpn, served(mobileOrVpn))
        for (guest in listOf("192.168.0.1", "192.168.2.1", "192.168.3.1")) assertFalse(guest, served(guest))
        for (none in listOf("127.0.0.1", "::1", "192.168.42.1", "192.168.99.1")) assertFalse(none, served(none))
    }

    /** Every interface has a link-local address, and two may have the same. */
    @Test
    fun anAddressThatAnotherInterfaceHasTooIsNotLocal() {
        val both = listOf(network("wlan0", "fe80::1", "192.168.1.5"), network("rmnet_data0", "fe80::1"))
        assertFalse(Addresses.isLocal(InetAddress.getByName("fe80::1"), both))
        assertTrue(Addresses.isLocal(InetAddress.getByName("192.168.1.5"), both))
    }

    @Test
    fun anAddressAsTextIsJudgedTheSame() {
        for (local in listOf("192.168.1.5", "2001:db8::7", "2001:DB8::7")) assertTrue(local, Addresses.isLocal(local, phone))
        for (other in listOf("10.1.2.3", "2001:db8:1::9", "10.8.0.2", "192.168.0.1", "a1b2.local", "", "192.168.1.5 ")) {
            assertFalse(other, Addresses.isLocal(other, phone))
        }
    }

    @Test
    fun theLocalNetworkIsRememberedUntilItIsReadAgain() {
        var now: List<Addresses.Interface>? = listOf(network("wlan0", "192.168.1.5"))
        val network = LocalNetwork { now }
        val wifi = InetAddress.getByName("192.168.1.5")
        assertFalse("nothing is served before the first look", network.serves(wifi, null))
        network.refresh()
        assertTrue(network.serves(wifi, null))
        now = null
        assertNull(network.refresh())
        assertTrue("a failed look changes nothing", network.serves(wifi, null))
        now = listOf(network("ap0", "192.168.43.1"))
        network.refresh()
        assertFalse(network.serves(wifi, null))
        assertTrue(network.serves(InetAddress.getByName("192.168.43.1"), null))
    }

    /** As [network], of addresses with their prefix, such as `192.168.1.5/24`. */
    private fun subnets(name: String, index: Int, vararg addresses: String, up: Boolean = true): Addresses.Interface {
        val parts = addresses.map { it.split('/') }
        return Addresses.Interface(
            name, up, isLoopback = false, parts.map { InetAddress.getByName(it[0]) },
            parts.map { Addresses.Subnet(InetAddress.getByName(it[0]), it[1].toInt()) }, index,
        )
    }

    private val wifi = subnets("wlan0", 10, "192.168.1.5/24", "fd00:1::5/64", "2001:db8:1::5/64", "fe80::5/64")
    private val tap = subnets("avf_tap_fixed", 20, "192.168.0.1/24", "fd00:2::1/64", "fe80::1/64")
    private val vpn = subnets("tun0", 21, "10.8.0.2/16", "fd00:3::2/48")
    private val mobile = subnets("rmnet_data0", 22, "10.1.2.3/30", "2001:db8:9::9/64", "fe80::9/64")

    private fun answers(caller: InetAddress, interfaces: List<Addresses.Interface>, here: String = "192.168.1.5") =
        LocalNetwork { interfaces }.also { it.refresh() }.serves(InetAddress.getByName(here), caller)

    private fun answers(caller: String, vararg interfaces: Addresses.Interface) =
        answers(InetAddress.getByName(caller), interfaces.toList())

    /** With the scope that the system gives the address of such a caller: the interface it came in on. */
    private fun linkLocal(scope: Int) = java.net.Inet6Address.getByAddress(null, InetAddress.getByName("fe80::77").address, scope)

    @Test
    fun aCallerFromAnotherNetworkOfThePhoneIsRefusedOnALocalAddressToo() {
        for (guest in listOf("192.168.0.1", "192.168.0.2", "192.168.0.255", "fd00:2::77")) {
            assertFalse(guest, answers(guest, wifi, tap, vpn, mobile))
            assertTrue("$guest without the VM", answers(guest, wifi, vpn, mobile))
        }
        for (peer in listOf("10.8.0.1", "10.8.255.9", "fd00:3:0:ffff::1")) assertFalse(peer, answers(peer, wifi, tap, vpn, mobile))
        for (provider in listOf("10.1.2.1", "2001:db8:9::1")) assertFalse(provider, answers(provider, wifi, tap, vpn, mobile))
    }

    @Test
    fun aCallerFromTheLocalNetworkIsAnswered() {
        for (browser in listOf("192.168.1.77", "192.168.1.5", "fd00:1::77", "2001:db8:1::77")) {
            assertTrue(browser, answers(browser, wifi, tap, vpn, mobile))
        }
    }

    @Test
    fun aCallerFromANetworkThatThePhoneDoesNotKnowIsAnswered() {
        for (routed in listOf("192.168.2.1", "10.9.0.1", "203.0.113.7", "10.1.2.4", "fd00:4::1", "2001:db8:a::1")) {
            assertTrue(routed, answers(routed, wifi, tap, vpn, mobile))
        }
    }

    @Test
    fun theCallersNetworkDoesNotReplaceTheCalledAddress() {
        val browser = InetAddress.getByName("192.168.1.77")
        for (other in listOf("192.168.0.1", "10.8.0.2", "10.1.2.3", "192.168.1.9")) {
            assertFalse(other, answers(browser, listOf(wifi, tap, vpn, mobile), here = other))
        }
    }

    /** A real browser is never locked out because two networks use the same addresses. */
    @Test
    fun whereNetworksOverlapTheLocalOneWins() {
        val sameAsWifi = subnets("avf_tap_fixed", 20, "192.168.1.1/24", "fd00:1::1/64")
        for (browser in listOf("192.168.1.77", "fd00:1::77")) assertTrue(browser, answers(browser, wifi, sameAsWifi))
        val everything = subnets("tun0", 21, "192.168.0.1/16")
        assertTrue(answers("192.168.1.77", everything, wifi))
        assertFalse(answers("192.168.2.77", everything, wifi))
        // The hotspot hands out addresses from the mobile network's IPv6 prefix.
        val hotspot = subnets("ap0", 11, "192.168.43.1/24", "2001:db8:9::1/64")
        assertTrue(answers("2001:db8:9::77", wifi, hotspot, mobile))
        // One that is down is no local network.
        assertFalse(answers("192.168.0.2", wifi, tap, subnets("usb0", 12, "192.168.0.9/24", up = false)))
    }

    /** Every interface has the same link-local network, so only the scope tells them apart. */
    @Test
    fun aLinkLocalCallerIsJudgedByItsInterface() {
        val phone = listOf(wifi, tap, mobile)
        assertTrue(answers(linkLocal(10), phone))
        assertFalse(answers(linkLocal(20), phone))
        assertFalse(answers(linkLocal(22), phone))
        assertTrue("an interface that is not known", answers(linkLocal(99), phone))
        assertTrue("no scope", answers(linkLocal(0), phone))
        assertTrue("an interface without a number", answers(linkLocal(0), listOf(wifi, network("tun0", "fe80::1"))))
    }

    @Test
    fun anInterfaceWithoutPrefixesRefusesNobody() {
        assertTrue(answers("192.168.0.2", wifi, network("avf_tap_fixed", "192.168.0.1")))
        assertTrue("0 would be everybody", answers("203.0.113.7", wifi, subnets("tun0", 21, "10.8.0.2/0", "fd00:3::2/0")))
        assertFalse("the first rule still counts", answers("192.168.0.2", network("wlan1", "192.168.1.9"), tap))
    }

    /** Whether the browser is in that network cannot be told then, and it must not be locked out. */
    @Test
    fun aLocalInterfaceWithoutItsPrefixMayBeTheCallers() {
        val sameAsWifi = subnets("avf_tap_fixed", 20, "192.168.1.1/24", "fd00:1::1/64")
        assertTrue(answers("192.168.1.77", network("wlan0", "192.168.1.5"), sameAsWifi))
        assertTrue("0 says nothing", answers("192.168.1.77", subnets("wlan0", 10, "192.168.1.5/0"), sameAsWifi))
        // Judged for each family of addresses.
        val onlyIpv6Known = Addresses.Interface(
            "wlan0", isUp = true, isLoopback = false, listOf("192.168.1.5", "fd00:9::5").map(InetAddress::getByName),
            listOf(Addresses.Subnet(InetAddress.getByName("fd00:9::5"), 64)), 10,
        )
        assertTrue(answers("192.168.1.77", onlyIpv6Known, sameAsWifi))
        assertFalse(answers("fd00:1::77", onlyIpv6Known, sameAsWifi))
        // Phones have interfaces that are up and have no address at all, or none of that family. Nobody calls from there.
        assertFalse(answers("192.168.0.2", wifi, tap, network("p2p0"), network("ap0", "fe80::3")))
        assertFalse(answers("fd00:2::77", wifi, tap, network("p2p0", "fe80::3"), subnets("ap0", 11, "192.168.43.1/24")))
        assertFalse("down", answers("192.168.0.2", wifi, tap, network("usb0", "192.168.42.1", up = false)))
    }

    @Test
    fun aSubnetComparesWholeBits() {
        fun inside(subnet: String, address: String) =
            InetAddress.getByName(address) in subnet.split('/').let { Addresses.Subnet(InetAddress.getByName(it[0]), it[1].toInt()) }
        assertTrue(inside("10.1.2.3/30", "10.1.2.0"))
        assertFalse(inside("10.1.2.3/30", "10.1.2.4"))
        assertTrue(inside("172.16.0.1/12", "172.31.255.255"))
        assertFalse(inside("172.16.0.1/12", "172.32.0.0"))
        assertTrue(inside("10.8.0.2/32", "10.8.0.2"))
        assertFalse(inside("10.8.0.2/32", "10.8.0.3"))
        assertTrue(inside("2001:db8::1/33", "2001:db8:7fff::1"))
        assertFalse(inside("2001:db8::1/33", "2001:db8:8000::1"))
        assertFalse("another family", inside("10.8.0.2/8", "a08::1"))
        for (nonsense in listOf("-1", "0", "33", "128")) assertFalse(nonsense, inside("10.8.0.2/$nonsense", "10.8.0.2"))
    }

    @Test
    fun theLogNamesEveryInterfaceThatMatters() {
        val scoped = java.net.Inet6Address.getByAddress(null, InetAddress.getByName("fe80::1").address, 3)
        assertEquals(
            "Network interfaces: wlan0 (up, 192.168.1.5), ncm0 (up, 10.72.1.1), rmnet0 (down), usb0 (up)",
            Addresses.describe(
                listOf(
                    network("lo", "127.0.0.1", loopback = true),
                    Addresses.Interface("wlan0", isUp = true, isLoopback = false, listOf(InetAddress.getByName("192.168.1.5"), scoped)),
                    network("ncm0", "10.72.1.1"),
                    network("rmnet0", "10.1.2.3", up = false),
                    // Phones have dozens of these.
                    network("rmnet1", up = false),
                    network("usb0"),
                ),
            ),
        )
        // The log is made to be passed on, and these say more about the phone than about its local network.
        val others = listOf("rmnet_data0", "tun0", "avf_tap_fixed", "dummy0", "odd0")
        assertEquals(
            "Network interfaces: " + others.joinToString { "$it (up)" },
            Addresses.describe(others.map { network(it, "100.64.0.9", "2001:db8::7") }),
        )
        assertEquals("Network interfaces: none", Addresses.describe(emptyList()))
    }

    /** A link-local address can spell out the hardware address. */
    @Test
    fun theLogLeavesOutLinkLocalIpv6() {
        assertEquals(
            "Network interfaces: wlan0 (up, [2001:db8::7]), usb0 (up)",
            Addresses.describe(
                listOf(network("wlan0", "fe80::211:22ff:fe33:4455", "2001:db8::7"), network("usb0", "fe80::1")),
            ),
        )
    }

    @Test
    fun onlyAddressesOfTheLocalNetworkAreNamedInTheLog() {
        val interfaces = listOf(
            network("wlan0", "192.168.1.5", "2001:db8:0:0:1:0:0:7"), network("ncm0", "10.72.1.1"),
            network("rmnet_data0", "100.64.0.9", "2001:db8::9"), network("tun0", "10.8.0.2"),
        )
        fun hiding(address: String) = Addresses.hiding(address, interfaces)
        for (shown in listOf("192.168.1.5", "10.72.1.1", "2001:db8::1:0:0:7", "2001:DB8::1:0:0:7")) assertNull(hiding(shown))
        assertEquals("rmnet_data0", hiding("100.64.0.9"))
        assertEquals("rmnet_data0", hiding("2001:db8::9"))
        assertEquals("tun0", hiding("10.8.0.2"))
        // An interface that is gone again, or could not be read.
        assertEquals("unknown interface", hiding("10.9.9.9"))
        assertEquals("unknown interface", Addresses.hiding("192.168.1.5", emptyList()))
        // Also on the local network: it can spell out the hardware address.
        assertEquals("wlan0", Addresses.hiding("fe80::211:22ff:fe33:4455", listOf(network("wlan0", "fe80::211:22ff:fe33:4455"))))
    }
}
