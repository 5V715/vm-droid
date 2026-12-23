package dev.silas.vmdroid.web

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketException

/** The phone's interfaces as last read, so that not every connection has to read them. Safe from any thread. */
class LocalNetwork(private val read: () -> List<Addresses.Interface>? = Addresses::current) {
    @Volatile
    private var interfaces: List<Addresses.Interface> = emptyList()

    /** What the phone has now. Null, and nothing changes, if it cannot be read just then. */
    fun refresh(): List<Addresses.Interface>? = read()?.also { interfaces = it }

    /** Whether the server answers a connection that came in on [address], one of this phone. */
    fun serves(address: InetAddress): Boolean = Addresses.isLocal(address, interfaces)

    /** Whether the browser may get [address], one of this phone as text without brackets. */
    fun isLocal(address: String): Boolean = Addresses.isLocal(address, interfaces)

    /** See [Addresses.hiding]. */
    fun hiding(address: String): String? = Addresses.hiding(address, interfaces)
}

/**
 * Which of the phone's addresses belong to the local network. One rule decides three things: which addresses
 * the app shows, on which the server answers (see [LocalNetwork]), and which the stream offers to the browser.
 * Mobile data, a VPN, the VM's own network and interfaces with a name not known here are not local.
 *
 * The server's socket itself is open on every interface, so a change of network changes only the answers
 * given here; ask again to follow it.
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
    }

    /** [host] as it goes into a URL. */
    data class Labelled(val host: String, val kind: Kind)

    /**
     * Hosts as they go into a URL, of the interfaces that are up and lead to the local network: IPv4
     * addresses of private networks and CGNAT first, then other IPv4, then IPv6 in brackets.
     * Link-local IPv6 is left out, as a URL cannot say which interface it belongs to.
     */
    fun usable(interfaces: List<Interface>): List<String> = labelled(interfaces).map { it.host }

    /** As [usable], in the same order, with what each address is of. */
    fun labelled(interfaces: List<Interface>): List<Labelled> = interfaces.filter { it.isLocal }
        .flatMap { owner -> owner.addresses.map { it to owner.kind!! } }
        .filterNot { (address) -> address.isLoopbackAddress || address.isAnyLocalAddress || address.isMulticastAddress }
        .filterNot { (address) -> isLinkLocalIpv6(address) || (address is Inet6Address && address.isSiteLocalAddress) }
        // Stable: within a group the interfaces' order stays.
        .sortedBy { (address) -> group(address) }
        .map { (address, kind) -> Labelled(host(address), kind) }
        .distinctBy { it.host }

    /**
     * Whether [address], one of this phone, belongs to the local network. Not if an interface that does not has
     * the same one, which link-local addresses can be.
     */
    fun isLocal(address: InetAddress, interfaces: List<Interface>): Boolean = isLocal(interfaces) { it == address }

    /** The same for an address as text, without brackets. Never looks up a name. */
    fun isLocal(address: String, interfaces: List<Interface>): Boolean =
        inUrl(address).let { wanted -> isLocal(interfaces) { host(it) == wanted } }

    private fun isLocal(interfaces: List<Interface>, wanted: (InetAddress) -> Boolean): Boolean {
        val owners = interfaces.filter { it.addresses.any(wanted) }
        return owners.isNotEmpty() && owners.all { it.isLocal }
    }

    /**
     * For the log: the interfaces that are up or have an address, without loopback. The log is made to be
     * passed on, so only those of the local network come with their addresses, and none with a link-local
     * IPv6 one, which can spell out the hardware address.
     */
    fun describe(interfaces: List<Interface>): String = interfaces
        .filter { !it.isLoopback && (it.isUp || it.addresses.isNotEmpty()) }
        .joinToString {
            val addresses = if (it.kind != null) it.addresses.filterNot(::isLinkLocalIpv6).map(::host) else emptyList()
            "${it.name} (${(listOf(if (it.isUp) "up" else "down") + addresses).joinToString()})"
        }
        .ifEmpty { "none" }
        .let { "Network interfaces: $it" }

    /**
     * Null if the log may name [address], one of this phone without brackets. Otherwise what to write
     * instead: the interface it belongs to. A link-local IPv6 address is never named, see [describe].
     */
    fun hiding(address: String, interfaces: List<Interface>): String? {
        val host = inUrl(address)
        for (owner in interfaces) {
            val found = owner.addresses.firstOrNull { host(it) == host } ?: continue
            return owner.name.takeUnless { owner.kind != null && !isLinkLocalIpv6(found) }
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

    /** Null if the name is not known to lead to the local network. */
    private val Interface.kind get() = Kind.entries.firstOrNull { kind -> kind.prefixes.any(name::startsWith) }

    private val Interface.isLocal get() = isUp && !isLoopback && kind != null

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

    private fun inUrl(address: String) = if (':' in address) "[${address.lowercase()}]" else address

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
