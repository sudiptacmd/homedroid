package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure logic for Tailscale Services (https://tailscale.com/docs/features/tailscale-services).
 *
 * A Service is a named, stable resource in the tailnet (`svc:<name>`) with its own virtual IP,
 * independent of the phone's device address. Homedroid creates it through the Tailscale API,
 * configures the phone as a Service host with `tailscale serve --service=...`, advertises the
 * endpoint, and asks the API to approve this host (an admin or auto-approval policy can also do
 * that). Every Service gets its own HTTPS port on its own TailVIP, so all of them can use 443.
 *
 * No Android imports and no I/O: the HTTP calls live in [TailscaleApi], and the command/JSON
 * handling here is covered by JVM unit tests.
 */
object TailscaleServiceCore {
    /** Every Service endpoint Homedroid creates is HTTPS on its own TailVIP. */
    const val LISTEN_PORT = 443

    /** Tailscale API base and default tailnet (the one the API token belongs to). */
    const val API_BASE = "https://api.tailscale.com/api/v2"
    const val DEFAULT_TAILNET = "-"

    private val NAME = Regex("[a-z0-9]([a-z0-9-]*[a-z0-9])?")
    private const val MAX_LABEL = 63

    /** The Service name for a catalog module id, e.g. `homeassistant` → `svc:homeassistant`. */
    fun serviceName(appId: String): String? =
        appId.takeIf { NAME.matches(it) && it.length <= MAX_LABEL }?.let { "svc:$it" }

    /** Normalizes a Service name or MagicDNS name to its bare label (no `svc:`, no trailing dot). */
    fun normalizeName(raw: String): String? =
        raw.trim().lowercase().removePrefix("svc:").substringBefore('.').removeSuffix(".")
            .takeIf { NAME.matches(it) && it.length <= MAX_LABEL }

    /**
     * Picks a name for [appId] when [taken] already holds names in the tailnet. Homedroid never
     * reuses an existing name (even one created by this phone): it always takes the next free
     * `svc:<appId>-2`, `svc:<appId>-3`, … suffix. [taken] may hold `svc:` names, bare labels or
     * MagicDNS hostnames. Returns null when [appId] isn't a valid DNS label.
     */
    fun allocateName(appId: String, taken: Collection<String>): String? {
        val stem = serviceName(appId)?.removePrefix("svc:") ?: return null
        val used = taken.mapNotNull(::normalizeName).toSet()
        if (stem !in used) return "svc:$stem"
        var n = 2
        while (stem.length + 1 + n.toString().length <= MAX_LABEL) {
            val candidate = "$stem-$n"
            if (candidate !in used) return "svc:$candidate"
            n++
        }
        return null
    }

    /** Service names returned by `GET /tailnet/-/vip-services`, as `svc:<name>`. */
    fun parseServices(json: String): List<String> {
        val arr = runCatching { JSONObject(json).optJSONArray("vipServices") }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("name")?.takeIf(::isServiceName) }
    }

    /** Bare labels of Services and device hostnames in the tailnet, to avoid name collisions. */
    fun takenNames(services: Collection<String>, devices: List<Device>): Set<String> =
        services.mapNotNull(::normalizeName).toSet() +
            devices.flatMap { it.hostnames }.mapNotNull(::normalizeName).toSet()

    data class Device(
        val id: String,
        val nodeId: String,
        val hostnames: List<String>,
        val addresses: List<String>,
        val tags: List<String>,
    ) {
        /** The device id accepted by the approval endpoint (nodeId preferred). */
        val approvalId: String get() = nodeId.ifEmpty { id }
    }

    /** Devices from `GET /tailnet/-/devices`; malformed JSON yields an empty list. */
    fun parseDevices(json: String): List<Device> {
        val arr = runCatching { JSONObject(json).optJSONArray("devices") }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id")
            val nodeId = o.optString("nodeId")
            if (id.isEmpty() && nodeId.isEmpty()) return@mapNotNull null
            val names = listOfNotNull(o.optString("name"), o.optString("hostname"))
                .filter { it.isNotEmpty() }
            val addrs = o.optJSONArray("addresses")?.let { a ->
                (0 until a.length()).mapNotNull { a.optString(it).takeIf(String::isNotEmpty) }
            }.orEmpty()
            val tags = o.optJSONArray("tags")?.let { a ->
                (0 until a.length()).mapNotNull { a.optString(it).takeIf(String::isNotEmpty) }
            }.orEmpty()
            Device(id, nodeId, names, addrs, tags)
        }
    }

    /** Finds this phone in the tailnet by its MagicDNS hostname or one of its tailnet addresses. */
    fun findDevice(devices: List<Device>, hostname: String, ips: List<String>): Device? {
        val host = normalizeName(hostname)
        val addresses = ips.map { it.trim().substringBefore('%') }.toSet()
        return devices.firstOrNull { d -> host != null && d.hostnames.any { normalizeName(it) == host } }
            ?: devices.firstOrNull { d -> addresses.isNotEmpty() && d.addresses.any { it in addresses } }
    }

    /** `{"approved": true, ...}` from an approval response; null when unparseable. */
    fun parseApproved(json: String): Boolean? = runCatching {
        val o = JSONObject(json)
        if (o.has("approved")) o.getBoolean("approved") else null
    }.getOrNull()

    /** Body for `PUT /tailnet/-/vip-services/<name>`, defining [name] with [port] as its TCP endpoint. */
    fun createBody(name: String, port: Int = LISTEN_PORT): String =
        JSONObject().put("name", name)
            .put("ports", JSONArray().put("tcp:$port"))
            .toString()

    /** Body for `POST /tailnet/-/services/<name>/device/<deviceId>/approved`. */
    fun approvalBody(approved: Boolean = true): String =
        JSONObject().put("approved", approved).toString()

    /** Configures this phone as a Service host for [service], forwarding to [localPort]. */
    fun configureCommand(service: String, localPort: Int, listen: Int = LISTEN_PORT): List<String> =
        listOf("serve", "--bg", "--yes", "--service=$service", "--https=$listen", "127.0.0.1:$localPort")

    /** Advertises this node as a host for [service]. */
    fun advertiseCommand(service: String): List<String> = listOf("serve", "advertise", service)

    /** Gracefully stops accepting new connections for [service] before removing it. */
    fun drainCommand(service: String): List<String> = listOf("serve", "drain", service)

    /** The MagicDNS address other tailnet devices use to reach [service]. */
    fun serviceUrl(service: String, magicDnsSuffix: String, listen: Int = LISTEN_PORT): String? {
        if (!isServiceName(service)) return null
        val stem = normalizeName(service) ?: return null
        val suffix = magicDnsSuffix.trim().trimEnd('.').takeIf { it.isNotEmpty() } ?: return null
        // HTTPS already defaults to 443, so the usual Service address stays short.
        return "https://$stem.$suffix${if (listen == 443) "" else ":$listen"}"
    }

    fun isServiceName(name: String) = name.startsWith("svc:") && normalizeName(name) != null

    /**
     * The Authorization header for the API: personal API access tokens (`tskey-api-…`) use HTTP
     * Basic with the token as the username and an empty password, exactly like
     * tailscale-client-go-v2; OAuth access tokens use Bearer.
     */
    fun authorization(token: String): String {
        val key = token.trim()
        return if (key.startsWith("tskey-api-"))
            "Basic " + java.util.Base64.getEncoder().encodeToString("$key:".toByteArray(Charsets.UTF_8))
        else "Bearer $key"
    }

    /** Shown when no free `svc:<appId>-<n>` label fits in a DNS name. */
    fun nameError(appId: String) = "Could not find a free Tailscale Service name for $appId"

    /** Keeps only the approval entries for [services] still published, so removed routes leave nothing behind. */
    fun pruneApprovals(json: String, services: Set<String>): String {
        val saved = runCatching { JSONObject(json) }.getOrDefault(JSONObject())
        val kept = JSONObject()
        for (key in saved.keys()) if (key in services) kept.put(key, saved.get(key))
        return kept.toString()
    }
}
