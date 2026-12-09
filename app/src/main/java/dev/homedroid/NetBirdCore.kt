package dev.homedroid

import java.net.URI

/** Validation and the netbirdd command line, kept free of Android for JVM tests. */
object NetBirdCore {
    const val PROXY_PORT = 1056

    /** The daemon's name in the Supervisor. */
    const val SERVICE = "netbirdd"

    private val HOSTNAME = Regex("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?")

    /** Returns an error message, or null if [host] can name the peer. */
    fun hostnameError(host: String): String? =
        if (HOSTNAME.matches(host)) null else "Use letters, digits and dashes for the device name"

    /** Empty means NetBird Cloud. Anything else must be an https:// address. */
    fun managementUrlError(url: String): String? {
        if (url.isEmpty()) return null
        val uri = runCatching { URI(url) }.getOrNull()
        return if (uri?.scheme == "https" && !uri.host.isNullOrEmpty() && uri.userInfo == null) null
        else "Use an https:// address for the management server"
    }

    /**
     * [ports] are the TCP ports NetBird peers may reach; netbirdd listens on the NetBird address
     * only on those and relays each connection to 127.0.0.1. Every other port stays closed.
     */
    fun command(
        exe: String, dir: String, socket: String, hostname: String, managementUrl: String, proxy: Boolean,
        ports: Collection<Int> = emptyList(),
    ): List<String> {
        val args = mutableListOf(exe, "--statedir=$dir", "--socket=$socket", "--hostname=$hostname")
        if (managementUrl.isNotEmpty()) args += "--management-url=$managementUrl"
        if (proxy) args += "--socks5=127.0.0.1:$PROXY_PORT"
        val open = ports.filter { it in 1..65535 }.distinct().sorted()
        if (open.isNotEmpty()) args += "--ports=" + open.joinToString(",")
        return args
    }
}
