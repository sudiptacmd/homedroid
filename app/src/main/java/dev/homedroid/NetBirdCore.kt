package dev.homedroid

import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean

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

    /**
     * The last status [fetch] returned, handed out without waiting. When it's older than
     * [maxAgeMs] one refresh is started through [run] (a background thread in the app), so a
     * slow or hung daemon never holds up the dashboard's polling.
     */
    class StatusCache<T>(
        initial: T,
        private val maxAgeMs: Long,
        private val clock: () -> Long = System::currentTimeMillis,
        private val run: (() -> Unit) -> Unit = { Thread(it, "netbird-status").apply { isDaemon = true; start() } },
        private val fetch: () -> T,
    ) {
        @Volatile private var value: T = initial
        @Volatile private var fetchedAt = Long.MIN_VALUE / 2
        private val refreshing = AtomicBoolean(false)

        fun get(): T {
            if (clock() - fetchedAt > maxAgeMs && refreshing.compareAndSet(false, true)) {
                run {
                    try { value = fetch(); fetchedAt = clock() } finally { refreshing.set(false) }
                }
            }
            return value
        }
    }
}
