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

    /** A published route: [app]'s local [port] at https://&lt;host&gt;:[listen]; [mode] is tailnet, funnel or service. */
    data class Route(val app: String, val mode: String, val port: Int, val listen: Int, val service: String? = null)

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
            val service = entry.optString("service").takeIf { it.isNotEmpty() }
            val ok = when (mode) {
                "service" -> port in 1..65535 && listen == TailscaleServiceCore.LISTEN_PORT &&
                    service != null && TailscaleServiceCore.isServiceName(service)
                "funnel" -> port in 1..65535 && listen in FUNNEL_PORTS
                "tailnet" -> port in 1..65535 && listen in 1..65535
                else -> false
            }
            if (ok) routes += Route(app, mode, port, listen, service)
        }
        return routes.sortedBy { it.app }
    }

    /** Serializes routes back to the Settings JSON; a tailnet route listens on its own port, so no listen key. */
    fun routesJson(routes: List<Route>): String {
        val saved = JSONObject()
        for (r in routes) {
            val entry = JSONObject().put("mode", r.mode).put("port", r.port)
            if (r.listen != r.port) entry.put("listen", r.listen)
            r.service?.let { entry.put("service", it) }
            saved.put(r.app, entry)
        }
        return saved.toString()
    }

    /**
     * The `tailscale` commands that make the dashboard's route plus [saved] app routes real.
     * One clean-slate reset first, every route re-applied after it, so nothing the user saved
     * is lost when Homedroid re-applies its settings. Service routes configure the local host
     * and advertise it to the tailnet.
     */
    fun applyPlan(serveMode: String, dashboardPort: Int, saved: List<Route>): List<List<String>> {
        val dashboard = dashboardRoute(serveMode, dashboardPort)
        val desired = (listOfNotNull(dashboard) + saved.sortedBy { it.app })
        if (desired.isEmpty()) return listOf(listOf("serve", "reset"))
        // `serve reset` and `funnel reset` are the same wipe, so one reset is enough.
        return listOf(listOf("serve", "reset")) + desired.flatMap(::routeCommands)
    }

    /** The `tailscale` commands that publish one [route]. */
    fun routeCommands(route: Route): List<List<String>> =
        if (route.mode == "service" && route.service != null) listOf(
            TailscaleServiceCore.configureCommand(route.service, route.port, route.listen),
            TailscaleServiceCore.advertiseCommand(route.service),
        ) else listOf(routeCommand(route))

    /** The `tailscale` command that publishes a device-level [route]. */
    fun routeCommand(route: Route): List<String> = listOf(
        if (route.mode == "funnel") "funnel" else "serve",
        "--bg", "--yes", "--https", route.listen.toString(), route.port.toString(),
    )

    /** Public Funnel listen ports the tailnet allows, in the order Homedroid prefers them. */
    val FUNNEL_PORTS = listOf(8443, 10000)

    /** The first [FUNNEL_PORTS] entry not in [taken], or null when both are used. */
    fun allocateFunnelPort(taken: Collection<Int>): Int? = FUNNEL_PORTS.firstOrNull { it !in taken }

    /**
     * Warnings for device-level listen ports two or more [routes] share; empty when every listen
     * is unique. Services each have their own TailVIP, so several can listen on 443 at once.
     */
    fun conflicts(routes: List<Route>): List<String> = routes.filter { it.mode != "service" }.groupBy { it.listen }
        .filterValues { it.size > 1 }
        .toSortedMap()
        .map { (_, onPort) -> "${onPort.map { it.app }.joinToString(", ")} both use port ${onPort.first().listen}" }

    /**
     * Builds the saved-route list from a dashboard [bodyAppRoutes] map of {appId: mode}.
     *
     * [catalogPorts] resolves each *installed* app's local port; apps missing from it (unknown or
     * not installed) and "off" are dropped. A
     * Funnel route keeps the listen port it already had when [current] saved the same app as
     * Funnel, and otherwise takes the first free public port. A `service` route gets a unique
     * `svc:<appId>` name from [takenNames] (always suffixing on a clash,
     * while keeping the service an app already owns in [current]). Returns the routes, or an error
     * message when no public port or Service name is left, as `routes to error`. Apps in
     * [pendingLogin] (a first-run login nobody has created yet, keyed by id to display name) are
     * refused: the first visitor on the tailnet or internet would otherwise claim the admin account.
     */
    fun validateAppRoutes(
        bodyAppRoutes: JSONObject,
        catalogPorts: Map<String, Int>,
        current: List<Route>,
        pendingLogin: Map<String, String> = emptyMap(),
        takenNames: Collection<String> = emptySet(),
    ): Pair<List<Route>, String?> {
        val wanted = bodyAppRoutes.keys().asSequence()
            .mapNotNull { app ->
                val mode = bodyAppRoutes.optString(app).let {
                    if (it == "tailnet" || it == "funnel" || it == "service") it else "off"
                }
                val port = catalogPorts[app] ?: 0
                if (mode == "off" || port !in 1..65535) null
                else Route(app, mode, port, if (mode == "service") TailscaleServiceCore.LISTEN_PORT else port)
            }
            .sortedBy { it.app }
            .toList()
        wanted.firstOrNull { it.app in pendingLogin }?.let {
            return emptyList<Route>() to pendingLoginError(pendingLogin.getValue(it.app))
        }
        // A Funnel route that already had a public listen keeps it, so saved URLs survive a save.
        val keep = current.filter { it.mode == "funnel" && it.listen in FUNNEL_PORTS }.associate { it.app to it.listen }
        // Tailnet routes listen on their own port and the dashboard keeps 443, so neither is free.
        val taken = wanted.filter { it.mode == "tailnet" }.map { it.port }.toMutableSet<Int>()
        taken += DASHBOARD_LISTEN
        wanted.filter { it.mode == "funnel" }.mapNotNull { keep[it.app] }.forEach { taken += it }
        // A Service owned by exactly one app stays stable; any other name in the tailnet is a clash.
        val own = current.filter { it.mode == "service" && it.service != null }
            .groupBy { it.service!! }.filterValues { it.size == 1 }.mapValues { it.value.single().app }
        val used = takenNames.toMutableSet()
        val routes = mutableListOf<Route>()
        for (route in wanted) {
            when (route.mode) {
                "funnel" -> {
                    val listen = keep[route.app] ?: allocateFunnelPort(taken) ?: return emptyList<Route>() to TOO_MANY_PUBLIC_ROUTES
                    taken += listen
                    routes += route.copy(listen = listen)
                }
                "service" -> {
                    val service = TailscaleServiceCore.allocateName(route.app, used.filterNot { own[it] == route.app })
                        ?: return emptyList<Route>() to TailscaleServiceCore.nameError(route.app)
                    // Reserve it so a later app whose id equals this suffixed name gets the next one.
                    used += service
                    routes += route.copy(service = service)
                }
                else -> routes += route
            }
        }
        return routes to null
    }

    /** Shown when an app route is saved before the app's first-run login exists. */
    fun pendingLoginError(appName: String) =
        "Create the $appName login on your local network before publishing it over Tailscale"

    /** Shown when the two public Funnel listen ports are already spoken for. */
    const val TOO_MANY_PUBLIC_ROUTES = "Only two public app routes fit (ports 8443 and 10000)"
}
