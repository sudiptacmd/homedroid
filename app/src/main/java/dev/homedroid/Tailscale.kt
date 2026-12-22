package dev.homedroid

import android.net.LocalSocket
import android.net.LocalSocketAddress
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Tailscale in userspace mode: joins the phone to a tailnet without root or a VPN slot.
 *
 * tailscaled forwards connections to the phone's Tailscale address to 127.0.0.1 on the same
 * port, so every module is reachable at 100.x.y.z:<port> (or <hostname>:<port> with MagicDNS).
 * DNS is the exception: an app can't listen on 53, so our tailscaled (patched, see
 * native/patches/tailscale-local-port-map.patch) sends port 53 to [DNS_PORT], where AdGuard
 * Home answers. Tailnet devices can then use the phone as their DNS server.
 * Settings are applied with `tailscale up --reset`, so the dashboard is the source of truth (an optional
 * login server, such as Headscale, is passed with --login-server; changing it logs out and in again);
 * status is read straight from tailscaled's local API over its Unix socket.
 */
class Tailscale(private val p: Paths, private val c: Config) {
    val dir = File(p.root, "tailscale")
    private val socket = File(dir, "tailscaled.sock")
    private val authKeyFile = File(dir, "authkey")

    fun spec(): Spec {
        dir.mkdirs()
        val proxy = if (c.tailscaleProxy) listOf(
            "--socks5-server=127.0.0.1:$PROXY_PORT", "--outbound-http-proxy-listen=127.0.0.1:$PROXY_PORT",
        ) else emptyList()
        return Spec(
            "tailscaled",
            listOf(
                p.exe("tailscaled"), "--tun=userspace-networking", "--statedir=${dir.path}",
                "--socket=${socket.path}", "--port=0",
            ) + proxy,
            mapOf("TS_LOGS_DIR" to File(dir, "logs").path, "XDG_CACHE_HOME" to File(dir, "cache").path,
                "TS_LOCAL_PORT_MAP" to "53=$DNS_PORT"),
        )
    }

    /** Runs the CLI (tailscaled answers to the name "tailscale"); returns exit code and output. */
    private fun cli(args: List<String>, timeoutS: Long = 30): Pair<Int, String> {
        val proc = try {
            ProcessBuilder(listOf(File(p.bin, "tailscale").path, "--socket=${socket.path}") + args)
                .redirectErrorStream(true).apply { environment().putAll(p.env()) }.start()
        } catch (e: java.io.IOException) {
            return -1 to (e.message ?: "couldn't run tailscale")
        }
        val out = StringBuilder()
        val reader = ProcessOutputCore.reader("tailscale-cli-out", proc.inputStream) { synchronized(out) { out.appendLine(it) } }
        val done = proc.waitFor(timeoutS, TimeUnit.SECONDS)
        if (!done) proc.destroy()
        reader.join(1000)
        return (if (done) proc.exitValue() else -1) to synchronized(out) { out.toString().trim() }
    }

    /**
     * Applies the saved settings. Without an auth key this starts an interactive login: the
     * URL shows up in [status] for the user to open. Returns an error message, or null.
     */
    fun apply(): String? = synchronized(LOCK) {
        if (!waitForSocket()) return remember("tailscaled isn't running")
        val key = c.tailscaleAuthKey
        if (key.isNotEmpty()) {
            authKeyFile.writeText(key)
            authKeyFile.setReadable(false, false); authKeyFile.setReadable(true, true)
        } else authKeyFile.delete()
        // A different login server needs a new login: sign out of the old one first. The logout may fail when
        // the old server is gone; `up --reset` below still switches, so its result is ignored.
        val server = TailscaleLoginCore.normalize(c.tailscaleLoginServer).orEmpty()
        if (TailscaleLoginCore.logoutFirst(c.tailscaleLoginServerApplied, server, state().optString("BackendState"))) cli(listOf("logout"), 20)
        val args = mutableListOf("up", "--reset", "--timeout=${if (key.isEmpty()) 5 else 45}s", "--hostname=${c.tailscaleHostname}")
        if (key.isNotEmpty()) args += "--auth-key=file:${authKeyFile.path}"
        if (server.isNotEmpty()) args += "--login-server=$server"
        if (c.tailscaleExitNode) args += "--advertise-exit-node"
        c.tailscaleRoutes.takeIf { it.isNotEmpty() }?.let { args += "--advertise-routes=$it" }
        c.tailscaleTags.takeIf { it.isNotEmpty() }?.let { args += "--advertise-tags=$it" }
        val (rc, out) = cli(args, 60)
        // A timeout while waiting for the user to log in is expected.
        val loginPending = "To authenticate" in out || "timeout waiting" in out
        if (rc != 0 && !loginPending) return remember(out.lines().lastOrNull { it.isNotBlank() } ?: "tailscale up failed ($rc)")
        c.tailscaleLoginServerApplied = server
        val error = remember(applyServe())
        approveServices()
        return error
    }

    /**
     * Publishes the dashboard and every saved app over HTTPS: Serve on the tailnet, Funnel on
     * the internet, and named Tailscale Services (`--service=svc:...`) on their own TailVIPs.
     * Re-applies all routes after the one clean-slate reset, so a route the user saved for an
     * app survives restarts and updates (issue #120).
     */
    private fun applyServe(): String? {
        if (state().optString("BackendState") != "Running") return null
        val desired = TailscaleServeCore.parseRoutes(c.tailscaleAppRoutes)
        // Drain Services that were configured locally but are no longer desired, so removing one
        // doesn't abruptly drop live connections (Tailscale Services docs).
        val (_, configJson) = cli(listOf("serve", "get-config", "--all"), 10)
        // The config file uses lowercase keys; older CLI JSON output capitalizes them.
        val configured = runCatching {
            JSONObject(configJson).let { it.optJSONObject("services") ?: it.optJSONObject("Services") }
        }.getOrNull()
        val wantedServices = desired.mapNotNull { it.service }.toSet()
        configured?.keys()?.asSequence()?.filter { it !in wantedServices }?.forEach { service ->
            cli(TailscaleServiceCore.drainCommand(service), 15)
        }
        val plan = TailscaleServeCore.applyPlan(c.tailscaleServe, c.dashboardPort, desired)
        var error: String? = null
        // Every route runs even when one fails: a single bad route must not drop the others.
        for (command in plan) {
            val reset = command.getOrNull(1) == "reset"
            val (rc, out) = cli(command, if (reset) 15 else 20)
            if (rc == 0) continue
            // The CLI asks the admin to turn on HTTPS or Funnel for the tailnet and prints where.
            val message = out.lines().firstOrNull { "https://login.tailscale.com" in it }?.trim()?.let { "Needs a tailnet setting: $it" }
                ?: out.lines().lastOrNull { it.isNotBlank() } ?: "tailscale ${command.first()} failed ($rc)"
            if (!reset) error = error ?: message
        }
        return error
    }

    /**
     * Asks the Tailscale API to approve this phone as a host for every saved Service route.
     * An admin or an auto-approver policy may also do it; when that happens the API returns
     * `approved: true` and the dashboard shows the Service as ready. Only runs from [apply],
     * never from [status].
     */
    private fun approveServices() {
        val token = c.tailscaleApiToken.takeIf { it.isNotEmpty() } ?: return
        if (state().optString("BackendState") != "Running") return
        val services = TailscaleServeCore.parseRoutes(c.tailscaleAppRoutes)
            .mapNotNull { it.service?.takeIf { s -> TailscaleServiceCore.isServiceName(s) } }
        if (services.isEmpty()) {
            c.tailscaleServiceApprovals = "{}"
            return
        }
        val api = TailscaleApi()
        val (code, body) = api.listDevices(token)
        if (code != 200) return
        val raw = state()
        val ips = raw.optJSONArray("TailscaleIPs")?.let { arr ->
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotEmpty) }
        }.orEmpty()
        val self = TailscaleServiceCore.findDevice(TailscaleServiceCore.parseDevices(body), c.tailscaleHostname, ips + deviceAddresses())
            ?: return
        val approvals = JSONObject()
        for (service in services) {
            val (rc, out) = api.approve(token, service, self.approvalId)
            val approved = rc in 200..299 && (TailscaleServiceCore.parseApproved(out) ?: true)
            approvals.put(service, if (approved) "approved" else "pending")
        }
        c.tailscaleServiceApprovals = approvals.toString()
    }

    fun logout(): String? = synchronized(LOCK) {
        if (!waitForSocket(2)) return "tailscaled isn't running"
        val (rc, out) = cli(listOf("logout"), 20)
        return remember(if (rc == 0) null else out.ifEmpty { "logout failed ($rc)" })
    }

    private fun waitForSocket(seconds: Int = 20): Boolean {
        repeat(seconds * 4) {
            if (socket.exists() && get("/localapi/v0/status?peers=false") != null) return true
            Thread.sleep(250)
        }
        return false
    }

    private fun state() = get("/localapi/v0/status?peers=false")?.let(::JSONObject) ?: JSONObject()

    /** What the dashboard shows: login state, addresses, peers and the Serve address. */
    fun status(): JSONObject {
        val o = JSONObject().put("error", lastError ?: JSONObject.NULL)
        val raw = get("/localapi/v0/status")
        // Another VPN app holding a tailnet address (issue #206); a local interface scan, no network I/O.
        fun conflict(ips: List<String>) = TailscaleConflictCore.detect(deviceAddresses(), ips)?.let {
            o.put("vpnConflict", JSONObject().put("address", it.address).put("key", it.messageKey))
        }
        if (raw == null) { conflict(emptyList()); return o.put("state", "Stopped") }
        val s = JSONObject(raw)
        val own = s.optJSONArray("TailscaleIPs")
        conflict((0 until (own?.length() ?: 0)).map { own!!.getString(it) })
        val self = s.optJSONObject("Self")
        val dns = self?.optString("DNSName").orEmpty().trimEnd('.')
        val peers = s.optJSONObject("Peer")
        val online = peers?.keys()?.asSequence()?.count { peers.getJSONObject(it).optBoolean("Online") } ?: 0
        o.put("state", s.optString("BackendState"))
            .put("authUrl", s.optString("AuthURL"))
            .put("ips", s.optJSONArray("TailscaleIPs") ?: org.json.JSONArray())
            .put("dnsName", dns)
            .put("tailnet", s.optJSONObject("CurrentTailnet")?.optString("Name").orEmpty())
            .put("magicDns", s.optJSONObject("CurrentTailnet")?.optString("MagicDNSSuffix").orEmpty())
            .put("peers", peers?.length() ?: 0)
            .put("peersOnline", online)
            .put("version", s.optString("Version"))
        if (dns.isNotEmpty() && c.tailscaleServe != "off" && s.optString("BackendState") == "Running") o.put("serveUrl", "https://$dns")
        s.optJSONArray("Health")?.let { o.put("health", it) }
        if (s.optString("BackendState") == "Running") {
            val magicDns = o.optString("magicDns").ifEmpty { dns.substringAfter('.') }
            val saved = TailscaleServeCore.parseRoutes(c.tailscaleAppRoutes)
            val routes = org.json.JSONArray()
            saved.forEach {
                val entry = JSONObject().put("app", it.app).put("mode", it.mode).put("port", it.port).put("listen", it.listen)
                it.service?.let { service -> entry.put("service", service) }
                if (it.mode == "service") TailscaleServiceCore.serviceUrl(it.service.orEmpty(), magicDns, it.listen)?.let { url -> entry.put("url", url) }
                routes.put(entry)
            }
            o.put("routes", routes)
            o.put("serviceApprovals", runCatching { JSONObject(c.tailscaleServiceApprovals) }.getOrDefault(JSONObject()))
            val warnings = org.json.JSONArray()
            TailscaleServeCore.conflicts(listOfNotNull(TailscaleServeCore.dashboardRoute(c.tailscaleServe, c.dashboardPort)) + saved)
                .forEach { warnings.put(it) }
            o.put("serveWarnings", warnings)
        }
        return o
    }

    /** GET on the local API over the Unix socket; null if tailscaled isn't answering. */
    private fun get(path: String): String? = try {
        LocalSocket().use { s ->
            s.connect(LocalSocketAddress(socket.path, LocalSocketAddress.Namespace.FILESYSTEM))
            s.soTimeout = 5000
            s.outputStream.write("GET $path HTTP/1.0\r\nHost: local-tailscaled.sock\r\n\r\n".toByteArray())
            val text = s.inputStream.readBytes().toString(Charsets.UTF_8)
            val status = text.substringBefore("\r\n").split(' ').getOrNull(1)
            if (status == "200") text.substringAfter("\r\n\r\n") else null
        }
    } catch (_: Exception) {
        null
    }

    companion object {
        /** Addresses of every up interface; fast and local (no network I/O). Empty if the scan fails. */
        private fun deviceAddresses(): List<String> = try {
            java.net.NetworkInterface.getNetworkInterfaces().toList().filter { runCatching { it.isUp }.getOrDefault(false) }
                .flatMap { n -> n.inetAddresses.toList().mapNotNull { it.hostAddress } }
        } catch (_: Exception) {
            emptyList()
        }

        const val PROXY_PORT = 1055
        /** Where AdGuard Home serves plain DNS; see apps.json. */
        const val DNS_PORT = 1053
        private val LOCK = Any()

        /** The last error from applying settings, until the next successful apply. */
        @Volatile
        private var lastError: String? = null

        private fun remember(error: String?) = error.also { lastError = it }
    }
}
