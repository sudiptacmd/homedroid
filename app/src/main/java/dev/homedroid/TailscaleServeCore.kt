package dev.homedroid

import org.json.JSONObject

/**
 * The Serve and Funnel routes Tailscale should be running, as Homedroid wants them.
 *
 * `tailscale serve` publishes a local port at an https address inside the tailnet; `tailscale
 * funnel` publishes the same address on the internet. A serve or funnel command only overwrites
 * the handler for its own listen port, but `serve reset` and `funnel reset` clear the whole
 * config for every app (they are the same wipe in the CLI). Homedroid re-applies its settings on
 * every start and settings save, so it owns the desired state: the dashboard's own route plus
 * one route per app saved in Settings. Applying that state must re-establish every route instead
 * of wiping the ones the user relies on (issue #120).
 */
object TailscaleServeCore {
    /** The dashboard serves on the tailnet host's default HTTPS port. */
    const val DASHBOARD_LISTEN = 443

    /** A published route: [app]'s local [port] at https://&lt;host&gt;:[listen]; [mode] is tailnet or funnel. */
    data class Route(val app: String, val mode: String, val port: Int, val listen: Int)

    /** The dashboard's own route from the "HTTPS address for this dashboard" setting; null when Serve is off. */
    fun dashboardRoute(serveMode: String, dashboardPort: Int): Route? =
        if (serveMode != "tailnet" && serveMode != "funnel") null
        else Route("dashboard", serveMode, dashboardPort, DASHBOARD_LISTEN)

    /**
     * Parses the per-app routes saved in Settings; malformed entries are dropped, not fatal.
     * Sorted by app id so the apply plan is deterministic regardless of JSON key order.
     */
    fun parseRoutes(json: String): List<Route> {
        if (json.isBlank()) return emptyList()
        val saved = try {
            JSONObject(json)
        } catch (_: Exception) {
            return emptyList()
        }
        val routes = mutableListOf<Route>()
        for (app in saved.keys()) {
            val entry = saved.optJSONObject(app) ?: continue
            val mode = entry.optString("mode")
            val port = entry.optInt("port", 0)
            val listen = if (entry.has("listen")) entry.optInt("listen") else port
            if ((mode == "tailnet" || mode == "funnel") && port in 1..65535 && listen in 1..65535) routes += Route(app, mode, port, listen)
        }
        return routes.sortedBy { it.app }
    }

    /** Serializes routes back to the Settings JSON; a tailnet route listens on its own port, so no listen key. */
    fun routesJson(routes: List<Route>): String {
        val saved = JSONObject()
        for (r in routes) {
            val entry = JSONObject().put("mode", r.mode).put("port", r.port)
            if (r.listen != r.port) entry.put("listen", r.listen)
            saved.put(r.app, entry)
        }
        return saved.toString()
    }

    /**
     * The `tailscale` commands that make the dashboard's route plus [saved] app routes real.
     * One clean-slate reset first, every route re-applied after it, so nothing the user saved
     * is lost when Homedroid re-applies its settings.
     */
    fun applyPlan(serveMode: String, dashboardPort: Int, saved: List<Route>): List<List<String>> {
        val port = dashboardPort.toString()
        return when (serveMode) {
            "tailnet" -> listOf(listOf("funnel", "reset"), listOf("serve", "--bg", "--yes", port))
            "funnel" -> listOf(listOf("funnel", "--bg", "--yes", port))
            else -> listOf(listOf("serve", "reset"))
        }
    }
}
