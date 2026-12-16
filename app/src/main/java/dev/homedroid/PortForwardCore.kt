package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress

/**
 * Rules and validation for the built-in port forwarder ([PortForwards]); no Android imports so it can be tested.
 * A rule relays connections (TCP), datagrams (UDP) or both from a port on this phone to a device on the local
 * network. Destinations are limited to private ranges and never to this phone itself, so a rule can't expose
 * loopback-only services.
 */
object PortForwardCore {
    const val MAX_RULES = 32
    const val MAX_NAME = 40
    const val MIN_LISTEN_PORT = 1024
    val PROTOCOLS = setOf("tcp", "udp", "both")
    /** all interfaces; this phone only (also what Tailscale's userspace mode and tunnels reach); a Tailscale interface address. */
    val BINDS = setOf("all", "localhost", "tailscale")

    /** Ports Homedroid itself listens on: dashboard, cluster, web, AI, solver, repeater proxies, Tailscale, SSH default. */
    val BUILTIN_PORTS = setOf(8800, 8801, 8080, 8090, 8091, 8191, 8282, 8283, 8284, 1053, 1055, 8022)

    /** The Firewall scope clients are judged by: rules for web sites and for everything (not the dashboard-only ones). */
    const val FIREWALL_SCOPE = "web"

    data class Rule(
        val id: String,
        val name: String,
        val listenPort: Int,
        val host: String,
        val port: Int,
        val protocol: String,
        val bind: String,
        val enabled: Boolean,
    ) {
        val tcp get() = protocol == "tcp" || protocol == "both"
        val udp get() = protocol == "udp" || protocol == "both"

        /** What a running forwarder depends on; a rename or an on/off switch alone doesn't restart anything else. */
        fun runtimeKey() = listOf(listenPort, host, port, protocol, bind)

        fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("listenPort", listenPort)
            .put("host", host).put("port", port).put("protocol", protocol).put("bind", bind).put("enabled", enabled)
    }

    private val PRIVATE = listOf(
        "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "100.64.0.0/10", "fc00::/7", "fe80::/10",
    ).map { FirewallCore.parseCidr(it)!! }

    /** True for private/LAN addresses: RFC 1918, link-local, CGNAT (Tailscale) and IPv6 ULA/link-local. */
    fun destinationAllowed(ip: ByteArray): Boolean = !FirewallCore.loopback(ip) && PRIVATE.any { it.contains(ip) }

    /** The addresses of [resolved] a forward may connect to: private ranges, never one of this phone's [own] addresses. */
    fun usableDestinations(resolved: List<InetAddress>, own: Collection<ByteArray>): List<InetAddress> =
        resolved.filter { a ->
            val b = FirewallCore.parseIp(a.hostAddress ?: return@filter false) ?: return@filter false
            destinationAllowed(b) && own.none { it.contentEquals(b) }
        }

    /** Interfaces a VPN-mode Tailscale uses: Linux/root "tailscale0", or the official Android app's "tun*". Carrier CGNAT (rmnet*) is not one. */
    fun tailscaleInterface(name: String) = name == "tailscale0" || Regex("tun[0-9]+").matches(name)

    /** The first IPv4 in 100.64.0.0/10 on a Tailscale interface among ([interface name], address) pairs. */
    fun tailscaleAddress(addresses: List<Pair<String, ByteArray>>): ByteArray? {
        val cgnat = FirewallCore.parseCidr("100.64.0.0/10")!!
        return addresses.firstOrNull { (n, a) -> tailscaleInterface(n) && a.size == 4 && cgnat.contains(a) }?.second
    }

    private val HOSTNAME = Regex("[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?(\\.[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*")

    /** The normalized destination ([host] as an IP literal or a lowercase hostname), or an error message. */
    fun cleanHost(raw: String): Result<String> {
        val s = raw.trim().removePrefix("[").removeSuffix("]")
        if (s.isEmpty()) return fail("Enter the address of the device to forward to")
        if ('%' in s) return fail("Scope ids (like %wlan0) aren't supported; use the device's IPv4 address")
        if (s.any { it.isISOControl() || it.isWhitespace() }) return fail("The address can't contain spaces")
        val ip = FirewallCore.parseIp(s)
        if (ip != null) {
            if (!destinationAllowed(ip)) {
                return fail(if (FirewallCore.loopback(ip)) "Loopback addresses aren't allowed: that would expose services on this phone"
                else "Only addresses on your own network are allowed (like 192.168.1.20, 10.x, 172.16-31.x, 169.254.x, 100.64-127.x or fc00::/7)")
            }
            return Result.success(FirewallCore.format(ip))
        }
        if (':' in s || s.all { it.isDigit() || it == '.' }) return fail("\"${s.take(60)}\" isn't a valid IP address")
        val name = s.lowercase().removeSuffix(".")
        if (name.length > 253 || !HOSTNAME.matches(name)) return fail("\"${s.take(60)}\" isn't a valid hostname")
        if (name == "localhost" || name.endsWith(".localhost")) return fail("Loopback addresses aren't allowed: that would expose services on this phone")
        return Result.success(name)
    }

    private fun <T> fail(msg: String): Result<T> = Result.failure(IllegalArgumentException(msg))

    private fun intOf(o: JSONObject, key: String): Int? = when (val v = o.opt(key)) {
        is Int -> v
        is Long -> v.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()
        is String -> v.trim().takeIf { Regex("[0-9]{1,6}").matches(it) }?.toInt()
        else -> null
    }

    /** Why [port] can't be a listen port, or null. [reserved] holds Homedroid's own and the modules' ports. */
    fun listenPortError(port: Int?, reserved: Set<Int>): String? = when {
        port == null -> "Enter the port to listen on"
        port !in MIN_LISTEN_PORT..65535 -> "The listen port must be between $MIN_LISTEN_PORT and 65535"
        port in reserved || port in BUILTIN_PORTS -> "Port $port is used by Homedroid or one of its modules; choose another"
        else -> null
    }

    /** One rule from a dashboard form; [id] is the existing rule's id or a new one. Cross-rule checks are in [validateSet]. */
    fun parseRule(o: JSONObject, id: String, reserved: Set<Int>): Result<Rule> {
        val name = o.optString("name").filter { !it.isISOControl() }.trim().take(MAX_NAME)
        val listen = intOf(o, "listenPort")
        listenPortError(listen, reserved)?.let { return fail(it) }
        val host = cleanHost(o.optString("host")).getOrElse { return Result.failure(it) }
        val port = intOf(o, "port")
        if (port == null || port !in 1..65535) return fail("The destination port must be between 1 and 65535")
        val protocol = o.optString("protocol", "tcp").ifEmpty { "tcp" }
        if (protocol !in PROTOCOLS) return fail("Protocol must be tcp, udp or both")
        val bind = o.optString("bind", "all").ifEmpty { "all" }
        if (bind !in BINDS) return fail("Listen on must be all, localhost or tailscale")
        val enabled = if (o.has("enabled")) o.optBoolean("enabled", true) else true
        return Result.success(Rule(id, name.ifEmpty { "$host:$port" }, listen!!, host, port, protocol, bind, enabled))
    }

    private fun overlap(a: Rule, b: Rule) = a.listenPort == b.listenPort && ((a.tcp && b.tcp) || (a.udp && b.udp))

    /** Rule-set checks: at most [MAX_RULES], and no two rules listening on the same port and protocol. */
    fun validateSet(rules: List<Rule>): String? {
        if (rules.size > MAX_RULES) return "That's more than $MAX_RULES rules"
        for (i in rules.indices) for (j in i + 1 until rules.size) {
            if (overlap(rules[i], rules[j])) return "Port ${rules[i].listenPort} is already used by \"${rules[j].name}\" for the same protocol"
        }
        return null
    }

    /** [current] with the rule in [o] added (no or unknown-free id) or replaced (known id), or an error message. */
    fun upsert(current: List<Rule>, o: JSONObject, reserved: Set<Int>, newId: () -> String): Result<List<Rule>> {
        val given = o.optString("id")
        val old = if (given.isEmpty()) null else current.firstOrNull { it.id == given }
        if (given.isNotEmpty() && old == null) return fail("No such forwarding rule")
        if (old == null && current.size >= MAX_RULES) return fail("That's the most rules this list holds ($MAX_RULES)")
        val rule = parseRule(o, old?.id ?: newId(), reserved).getOrElse { return Result.failure(it) }
        val next = if (old == null) current + rule else current.map { if (it.id == old.id) rule else it }
        validateSet(next)?.let { return fail(it) }
        return Result.success(next)
    }

    /** Parses the saved file; anything unreadable is skipped, and the list is cut to [MAX_RULES]. */
    fun load(text: String): List<Rule> = try {
        val arr = JSONObject(text).optJSONArray("rules") ?: JSONArray()
        val out = mutableListOf<Rule>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id").takeIf { it.isNotEmpty() } ?: continue
            // Saved rules skip the reserved-port check (a module added later must not delete a rule); only shape is checked.
            val r = parseRule(o, id, emptySet()).getOrNull() ?: continue
            if (out.none { it.id == id } && out.none { overlap(it, r) }) out += r
            if (out.size == MAX_RULES) break
        }
        out
    } catch (_: Exception) { emptyList() }

    fun toFile(rules: List<Rule>): String = JSONObject().put("rules", JSONArray(rules.map { it.toJson() })).toString(2)

    /** The rules that must be stopped and those that must be (re)started to go from [old] running rules to [next]. */
    fun diff(old: Map<String, Rule>, next: List<Rule>): Pair<List<String>, List<Rule>> {
        val wanted = next.filter { it.enabled }.associateBy { it.id }
        val stop = old.filter { (id, r) -> wanted[id]?.runtimeKey() != r.runtimeKey() }.keys.toList()
        val start = wanted.values.filter { old[it.id]?.runtimeKey() != it.runtimeKey() }
        return stop to start
    }
}
