package dev.silas.vmdroid

import dev.silas.vmdroid.stream.SelectedPair
import dev.silas.vmdroid.stream.StreamPath
import dev.silas.vmdroid.web.Addresses
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.InetAddress

class StreamPathTest {
    private fun network(name: String, prefix: Int, vararg addresses: String) = InetAddress.getByName(addresses[0]).let { first ->
        Addresses.Interface(
            name, isUp = true, isLoopback = false, addresses.map(InetAddress::getByName), listOf(Addresses.Subnet(first, prefix)),
        )
    }

    private val local = listOf(
        network("ncm0", 24, "10.202.95.96"),
        network("wlan0", 24, "192.168.1.5"),
        network("ap0", 64, "fd00::2", "fe80::1"),
        network("rmnet_data0", 24, "100.64.0.9"),
        network("tun0", 8, "10.8.0.2"),
        // In the Wi-Fi's range, as a VM's network can happen to be.
        network("avf_tap_fixed", 24, "192.168.1.77"),
    )
    private var clock = 0L
    private val path = StreamPath({ clock }) { local }

    private fun pair(from: String?, to: String?, port: Int? = 50801, protocol: String? = "udp") =
        SelectedPair("P", from, port, protocol, to, null, null)

    /** What a new connection says of it. */
    private fun line(pair: SelectedPair) = StreamPath({ clock }) { local }.update(pair)

    private val usb = pair("10.202.95.96", "10.202.95.12")
    private val wifi = pair("192.168.1.5", "192.168.1.20")
    private val usbLine = "Stream path: ncm0 10.202.95.96:50801 udp to 10.202.95.12"
    private val wifiLine = "Stream path: wlan0 192.168.1.5:50801 udp to 192.168.1.20"

    @Test
    fun thePathNamesInterfaceAndBothAddresses() {
        assertEquals(usbLine, line(usb))
        assertEquals("Stream path: ap0 [fd00::2]:50801 udp to [fd00::7:1]", line(pair("fd00::2", "fd00:0:0:0:0:0:7:1")))
        assertEquals("Stream path: wlan0 192.168.1.5:9 tcp to 192.168.1.20", line(pair("192.168.1.5", "192.168.1.20", 9, "TCP")))
    }

    @Test
    fun anAddressOfThePhoneThatIsNotLocalIsNeverPrinted() {
        assertEquals("Stream path: rmnet_data0 (address not shown) udp to another network", line(pair("100.64.0.9", "100.64.0.1")))
        assertEquals("Stream path: unknown interface udp to another network", line(pair("203.0.113.4", "192.168.1.20")))
        assertEquals("Stream path: ap0 (address not shown) udp to another network", line(pair("fe80::1", "fe80::2")))
    }

    /** Then it is not the browser on the Wi-Fi that happens to have the same address. */
    @Test
    fun overAnInterfaceThatIsNotLocalEveryBrowserIsInAnotherNetwork() {
        for (address in listOf("192.168.1.20", "10.8.0.7", "", null)) {
            assertEquals("Stream path: tun0 (address not shown) udp to another network", line(pair("10.8.0.2", address)))
            assertEquals("Stream path: unknown interface udp to another network", line(pair("203.0.113.4", address)))
        }
        // The address of an interface that is not local too.
        val both = local + network("tun1", 24, "192.168.1.5")
        val line = StreamPath({ clock }) { both }.update(wifi)
        assertEquals("Stream path: wlan0 (address not shown) udp to another network", line)
    }

    @Test
    fun aBrowserInNoLocalNetworkIsInAnotherNetwork() {
        // The last is in the range of the Wi-Fi, but it is the VM's own.
        for (address in listOf("203.0.113.4", "10.8.0.7", "2001:db8::1", "192.168.1.77")) {
            assertEquals(address, "Stream path: wlan0 192.168.1.5:50801 udp to another network", line(pair("192.168.1.5", address)))
        }
    }

    /** With phone and browser in the same network of the Wi-Fi. */
    private fun wifi(phone: String, browser: String, prefix: Int): String? {
        val wifi = listOf(network("ncm0", 24, "10.202.95.96"), network("wlan0", prefix, phone))
        return StreamPath({ clock }) { wifi }.update(pair(phone, browser))
    }

    @Test
    fun addressesForPrivateUseArePrinted() {
        for (net in listOf("10.0.0", "10.255.255", "172.16.0", "172.31.255", "192.168.0", "192.168.255", "169.254.7", "100.64.0", "100.127.255")) {
            assertEquals("Stream path: wlan0 $net.5:50801 udp to $net.20", wifi("$net.5", "$net.20", 24))
        }
        for (net in listOf("fc00::", "fdff:1:2:3::")) {
            assertEquals("Stream path: wlan0 [${net}5]:50801 udp to [${net}20]", wifi("${net}5", "${net}20", 64))
        }
    }

    @Test
    fun publicAddressesAreNotPrinted() {
        val nets = listOf("9.255.255.", "11.0.0.", "172.15.255.", "172.32.0.", "192.167.255.", "192.169.0.", "169.253.0.", "100.63.255.", "100.128.0.", "8.8.4.")
        val line = "Stream path: wlan0 (public address) udp to a browser on wlan0's network"
        for (net in nets) assertEquals(net, line, wifi("${net}5", "${net}20", 24))
        for (net in listOf("2001:db8:1:2::", "2a02:3100::", "fbff::", "fe00::")) assertEquals(net, line, wifi("${net}5", "${net}20", 64))
    }

    @Test
    fun eachSideIsJudgedByItsOwnAddress() {
        val both = listOf(
            Addresses.Interface(
                "wlan0", isUp = true, isLoopback = false, listOf("192.168.1.5", "2001:db8::5").map(InetAddress::getByName),
                listOf(Addresses.Subnet(InetAddress.getByName("192.168.1.5"), 24), Addresses.Subnet(InetAddress.getByName("2001:db8::5"), 64)),
            ),
        )
        fun line(from: String, to: String) = StreamPath({ clock }) { both }.update(pair(from, to))
        assertEquals("Stream path: wlan0 192.168.1.5:50801 udp to a browser on wlan0's network", line("192.168.1.5", "2001:db8::20"))
        assertEquals("Stream path: wlan0 (public address) udp to 192.168.1.20", line("2001:db8::5", "192.168.1.20"))
        assertEquals("Stream path: wlan0 (public address) udp to another network", line("2001:db8::5", "2001:db8:0:1::20"))
    }

    /** Every interface has this network, so it is that of the phone's side. */
    @Test
    fun aLinkLocalIpv6BrowserIsOnTheNetworkOfThePhonesInterface() {
        val all = listOf(network("ncm0", 64, "fe80::1"), network("wlan0", 64, "fe80::2"), network("tun0", 64, "fe80::3"))
        val line = StreamPath({ clock }) { all }.update(pair("fe80::2", "fe80::9"))
        assertEquals("Stream path: wlan0 (address not shown) udp to a browser on wlan0's network", line)
    }

    /** libwebrtc blanks the address of a browser that hides it, so it says nothing about the network. */
    @Test
    fun aBrowserWhoseAddressIsNotKnownIsNotSaidToBeElsewhere() {
        for (address in listOf(null, "")) {
            assertEquals("Stream path: ncm0 10.202.95.96:50801 udp to a browser that hides its address", line(pair("10.202.95.96", address)))
        }
    }

    /** Nothing that is no address is repeated or looked up. */
    @Test
    fun aNameInPlaceOfAnAddressIsNotRepeated() {
        for (name in listOf("x.local", "localhost", "192.168.1.999", "192.168.1", "192.168.1.20\nforged", "fd00::zz")) {
            assertEquals(name, "Stream path: wlan0 192.168.1.5:50801 udp to another network", line(pair("192.168.1.5", name)))
        }
    }

    @Test
    fun whatIsMissingIsLeftOut() {
        assertEquals("Stream path: ncm0 10.202.95.96 to 10.202.95.12", line(pair("10.202.95.96", "10.202.95.12", null, null)))
        assertEquals("Stream path: unknown interface udp to another network", line(pair(null, "10.202.95.12")))
    }

    /** What is said when each second has the pair that [at] gives. */
    private fun follow(seconds: IntRange, at: (Int) -> SelectedPair) = seconds.mapNotNull { second ->
        clock = second * 1000L
        path.update(at(second))?.let { second to it }
    }

    @Test
    fun aPathThatStaysIsSaidOnce() {
        assertEquals(listOf(0 to usbLine), follow(0..100) { usb })
    }

    @Test
    fun aChangeIsSaidAtOnceIfTheLastLineIsOldEnough() {
        assertEquals(listOf(0 to usbLine, 20 to wifiLine), follow(0..100) { if (it < 20) usb else wifi })
    }

    @Test
    fun aChangeSoonAfterALineWaitsUntilItIs5SecondsOld() {
        assertEquals(listOf(0 to usbLine, 5 to wifiLine), follow(0..100) { if (it < 2) usb else wifi })
    }

    @Test
    fun aChangeThatIsUndoneInTimeIsNotSaid() {
        assertEquals(listOf(0 to usbLine), follow(0..100) { if (it == 2) wifi else usb })
    }

    @Test
    fun aFlappingPathIsSaidToBeOneOnceAndThenNothingFor60Seconds() {
        val lines = follow(0..63) { if (it % 2 == 0) usb else wifi }
        assertEquals(listOf(0 to usbLine, 4 to "Stream path keeps changing"), lines)
    }

    @Test
    fun aPathThatSettledElsewhereIsSaidAfterTheSilence() {
        val lines = follow(0..200) { if (it < 10 && it % 2 == 0) usb else wifi }
        assertEquals(listOf(0 to usbLine, 4 to "Stream path keeps changing", 64 to wifiLine), lines)
    }

    @Test
    fun rareChangesAreNoFlapping() {
        val lines = follow(0..100) { if (it / 20 % 2 == 0) usb else wifi }
        assertEquals(listOf(0, 20, 40, 60, 80, 100), lines.map { it.first })
        assertNull(lines.firstOrNull { "keeps" in it.second })
    }

    /** The list can be replaced at any time: a name of one and a judgement by another could go together. */
    @Test
    fun aLineIsMadeFromOneReadingOfTheInterfaces() {
        // Ever another list, in which the address went from the Wi-Fi to a VPN.
        val readings = ArrayDeque(listOf(local, listOf(network("tun0", 24, "192.168.1.5"))))
        val path = StreamPath({ clock }) { readings.removeFirst() }
        assertEquals(wifiLine, path.update(wifi))
        assertEquals("the second is not used", 1, readings.size)
    }
}
