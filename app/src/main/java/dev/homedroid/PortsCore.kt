package dev.homedroid

import org.json.JSONArray

internal object PortsCore {
    // Core and auxiliary service ports that aren't declared as catalog listeners. The second group
    // are the extra listeners a module opens beside its catalog port; they cost nothing to reserve.
    private val FIXED_PORTS = setOf(
        2019, 5432, 6379, 8080, 8090, 8091, 8800, 8801,
        1053, 1055, // Tailscale: DNS and the local API proxy
        5434, 18080, // Engram: Postgres and Engram Cloud
        47471, 47472, 8443, // gentle-shell: tailnet, loopback web, Phone access (Funnel)
        8282, 8283, 8284, // Repeater: HTTP, PAC and SOCKS
        8191, // Cloudflare solver
    )

    fun reservedPorts(catalogJson: String): Set<Int> = buildSet {
        addAll(FIXED_PORTS)
        val catalog = JSONArray(catalogJson)
        for (i in 0 until catalog.length()) {
            val app = catalog.getJSONObject(i)
            val port = app.getInt("port")
            if (port > 0) add(port)
            app.optJSONObject("gate")?.let { add(it.getInt("internalPort")) }
        }
    }

    /** Existing listeners can keep a port that is now reserved by the catalog. */
    fun available(port: Int, previous: Int?, reserved: Set<Int>, occupied: Set<Int> = emptySet()): Boolean =
        port !in occupied && (port == previous || port !in reserved)
}
