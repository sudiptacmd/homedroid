package dev.homedroid

import java.net.URI
import java.util.Locale

/** Scope guest discovery to a browser origin on a directly attached private network. */
object DirectShareNetworkCore {
    private val privateNetworks = listOf("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "fc00::/7")
        .map { FirewallCore.parseCidr(it)!! }

    fun scope(remote: String, headers: Map<String, String>, networks: List<Cidr>): String? {
        val origin = runCatching { URI(headers["origin"] ?: return null) }.getOrNull() ?: return null
        if (origin.host == null || !AuthSecurity.browserAllowed("POST", headers)) return null
        val address = FirewallCore.parseIp(remote) ?: return null
        val peer = if (FirewallCore.loopback(address)) {
            // A loopback reverse proxy can supply its most recent hop. Public tunnel visitors
            // and proxies without an original address stay outside the device list.
            if ("cf-connecting-ip" in headers) return null
            val forwarded = headers["x-forwarded-for"]?.substringAfterLast(',')
            if (forwarded == null) {
                val local = origin.host == "localhost" ||
                    FirewallCore.parseIp(origin.host)?.let(FirewallCore::loopback) == true
                return if (local) origin.toString().lowercase(Locale.ROOT) else null
            }
            if (origin.scheme != "https" || headers["x-forwarded-proto"] != "https") return null
            FirewallCore.parseIp(forwarded) ?: return null
        } else address
        if (privateNetworks.none { it.contains(peer) }) return null
        val network = networks.filter { it.contains(peer) }.maxByOrNull { it.prefix } ?: return null
        if (origin.scheme == "http") {
            val destination = FirewallCore.parseIp(origin.host) ?: return null
            if (!network.contains(destination)) return null
        }
        return "${origin.toString().lowercase(Locale.ROOT)}@${network}"
    }
}
