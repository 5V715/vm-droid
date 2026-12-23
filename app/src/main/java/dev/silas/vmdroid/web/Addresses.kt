package dev.silas.vmdroid.web

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketException
import java.net.UnknownHostException

/** The phone's interfaces as last read, so that not every connection has to read them. Safe from any thread. */
class LocalNetwork(private val read: () -> List<Addresses.Interface>? = Addresses::current) {
    @Volatile
    private var interfaces: List<Addresses.Interface> = emptyList()

    /** What the phone has now. Null, and nothing changes, if it cannot be read just then. */
    fun refresh(): List<Addresses.Interface>? = read()?.also { interfaces = it }

    /**
     * Whether the server answers a connection to [here], an address of this phone, from [caller]. Null if it is
     * not known who calls: then only [here] decides.
     */
    fun serves(here: InetAddress, caller: InetAddress?): Boolean {
        // Read once, so that both rules see the same.
        val now = interfaces
        return Addresses.isLocal(here, now) && (caller == null || !Addresses.isFromElsewhere(caller, now))
    }

    /** Whether the browser may get [address], one of this phone as text without brackets. */
    fun isLocal(address: String): Boolean = Addresses.isLocal(address, interfaces)

    /** See [Addresses.hiding]. */
    fun hiding(address: String): String? = Addresses.hiding(address, interfaces)

    /** As last read, for several questions that must be answered by the same. */
    fun known(): List<Addresses.Interface> = interfaces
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
    /** What is needed of a [NetworkInterface], which tests cannot make. */
    class Interface(
        val name: String, val isUp: Boolean, val isLoopback: Boolean, val addresses: List<InetAddress>,
        /** The networks it leads to. Empty if the system does not say. */
        val subnets: List<Subnet> = emptyList(),
        /** The number that is the scope of link-local IPv6 addresses. 0 if it is not known. */
        val index: Int = 0,
    )

    /**
     * The addresses that share their first [prefix] bits with [address]. None if [prefix] is not possible, and also
     * with 0, which would be every address and is what a system may say that does not know.
     */
    class Subnet(private val address: InetAddress, private val prefix: Int) {
        operator fun contains(other: InetAddress): Boolean {
            val ours = address.address
            val theirs = other.address
            if (ours.size != theirs.size || prefix !in 1..8 * ours.size) return false
            return (0 until prefix).all { bit -> (ours[bit / 8].toInt() xor theirs[bit / 8].toInt()) and (0x80 shr bit % 8) == 0 }
        }
    }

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

    /**
     * Whether [caller], who calls a local address of this phone, comes from a network of the phone that is not local:
     * Linux in the VM, for example, can call the phone's Wi-Fi address.
     *
     * If the caller's address is in a local network too, that one wins. The VM or a VPN may happen to use the same
     * addresses as the Wi-Fi, and that must never lock a real browser out.
     *
     * Unlike [isLocal] this lets through what it cannot tell. An interface whose subnets are not known refuses
     * nobody, and if it is a local one, the caller may be in its network. A caller in no network of the phone is let
     * through too. The called address was judged before, and the login comes after.
     */
    fun isFromElsewhere(caller: InetAddress, interfaces: List<Interface>): Boolean {
        if (isLinkLocalIpv6(caller)) {
            // Every interface has this network. The scope says on which one the call came in.
            val scope = (caller as Inet6Address).scopeId
            return scope != 0 && interfaces.any { it.index == scope && !it.isLocal }
        }
        val owners = interfaces.filter { owner -> owner.subnets.any { caller in it } }
        return owners.isNotEmpty() && owners.none { it.isLocal } && interfaces.none { it.isLocal && it.mayReach(caller) }
    }

    /** Whether it has an address of the same family as [caller], not only a link-local one, whose subnet is not known. */
    private fun Interface.mayReach(caller: InetAddress) = addresses.any { own ->
        own.address.size == caller.address.size && !isLinkLocalIpv6(own) && subnets.none { own in it }
    }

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

    /** The name of the interface that [address], one of this phone without brackets, belongs to. Null if there is none. */
    fun interfaceOf(address: String, interfaces: List<Interface>): String? =
        inUrl(address).let { host -> interfaces.firstOrNull { owner -> owner.addresses.any { host(it) == host } }?.name }

    /**
     * What the log may say of [browser], the address of a browser as text that is reached [through] the interface of that
     * name: the address if it is for private use, otherwise only whose network it is in. Null if it is in no network of
     * a local interface, by the same rules as [isFromElsewhere] and [hiding], also if it is one of this phone that is
     * not local, or no address at all. Never looks up a name.
     */
    fun nameable(browser: String, through: String, interfaces: List<Interface>): String? {
        val address = parsed(browser) ?: return null
        if (interfaces.any { !it.isLocal && address in it.addresses }) return null
        val names = interfaces.filter { it.isLocal && it.subnets.any { subnet -> address in subnet } }.map { it.name }
        val name = when {
            through in names -> through
            // Every interface has this network, so another one's says nothing.
            isLinkLocalIpv6(address) -> null
            else -> names.firstOrNull()
        } ?: return null
        return if (isPrivate(address)) host(address) else "a browser on $name's network"
    }

    /** Whether [address], as text without brackets, says nothing outside its network, see the other [isPrivate]. */
    fun isPrivate(address: String): Boolean = parsed(address)?.let(::isPrivate) == true

    /** IPv4 of private networks, link-local and CGNAT, and unique local IPv6, fc00::/7. */
    private fun isPrivate(address: InetAddress) = when (address) {
        is Inet4Address -> address.isSiteLocalAddress || address.isLinkLocalAddress || isCgnat(address)
        else -> address.address[0].toInt() and 0xfe == 0xfc
    }

    private fun parsed(address: String): InetAddress? {
        val numeric = when {
            ':' in address -> address.all { it in "0123456789abcdefABCDEF:." }
            else -> address.split('.').let { parts ->
                parts.size == 4 && parts.all { part -> part.length in 1..3 && part.all { it in '0'..'9' } && part.toInt() <= 255 }
            }
        }
        return try {
            if (numeric) InetAddress.getByName(address) else null
        } catch (_: UnknownHostException) {
            null
        }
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
        Interface(
            source.name, source.isUp, source.isLoopback, source.inetAddresses.toList(),
            source.interfaceAddresses.orEmpty().mapNotNull { entry -> entry?.address?.let { Subnet(it, entry.networkPrefixLength.toInt()) } },
            source.index,
        )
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
