package dev.homedroid

import org.json.JSONArray

internal object PortsCore {
    // Core and auxiliary service ports that aren't declared as catalog listeners.
    private val FIXED_PORTS = setOf(2019, 5432, 6379, 8080, 8090, 8091, 8800, 8801)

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
