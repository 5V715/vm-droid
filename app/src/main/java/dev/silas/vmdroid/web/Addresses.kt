package dev.silas.vmdroid.web

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketException

/**
 * The addresses to show for reaching the server. The server listens on all of them, so a change of
 * network only changes this list; ask again to follow it.
 */
object Addresses {
    /** What [usable] needs of a [NetworkInterface], which tests cannot make. */
    class Interface(val name: String, val isUp: Boolean, val isLoopback: Boolean, val addresses: List<InetAddress>)

    /**
     * What an address is of, by how its interface's name begins. A phone's hotspot can also be on a `wlan`
     * interface, which the name does not tell, so that stays Wi-Fi.
     */
    enum class Kind(val label: String, internal vararg val prefixes: String) {
        WIFI("Wi-Fi", "wlan"),
        HOTSPOT("Hotspot", "ap", "swlan", "softap"),
        WIFI_DIRECT("Wi-Fi Direct", "p2p"),
        ETHERNET("Ethernet", "eth"),
        USB("USB", "rndis", "usb", "ncm"),
        BLUETOOTH("Bluetooth", "bt-pan", "bnep"),

        /** Not known to lead to the local network. */
        OTHER("Other"),
    }

    /** [host] as it goes into a URL. */
    data class Labelled(val host: String, val kind: Kind)

    /** Those of the local network. */
    private val LOCAL = Kind.entries.flatMap { it.prefixes.asList() }

    /** The phone's end of the VM's own network, and placeholders. No browser gets there. */
    private val INTERNAL = listOf("avf", "crosvm", "vmnic", "dummy")

    /**
     * Hosts as they go into a URL, of the interfaces that are up and lead to the local network: IPv4
     * addresses of private networks and CGNAT first, then other IPv4, then IPv6 in brackets.
     * Link-local IPv6 is left out, as a URL cannot say which interface it belongs to.
     *
     * If there is none, those of other interfaces, such as a VPN or one with a name not known here:
     * they may work, and the server listens on them too.
     */
    fun usable(interfaces: List<Interface>): List<String> = labelled(interfaces).map { it.host }

    /** As [usable], in the same order, with what each address is of. */
    fun labelled(interfaces: List<Interface>): List<Labelled> {
        val candidates = interfaces.filter { it.isUp && !it.isLoopback && !it.isNamed(INTERNAL) }
        return hosts(candidates.filter { it.isNamed(LOCAL) }).ifEmpty { hosts(candidates) }
    }

    /**
     * For the log: the interfaces that are up or have an address, without loopback. The log is made to be
     * passed on, so only those of the local network come with their addresses, and none with a link-local
     * IPv6 one, which can spell out the hardware address.
     */
    fun describe(interfaces: List<Interface>): String = interfaces
        .filter { !it.isLoopback && (it.isUp || it.addresses.isNotEmpty()) }
        .joinToString {
            val addresses = if (it.isNamed(LOCAL)) it.addresses.filterNot(::isLinkLocalIpv6).map(::host) else emptyList()
            "${it.name} (${(listOf(if (it.isUp) "up" else "down") + addresses).joinToString()})"
        }
        .ifEmpty { "none" }
        .let { "Network interfaces: $it" }

    /**
     * Null if the log may name [address], one of this phone without brackets. Otherwise what to write
     * instead: the interface it belongs to. A link-local IPv6 address is never named, see [describe].
     */
    fun hiding(address: String, interfaces: List<Interface>): String? {
        val host = if (':' in address) "[${address.lowercase()}]" else address
        for (owner in interfaces) {
            val found = owner.addresses.firstOrNull { host(it) == host } ?: continue
            return owner.name.takeUnless { owner.isNamed(LOCAL) && !isLinkLocalIpv6(found) }
        }
        return "unknown interface"
    }

    fun read(interfaces: List<NetworkInterface>): List<Interface> = interfaces.mapNotNull(::read)

    /** What the phone has now. Null if it cannot be read just then. */
    fun current(): List<Interface>? = try {
        read(NetworkInterface.getNetworkInterfaces()?.toList().orEmpty())
    } catch (_: SocketException) {
        null
    }

    private fun isLinkLocalIpv6(address: InetAddress) = address is Inet6Address && address.isLinkLocalAddress

    private fun Interface.isNamed(prefixes: List<String>) = prefixes.any(name::startsWith)

    private fun kind(owner: Interface) = Kind.entries.firstOrNull { owner.isNamed(it.prefixes.asList()) } ?: Kind.OTHER

    private fun hosts(interfaces: List<Interface>): List<Labelled> = interfaces
        .flatMap { owner -> owner.addresses.map { it to kind(owner) } }
        .filterNot { (address) -> address.isLoopbackAddress || address.isAnyLocalAddress || address.isMulticastAddress }
        .filterNot { (address) -> isLinkLocalIpv6(address) || (address is Inet6Address && address.isSiteLocalAddress) }
        // Stable: within a group the interfaces' order stays.
        .sortedBy { (address) -> group(address) }
        .map { (address, kind) -> Labelled(host(address), kind) }
        .distinctBy { it.host }

    /** Null for an interface that went away while being read. */
    private fun read(source: NetworkInterface): Interface? = try {
        Interface(source.name, source.isUp, source.isLoopback, source.inetAddresses.toList())
    } catch (e: SocketException) {
        null
    }

    private fun group(address: InetAddress) = when {
        address !is Inet4Address -> 2
        address.isSiteLocalAddress || isCgnat(address) -> 0
        else -> 1
    }

    /** 100.64.0.0/10. */
    private fun isCgnat(address: Inet4Address): Boolean {
        val bytes = address.address
        return bytes[0] == 100.toByte() && bytes[1].toInt() and 0xC0 == 0x40
    }

    private fun host(address: InetAddress): String =
        if (address is Inet6Address) "[${compressed(address)}]" else address.hostAddress!!

    /** As RFC 5952 writes it, which Java does not: the longest run of zero groups becomes `::`. */
    private fun compressed(address: Inet6Address): String {
        val bytes = address.address
        val groups = List(8) { (bytes[2 * it].toInt() and 0xff shl 8) or (bytes[2 * it + 1].toInt() and 0xff) }
        var start = 0
        var length = 0
        var run = 0
        groups.forEachIndexed { index, group ->
            run = if (group == 0) run + 1 else 0
            if (run > length) {
                length = run
                start = index - run + 1
            }
        }
        fun join(part: List<Int>) = part.joinToString(":") { it.toString(16) }
        // A single zero group is written out.
        if (length < 2) return join(groups)
        return join(groups.take(start)) + "::" + join(groups.drop(start + length))
    }
}
