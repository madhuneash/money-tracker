package app.moneytracker.ui.laptop

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket

/**
 * Finds the laptop's phone link on this Wi-Fi, so nobody has to look up an address: it knocks on the
 * link's port at each address of the phone's own home network and lists the ones that answer.
 * Nothing is sent and nothing is trusted here; the certificate check while pairing still decides.
 */
object LaptopFinder {
    /** Addresses where something is listening on [port], nearest first. Empty when not on Wi-Fi. */
    suspend fun find(port: Int = 8443): List<String> = withContext(Dispatchers.IO) {
        val gate = Semaphore(64)
        coroutineScope {
            neighbours().map { a ->
                async { gate.withPermit { if (answers(a, port)) a.hostAddress else null } }
            }.awaitAll().filterNotNull()
        }
    }

    /** Every other address on the phone's Wi-Fi network (home networks only, at most 1022 of them). */
    fun neighbours(): List<Inet4Address> {
        val wifi = runCatching { NetworkInterface.getNetworkInterfaces().toList() }.getOrDefault(emptyList())
            .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) && WIFI.any(it.name::startsWith) }
        return wifi.flatMap { it.interfaceAddresses }
            .filter { it.address is Inet4Address && it.address.isSiteLocalAddress }
            .flatMap { neighbours(it.address as Inet4Address, it.networkPrefixLength.toInt()) }
            .distinct()
    }

    /** The addresses next to [own] in a network of [prefixLength] bits; very large networks are cut to own /24. */
    fun neighbours(own: Inet4Address, prefixLength: Int): List<Inet4Address> {
        val prefix = if (prefixLength in 22..30) prefixLength else 24
        val ip = own.address.fold(0) { acc, b -> (acc shl 8) or (b.toInt() and 0xff) }
        val net = ip and (-1 shl (32 - prefix))
        val size = 1 shl (32 - prefix)
        return (1 until size - 1).map { net + it }.filter { it != ip }.map { n ->
            InetAddress.getByAddress(byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte())) as Inet4Address
        }
    }

    private fun answers(address: InetAddress, port: Int) = runCatching {
        Socket().use { it.connect(InetSocketAddress(address, port), 500) }
    }.isSuccess

    private val WIFI = listOf("wlan", "eth", "swlan")
}
