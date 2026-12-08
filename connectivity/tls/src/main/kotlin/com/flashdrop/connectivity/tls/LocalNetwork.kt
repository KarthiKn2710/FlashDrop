package com.flashdrop.connectivity.tls

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketException

/**
 * The device's own local-network IPv4 addresses: Wi-Fi and Ethernet only. Mobile data, VPN and
 * Wi-Fi Direct group interfaces are left out, since no nearby phone can reach them.
 */
object LocalNetwork {

    class Subnet(val address: Inet4Address, val prefix: Int) {
        val host: String get() = address.hostAddress.orEmpty()
        fun contains(other: InetAddress): Boolean =
            other is Inet4Address && samePrefix(address.address, other.address, prefix)
    }

    fun subnets(context: Context): List<Subnet> {
        val excluded = excludedInterfaces(context)
        return try {
            NetworkInterface.getNetworkInterfaces().asSequence()
                .filter { it.isUp && !it.isLoopback && !it.isVirtual && it.name !in excluded && !isExcludedName(it.name) }
                .flatMap { it.interfaceAddresses.asSequence() }
                .mapNotNull { a -> (a.address as? Inet4Address)?.let { Subnet(it, a.networkPrefixLength.toInt()) } }
                .filter { !it.address.isLinkLocalAddress }
                .toList()
        } catch (e: SocketException) {
            emptyList()
        }
    }

    fun addresses(context: Context): List<String> = subnets(context).map { it.host }.filter { it.isNotEmpty() }

    /** True when [host] (a literal IPv4 address) is on one of this device's local subnets. */
    fun isOnLocalSubnet(context: Context, host: String): Boolean {
        val address = parseIpv4(host) ?: return false
        return subnets(context).any { it.contains(address) }
    }

    fun parseIpv4(host: String): Inet4Address? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val bytes = ByteArray(4)
        for (i in 0..3) bytes[i] = (parts[i].toIntOrNull()?.takeIf { it in 0..255 } ?: return null).toByte()
        return InetAddress.getByAddress(bytes) as? Inet4Address
    }

    fun samePrefix(a: ByteArray, b: ByteArray, prefix: Int): Boolean {
        if (a.size != b.size || prefix <= 0) return false
        var bits = prefix
        for (i in a.indices) {
            if (bits <= 0) return true
            val mask = if (bits >= 8) 0xFF else (0xFF shl (8 - bits)) and 0xFF
            if ((a[i].toInt() and mask) != (b[i].toInt() and mask)) return false
            bits -= 8
        }
        return true
    }

    /** Interfaces of networks Android itself reports as mobile data or VPN. */
    @Suppress("DEPRECATION") // allNetworks is the only synchronous way to list every network
    private fun excludedInterfaces(context: Context): Set<String> {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return emptySet()
        return try {
            cm.allNetworks.mapNotNullTo(HashSet()) { network ->
                val caps = cm.getNetworkCapabilities(network) ?: return@mapNotNullTo null
                val remote = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                if (remote) cm.getLinkProperties(network)?.interfaceName else null
            }
        } catch (e: SecurityException) {
            emptySet()
        }
    }

    private val EXCLUDED_PREFIXES = listOf("p2p", "rmnet", "ccmni", "v4-", "clat", "tun", "ppp", "ipsec", "dummy", "rev_rmnet", "seth")

    private fun isExcludedName(name: String) = EXCLUDED_PREFIXES.any { name.startsWith(it) }
}
