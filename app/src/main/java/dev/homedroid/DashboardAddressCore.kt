package dev.homedroid

import java.net.Inet4Address
import java.net.InetAddress

internal object DashboardAddressCore {
    data class LanLink(val active: Boolean, val addresses: List<InetAddress>)

    fun preferredIpv4(links: List<LanLink>, fallback: () -> List<String>): String? =
        links.sortedByDescending { it.active }.asSequence()
            .flatMap { it.addresses.asSequence() }
            .filterIsInstance<Inet4Address>()
            .filterNot { it.isAnyLocalAddress || it.isLoopbackAddress || it.isMulticastAddress }
            .mapNotNull { it.hostAddress }
            .firstOrNull() ?: fallback().firstOrNull()
}
