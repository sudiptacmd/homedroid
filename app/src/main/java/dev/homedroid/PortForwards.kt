package dev.homedroid

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetAddress
import java.net.NetworkInterface
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The built-in port forwarder: rules in port-forwards.json, one [PortForwarder] per enabled rule. They start and stop
 * with the dashboard (the server), and a rule change restarts only the rules whose listen/destination settings changed.
 * Status is cached here and read without I/O; rules that couldn't open their port are retried every 30 seconds.
 * Clients are judged with the Firewall rules for web sites and everything (see [PortForwardCore.FIREWALL_SCOPE]);
 * rules that listen on localhost only skip that check, since only programs on this phone (tunnels, Tailscale) can reach them.
 */
class PortForwards(
    ctx: Context,
    private val reserved: () -> Set<Int>,
    private val firewallRules: () -> List<FirewallCore.Rule>,
) {
    private val file = File(ctx.filesDir, "port-forwards.json")
    private val rnd = SecureRandom()
    private val total = AtomicInteger()

    @Volatile private var rules: List<PortForwardCore.Rule> = try { PortForwardCore.load(file.readText()) } catch (_: Exception) { emptyList() }
    private val running = HashMap<String, PortForwarder>()
    private val errors = HashMap<String, String>()
    @Volatile private var started = false
    private var retry: ScheduledExecutorService? = null

    @Volatile private var ownCache: Pair<Long, List<ByteArray>> = 0L to emptyList()

    /** Every address of this phone, cached for 10 seconds; destinations equal to one are refused. */
    private fun ownAddresses(): List<ByteArray> {
        val now = System.nanoTime()
        ownCache.let { if ((now - it.first) / 1_000_000 < 10_000 && it.second.isNotEmpty()) return it.second }
        val list = try {
            NetworkInterface.getNetworkInterfaces().toList().flatMap { n -> n.inetAddresses.toList().mapNotNull { FirewallCore.parseIp(it.hostAddress ?: "") } }
        } catch (_: Exception) { emptyList() }
        ownCache = now to list
        return list
    }

    private fun interfaceAddresses(): List<Pair<String, ByteArray>> = try {
        NetworkInterface.getNetworkInterfaces().toList().filter { runCatching { it.isUp }.getOrDefault(false) }
            .flatMap { n -> n.inetAddresses.toList().mapNotNull { a -> FirewallCore.parseIp(a.hostAddress ?: "")?.let { n.name to it } } }
    } catch (_: Exception) { emptyList() }

    private fun destinations(host: String): List<InetAddress> =
        PortForwardCore.usableDestinations(InetAddress.getAllByName(host).toList(), ownAddresses())

    @Synchronized
    fun start() {
        started = true
        applyRunning()
        retry = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "portfwd-retry").apply { isDaemon = true } }.also {
            it.scheduleWithFixedDelay({ runCatching { retryFailed() } }, 30, 30, TimeUnit.SECONDS)
        }
    }

    @Synchronized
    fun stop() {
        started = false
        retry?.shutdownNow(); retry = null
        running.values.forEach { it.close() }
        running.clear(); errors.clear()
    }

    private fun bindAddress(rule: PortForwardCore.Rule): InetAddress? = when (rule.bind) {
        "localhost" -> InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        "tailscale" -> PortForwardCore.tailscaleAddress(interfaceAddresses())?.let { InetAddress.getByAddress(it) }
            ?: throw java.io.IOException("This phone has no Tailscale interface address. Homedroid's own Tailscale (userspace) reaches \"This phone only\" rules instead.")
        else -> null
    }

    private fun launch(rule: PortForwardCore.Rule) {
        val trustLocal = rule.bind == "localhost"
        try {
            val fw = PortForwarder(rule, bindAddress(rule), ::destinations, { ip ->
                trustLocal || FirewallCore.allows(firewallRules(), PortForwardCore.FIREWALL_SCOPE, FirewallCore.parseIp(ip.hostAddress ?: ""))
            }, total)
            fw.start()
            running[rule.id] = fw; errors.remove(rule.id)
        } catch (e: Exception) {
            errors[rule.id] = when (e) {
                is java.net.BindException -> "Port ${rule.listenPort} is already in use"
                else -> e.message ?: "Couldn't listen on port ${rule.listenPort}"
            }
        }
    }

    /** Brings the running forwarders in line with [rules]: stops removed or changed ones, starts new ones. */
    @Synchronized
    private fun applyRunning() {
        if (!started) return
        val (stop, start) = PortForwardCore.diff(running.mapValues { it.value.rule }, rules)
        stop.forEach { running.remove(it)?.close() }
        errors.keys.retainAll(rules.filter { it.enabled }.map { it.id }.toSet())
        // A rule whose last start failed is retried on every change and by the timer; a changed rule starts fresh.
        val start2 = (start + rules.filter { it.enabled && it.id in errors && start.none { s -> s.id == it.id } })
        for (r in start2) { errors.remove(r.id); launch(r) }
    }

    @Synchronized
    private fun retryFailed() {
        if (!started) return
        for (r in rules.filter { it.enabled && it.id in errors }) { errors.remove(r.id); launch(r) }
    }

    private fun newId() = ByteArray(4).also { rnd.nextBytes(it) }.joinToString("") { "%02x".format(it) }

    @Synchronized
    private fun json(): JSONObject {
        val arr = JSONArray()
        for (r in rules) {
            val f = running[r.id]
            val state = when {
                !r.enabled -> "off"
                f != null -> "listening"
                errors.containsKey(r.id) -> "error"
                else -> "starting"
            }
            arr.put(r.toJson().put("state", state).put("error", errors[r.id] ?: JSONObject.NULL)
                .put("connections", f?.connections?.get() ?: 0).put("bytesUp", f?.bytesUp?.get() ?: 0L).put("bytesDown", f?.bytesDown?.get() ?: 0L))
        }
        return JSONObject().put("rules", arr).put("max", PortForwardCore.MAX_RULES)
            .put("reserved", JSONArray((reserved() + PortForwardCore.BUILTIN_PORTS).sorted()))
    }

    /** [fromPeer]: the request came from another phone in the cluster, which may look but never change rules. */
    fun handle(r: Request, seg: List<String>, fromPeer: Boolean): Response {
        if (r.method == "GET" && seg.isEmpty()) return Response.json(json())
        if (fromPeer) return Response.error(403, "Port forwarding can only be changed from this phone's own dashboard")
        return when {
            r.method == "POST" && seg.isEmpty() -> save(r)
            r.method == "DELETE" && seg.size == 1 -> delete(seg[0])
            else -> Response.error(404, "No such port forwarding endpoint")
        }
    }

    @Synchronized
    private fun commit(next: List<PortForwardCore.Rule>): Response? {
        if (!writeDurably(file, PortForwardCore.toFile(next).toByteArray())) return Response.error(500, "Couldn't save the rules")
        rules = next
        applyRunning()
        return null
    }

    @Synchronized
    private fun save(r: Request): Response {
        val next = PortForwardCore.upsert(rules, r.json(), reserved(), ::newId).getOrElse { return Response.error(400, it.message ?: "Invalid rule") }
        commit(next)?.let { return it }
        return Response.json(json())
    }

    @Synchronized
    private fun delete(id: String): Response {
        if (rules.none { it.id == id }) return Response.error(404, "No such forwarding rule")
        commit(rules.filter { it.id != id })?.let { return it }
        return Response.json(json())
    }
}
