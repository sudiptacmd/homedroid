package dev.homedroid

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * The web dashboard: a single-page UI (assets/dashboard.html) plus a JSON API to manage
 * modules, apps and deployments. Runs inside [ServerService], beside the supervisor, so
 * restarting services doesn't take it down.
 *
 * Auth: log in with the dashboard password (shown in the app) for a session cookie. Scripts send
 * an API token made under Settings → API tokens as "Authorization: Bearer hdt_…" ([ApiTokensCore]).
 * The password as a Bearer token still works for older scripts, but is deprecated.
 */
class Dashboard(private val ctx: Context) {
    private val cfg = Config(ctx)
    private val paths = Paths(ctx)
    private val apps = Apps(ctx, paths)
    private val customApps = CustomApps(ctx)
    private val deploys = Deploys(ctx, paths)
    private val deployApi = DeployApi(ctx, paths)
    private val alpine = Alpine(ctx, paths)
    private val files = FileBrowser(ctx, paths)
    private val ssh = SshAdmin(paths, alpine)
    private val auth = AuthSecurity(cfg.dashboardAuth, persist = { cfg.dashboardAuth = it })
    // Room for live views and downloads forwarded to other phones, which hold a thread each.
    private val http = Http(cfg.dashboardPort, threads = 64, keepAlive = true, perAddress = 16, handler = ::handle)
    private val cluster = Cluster(ctx) { r, peer -> route(r, peer) }
    private val network = NetworkTools(ctx, paths)
    private val ai = Ai(ctx)
    private val solver = Solver(ctx, cfg)
    private val wol = WakeOnLan(ctx, cfg)
    private val ir = IrBlaster(ctx, cfg)
    private val batteryGuard = BatteryGuard(ctx, cfg)
    private val mail = Mail(cfg, apps, alpine)
    private val repeater = WifiRepeater.get(ctx)
    private val routines = Routines(ctx, ai)
    private val databases = Databases(paths, files, apps, deploys, alpine)
    private val mcp = Mcp(ctx, cfg, files, ai) { route(it) }
    private val firewall: Firewall = Firewall(ctx) { domains.apply() }
    private val domains: Domains = Domains(ctx, paths, deploys, apps) { firewall.rules }
    private val ddns = Ddns(ctx)
    private val appVersion: String by lazy {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName.orEmpty()
    }
    private val pageEtag: String by lazy {
        "\"${ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime}\""
    }
    private val backups = Backups(ctx)
    private val portForwards = PortForwards(ctx, { apps.catalog.flatMap { listOfNotNull(it.port, it.gate?.internalPort) }.toSet() + cfg.sshPort + cfg.dashboardPort + cfg.webPort }, { firewall.rules })
    private val uiPrefs = UiPrefs(java.io.File(paths.root, "ui-prefs.json"))
    private val directShare = DirectShare(lanNetworks = ::shareNetworks)

    fun start() {
        http.start()
        phoneInstance = this
        ai.start()
        solver.start()
        routines.start()
        batteryGuard.start()
        domains.start()
        ddns.start()
        portForwards.start()
        repeater.resume()
        try {
            cluster.start()
        } catch (e: java.io.IOException) {
            Jobs.line("cluster port could not open: ${e.message}")
        }
        // Apps come and go while the dashboard runs; their gates follow.
        gateTimer.scheduleWithFixedDelay({ runCatching { syncGates() } }, 1, 3, java.util.concurrent.TimeUnit.SECONDS)
    }

    // --- login gates in front of apps' admin pages (see AppGate) ----------------------------

    private val gates = java.util.concurrent.ConcurrentHashMap<String, AppGate>()
    private val gateMisses = HashMap<String, Int>()
    private val gateErrors = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    /** Apps that answer on their own port themselves, so no login is in front of them. */
    private val ungated = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val gateTimer = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { Thread(it, "gates").apply { isDaemon = true } }

    /** Also when the app's own settings bind it to one of the phone's network addresses, not to all of them. */
    private fun reachable(port: Int) = listening(port) || runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
            .filter { it is java.net.Inet4Address && !it.isLoopbackAddress }.mapNotNull { it.hostAddress }
    }.getOrDefault(emptyList()).any { listening(port, it) }

    private fun listening(port: Int, host: String = "127.0.0.1") = try {
        java.net.Socket().use { it.connect(java.net.InetSocketAddress(java.net.InetAddress.getByName(host), port), 300); true }
    } catch (_: java.io.IOException) { false }

    /** Kept apart from the gates, so a restarted gate still counts wrong keys. */
    private val gateAuths = java.util.concurrent.ConcurrentHashMap<String, GateAuth>()

    /** The app's configuration file, only if it really is inside Alpine. */
    private fun alpineFile(path: String): java.io.File? = runCatching {
        val root = alpine.root.canonicalFile
        java.io.File(root, path.trimStart('/')).canonicalFile.takeIf { it.toPath().startsWith(root.toPath()) }
    }.getOrNull()

    /**
     * A gate takes an app's port only while the app answers on its internal one. An app whose own
     * settings (edited by the user) keep it on its usual port is left there, working as before.
     */
    @Synchronized private fun syncGates() {
        if (gateTimer.isShutdown) return
        for (app in apps.catalog) {
            val spec = app.gate ?: continue
            val installed = apps.isInstalled(app)
            val up = installed && listening(spec.internalPort, GateAuthCore.APP_HOST)
            val have = gates[app.id]
            if (up) gateMisses.remove(app.id)
            if (have != null && !up) {
                val misses = (gateMisses[app.id] ?: 0) + 1
                gateMisses[app.id] = misses
                // A restarting app keeps its gate for a few seconds.
                if (!installed || misses >= 3) { have.stop(); gates.remove(app.id) }
            } else if (have == null && up) {
                val check = gateAuths.getOrPut(app.id) { GateAuth(spec.auth, { alpineFile(spec.authFile) }, spec.internalPort) }
                val gate = AppGate(app.name, app.port, spec.internalPort, check, spec.rewriteHost, COOKIE,
                    session = { r -> synchronized(auth) { auth.session(r.cookie(COOKIE)) } },
                    login = ::gateLogin, allowed = firewall::allows, enforce = { app.id !in cfg.gateOff })
                try {
                    gate.start()
                    gates[app.id] = gate
                    gateErrors.remove(app.id)
                } catch (e: java.io.IOException) {
                    gate.stop()
                    if (gateErrors.add(app.id)) Jobs.line("${app.name}: port ${app.port} isn't free for its login gate (${e.message})")
                }
            }
            if (installed && !up && !gates.containsKey(app.id) && reachable(app.port)) {
                if (ungated.add(app.id)) Jobs.line("${app.name}: its own settings keep it on port ${app.port}, without the Homedroid login")
            } else ungated.remove(app.id)
        }
    }

    /** A gate's login form: the dashboard password, with the dashboard's lockout; a new session's cookie. */
    private fun gateLogin(r: Request, password: String): Result<String> = synchronized(auth) {
        val result = auth.password(r.client) { passwordMatches(password) }
        if (!result.accepted) return Result.failure(IllegalStateException(
            if (result.retrySeconds > 0) "Too many password attempts. Try again in ${result.retrySeconds} seconds." else "Incorrect password"))
        Result.success("$COOKIE=${auth.newSession()}; Max-Age=${AuthSecurity.SESSION_MS / 1000}; Path=/; HttpOnly; SameSite=Strict" +
            if (AuthSecurity.secureCookie(r.headers)) "; Secure" else "")
    }

    fun stop() {
        if (phoneInstance === this) phoneInstance = null
        gateTimer.shutdownNow()
        synchronized(this) { gates.values.forEach { it.stop() }; gates.clear() }
        routines.stop()
        batteryGuard.stop()
        repeater.suspend()
        portForwards.stop()
        ddns.stop()
        ai.stop()
        solver.stop()
        network.stop()
        databases.close()
        domains.stop()
        cluster.stop()
        DesktopLink.closeIfInitialized()
        http.stop()
    }

    private fun shareNetworks(): List<Cidr> = runCatching {
        val connectivity = ctx.getSystemService(ConnectivityManager::class.java)
        connectivity.allNetworks.flatMap { network ->
            val capabilities = connectivity.getNetworkCapabilities(network)
            if (capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true &&
                capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) != true) return@flatMap emptyList()
            connectivity.getLinkProperties(network)?.linkAddresses.orEmpty().mapNotNull { link ->
                FirewallCore.parseCidr("${link.address.hostAddress}/${link.prefixLength}")?.takeIf { it.prefix > 0 }
            }
        }
    }.getOrDefault(emptyList())

    private fun handle(r: Request): Response {
        // Only the phone's own control panel is exempt from the firewall; see FirewallCore.allows.
        if (!firewall.allows(r)) return Response.error(403, "This address is blocked by the dashboard firewall")
        if (r.path == DirectShare.API || r.path.startsWith("${DirectShare.API}/")) {
            return directShare.handle(r) { authorized(r) }
        }
        if (r.method == "GET") when (r.path) {
            "/share", "/share/" -> return Response(200, sharePage, "text/html; charset=utf-8", DirectShare.PAGE_HEADERS)
            "/share/app.js" -> return Response(200, shareScript, "text/javascript; charset=utf-8", DirectShare.PAGE_HEADERS)
        }
        if (r.method == "GET" && (r.path == "/" || r.path == "/index.html")) return page(r)
        if (r.method == "GET" && r.path == "/favicon.svg") {
            val svg = ctx.assets.open("favicon.svg").use { it.readBytes() }
            return Response(200, svg, "image/svg+xml", mapOf("Cache-Control" to "max-age=86400"))
        }
        if (r.method == "GET" && r.path.startsWith("/vendor/")) return vendor(r)
        if (r.method == "GET" && r.path.startsWith("/guides/")) return pngAsset("guides", r.path.removePrefix("/guides/"))
        if (r.method == "GET" && r.path.startsWith("/module-icons/")) {
            return pngAsset("module-icons", r.path.removePrefix("/module-icons/"))
        }
        if (r.path.startsWith("/desktop/v1/")) return DesktopLink.get(ctx).handle(r)
        // MCP clients use their own token, not a dashboard session.
        if (r.path == "/mcp" || r.path.startsWith("/mcp/")) return mcp.handle(r)
        // Deploy hooks for CI: authenticated by their own token or signature, not a session.
        if (r.path.startsWith("/hooks/")) return deployApi.hook(r)
        // A dashboard menu can be bookmarked on its own: /ai, /files, … (same page, same login).
        if (r.method == "GET") DirectLinksCore.tabForPath(r.path)?.let { return page(r) }
        if (!r.path.startsWith("/api/")) return Response.error(404, "not found")
        val terminal = r.path == "/api/terminal" || r.path.startsWith("/api/nodes/") && r.path.endsWith("/terminal")
        if (!AuthSecurity.browserAllowed(r.method, r.headers, terminal)) {
            return Response.error(403, "Use the dashboard from its own address")
        }
        if (r.path == "/api/login" && r.method == "POST") return login(r)
        if (auth.viewerSession(r.cookie(COOKIE)) && !auth.session(r.cookie(COOKIE))) return viewerRoute(r)
        val access = authorize(r)
        access.refusal?.let { return it }
        // A read token answers like a viewer login: the same endpoints, the same redactions.
        if (access.token?.scope == "read") return viewerRoute(r)
        val seg = r.path.removePrefix("/api/").split('/')
        if (seg[0] == "nodes" && seg.size >= 3) return cluster.proxy(r, seg[1], seg.drop(2)) { sessionValid(r) }
        if (seg[0] == "cluster") return clusterRoute(r, seg.drop(1))
        val response = route(r)
        // Tells a script author, without logging anything they sent.
        return if (access.password) response.withHeaders(ApiTokensCore.PASSWORD_DEPRECATION) else response
    }

    /** Still logged in: rechecked while a forwarded terminal is open (a revoked token closes it). */
    private fun sessionValid(r: Request): Boolean {
        if (synchronized(auth) { auth.session(r.cookie(COOKIE)) }) return true
        val bearer = AuthSecurity.bearer(r.headers) ?: return false
        return tokenFor(bearer)?.let { ApiTokensCore.allows(it, r.method, r.path, r.query) } ?: passwordMatches(bearer)
    }

    private fun clusterRoute(r: Request, seg: List<String>): Response {
        val body = if (r.method == "POST") r.json() else JSONObject()
        return when {
            r.method == "GET" && seg.isEmpty() -> Response.json(cluster.json())
            r.method != "POST" -> Response.error(404, "No such cluster endpoint")
            seg == listOf("discover") -> { cluster.discovery.discover(); Response.ok() }
            seg == listOf("pair") -> {
                val target = body.optString("address").trim()
                // "host", "host:port" or "[v6]:port"
                val m = Regex("""^\[?([0-9A-Za-z.:%-]+?)]?(?::(\d{1,5}))?$""").matchEntire(target)
                    ?: return Response.error(400, "Enter the other phone's address, like 192.168.1.20")
                cluster.pair(m.groupValues[1], m.groupValues[2].toIntOrNull() ?: ClusterState.PORT)
            }
            seg == listOf("pair", "cancel") -> { cluster.cancelPairing(); Response.ok() }
            seg.size == 3 && seg[0] == "requests" && seg[2] in setOf("approve", "reject") ->
                if (if (seg[2] == "approve") cluster.approve(seg[1]) else cluster.reject(seg[1])) Response.ok()
                else Response.error(404, "That request expired; ask again from the other phone")
            seg.size == 3 && seg[0] == "members" && seg[2] == "remove" ->
                if (cluster.remove(seg[1])) Response.ok() else Response.error(404, "No such phone in the cluster")
            seg == listOf("leave") -> { cluster.leave(); Response.ok() }
            seg == listOf("name") -> {
                val name = Peer.cleanName(body.optString("name"))
                if (name.isEmpty()) return Response.error(400, "Enter a name")
                cluster.state.rename(name)
                Response.ok()
            }
            else -> Response.error(404, "No such cluster endpoint")
        }
    }

    /**
     * The single-page UI, gzipped once and revalidated by ETag: it only changes when the app
     * is updated, so browsers usually get a 304 instead of the page.
     */
    private fun page(r: Request): Response {
        val etag = pageEtag
        val headers = SECURITY_HEADERS + mapOf("ETag" to etag, "Cache-Control" to "no-cache", "Vary" to "Accept-Encoding")
        if (r.headers["if-none-match"] == etag) return Response(304, ByteArray(0), "text/html; charset=utf-8", headers)
        val gzip = HttpOptimizationCore.acceptsGzip(r.headers["accept-encoding"])
        return Response(
            200,
            if (gzip) pageGzip else ctx.assets.open("dashboard.html").use { it.readBytes() },
            "text/html; charset=utf-8",
            if (gzip) headers + ("Content-Encoding" to "gzip") else headers,
        )
    }

    /** Third-party files (xterm.js), gzipped once; the page asks for them with a version, so cache them long. */
    private val vendorCache = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()

    private fun vendor(r: Request): Response {
        val name = r.path.removePrefix("/vendor/")
        if (name !in VENDOR) return Response.error(404, "not found")
        val type = when { name.endsWith(".woff2") -> "font/woff2"; name.endsWith(".css") -> "text/css"; else -> "text/javascript" }
        // WOFF2 is already Brotli-compressed; serving raw avoids wasted CPU and heap in vendorCache.
        if (name.endsWith(".woff2")) {
            val raw = vendorCache.getOrPut(name) { ctx.assets.open("vendor/$name").use { it.readBytes() } }
            return Response(200, raw, type, mapOf("Cache-Control" to "max-age=2592000, immutable"))
        }
        val gz = vendorCache.getOrPut(name) {
            java.io.ByteArrayOutputStream().also { out ->
                java.util.zip.GZIPOutputStream(out).use { z -> ctx.assets.open("vendor/$name").use { it.copyTo(z) } }
            }.toByteArray()
        }
        val headers = mapOf("Cache-Control" to "max-age=2592000, immutable", "Vary" to "Accept-Encoding")
        return if (HttpOptimizationCore.acceptsGzip(r.headers["accept-encoding"])) Response(200, gz, type, headers + ("Content-Encoding" to "gzip"))
        else Response(200, ctx.assets.open("vendor/$name").use { it.readBytes() }, type, headers)
    }

    /** Bundled guide screenshots and module logos change only with the app. */
    private fun pngAsset(directory: String, name: String): Response {
        if (!PNG_ASSET_RE.matches(name)) return Response.error(404, "not found")
        val bytes = try {
            ctx.assets.open("$directory/$name").use { it.readBytes() }
        } catch (_: java.io.IOException) {
            return Response.error(404, "not found")
        }
        return Response(200, bytes, "image/png", mapOf("Cache-Control" to "max-age=86400", "ETag" to pageEtag))
    }

    private val sharePage by lazy { ctx.assets.open("direct-share.html").use { it.readBytes() } }
    private val shareScript by lazy { ctx.assets.open("direct-share.js").use { it.readBytes() } }
    /** Stream directly into GZIP so the 1.3 MB uncompressed dashboard.html is never pinned in RAM. */
    private val pageGzip by lazy {
        java.io.ByteArrayOutputStream(400 * 1024).also { out ->
            java.util.zip.GZIPOutputStream(out).use { z -> ctx.assets.open("dashboard.html").use { it.copyTo(z) } }
        }.toByteArray()
    }

    /** The API itself; [peer] is set when another phone in the cluster sent the request. */
    private fun route(r: Request, peer: Peer? = null): Response {
        if (r.path.startsWith("/api/desktop/")) return DesktopLink.get(ctx).api(r)
        if (r.path == "/api/macropads" || r.path.startsWith("/api/macropads/")) return MacroPads.get(ctx).api(r)
        val seg = r.path.removePrefix("/api/").split('/')
        return when {
            r.method == "POST" && seg == listOf("logout") -> {
                auth.logout(r.cookie(COOKIE))
                Response.json(JSONObject().put("ok", true), headers = mapOf("Set-Cookie" to "$COOKIE=; Max-Age=0; Path=/; HttpOnly; SameSite=Strict"))
            }
            seg.firstOrNull() == "camera" -> cameraRoute(r, seg.drop(1))
            seg.firstOrNull() == "ai" && seg.getOrNull(1) in setOf("routines", "briefs", "speak") -> routines.handle(r, seg.drop(1))
            seg.firstOrNull() == "ai" -> ai.handle(r, seg.drop(1))
            seg.firstOrNull() == "wol" -> wol.handle(r, seg.drop(1))
            seg.firstOrNull() == "ir" -> ir.handle(r, seg.drop(1))
            seg.firstOrNull() == "battery-guard" -> batteryGuard.handle(r, seg.drop(1), peer != null)
            seg.firstOrNull() == "root" -> Root.get(ctx).handle(r, seg.drop(1), peer != null)
            seg.firstOrNull() == "mail" -> mail.handle(r, seg.drop(1))
            seg.firstOrNull() == "repeater" -> repeater.handle(r, seg.drop(1))
            seg.firstOrNull() == "mcp" -> mcp.api(r, seg.drop(1), peer != null)
            seg.firstOrNull() == "network" -> network.handle(r, seg.drop(1))
            seg.firstOrNull() == "ddns" -> ddns.handle(r, seg.drop(1))
            seg.firstOrNull() == "backups" -> backups.handle(r, seg.drop(1))
            seg.firstOrNull() == "domains" -> domains.handle(r, seg.drop(1))
            seg.firstOrNull() == "firewall" -> firewall.handle(r, seg.drop(1))
            seg.firstOrNull() == "port-forwards" -> portForwards.handle(r, seg.drop(1), peer != null)
            seg.firstOrNull() == "ui" && seg.getOrNull(1) == "prefs" -> uiPrefs.handle(r, seg.drop(2))
            seg.firstOrNull() == "tokens" -> tokensRoute(r, seg.drop(1).filter { it.isNotEmpty() }, peer)
            r.method == "GET" && seg == listOf("status") -> Response.json(status())
            // Everything the overview shows, in one request instead of four.
            r.method == "GET" && seg == listOf("overview") -> Response.json(
                JSONObject().put("status", status()).put("modules", modules()).put("deploys", deploysJson()).put("services", servicesJson())
            )
            r.method == "GET" && seg == listOf("diagnostics") -> diagnostics()
            r.method == "GET" && seg == listOf("settings") -> Response.json(settings())
            r.method == "GET" && seg == listOf("session") -> Response.json(JSONObject().put("role", ViewerAccessCore.ADMIN))
            r.method == "POST" && seg == listOf("settings", "viewer-password") -> saveViewerPassword(r)
            r.method == "POST" && seg == listOf("settings") -> saveSettings(r)
            r.method == "GET" && seg == listOf("modules") -> {
                if (r.query["check"] == "1") AppUpdates.maybeCheckAsync(ctx, force = false)
                Response.json(modules(), etag = true)
            }
            r.method == "POST" && seg == listOf("modules", "check-updates") -> checkModuleUpdates()
            r.method == "POST" && seg == listOf("modules", "update-all") -> updateAllModules(r)
            seg.size >= 2 && seg[0] == "modules" && seg[1] == "custom" -> customModulesRoute(r, seg.drop(2))
            r.method == "GET" && seg.size == 3 && seg[0] == "modules" && seg[2] == "export" -> exportApp(seg[1], r, peer)
            r.method == "GET" && seg.size == 3 && seg[0] == "modules" && seg[2] == "connection" -> moduleConnection(seg[1])
            r.method == "GET" && seg.size == 3 && seg[0] == "modules" && seg[2] == "notice" -> moduleNotice(seg[1])
            r.method == "GET" && seg == listOf("modules", "minecraft", "server") -> minecraftServer()
            r.method == "POST" && seg == listOf("modules", "minecraft", "server") -> minecraftServer(r)
            r.method == "GET" && seg == listOf("modules", "minecraft", "versions") -> minecraftVersions(r)
            r.method == "POST" && seg == listOf("modules", "minecraft", "version") -> minecraftVersion(r)
            r.method == "POST" && seg == listOf("modules", "minecraft", "plugin") -> minecraftPlugin(r)
            r.method == "POST" && seg == listOf("modules", "minecraft", "plugin", "upload") -> minecraftPluginUpload(r)
            r.method == "POST" && seg == listOf("modules", "minecraft", "plugin", "delete") -> minecraftPluginDelete(r)
            r.method == "POST" && seg == listOf("modules", GentleShellCore.APP_ID, "server") -> gentleShellServer(r)
            r.method == "POST" && seg == listOf("modules", EngramCloudCore.APP_ID, "cloud") -> engramCloudSave(r)
            r.method == "GET" && seg == listOf("modules", EngramCloudCore.APP_ID, "cloud", "credentials") -> engramCloudCredentials()
            r.method == "POST" && seg == listOf("modules", EngramCloudCore.APP_ID, "cloud", "rotate") -> engramCloudRotate(r)
            r.method == "POST" && seg == listOf("modules", EngramCloudCore.APP_ID, "cloud", "enroll") -> engramCloudEnroll(r)
            r.method == "POST" && seg == listOf("modules", OpenMausBotCore.APP_ID, "pair") -> openMausBotPair()
            r.method == "POST" && seg == listOf("modules", T3CodeCore.APP_ID, "tailscale") -> t3CodeTailscale(r)
            r.method == "POST" && seg == listOf("modules", T3CodeCore.APP_ID, "push") -> t3CodePush(r)
            r.method == "POST" && seg == listOf("modules", T3CodeCore.APP_ID, "connect") -> t3CodeConnect(r)
            r.method == "POST" && seg == listOf("modules", T3CodeCore.APP_ID, "agent-tools") -> t3CodeAgentTools(r)
            r.method == "POST" && seg == listOf("modules", T3CodeCore.APP_ID, "pair") -> t3CodePair()
            r.method == "POST" && seg.size == 3 && seg[0] in setOf("modules", "deploys") && seg[2] == "move" -> startMove(seg[0], seg[1], r)
            seg[0] == "deploys" && seg.size >= 3 && seg[2] in DeployApi.ACTIONS -> deployApi.handle(r, seg[1], seg[2], seg.drop(3), peer)
            r.method == "GET" && seg.size == 3 && seg[0] == "deploys" && seg[2] == "config" -> {
                // The full config includes secrets (env, repo token): only for a phone taking it over.
                if (peer == null) return Response.error(403, "Only other phones in the cluster can read this")
                deploys.get(seg[1])?.let { Response.json(it.toStored()) } ?: Response.error(404, "no deployment ${seg[1]}")
            }
            r.method == "POST" && seg.size == 3 && seg[0] == "modules" -> moduleAction(seg[1], seg[2], r)
            r.method == "GET" && seg.size == 3 && seg[0] == "services" && seg[2] == "logs" -> logs(seg[1])
            r.method == "POST" && seg.size == 3 && seg[0] == "services" && seg[2] == "restart" -> restart(seg[1])
            r.method == "POST" && seg == listOf("server", "restart") -> {
                ServerService.restart(ctx)
                Response.ok()
            }
            r.method == "GET" && seg == listOf("job") -> Response.json(job())
            r.method == "GET" && seg == listOf("services") -> Response.json(servicesJson(), etag = true)
            r.method == "GET" && seg == listOf("deploys") -> Response.json(deploysJson(), etag = true)
            r.method == "POST" && seg == listOf("deploys") -> createDeploy(r)
            r.method == "POST" && seg.size == 3 && seg[0] == "deploys" -> deployAction(seg[1], seg[2])
            r.method == "DELETE" && seg.size == 2 && seg[0] == "deploys" -> deleteDeploy(seg[1])
            r.method == "GET" && seg == listOf("stacks") -> Response.json(stacksJson(), etag = true)
            r.method == "POST" && seg == listOf("stacks") -> createStack(r)
            r.method == "PUT" && seg.size == 2 && seg[0] == "stacks" -> updateStack(seg[1], r)
            r.method == "POST" && seg.size == 3 && seg[0] == "stacks" && seg[2] == "toggle" -> toggleStack(seg[1], r)
            r.method == "POST" && seg.size == 3 && seg[0] == "stacks" && seg[2] == "pull" -> pullStack(seg[1])
            r.method == "DELETE" && seg.size == 2 && seg[0] == "stacks" -> deleteStack(seg[1], r)
            seg.firstOrNull() == "db" -> databases.handle(r, seg.drop(1).filter { it.isNotEmpty() })
            seg.firstOrNull() == "docs" -> databases.handleDocs(r, seg.drop(1).filter { it.isNotEmpty() })
            seg[0] == "files" -> files.handle(r, seg.drop(1).filter { it.isNotEmpty() })
            r.method == "GET" && seg == listOf("terminal") ->
                if (peer != null) Terminal.open(r, ServerService.running, fromPeer = true) { cluster.state.byFingerprint(r.peer) != null }
                else Terminal.open(r, ServerService.running) { sessionValid(r) }
            seg[0] == "ssh" -> ssh.handle(r, seg.drop(1))
            seg[0] == "tailscale" -> tailscaleRoute(r, seg.drop(1))
            r.method == "GET" && seg == listOf("update") -> Response.json(Updater.json(ctx, r.query["refresh"] == "1"))
            r.method == "POST" && seg == listOf("update", "allow-installs") -> {
                Updater.requestInstallAccess(ctx)
                Response.ok()
            }
            r.method == "POST" && seg == listOf("update", "install") ->
                Updater.installLatest(ctx)?.let { Response.error(409, it) } ?: Response.ok()
            r.method == "POST" && seg == listOf("update", "settings") -> saveUpdateSettings(r)
            r.method == "POST" && seg == listOf("update", "upload") ->
                Updater.installUpload(ctx, r)?.let { Response.error(409, it) }
                    ?: Updater.error?.let { Response.error(400, it) } ?: Response.ok()
            else -> Response.error(404, "no such endpoint")
        }
    }

    // --- auth ---------------------------------------------------------------------------

    private fun login(r: Request): Response {
        // Read before taking the lock: a slow body must not stall every other login and session check.
        val password = r.json(PRE_AUTH_BODY).optString("password")
        return synchronized(auth) { loginLocked(r, password) }
    }

    private fun loginLocked(r: Request, password: String): Response {
        // The password decides the role; both are checked under the same attempt limits.
        var role = ViewerAccessCore.ADMIN
        val result = auth.password(r.client) {
            passwordMatches(password) || viewerPasswordMatches(password).also { if (it) role = ViewerAccessCore.VIEWER }
        }
        return if (result.accepted) newSession(r, role) else authError(result)
    }

    private fun newSession(r: Request, role: String = ViewerAccessCore.ADMIN): Response {
        val token = if (role == ViewerAccessCore.VIEWER) auth.newViewerSession() else auth.newSession()
        return Response.json(
            JSONObject().put("ok", true).put("role", role),
            headers = mapOf("Set-Cookie" to "$COOKIE=$token; Max-Age=${AuthSecurity.SESSION_MS / 1000}; Path=/; HttpOnly; SameSite=Strict" +
                if (AuthSecurity.secureCookie(r.headers)) "; Secure" else ""),
        )
    }

    /** Who made a request: [refusal] if nobody allowed to, the API [token] used, or the [password] as Bearer. */
    private class Access(val refusal: Response? = null, val token: ApiTokensCore.Token? = null, val password: Boolean = false)

    private fun authorized(r: Request): Response? = authorize(r).refusal

    /**
     * A browser session, an API token allowed this request, or (deprecated) the dashboard password
     * as a Bearer token. The token is looked up once, so a revocation can't fall between checks.
     * Tokens are 256 random bits: they are not rate limited, so a script left with an expired one
     * can't lock its address, or the account, out of logging in. Passwords are.
     */
    private fun authorize(r: Request): Access {
        if (synchronized(auth) { auth.session(r.cookie(COOKIE)) }) return Access()
        val bearer = AuthSecurity.bearer(r.headers) ?: return Access(Response.error(401, "log in first"))
        val token = tokenFor(bearer)
        if (token != null) {
            if (ApiTokensCore.allows(token, r.method, r.path, r.query)) return Access(token = token)
            return Access(Response.error(403,
                if (token.scope == "read") "This API token can only read the overview, status and settings, like a viewer login"
                else "API tokens can't manage API tokens; use the dashboard"))
        }
        val unknownToken = Access(Response.error(401, "Unknown, revoked or expired API token"))
        if (ApiTokensCore.looksLikeToken(bearer) && !cfg.dashboardPassword.startsWith(ApiTokensCore.PREFIX)) return unknownToken
        val result = synchronized(auth) { auth.password(r.client) { passwordMatches(bearer) } }
        if (!result.accepted) return Access(authError(result))
        notePasswordBearer()
        return Access(password = true)
    }

    /** When a script last sent the password as a Bearer token, for the notice under Settings → API tokens. */
    private fun notePasswordBearer() {
        val now = System.currentTimeMillis()
        if (now - cfg.passwordBearerUsed >= ApiTokensCore.LAST_USED_EVERY_MS) cfg.passwordBearerUsed = now
    }

    /** The live API token [bearer] is, noting when it was last used; null otherwise. */
    private fun tokenFor(bearer: String): ApiTokensCore.Token? = synchronized(apiTokensLock) {
        val now = System.currentTimeMillis()
        val tokens = ApiTokensCore.parse(cfg.apiTokens)
        val t = ApiTokensCore.authenticate(tokens, bearer, now) ?: return null
        ApiTokensCore.touch(tokens, t.id, now)?.let { runCatching { cfg.apiTokens = ApiTokensCore.serialize(it) } }
        t
    }

    private val apiTokensLock = Any()

    /** Listing, making and revoking API tokens: only from a logged-in browser on this phone. */
    private fun tokensRoute(r: Request, seg: List<String>, peer: Peer?): Response {
        // Checked before taking the token lock: the two locks are never held together.
        if (peer != null || !synchronized(auth) { auth.session(r.cookie(COOKIE)) }) {
            return Response.error(403, "Manage API tokens from the dashboard on this phone")
        }
        val body = if (r.method == "POST") r.json() else JSONObject()
        return synchronized(apiTokensLock) {
            val now = System.currentTimeMillis()
            val tokens = ApiTokensCore.parse(cfg.apiTokens)
            fun list(l: List<ApiTokensCore.Token>) = JSONObject().put("tokens", jsonArray(l.sortedByDescending { it.created }.map { it.toPublic(now) }))
                .put("passwordUsed", cfg.passwordBearerUsed)
            when {
                r.method == "GET" && seg.isEmpty() -> Response.json(list(tokens))
                r.method == "POST" && seg.isEmpty() -> ApiTokensCore.create(tokens, body.optString("name"), body.optString("scope"),
                    ApiTokensCore.days(body.opt("days")), now).fold(
                    { created ->
                        cfg.apiTokens = ApiTokensCore.serialize(created.tokens)
                        // The only time the token is ever sent.
                        Response.json(list(created.tokens).put("token", created.secret).put("id", created.token.id))
                    },
                    { Response.error(400, it.message ?: "Invalid token") },
                )
                r.method == "DELETE" && seg.size == 1 -> ApiTokensCore.revoke(tokens, seg[0])?.let { left ->
                    cfg.apiTokens = ApiTokensCore.serialize(left)
                    Response.json(list(left))
                } ?: Response.error(404, "No such API token")
                else -> Response.error(404, "No such API tokens endpoint")
            }
        }
    }

    private fun authError(result: AuthSecurity.Result, status: Int = 401): Response = if (result.retrySeconds > 0) {
        Response.json(JSONObject().put("error", "Too many password attempts. Try again in ${result.retrySeconds} seconds.")
            .put("retryAfter", result.retrySeconds), 429, mapOf("Retry-After" to result.retrySeconds.toString()))
    } else Response.error(status, "Incorrect password")

    private fun passwordMatches(given: String) = cfg.dashboardPassword.let { pw ->
        pw.isNotEmpty() && MessageDigest.isEqual(given.toByteArray(), pw.toByteArray())
    }

    private fun viewerPasswordMatches(given: String) =
        cfg.viewerPasswordHash.let { it.isNotEmpty() && ViewerAccessCore.verifyPassword(given, it) }

    /**
     * A viewer session: only the read-only GETs in [ViewerAccessCore.allowed], with secrets
     * removed from the answers. Everything else (including cluster forwarding, terminals and
     * every other phone's API) is refused here, before any handler runs.
     */
    private fun viewerRoute(r: Request): Response {
        if (!ViewerAccessCore.allowed(r.method, r.path, r.query)) return Response.error(403, "This login is view-only")
        if (r.method == "POST") return route(r)
        if (r.path == "/api/session") return Response.json(JSONObject().put("role", ViewerAccessCore.VIEWER))
        val res = route(r)
        if (res.status != 200 || res.stream != null || !res.contentType.startsWith("application/json")) {
            return if (res.status in 400..599 && res.stream == null) res else Response.error(502, "Could not prepare a view-only answer")
        }
        val body = ViewerAccessCore.redact(r.path, res.body) ?: return Response.error(502, "Could not prepare a view-only answer")
        return Response(res.status, body, res.contentType, res.headers, etag = res.etag)
    }

    private fun saveViewerPassword(r: Request): Response = synchronized(auth) {
        val body = r.json()
        val result = auth.password(r.client) { passwordMatches(body.optString("currentPassword")) }
        if (!result.accepted) return authError(result, 403)
        if (body.optBoolean("clear")) {
            cfg.viewerPasswordHash = ""
        } else {
            ViewerAccessCore.passwordError(body.optString("password"), cfg.dashboardPassword)?.let { return Response.error(400, it) }
            cfg.viewerPasswordHash = ViewerAccessCore.hashPassword(body.optString("password"))
        }
        auth.revokeViewerSessions()
        Response.ok()
    }

    // --- views --------------------------------------------------------------------------

    private fun status(): JSONObject {
        val d = Device.snapshot(ctx)
        return JSONObject()
            .put("model", d.model)
            .put("android", d.android)
            .put("battery", d.batteryPercent)
            .put("batteryTemp", d.batteryTempC.toDouble())
            .put("charging", d.charging)
            .put("hot", d.hot)
            .put("ramFreeMb", d.ramFreeMb)
            .put("ramTotalMb", d.ramTotalMb)
            .put("storageFreeMb", d.storageFreeMb)
            .put("storageTotalMb", d.storageTotalMb)
            .put("ips", jsonArray(d.ips))
            .put("uptime", d.uptimeS)
            .put("running", ServerService.running)
            .put("version", appVersion)
            .put("metrics", Metrics.sample(ctx))
            .put("node", JSONObject().put("id", cluster.state.id).put("name", cluster.name))
    }

    private fun servicesJson() = jsonArray(
        ServerService.supervisor?.daemons.orEmpty().map { d ->
            JSONObject().put("name", d.spec.name).put("state", d.state.name.lowercase()).put("restarts", d.restarts)
        }
    )

    private fun deploysJson() = jsonArray(deploys.all().map { it.toJson(daemon(it.service), deploys.state(it, alpine)) })

    private fun daemon(name: String) = ServerService.supervisor?.daemons?.firstOrNull { it.spec.name == name }

    private fun serviceJson(o: JSONObject, name: String, daemons: Map<String, Supervisor.Daemon>? = null): JSONObject {
        val d = if (daemons != null) daemons[name] else daemon(name)
        o.put("state", SupervisorCore.aggregateAppState(listOf(d?.state?.name?.lowercase())))
        if (d != null) o.put("restarts", d.restarts)
        return o
    }

    /** Aggregate state of an app's processes: the least healthy one wins. */
    private fun appState(o: JSONObject, a: AppDef, daemons: Map<String, Supervisor.Daemon>? = null): JSONObject {
        val ds = apps.activeServiceNames(a, cfg, alpine).map { name -> if (daemons != null) daemons[name] else daemon(name) }
        o.put("state", SupervisorCore.aggregateAppState(ds.map { it?.state?.name?.lowercase() }))
        if (ds.any { it != null }) o.put("restarts", ds.filterNotNull().sumOf { it.restarts })
        return o
    }

    /** Every module the user can add or remove: built-ins and catalog apps. */
    private fun modules(): JSONObject {
        val daemonsByName = ServerService.supervisor?.daemons.orEmpty().associateBy { it.spec.name }
        val installedApps = apps.installed()
        val installedIds = installedApps.mapTo(HashSet(installedApps.size)) { it.id }
        val sharedByKey = installedApps.filter { it.storageShared != null }.groupBy { it.storageKey }
        var tsDns: String? = null
        val core = jsonArray(CORE.map { m ->
            serviceJson(
                JSONObject()
                    .put("id", m.id)
                    .put("name", m.name)
                    .put("description", m.description)
                    .put("port", if (m.id == "ssh") cfg.sshPort else m.port)
                    .put("kind", "core")
                    .put("installed", true)
                    .put("enabled", coreEnabled(m.id))
                    .apply {
                        if (m.id == "tailscale") {
                            val ts = tailscaleJson()
                            tsDns = ts.optJSONObject("status")?.optString("dnsName")?.takeIf { it.isNotBlank() }
                            put("tailscale", ts)
                        }
                    },
                m.service,
                daemonsByName,
            )
        })
        val catalog = jsonArray(apps.catalog.map { a ->
            val installed = a.id in installedIds
            val sharedWith = if (a.storageShared != null) {
                sharedByKey[a.storageKey].orEmpty().filter { it.id != a.id }.map { it.name }
            } else {
                emptyList()
            }
            val o = JSONObject()
                .put("id", a.id)
                .put("name", a.name)
                .put("description", a.description)
                .put("port", a.port)
                .put("openable", a.openable)
                .put("hasConnection", installed && a.connection != null)
                .put("size", a.size)
                .put("kind", "app")
                .put("installed", installed)
                .put("enabled", !cfg.isDisabled(a.id))
                .put("panicStop", cfg.panicStop(a.id))
                .put("storageLabel", a.storageLabel ?: JSONObject.NULL)
                .put("storageDir", cfg.storageDir(a) ?: JSONObject.NULL)
                .put("sharedWith", jsonArray(sharedWith))
                .put("startAfterCatalog", jsonArray(a.after))
                .put("startAfterUser", jsonArray(cfg.startAfter(a.id)))
                .put("setupNotice", SetupNoticeCore.visible(a.setupNotice, installed, apps.dataDir(a)))
                .put("custom", a.custom)
            if (a.custom) o.put("image", a.images["server"] ?: "")
            var mcState: MinecraftCore.State? = null
            if (installed) {
                AppUpdates.statusFor(ctx, apps, alpine, a)?.let { o.put("update", it.toJson()) }
                if (a.id == "minecraft") {
                    mcState = MinecraftCore.state(alpine.root, cfg.storageDir(a))
                    o.put("server", mcState.toJson())
                }
                if (a.id == GentleShellCore.APP_ID) {
                    val hasKeys = paths.authorizedKeys.isFile &&
                        runCatching { GentleShellCore.hasAuthorizedKeys(paths.authorizedKeys.readText()) }.getOrDefault(false)
                    o.put("gentleShellServer", cfg.gentleShellServerEnabled)
                    o.put("gentleShellPhoneAccess", cfg.gentleShellPhoneAccess)
                    o.put("gentleShellServerRunning", daemonsByName[GentleShellCore.SERVER_DAEMON]?.state == Supervisor.State.RUNNING)
                    o.put("gentleShellSshTarget", GentleShellCore.sshTarget(tsDns) ?: JSONObject.NULL)
                    o.put(
                        "gentleShellPhoneUrl",
                        if (cfg.gentleShellPhoneAccess) (GentleShellCore.phoneAccessUrl(tsDns) ?: JSONObject.NULL) else JSONObject.NULL,
                    )
                    o.put("gentleShellHasKeys", hasKeys)
                    val pubKeyFile = File(alpine.root, "root/.ssh/id_ed25519.pub")
                    val publicKey = if (pubKeyFile.isFile) {
                        runCatching { GentleShellCore.parsePublicKey(pubKeyFile.readText()) }.getOrNull()
                    } else {
                        null
                    }
                    if (publicKey != null) o.put("gentleShellPublicKey", publicKey)
                }
                if (a.id == EngramCloudCore.APP_ID) {
                    o.put("engramCloud", EngramCloud.status(cfg, apps, a, alpine, daemonsByName, tsDns).toJson())
                }
                if (a.id == OpenMausBotCore.APP_ID && !cfg.isDisabled(a.id) &&
                    daemonsByName[a.serviceNames.firstOrNull()]?.state == Supervisor.State.RUNNING
                ) {
                    o.put("openmausbot", OpenMausBot.cachedStatus(tsDns).toJson())
                }
                if (a.id == T3CodeCore.APP_ID && !cfg.isDisabled(a.id) &&
                    daemonsByName[a.serviceNames.firstOrNull()]?.state == Supervisor.State.RUNNING
                ) {
                    o.put("t3code", t3CodeJson(T3Code.cachedStatus(alpine, apps, a, if (t3CodeTailnet()) tsDns else null), a))
                }
                if (!cfg.isDisabled(a.id)) {
                    AppAuth.statusFor(apps, a)?.let { o.put("loginSetup", it.toJson()) }
                }
            }
            // Suppress a stale EULA log notice once the EULA has been accepted on disk.
            if (!(a.id == "minecraft" && mcState?.eula == true)) {
                a.serviceNames.mapNotNull(daemonsByName::get).lastOrNull()?.let { d ->
                    a.noticePattern?.let { p ->
                        d.log.tail(400).asReversed().firstNotNullOfOrNull { l -> p.find(l) }?.let { m ->
                            o.put("notice", a.noticeText.orEmpty().replace("$1", m.groupValues.getOrElse(1) { "" }))
                        }
                    }
                }
            }
            // Generated logins are masked here: this list is polled every 5 s and relayed to peers. The
            // real text comes from GET /api/modules/<id>/notice when the user asks for it.
            if (installed && !cfg.isDisabled(a.id)) apps.fileNotice(a, alpine.root, mask = true)?.let { o.put("notice", it).put("hasLoginNotice", true) }
            o.put("services", jsonArray(apps.activeServiceNames(a, cfg, alpine)))
            if (installed && a.gate != null) o.put("gate", JSONObject().put("enabled", a.id !in cfg.gateOff).put("ungated", a.id in ungated))
            appState(o, a, daemonsByName)
        })
        core.put(JSONObject().put("id", "camera").put("name", "IPCam")
            .put("description", "Remote photos, video, flash, microphone and speaker announcements. Enable access in the phone app.")
            .put("port", 0).put("kind", "core").put("installed", true).put("enabled", cfg.cameraEnabled)
            .put("state", if (CameraService.instance != null) "ready" else "needs phone setup"))
        core.put(JSONObject().put("id", "ai").put("name", "AI")
            .put("description", "Chat and an OpenAI-compatible API for your other apps, with models on this phone or cloud services you connect.")
            .put("port", AiCore.PORT).put("kind", "core").put("installed", true).put("enabled", ai.cfg.enabled)
            .put("state", if (ai.running) "running" else "stopped"))
        core.put(JSONObject().put("id", "wol").put("name", "Wake on LAN")
            .put("description", "Wake computers at home from anywhere: the phone sends the magic packet on your network.")
            .put("port", 0).put("kind", "core").put("installed", true).put("enabled", cfg.wolEnabled)
            .put("state", if (cfg.wolEnabled) "ready" else "stopped"))
        val irAvailable = ir.available
        core.put(JSONObject().put("id", "ir").put("name", "IR blaster")
            .put("description", "Send infrared codes from this phone's own emitter, for example from Home Assistant automations. Only on phones with an IR emitter.")
            .put("port", 0).put("kind", "core").put("installed", true).put("enabled", cfg.irEnabled && irAvailable).put("available", irAvailable)
            .put("state", if (!irAvailable) "no IR emitter" else if (cfg.irEnabled) "ready" else "stopped"))
        core.put(JSONObject().put("id", "battery").put("name", "Battery guard")
            .put("description", "For a phone that stays plugged in: switches a smart plug so the battery stays between two levels instead of sitting at 100%.")
            .put("port", 0).put("kind", "core").put("installed", true).put("enabled", cfg.batteryGuardEnabled)
            .put("state", if (cfg.batteryGuardEnabled) "ready" else "stopped"))
        core.put(JSONObject().put("id", "solver").put("name", "Cloudflare solver")
            .put("description", "Passes Cloudflare's browser checks for Prowlarr with this phone's own WebView, so indexers behind them work. A FlareSolverr stand-in that only this phone can reach; Prowlarr and its indexers are connected to it for you.")
            .put("port", 0).put("kind", "core").put("installed", true).put("enabled", cfg.solverEnabled)
            .put("state", if (solver.running) "running" else "stopped")
            .put("notice", solver.lastError?.let { "The last check failed: $it" }))
        core.put(JSONObject().put("id", "repeater").put("name", "Wi-Fi repeater")
            .put("description", "Share this phone's internet over its own Wi-Fi network (Wi-Fi Direct) through built-in HTTP and SOCKS5 proxies. No root; devices set a proxy.")
            .put("port", RepeaterCore.HTTP_PORT).put("kind", "core").put("installed", true).put("enabled", cfg.repeaterEnabled)
            .put("state", repeater.json().getString("state")))
        core.put(network.module())
        // Typical memory and CPU use, shown on each module card.
        val resources = ModuleResources.all(ctx)
        for (list in listOf(core, catalog)) for (i in 0 until list.length()) {
            val m = list.getJSONObject(i)
            resources[m.getString("id")]?.let { m.put("resources", it.json()) }
        }
        return JSONObject().put("core", core).put("apps", catalog).put("job", job())
            .put("updateChecking", AppUpdates.checking)
            .put("alpineMigration", alpineMigrationJson(installedApps))
    }

    /**
     * Whether the next apk update moves Alpine to a newer release branch. Reads only the small
     * local repositories file (no network, no proot), so it is safe in the polled status.
     */
    private fun alpineMigrationJson(installed: List<AppDef> = apps.installed()): JSONObject {
        val pending = alpine.migrationPending()
        return JSONObject()
            .put("pending", pending)
            .put("from", if (pending) alpine.branch() ?: JSONObject.NULL else JSONObject.NULL)
            .put("to", AlpineBranchCore.TARGET)
            .put("apkApps", jsonArray(if (pending) installed.filter { it.update.kind == "apk" }.map { it.id } else emptyList()))
            .put("jumps", jsonArray(if (pending) AlpineBranchCore.bigJumps(installed.map { it.id }) else emptyList()))
    }

    /** 409 for an update that would migrate Alpine without the user's explicit confirmation. */
    private fun alpineMigrationRefusal(targets: List<AppDef>, body: JSONObject): Response? {
        val needs = AlpineBranchCore.confirmationRequired(
            alpine.migrationPending(), targets.map { it.update.kind }, body.optBoolean(AlpineBranchCore.CONFIRM_FIELD),
        )
        return if (needs) Response.error(409, AlpineBranchCore.REFUSED) else null
    }

    private fun job() = JSONObject()
        .put("title", Jobs.title ?: JSONObject.NULL)
        .put("running", Jobs.running)
        .put("error", Jobs.error ?: JSONObject.NULL)
        .put("progress", Jobs.progress?.toJson() ?: JSONObject.NULL)
        .put("log", jsonArray(Jobs.log.tail(200)))

    /**
     * A redacted plain-text report for bug reports. Reads only what the status endpoints already
     * hold in memory or cache (no network, no proot); formatting and redaction are in [DiagnosticsCore].
     * Other phones in the cluster get theirs through /api/nodes/<id>/diagnostics.
     */
    private fun diagnostics(): Response {
        val d = Device(ctx)
        val now = java.util.Date()
        fun stamp(pattern: String) = java.text.SimpleDateFormat(pattern, java.util.Locale.US)
            .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(now)
        val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        val code = if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
        val report = DiagnosticsCore.Report(
            generatedAt = stamp("yyyy-MM-dd'T'HH:mm:ss'Z'"),
            appVersion = info.versionName.orEmpty(),
            versionCode = code,
            androidRelease = d.android,
            sdk = android.os.Build.VERSION.SDK_INT,
            deviceModel = d.model,
            abi = android.os.Build.SUPPORTED_ABIS.joinToString(", "),
            serverRunning = ServerService.running,
            uptimeS = d.uptimeS,
            ramFreeMb = d.ramFreeMb, ramTotalMb = d.ramTotalMb,
            storageFreeMb = d.storageFreeMb, storageTotalMb = d.storageTotalMb,
            batteryPercent = d.batteryPercent, charging = d.charging, batteryTempC = d.batteryTempC.toDouble(),
            services = ServerService.supervisor?.daemons.orEmpty().map {
                DiagnosticsCore.Service(it.spec.name, it.state.name.lowercase(), it.restarts, it.log.tail(DiagnosticsCore.MAX_SERVICE_LINES + 1))
            },
            job = DiagnosticsCore.Job(Jobs.title, Jobs.running, Jobs.error, Jobs.log.tail(DiagnosticsCore.MAX_JOB_LINES + 1)),
            modules = apps.catalog.filter(apps::isInstalled).map { a ->
                DiagnosticsCore.Module(a.id, appState(JSONObject(), a).getString("state"), AppUpdates.statusFor(ctx, apps, alpine, a)?.status)
            },
            solverLog = solver.log.tail(DiagnosticsCore.MAX_SERVICE_LINES + 1),
            rootLog = RootAudit.log(ctx).lines(),
            memoryOnlyLogs = LogStore.memoryOnly,
        )
        return Response(
            200, DiagnosticsCore.format(report).toByteArray(Charsets.UTF_8), "text/plain; charset=utf-8",
            mapOf(
                "Content-Disposition" to "attachment; filename=\"${DiagnosticsCore.fileName(stamp("yyyyMMdd-HHmmss"))}\"",
                "Cache-Control" to "no-store",
            ),
        )
    }

    private fun logs(name: String): Response {
        if (name == "solver") return Response.json(JSONObject().put("name", name).put("lines", jsonArray(solver.log.tail(200))))
        val d = daemon(name) ?: return Response.error(404, "$name is not running")
        return Response.json(JSONObject().put("name", name).put("lines", jsonArray(d.log.tail(200))))
    }

    // --- actions ------------------------------------------------------------------------

    private fun restart(name: String): Response {
        val d = daemon(name) ?: return Response.error(404, "$name is not running")
        d.restart()
        return Response.ok()
    }

    private fun checkModuleUpdates(): Response {
        if (Jobs.busy) return Response.error(409, "another install is running")
        AppUpdates.maybeCheckAsync(ctx, force = true)
        return Response.json(modules())
    }

    private fun updateAllModules(r: Request): Response {
        if (Jobs.busy) return Response.error(409, "another install is running")
        // A phone that runs out of RAM or storage mid-write can die; the batch stops before that, like single installs.
        // Unreadable readings never block (ResourceGuardCore), so a failed snapshot proceeds as before.
        val refusal = runCatching { Device.snapshot(ctx) }.map { d ->
            val memory = ResourceGuardCore.blocksNewWork(ResourceGuardCore.level(d.ramFreeMb, d.ramTotalMb))
            val storage = ResourceGuardCore.blocksNewWork(ResourceGuardCore.level(d.storageFreeMb, d.storageTotalMb))
            if (memory || storage) ResourceGuardCore.blockedMessage(memory, storage) else null
        }.getOrNull()
        refusal?.let { return Response.error(507, it) }
        val requested = r.json().optJSONArray("ids")?.let { arr ->
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotEmpty() } }.toSet()
        }?.takeIf { it.isNotEmpty() }
        val ids = AppUpdatesCore.selectUpdateAllIds(
            AppUpdates.eligibleApps(ctx, apps, alpine).map { it.id },
            requested,
        )
        if (ids.isEmpty()) return Response.error(409, "No apps have updates available")
        alpineMigrationRefusal(apps.catalog.filter { it.id in ids }, r.json())?.let { return it }
        if (!ServerService.updateAll(ctx, ids, onlyIfIdle = true)) return Response.error(409, "another install is running")
        return Response.json(JSONObject().put("ok", true).put("ids", jsonArray(ids)))
    }

    /** Toggles the optional gentle-shell-server daemon and phone access under the gentle-shell module. */
    private fun gentleShellServer(r: Request): Response {
        apps.catalog.firstOrNull { it.id == GentleShellCore.APP_ID && apps.isInstalled(it) }
            ?: return Response.error(404, "Gentle Shell is not installed")
        val settings = try {
            GentleShellCore.parseSettings(String(r.body, Charsets.UTF_8), cfg.gentleShellPhoneAccess)
        } catch (e: IllegalArgumentException) {
            return Response.error(400, e.message ?: "Invalid request")
        }
        cfg.gentleShellServerEnabled = settings.serverEnabled
        cfg.gentleShellPhoneAccess = settings.phoneAccess
        cfg.editTailscaleAppRoutes(GentleShellCore::stripGenericTailscaleRoute)
        ServerService.reconcile(ctx)
        if (!(settings.serverEnabled && settings.phoneAccess) && cfg.tailscaleEnabled) {
            Thread({ Tailscale(paths, cfg).apply() }, "homedroid-gs-tailscale").start()
        }
        return Response.json(
            JSONObject()
                .put("ok", true)
                .put("serverEnabled", settings.serverEnabled)
                .put("phoneAccess", settings.phoneAccess)
        )
    }

    /** Saves Engram Cloud server settings (Postgres + engram cloud serve + optional Tailscale + local autosync). */
    private fun engramCloudSave(r: Request): Response {
        val app = apps.catalog.firstOrNull { it.id == EngramCloudCore.APP_ID && apps.isInstalled(it) }
            ?: return Response.error(404, "Gentle Engram is not installed")
        val current = EngramCloudCore.Settings(
            enabled = cfg.engramCloudEnabled,
            tailscaleOn = EngramCloudCore.tailnetOn(cfg.tailscaleAppRoutes),
            allowedProjects = cfg.engramCloudAllowedProjects,
            localAutosync = cfg.engramCloudLocalAutosync,
        )
        val next = try {
            EngramCloudCore.parseSettings(String(r.body, Charsets.UTF_8), current)
        } catch (e: IllegalArgumentException) {
            return Response.error(400, e.message ?: "Invalid request")
        }
        if (!next.enabled) {
            EngramCloud.clearTailscaleRoute(paths, cfg)
        } else if (next.tailscaleOn != current.tailscaleOn) {
            EngramCloud.setTailscale(paths, cfg, next.tailscaleOn)?.let { return Response.error(409, it) }
        }
        cfg.engramCloudEnabled = next.enabled
        cfg.engramCloudAllowedProjects = next.allowedProjects
        cfg.engramCloudLocalAutosync = next.localAutosync
        if (next.localAutosync && !cfg.tailscaleProxy) cfg.tailscaleProxy = true
        if (next.enabled) {
            EngramCloud.ensureSecrets(apps, app)
            // Record the shared server only on this explicit write, never while polling status: a
            // paused `postgresql` module must stay the Cloud database instead of a second empty one.
            if (EngramCloud.postgresMode(apps, cfg, alpine, app) == EngramCloudCore.PostgresMode.SHARED) {
                EngramCloud.markSharedPostgres(apps, app)
            }
        }
        ServerService.reconcile(ctx)
        val daemonsByName = ServerService.supervisor?.daemons.orEmpty().associateBy { it.spec.name }
        return Response.json(
            EngramCloud.status(cfg, apps, app, alpine, daemonsByName, tailscaleDns()).toJson(),
            headers = mapOf("Cache-Control" to "no-store"),
        )
    }

    /** Returns admin-only Engram Cloud sync/admin tokens and ready-to-copy client setup commands. */
    private fun engramCloudCredentials(): Response {
        val app = apps.catalog.firstOrNull { it.id == EngramCloudCore.APP_ID && apps.isInstalled(it) }
            ?: return Response.error(404, "Gentle Engram is not installed")
        if (!cfg.engramCloudEnabled) return Response.error(409, "Enable Engram Cloud in settings first")
        val credentials = EngramCloud.credentials(cfg, apps, app, tailscaleDns())
            ?: return Response.error(409, EngramCloudCore.SECRETS_UNAVAILABLE)
        return Response.json(
            credentials.toJson(),
            headers = mapOf("Cache-Control" to "no-store"),
        )
    }

    /** Rotates Engram Cloud's sync token (and optionally the admin dashboard token) and reconciles daemons. */
    private fun engramCloudRotate(r: Request): Response {
        val app = apps.catalog.firstOrNull { it.id == EngramCloudCore.APP_ID && apps.isInstalled(it) }
            ?: return Response.error(404, "Gentle Engram is not installed")
        if (!cfg.engramCloudEnabled) return Response.error(409, "Enable Engram Cloud in settings first")
        val rotateAdmin = r.json().optBoolean("rotateAdmin", false)
        EngramCloud.rotateSecrets(apps, app, rotateAdmin = rotateAdmin)
            ?: return Response.error(409, EngramCloudCore.SECRETS_UNAVAILABLE)
        ServerService.reconcile(ctx)
        val credentials = EngramCloud.credentials(cfg, apps, app, tailscaleDns())
            ?: return Response.error(409, EngramCloudCore.SECRETS_UNAVAILABLE)
        return Response.json(
            credentials.toJson(),
            headers = mapOf("Cache-Control" to "no-store"),
        )
    }

    /** Enrolls one project in this phone's local Engram store against the local Engram Cloud server. */
    private fun engramCloudEnroll(r: Request): Response {
        val app = apps.catalog.firstOrNull { it.id == EngramCloudCore.APP_ID && apps.isInstalled(it) }
            ?: return Response.error(404, "Gentle Engram is not installed")
        if (!cfg.engramCloudEnabled) return Response.error(409, "Enable Engram Cloud in settings first")
        if (cfg.isDisabled(app.id)) return Response.error(409, "Turn Gentle Engram on first")
        val project = EngramCloudCore.normalizeProject(r.json().optString("project"))
            ?: return Response.error(400, "Enter a valid project name")
        val targetUrl = if (EngramCloudCore.tailnetOn(cfg.tailscaleAppRoutes)) {
            EngramCloudCore.tailscaleUrl(tailscaleDns()) ?: EngramCloudCore.LOCAL_URL
        } else EngramCloudCore.LOCAL_URL
        EngramCloud.enrollLocalProject(alpine, project, targetUrl)?.let { return Response.error(502, it) }
        return Response.json(JSONObject().put("ok", true).put("project", project), headers = mapOf("Cache-Control" to "no-store"))
    }

    /** Generates a new OpenMausBot pairing code on demand via its loopback API. */
    private fun openMausBotPair(): Response {
        val app = apps.catalog.firstOrNull { it.id == OpenMausBotCore.APP_ID && apps.isInstalled(it) }
            ?: return Response.error(409, "OpenMausBot isn't installed")
        if (cfg.isDisabled(app.id)) return Response.error(409, "Turn OpenMausBot on first")
        val running = daemon(app.serviceNames.firstOrNull() ?: app.id)?.state == Supervisor.State.RUNNING
        if (!running) return Response.error(409, "OpenMausBot isn't running")
        val status = OpenMausBot.createPairing(tailscaleDns())
        if (status.error != null && !status.hasActiveCode()) return Response.error(502, status.error)
        return Response.json(status.toJson(), headers = mapOf("Cache-Control" to "no-store"))
    }

    private fun requireRunningT3Code(): Pair<AppDef?, Response?> {
        val app = apps.catalog.firstOrNull { it.id == T3CodeCore.APP_ID && apps.isInstalled(it) }
            ?: return null to Response.error(409, "T3 Code isn't installed")
        if (cfg.isDisabled(app.id)) return null to Response.error(409, "Turn T3 Code on first")
        val running = daemon(app.serviceNames.firstOrNull() ?: T3CodeCore.SERVICE_NAME)?.state == Supervisor.State.RUNNING
        if (!running) return null to Response.error(409, "T3 Code isn't running")
        return app to null
    }

    private fun t3CodeTailnet() = T3CodeCore.tailnetOn(cfg.tailscaleAppRoutes)

    /** T3 Code's host name for links, only while its Tailscale switch is on. */
    private fun t3CodeDns(): String? = if (t3CodeTailnet()) tailscaleDns() else null

    private fun t3CodeJson(status: T3CodeCore.Status, app: AppDef): JSONObject {
        val (toolsOn, toolsState, toolsError) = T3Code.agentToolsSnapshot(apps, app, cfg.t3CodeAgentToolsEnabled)
        return status.copy(
            tailscaleOn = t3CodeTailnet(),
            agentToolsOn = toolsOn,
            agentToolsState = toolsState,
            agentToolsError = toolsError,
        ).toJson()
    }

    private fun t3CodeAnswer(status: T3CodeCore.Status, app: AppDef): Response =
        if (status.error != null) Response.error(502, status.error)
        else Response.json(t3CodeJson(status, app), headers = mapOf("Cache-Control" to "no-store"))

    /** Runs [block] with the running T3 Code app and the "enabled" switch from the request. */
    private fun t3CodeSwitch(r: Request, block: (AppDef, Boolean, JSONObject) -> Response): Response {
        val (app, err) = requireRunningT3Code()
        if (app == null) return err!!
        val body = r.json()
        val on = body.opt("enabled") as? Boolean ?: return Response.error(400, "enabled must be true or false")
        return block(app, on, body)
    }

    /** Settings → Tailscale: gives T3 Code its own address on the tailnet, or withdraws it. */
    private fun t3CodeTailscale(r: Request) = t3CodeSwitch(r) { app, on, _ ->
        val prevProxy = cfg.tailscaleProxy
        T3Code.setTailscale(paths, cfg, on)?.let { return@t3CodeSwitch Response.error(409, it) }
        if (cfg.tailscaleProxy != prevProxy) ServerService.reconcile(ctx)
        t3CodeAnswer(T3Code.cachedStatus(alpine, apps, app, t3CodeDns()).copy(error = null), app)
    }

    /** Settings → Mobile push: notifications through T3 Connect without its tunnel. */
    private fun t3CodePush(r: Request) = t3CodeSwitch(r) { app, on, _ ->
        t3CodeAnswer(T3Code.setPush(alpine, apps, app, on, t3CodeDns()) {
            ServerService.reconcile(ctx, forceRestart = setOf(T3CodeCore.SERVICE_NAME))
        }, app)
    }

    /** Settings → T3 Connect: asks to join the account of "email", or leaves it. */
    private fun t3CodeConnect(r: Request) = t3CodeSwitch(r) { app, on, body ->
        val email = if (on) T3CodeCore.normalizeEmail(body.optString("email")) else null
        if (on && email == null) Response.error(400, "Enter a valid T3 Connect email address")
        else t3CodeAnswer(T3Code.setConnect(alpine, apps, app, email, t3CodeDns()), app)
    }

    /** Settings → Agent tools: installs Debian CLI/Python/build tools and a phone guide for agents. */
    private fun t3CodeAgentTools(r: Request) = t3CodeSwitch(r) { app, on, _ ->
        t3CodeAnswer(T3Code.setAgentTools(alpine, apps, app, cfg, on, t3CodeDns()), app)
    }

    /** Mints a one-time pairing code; without an address on the tailnet nothing could use it. */
    private fun t3CodePair(): Response {
        val (app, err) = requireRunningT3Code()
        if (app == null) return err!!
        if (!cfg.tailscaleEnabled || !t3CodeTailnet()) return Response.error(409, "Turn on Tailscale in T3 Code's settings first")
        return t3CodeAnswer(T3Code.createPairing(alpine, apps, app, t3CodeDns()), app)
    }

    private fun tailscaleDns(): String? =
        if (cfg.tailscaleEnabled) tailscale.status().optString("dnsName").takeIf { it.isNotBlank() } else null

    private fun stacksJson(): JSONObject {
        val stacks = ComposeStacks(ctx, paths)
        val daemonsByName = ServerService.supervisor?.daemons.orEmpty().associateBy { it.spec.name }
        val arr = org.json.JSONArray()
        for (st in stacks.all()) {
            val o = ComposeCore.toJson(st)
            val svcArr = o.getJSONArray("services")
            for (i in 0 until svcArr.length()) {
                val sObj = svcArr.getJSONObject(i)
                val svcName = sObj.getString("name")
                val dName = ComposeCore.daemonName(st.id, svcName)
                val d = daemonsByName[dName]
                sObj.put("daemon", dName)
                sObj.put("state", d?.state?.name?.lowercase() ?: "stopped")
                sObj.put("restarts", d?.restarts ?: 0)
            }
            arr.put(o)
        }
        return JSONObject().put("stacks", arr).put("job", job())
    }

    private fun createStack(r: Request): Response {
        val b = r.json()
        val name = b.optString("name", "").trim()
        val yaml = b.optString("yaml", "")
        val stack = try {
            ComposeStacks(ctx, paths).create(name, yaml)
        } catch (e: IllegalArgumentException) {
            return Response.error(400, e.message ?: "Invalid compose.yaml")
        }
        ServerService.deployStack(ctx, stack.id, forcePull = false)
        return Response.json(JSONObject().put("ok", true).put("stack", ComposeCore.toJson(stack)))
    }

    private fun updateStack(id: String, r: Request): Response {
        val b = r.json()
        val yaml = b.optString("yaml", "")
        val name = b.optString("name", "").takeIf { it.isNotBlank() }
        val stack = try {
            ComposeStacks(ctx, paths).update(id, yaml, name)
        } catch (e: NoSuchElementException) {
            return Response.error(404, e.message ?: "Unknown stack")
        } catch (e: IllegalArgumentException) {
            return Response.error(400, e.message ?: "Invalid compose.yaml")
        }
        ServerService.deployStack(ctx, stack.id, forcePull = false)
        return Response.json(JSONObject().put("ok", true).put("stack", ComposeCore.toJson(stack)))
    }

    private fun toggleStack(id: String, r: Request): Response {
        val b = r.json()
        val enabled = b.opt("enabled") as? Boolean ?: return Response.error(400, "enabled must be true or false")
        val stack = try {
            ComposeStacks(ctx, paths).setEnabled(id, enabled)
        } catch (e: NoSuchElementException) {
            return Response.error(404, e.message ?: "Unknown stack")
        }
        ServerService.reconcile(ctx)
        return Response.json(JSONObject().put("ok", true).put("enabled", stack.enabled))
    }

    private fun pullStack(id: String): Response {
        ComposeStacks(ctx, paths).get(id) ?: return Response.error(404, "Unknown stack $id")
        ServerService.deployStack(ctx, id, forcePull = true)
        return Response.ok()
    }

    private fun deleteStack(id: String, r: Request): Response {
        ComposeStacks(ctx, paths).get(id) ?: return Response.error(404, "Unknown stack $id")
        val deleteData = r.query["deleteData"] == "1"
        ServerService.removeStack(ctx, id, deleteData = deleteData)
        return Response.ok()
    }

    /** The Paper server's settings in the Minecraft folder, for the module card's server dialog. */
    private fun minecraftServer(): Response {
        val app = minecraftApp() ?: return Response.error(404, "Minecraft is not installed")
        val storageDir = cfg.storageDir(app)
        return Response.json(minecraftServerJson(MinecraftCore.state(alpine.root, storageDir), storageDir))
    }

    private fun minecraftServer(r: Request): Response {
        val app = minecraftApp() ?: return Response.error(404, "Minecraft is not installed")
        val body = r.json()
        val storageDir = cfg.storageDir(app)
        return try {
            val patch = MinecraftCore.parsePatch(body)
            val state = MinecraftCore.apply(
                alpine.root,
                storageDir,
                acceptEula = patch.acceptEula,
                memoryMb = patch.memoryMb,
                players = patch.players,
                onlineMode = patch.onlineMode,
                motd = patch.motd,
                performanceProfile = patch.performanceProfile,
                viewDistance = patch.viewDistance,
                simulationDistance = patch.simulationDistance,
                allowNether = patch.allowNether,
                networkCompressionThreshold = patch.networkCompressionThreshold,
                gcProfile = patch.gcProfile,
                entityDensity = patch.entityDensity,
                resourcePack = patch.resourcePack,
                resourcePackSha1 = patch.resourcePackSha1,
                requireResourcePack = patch.requireResourcePack,
                resourcePackPrompt = patch.resourcePackPrompt,
            )
            // Settings apply on the next start, so the dialog offers to restart a running server.
            val running = patch.hasSettingsChange && app.serviceNames.mapNotNull(::daemon).any { it.state == Supervisor.State.RUNNING }
            Response.json(minecraftServerJson(state, storageDir).put("restart", running))
        } catch (e: IllegalArgumentException) {
            Response.error(400, e.message ?: "Invalid setting")
        }
    }

    /** The server dialog's payload: the saved state plus this phone's load estimate and plugins. */
    private fun minecraftServerJson(state: MinecraftCore.State, storageDir: String?): JSONObject {
        val lowRam = lowRamPhone()
        return state.toJson()
            .put("lowRamPhone", lowRam)
            .put("load", MinecraftCore.loadJson(state, lowRam))
            .put("plugins", jsonArray(MinecraftCore.listPlugins(alpine.root, storageDir).map { it.toJson() }))
    }

    private fun minecraftPlugin(r: Request): Response {
        val app = minecraftApp() ?: return Response.error(404, "Minecraft is not installed")
        return try {
            val (name, enabled) = MinecraftCore.parsePluginToggle(r.json())
            val storageDir = cfg.storageDir(app)
            val before = MinecraftCore.listPlugins(alpine.root, storageDir)
                .firstOrNull { it.name == name.trim().removeSuffix(".disabled") }?.enabled
            val plugin = MinecraftCore.togglePlugin(alpine.root, storageDir, name, enabled)
            val plugins = MinecraftCore.listPlugins(alpine.root, storageDir)
            // Plugins load on the next start, so a change on a running server needs a restart.
            val changed = before != null && before != enabled
            val running = app.serviceNames.mapNotNull(::daemon).any { it.state == Supervisor.State.RUNNING }
            Response.json(JSONObject().put("plugin", plugin.toJson())
                .put("plugins", jsonArray(plugins.map { it.toJson() }))
                .put("restart", changed && running))
        } catch (e: IllegalArgumentException) {
            Response.error(400, e.message ?: "Invalid plugin")
        }
    }

    /**
     * Receives a `.jar` upload. [Request.body] refuses anything over 1 MB, so this reads the body
     * as it arrives with [Request.bodyTo] into a cache file and hands that stream to the core.
     */
    private fun minecraftPluginUpload(r: Request): Response {
        val app = minecraftApp() ?: return Response.error(404, "Minecraft is not installed")
        val storageDir = cfg.storageDir(app)
        val name = try {
            MinecraftCore.checkPluginName(r.query["name"].orEmpty())
        } catch (e: IllegalArgumentException) {
            return Response.error(400, e.message ?: "Bad plugin name")
        }
        val temp = File.createTempFile("minecraft-plugin-", ".upload", ctx.cacheDir)
        return try {
            // Refused on its declared length, before a single byte reaches the cache file.
            MinecraftCore.checkPluginSize(r.length)
            temp.outputStream().use { if (!r.bodyTo(it)) throw java.io.IOException("Upload interrupted") }
            val plugin = temp.inputStream().use {
                MinecraftCore.savePlugin(alpine.root, storageDir, name, it, r.length)
            }
            val plugins = MinecraftCore.listPlugins(alpine.root, storageDir)
            // An added jar loads on the next start, so a running server needs a restart for it.
            val running = app.serviceNames.mapNotNull(::daemon).any { it.state == Supervisor.State.RUNNING }
            Response.json(JSONObject().put("plugin", plugin.toJson())
                .put("plugins", jsonArray(plugins.map { it.toJson() }))
                .put("restart", running))
        } catch (e: IllegalArgumentException) {
            Response.error(400, e.message ?: "Invalid plugin")
        } catch (e: java.io.IOException) {
            Response.error(400, e.message ?: "Upload failed")
        } finally {
            temp.delete()
        }
    }

    private fun minecraftPluginDelete(r: Request): Response {
        val app = minecraftApp() ?: return Response.error(404, "Minecraft is not installed")
        return try {
            val name = MinecraftCore.parsePluginDelete(r.json())
            val storageDir = cfg.storageDir(app)
            val wasEnabled = MinecraftCore.listPlugins(alpine.root, storageDir)
                .firstOrNull { it.name == name.trim().removeSuffix(".disabled") }?.enabled == true
            val plugin = MinecraftCore.deletePlugin(alpine.root, storageDir, name)
            val plugins = MinecraftCore.listPlugins(alpine.root, storageDir)
            // Removing an enabled jar takes effect on the next start, like a toggle does.
            val running = app.serviceNames.mapNotNull(::daemon).any { it.state == Supervisor.State.RUNNING }
            Response.json(JSONObject().put("deleted", plugin.toJson())
                .put("plugins", jsonArray(plugins.map { it.toJson() }))
                .put("restart", wasEnabled && running))
        } catch (e: IllegalArgumentException) {
            Response.error(400, e.message ?: "Invalid plugin")
        }
    }

    /** Total RAM as Android reports it, so it is asked for once instead of on every request. */
    private var lowRam: Boolean? = null

    private fun lowRamPhone(): Boolean = lowRam ?: run {
        val memory = ActivityManager.MemoryInfo()
        ctx.getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
        MinecraftCore.isLowRamPhone(memory.totalMem / (1024L * 1024L)).also { lowRam = it }
    }

    /** Fetches PaperMC Fill v3 release versions on demand when opening the version picker. */
    private fun minecraftVersions(r: Request): Response {
        val app = minecraftApp() ?: return Response.error(404, "Minecraft is not installed")
        return try {
            val state = MinecraftCore.state(alpine.root, cfg.storageDir(app))
            val versions = MinecraftPaper.listVersions(force = r.query["refresh"] == "1")
            Response.json(MinecraftCore.versionListJson(state, versions))
        } catch (e: java.io.IOException) {
            Response.error(502, e.message ?: "Couldn't reach PaperMC")
        }
    }

    /** Queues a background job to install the chosen Paper release and matching Java runtime. */
    private fun minecraftVersion(r: Request): Response {
        minecraftApp() ?: return Response.error(404, "Minecraft is not installed")
        if (Jobs.busy) return Response.error(409, "Another job is already running")
        val version = try {
            MinecraftCore.parseVersionRequest(r.json())
        } catch (e: IllegalArgumentException) {
            return Response.error(400, e.message ?: "Invalid Paper version")
        }
        if (!ServerService.switchMinecraftVersion(ctx, version, onlyIfIdle = true)) {
            return Response.error(409, "Another job is already running")
        }
        return Response.json(JSONObject().put("ok", true).put("version", version).put("job", true))
    }

    private fun minecraftApp() = apps.catalog.firstOrNull { it.id == "minecraft" && apps.isInstalled(it) }

    // --- custom OCI containers ---------------------------------------------------------------

    private fun customModulesRoute(r: Request, seg: List<String>): Response {
        return when {
        r.method == "GET" && seg.isEmpty() -> Response.json(
            JSONObject().put("apps", jsonArray(customApps.all().map(CustomAppsCore::toEditableJson))),
            headers = mapOf("Cache-Control" to "no-store"),
        )
        r.method == "POST" && seg == listOf("import") -> {
            val body = try { r.json() } catch (_: Exception) { return Response.error(400, "Invalid request body") }
            try {
                val parsed = CustomAppsCore.parseImport(body.optString("text"))
                Response.json(
                    JSONObject()
                        .put("config", CustomAppsCore.toEditableJson(parsed.config))
                        .put("warnings", jsonArray(parsed.warnings.map { JSONObject().put("text", it.template).put("args", jsonArray(it.args)) })),
                    headers = mapOf("Cache-Control" to "no-store"),
                )
            } catch (e: IllegalArgumentException) {
                Response.error(400, e.message ?: "Could not parse input")
            }
        }
        r.method == "POST" && seg.isEmpty() -> {
            val body = try { r.json() } catch (_: Exception) { return Response.error(400, "Invalid request body") }
            val installNow = body.optBoolean("install", false)
            if (installNow && Jobs.busy) return Response.error(409, "another install is running")
            val registryPassword = if (body.has("registryPassword") && !body.isNull("registryPassword")) {
                body.optString("registryPassword")
            } else null
            val created = try {
                customApps.create(CustomAppsCore.fromJson(body), registryPassword, apps.reservedIds, takenPorts())
            } catch (e: IllegalArgumentException) {
                return Response.error(400, e.message ?: "Invalid custom container")
            }
            // Someone else may have started a job while the definition was saved; it then stays uninstalled.
            val installing = installNow && ServerService.install(ctx, CustomAppsCore.toAppDef(created), onlyIfIdle = true)
            Response.json(
                JSONObject().put("ok", true).put("app", CustomAppsCore.toEditableJson(created)).put("installing", installing),
                headers = mapOf("Cache-Control" to "no-store"),
            )
        }
        r.method == "GET" && seg.size == 1 -> {
            val item = customApps.get(seg[0]) ?: return Response.error(404, "No custom container ${seg[0]}")
            Response.json(CustomAppsCore.toEditableJson(item), headers = mapOf("Cache-Control" to "no-store"))
        }
        r.method == "PUT" && seg.size == 1 -> {
            val id = seg[0]
            val body = try { r.json() } catch (_: Exception) { return Response.error(400, "Invalid request body") }
            val updateNow = body.optBoolean("updateNow", false)
            val registryPassword = if (body.has("registryPassword") && !body.isNull("registryPassword")) {
                body.optString("registryPassword")
            } else null
            val clearRegistryPassword = body.optBoolean("clearRegistryPassword", false)
            val (previous, updated) = try {
                customApps.update(id, CustomAppsCore.fromJson(body, existingId = id), registryPassword, clearRegistryPassword, apps.reservedIds, takenPorts())
            } catch (_: NoSuchElementException) {
                return Response.error(404, "No custom container $id")
            } catch (e: IllegalArgumentException) {
                return Response.error(400, e.message ?: "Invalid custom container")
            }
            val app = CustomAppsCore.toAppDef(updated)
            val installed = apps.isInstalled(app)
            val imageChanged = previous.image != updated.image
            var updating = false
            if (installed) {
                if (imageChanged) AppUpdates.invalidate(id)
                updating = imageChanged && updateNow && ServerService.update(ctx, app, onlyIfIdle = true)
                if (!updating) {
                    // Also when the new image waits for a manual update: the other edits apply now.
                    ServerService.reconcile(ctx)
                }
            }
            Response.json(
                JSONObject().put("ok", true).put("app", CustomAppsCore.toEditableJson(updated))
                    .put("imageChanged", imageChanged).put("updating", updating),
                headers = mapOf("Cache-Control" to "no-store"),
            )
        }
        r.method == "DELETE" && seg.size == 1 -> {
            val id = seg[0]
            val existing = customApps.get(id) ?: return Response.error(404, "No custom container $id")
            val app = CustomAppsCore.toAppDef(existing)
            if (apps.isInstalled(app)) {
                return Response.error(409, "Remove ${existing.name} first before deleting its definition")
            }
            if (Jobs.busy) return Response.error(409, "another install is running")
            try { customApps.delete(id) } catch (e: IllegalArgumentException) {
                return Response.error(409, e.message ?: "Could not delete")
            }
            alpine.removeGuestHost(apps.dataDir(app))
            for (key in app.images.keys) alpine.removeImageDirs(apps.imageDir(app, key))
            // A later container may reuse the id: it must not inherit these choices.
            cfg.setDisabled(id, false)
            cfg.setStartAfter(id, emptyList())
            cfg.setStorageDir(app, null)
            AppUpdates.invalidate(id)
            Response.ok()
        }
        else -> Response.error(404, "No such custom container endpoint")
        }
    }

    /** Ports a custom container may not take: Homedroid's own, deployments and installed catalog apps. */
    private fun takenPorts(): Map<Int, String> = buildMap {
        for (a in apps.builtInCatalog) if (apps.isInstalled(a)) {
            if (a.port > 0) put(a.port, a.name)
            // Where the app itself listens behind its login gate.
            a.gate?.let { put(it.internalPort, a.name) }
        }
        for (d in deploys.all()) put(d.port, d.name)
        for (r in runCatching { PortForwardCore.load(File(ctx.filesDir, "port-forwards.json").readText()) }.getOrDefault(emptyList())) put(r.listenPort, r.name)
        for (p in listOf(
            cfg.sshPort, cfg.dashboardPort, cfg.webPort, Terminal.port(cfg.sshPort), ClusterState.PORT,
            AiCore.PORT, AiCore.LOCAL_PORT, SolverCore.PORT,
        )) put(p, "Homedroid")
    }

    private fun moduleConnection(id: String): Response {
        val app = apps.catalog.firstOrNull { it.id == id && it.connection != null && apps.isInstalled(it) }
            ?: return Response.error(404, "No module connection details")
        val connection = checkNotNull(app.connection)
        val password = connection.password(alpine.root, apps.dataDir(app))
            ?: return Response.error(404, "Default credentials are unavailable")
        return Response.json(JSONObject().put("port", app.port).put("username", connection.username).put("password", password),
            headers = mapOf("Cache-Control" to "no-store"))
    }

    /** The unmasked generated login of a module, read from its files on request (never part of polled status). */
    private fun moduleNotice(id: String): Response {
        val app = apps.catalog.firstOrNull { it.id == id && it.noticeFields.isNotEmpty() && apps.isInstalled(it) && !cfg.isDisabled(it.id) }
            ?: return Response.error(404, "No login details for this module")
        val text = apps.fileNotice(app, alpine.root) ?: return Response.error(404, "The login has not been generated yet")
        return Response.json(JSONObject().put("notice", text), headers = mapOf("Cache-Control" to "no-store"))
    }

    private fun moduleAction(id: String, action: String, r: Request): Response {
        if (action == "gate-on" || action == "gate-off") {
            val app = apps.catalog.firstOrNull { it.id == id && it.gate != null }
                ?: return Response.error(404, "This module has no Homedroid login")
            if (!cfg.setModuleGateOff(id, action == "gate-off") { apps.isInstalled(app) }) {
                return Response.error(409, "${app.name} isn't installed")
            }
            return Response.ok()
        }
        if (id == "network") {
            if (action !in setOf("enable", "disable")) return Response.error(400, "Network tools can only be turned on or off")
            return network.enable(action == "enable")
        }
        if (id == "camera") {
            if (action !in setOf("enable", "disable")) return Response.error(400, "IPCam can only be enabled or disabled")
            cfg.cameraEnabled = action == "enable"
            if (!cfg.cameraEnabled) {
                cfg.cameraArmed = false
                CameraService.stop(ctx)
            }
            return Response.ok()
        }
        if (id == "ir") {
            if (action !in setOf("enable", "disable")) return Response.error(400, "The IR blaster can only be turned on or off")
            return ir.setEnabled(action == "enable")?.let { Response.error(409, it) } ?: Response.ok()
        }
        if (id == "battery") {
            if (action !in setOf("enable", "disable")) return Response.error(400, "Battery guard can only be turned on or off")
            batteryGuard.setEnabled(action == "enable")
            return Response.ok()
        }
        if (id == "wol") {
            if (action !in setOf("enable", "disable")) return Response.error(400, "Wake on LAN can only be turned on or off")
            cfg.wolEnabled = action == "enable"
            return Response.ok()
        }
        if (id == "repeater") {
            if (action !in setOf("enable", "disable")) return Response.error(400, "The Wi-Fi repeater can only be turned on or off")
            return repeater.setEnabled(action == "enable")?.let { Response.error(409, it) } ?: Response.ok()
        }
        if (id == "solver") {
            if (action !in setOf("enable", "disable")) return Response.error(400, "The Cloudflare solver can only be turned on or off")
            cfg.solverEnabled = action == "enable"
            if (cfg.solverEnabled) solver.start() else solver.stop()
            return Response.ok()
        }
        if (id == "ai") {
            if (action !in setOf("enable", "disable")) return Response.error(400, "AI can only be turned on or off")
            ai.cfg.enabled = action == "enable"
            if (ai.cfg.enabled) ai.start() else ai.stop()
            // Starts or stops the on-phone model with the other services.
            ServerService.reconcile(ctx)
            return Response.ok()
        }
        CORE.firstOrNull { it.id == id }?.let { m ->
            val wasTailscaleEnabled = cfg.tailscaleEnabled
            val tailscaledPresent = daemon("tailscaled") != null
            val prevTailscaleProxy = cfg.tailscaleProxy
            when (action) {
                "enable", "disable" -> setCoreEnabled(m.id, action == "enable", r)?.let { return it }
                else -> return Response.error(400, "built-in modules can only be enabled or disabled")
            }
            ServerService.reconcile(ctx)
            if (m.id == "tailscale" && action == "enable" && (wasTailscaleEnabled || tailscaledPresent) && prevTailscaleProxy == cfg.tailscaleProxy) {
                background { tailscale.apply() }
            }
            return Response.ok()
        }
        val app = apps.catalog.firstOrNull { it.id == id } ?: return Response.error(404, "no module $id")
        val jobRefusal = { Response.error(409, "another install is running") }
        if (Jobs.busy && action in setOf("install", "update", "remove", "clear", "setup-login")) return jobRefusal()
        when (action) {
            "dismiss-setup-notice" -> {
                if (!apps.isInstalled(app)) return Response.error(409, "${app.name} isn't installed")
                SetupNoticeCore.dismiss(apps.dataDir(app))
            }
            "panic-stop" -> {
                // Marks (or unmarks) the module the RAM panic restart may cycle when memory turns critically full.
                // Just a flag: nothing restarts here, the guard tick reads it the next time RAM is critical.
                val body = runCatching { r.json() }.getOrNull() ?: return Response.error(400, "Invalid request body")
                cfg.setPanicStop(app.id, body.optBoolean("on"))
            }
            "install" -> {
                if (!ServerService.install(ctx, app, onlyIfIdle = true)) return jobRefusal()
            }
            "update" -> {
                if (!apps.isInstalled(app)) return Response.error(409, "${app.name} isn't installed")
                alpineMigrationRefusal(listOf(app), r.json())?.let { return it }
                if (!ServerService.update(ctx, app, onlyIfIdle = true)) return jobRefusal()
            }
            "remove" -> r.json().let {
                val library = it.optBoolean("deleteLibrary")
                if (library && !LibraryDeleteCore.confirmed(it.optString(LibraryDeleteCore.FIELD))) return Response.error(400, LibraryDeleteCore.REFUSED)
                if (app.id == OpenMausBotCore.APP_ID) OpenMausBot.clearCache()
                if (app.id == T3CodeCore.APP_ID) T3Code.clearCache()
                if (!ServerService.uninstall(ctx, app, it.optBoolean("deleteData") || library, library, onlyIfIdle = true)) return jobRefusal()
            }
            "clear" -> {
                if (!apps.isInstalled(app)) return Response.error(409, "${app.name} isn't installed")
                val body = r.json()
                val library = body.optBoolean("deleteLibrary")
                if (library && !LibraryDeleteCore.confirmed(body.optString(LibraryDeleteCore.FIELD))) return Response.error(400, LibraryDeleteCore.REFUSED)
                if (app.id == OpenMausBotCore.APP_ID) OpenMausBot.clearCache()
                if (app.id == T3CodeCore.APP_ID) T3Code.clearCache()
                if (!ServerService.clearData(ctx, app, library, onlyIfIdle = true)) return jobRefusal()
            }
            "setup-login" -> return setupAppLogin(app, r)
            "start-after" -> return setStartAfter(app, r)
            "enable", "disable" -> {
                if (!cfg.setInstalledModuleDisabled(app.id, action == "disable") { apps.isInstalled(app) }) {
                    return Response.error(409, "${app.name} isn't installed")
                }
                if (app.id == OpenMausBotCore.APP_ID && action == "disable") OpenMausBot.clearCache()
                if (app.id == T3CodeCore.APP_ID && action == "disable") T3Code.clearCache()
                ServerService.reconcile(ctx)
            }
            else -> return Response.error(400, "unknown action $action")
        }
        return Response.ok()
    }

    /**
     * Saves which modules [app] waits for before it starts (the user's list, on top of the catalog's). Nothing
     * restarts: the choice is read the next time the module starts.
     */
    private fun setStartAfter(app: AppDef, r: Request): Response {
        if (!apps.isInstalled(app)) return Response.error(409, "${app.name} isn't installed")
        val body = try {
            r.json()
        } catch (_: Exception) {
            return Response.error(400, "Invalid request body")
        }
        val raw = body.optJSONArray("after") ?: return Response.error(400, "Choose the modules to start after")
        val wanted = (0 until raw.length()).map { raw.optString(it) }
        val known = apps.catalog.map { it.id }.toSet()
        val checked = StartOrderCore.check(
            app.id, wanted, known,
            apps.catalog.associate { it.id to it.after },
            known.associateWith { cfg.startAfter(it) }.filterValues { it.isNotEmpty() },
        )
        val name = { id: String -> apps.catalog.firstOrNull { it.id == id }?.name ?: id }
        when (checked.problem) {
            StartOrderCore.Problem.SELF -> return Response.error(400, "${app.name} can't start after itself")
            StartOrderCore.Problem.UNKNOWN -> return Response.error(400, "No module ${checked.culprit}")
            StartOrderCore.Problem.CYCLE -> return Response.error(400, "${name(checked.culprit.orEmpty())} already starts after ${app.name}, directly or through other modules")
            null -> {}
        }
        cfg.setStartAfter(app.id, checked.list)
        ServerService.reconcile(ctx)
        return Response.ok()
    }

    private fun setupAppLogin(app: AppDef, r: Request): Response {
        if (!apps.isInstalled(app)) return Response.error(409, "${app.name} isn't installed")
        if (cfg.isDisabled(app.id)) return Response.error(409, "Turn ${app.name} on first")
        val body = try {
            r.json()
        } catch (_: Exception) {
            return Response.error(400, "Invalid request body")
        }
        val username = if (body.isNull("username")) "" else body.optString("username")
        val password = if (body.isNull("password")) "" else body.optString("password")
        val confirm = if (!body.has("confirmPassword") || body.isNull("confirmPassword")) null else body.optString("confirmPassword")
        val res = AppAuth.setupLogin(
            apps = apps,
            app = app,
            username = username,
            password = password,
            confirmPassword = confirm,
            onRestartFallback = { app.serviceNames.mapNotNull(::daemon).lastOrNull()?.restart() },
        )
        if (res.status == 200) domains.syncAuthGatesAsync(force = true)
        return Response.json(res.body, res.status)
    }

    // --- moving apps between phones ----------------------------------------------------------

    /**
     * An app's data for the phone taking it over (see [ServerService.move]); ?size=1 only
     * measures it. The app must be off, so its database isn't copied mid-write.
     */
    private fun exportApp(id: String, r: Request, peer: Peer?): Response {
        if (peer == null) return Response.error(403, "Only other phones in the cluster can copy an app's data")
        val app = apps.catalog.firstOrNull { it.id == id } ?: return Response.error(404, "no module $id")
        if (!apps.isInstalled(app)) return Response.error(409, "${app.name} isn't installed on ${cluster.name}")
        val library = r.query["library"] == "1"
        val roots = apps.archiveRoots(app, cfg, alpine, library)
        if (r.query["size"] == "1") {
            val lib = roots.firstOrNull { it.name == "library" }
            return Response.json(JSONObject()
                .put("bytes", AppArchive.size(roots.filter { it !== lib }))
                .put("libraryBytes", lib?.let { AppArchive.size(listOf(it)) } ?: 0)
                .put("sharedWith", jsonArray(apps.sharing(app).map { it.name })))
        }
        if (!cfg.isDisabled(app.id) || app.serviceNames.any { daemon(it) != null }) {
            return Response.error(409, "Turn ${app.name} off on ${cluster.name} first")
        }
        // A local job (restore, clear data) may be replacing these files.
        if (PausedApps.contains(app.id)) return Response.error(409, "${app.name} is busy on ${cluster.name}")
        return Response(200, ByteArray(0), "application/octet-stream", stream = { out ->
            try {
                PausedApps.during(listOf(app.id)) {
                    // Turned on since the check above: cut the stream short rather than copy a live database.
                    if (!cfg.isDisabled(app.id)) throw java.io.IOException("${app.name} was turned on")
                    AppArchive.write(roots, out)
                }
            } finally {
                // Turning it on during the copy was held back until now.
                if (!cfg.isDisabled(app.id)) ServerService.reconcile(ctx)
            }
        })
    }

    /** Takes over app or deployment [id] from another phone; runs as a job on this phone. */
    private fun startMove(kind: String, id: String, r: Request): Response {
        val body = r.json()
        val from = cluster.state.peer(body.optString("from")) ?: return Response.error(404, "Pick a phone in the cluster to move it from")
        if (Jobs.busy) return Response.error(409, "Another job is running on ${cluster.name}; wait for it to finish")
        if (kind == "modules") {
            val app = apps.catalog.firstOrNull { it.id == id } ?: return Response.error(404, "no module $id")
            // The other phone may define this id differently, so its data and library can't be matched safely.
            if (app.custom) return Response.error(409, "Custom containers can’t be moved between phones yet")
            val arch = Oci.archFor(paths.libDir)
            if (app.arches.isNotEmpty() && arch !in app.arches) return Response.error(409, "${app.name} isn't available for ${cluster.name}'s CPU ($arch)")
        } else {
            if (!Regex("[a-z0-9-]{1,64}").matches(id)) return Response.error(400, "invalid deployment")
            if (deploys.get(id) != null) return Response.error(409, "${cluster.name} already has a deployment called $id")
        }
        val queued = ServerService.move(
            ctx, if (kind == "modules") "app" else "deploy", id, from.id,
            body.optBoolean("library"), body.optBoolean("removeSource"),
        )
        if (!queued) return Response.error(409, "Another job is running on ${cluster.name}; wait for it to finish")
        return Response.ok()
    }

    private fun coreEnabled(id: String) = when (id) {
        "ssh" -> cfg.sshEnabled
        "web" -> cfg.webEnabled
        "tunnel" -> cfg.tunnelToken.isNotEmpty() && !cfg.isDisabled("tunnel")
        "tailscale" -> cfg.tailscaleEnabled
        else -> false
    }

    /** Returns an error response, or null on success. */
    private fun setCoreEnabled(id: String, on: Boolean, r: Request): Response? {
        when (id) {
            "ssh" -> cfg.sshEnabled = on
            "web" -> cfg.webEnabled = on
            "tunnel" -> {
                val token = r.json().optString("token").trim()
                if (token.isNotEmpty()) cfg.tunnelToken = token
                if (on && cfg.tunnelToken.isEmpty()) return Response.error(400, "a tunnel token is needed")
                cfg.setDisabled("tunnel", !on)
            }
            "tailscale" -> {
                if (on) saveTailscale(r.json())?.let { return it }
                cfg.tailscaleEnabled = on
            }
        }
        return null
    }

    // --- Tailscale ----------------------------------------------------------------------

    private val tailscale get() = Tailscale(paths, cfg)

    private fun tailscaleJson() = JSONObject()
        .put("enabled", cfg.tailscaleEnabled)
        .put("hostname", cfg.tailscaleHostname)
        .put("loginServer", cfg.tailscaleLoginServer)
        .put("hasAuthKey", cfg.tailscaleAuthKey.isNotEmpty())
        .put("exitNode", cfg.tailscaleExitNode)
        .put("routes", cfg.tailscaleRoutes)
        .put("tags", cfg.tailscaleTags)
        .put("serve", cfg.tailscaleServe)
        .put("appRoutes", appRoutesJson())
        .put("proxy", cfg.tailscaleProxy)
        .put("proxyPort", Tailscale.PROXY_PORT)
        .put("status", if (cfg.tailscaleEnabled) tailscale.status() else JSONObject().put("state", "Stopped"))

    /** The saved per-app Serve/Funnel routes as {appId: mode}, for the settings dialog. */
    private fun appRoutesJson(): JSONObject = JSONObject().apply {
        TailscaleServeCore.parseRoutes(cfg.tailscaleAppRoutes).forEach { put(it.app, it.mode) }
    }

    private fun tailscaleRoute(r: Request, seg: List<String>): Response {
        if (r.method == "GET" && seg.isEmpty()) return Response.json(tailscaleJson())
        if (r.method != "POST") return Response.error(404, "No such Tailscale endpoint")
        if (!cfg.tailscaleEnabled || daemon("tailscaled") == null) return Response.error(409, "Turn on the Tailscale module first")
        when (seg) {
            emptyList<String>() -> {
                val proxy = cfg.tailscaleProxy
                saveTailscale(r.json())?.let { return it }
                // The proxy is a tailscaled flag, so it needs a new process (which then applies
                // everything); the rest is applied to the running one with `tailscale up`.
                if (proxy != cfg.tailscaleProxy) ServerService.reconcile(ctx) else background { tailscale.apply() }
            }
            listOf("login") -> background { tailscale.apply() }
            listOf("logout") -> tailscale.logout()?.let { return Response.error(500, it) }
            else -> return Response.error(404, "No such Tailscale endpoint")
        }
        return Response.ok()
    }

    private fun background(block: () -> Unit) = Thread({ runCatching(block) }, "tailscale-up").apply { isDaemon = true; start() }

    /** Validates and saves Tailscale settings present in [body]; returns an error, or null. */
    private fun saveTailscale(body: JSONObject): Response? {
        val host = body.optString("hostname", cfg.tailscaleHostname).trim().lowercase()
        if (!Regex("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?").matches(host)) {
            return Response.error(400, "Use letters, digits and dashes for the device name")
        }
        val cidr = Regex("[0-9a-fA-F:.]+/[0-9]{1,3}")
        val routes = body.optString("routes", cfg.tailscaleRoutes).split(',', ' ', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        routes.firstOrNull { !cidr.matches(it) }?.let { return Response.error(400, "$it isn't a subnet like 192.168.1.0/24") }
        val tags = body.optString("tags", cfg.tailscaleTags).split(',', ' ').map { it.trim() }.filter { it.isNotEmpty() }
            .map { if (it.startsWith("tag:")) it else "tag:$it" }
        val loginServer = if (body.has("loginServer")) TailscaleLoginCore.normalize(body.optString("loginServer"))
            ?: return Response.error(400, "Use an https:// address with a host for the login server, like https://headscale.example.com (no username, query or #)")
        else cfg.tailscaleLoginServer
        val serve = body.optString("serve", cfg.tailscaleServe)
        if (serve !in setOf("off", "tailnet", "funnel")) return Response.error(400, "Unknown Serve mode")
        // Per-app Serve/Funnel routes; a body without the key keeps what Settings already saved.
        // Read, checked and saved under the routes lock: an uninstall or a data clear finishing meanwhile
        // must not have its route put back, or an app whose login just went published.
        // Probing whether an app still needs its login reads Audiobookshelf's SQLite, and that has
        // nothing to do with the routes: ask before taking the lock so an uninstall never waits on it.
        val loginMissing = if (body.has("appRoutes")) {
            apps.installed().filter { it.authSetup != null && !AppAuth.isLoginConfigured(apps, it) }
                .associate { it.id to it.name }
        } else emptyMap()
        var refused: String? = null
        if (body.has("appRoutes")) cfg.editTailscaleAppRoutes { saved ->
            val installedNow = apps.installed()
            val existingRoutes = TailscaleServeCore.parseRoutes(saved)
            val bodyRoutes = JSONObject((body.optJSONObject("appRoutes") ?: JSONObject()).toString())
            val ports = installedNow.filter { it.port > 0 }.associate { it.id to it.port }.toMutableMap()
            if (cfg.engramCloudEnabled && installedNow.any { it.id == EngramCloudCore.APP_ID }) {
                if (bodyRoutes.optString(EngramCloudCore.CLOUD_DAEMON) == "funnel") {
                    refused = "Engram Cloud can only be published inside your tailnet"
                    return@editTailscaleAppRoutes saved
                }
                ports[EngramCloudCore.CLOUD_DAEMON] = EngramCloudCore.CLOUD_PORT
                if (!bodyRoutes.has(EngramCloudCore.CLOUD_DAEMON) && existingRoutes.any { it.app == EngramCloudCore.CLOUD_DAEMON }) {
                    bodyRoutes.put(EngramCloudCore.CLOUD_DAEMON, "tailnet")
                }
            }
            val (appRouteList, error) = TailscaleServeCore.validateAppRoutes(
                bodyRoutes,
                ports,
                existingRoutes,
                loginMissing,
            )
            if (error != null) {
                refused = error
                saved
            } else TailscaleServeCore.routesJson(appRouteList)
        }
        refused?.let { return Response.error(400, it) }
        cfg.tailscaleHostname = host
        cfg.tailscaleLoginServer = loginServer
        cfg.tailscaleRoutes = routes.joinToString(",")
        cfg.tailscaleTags = tags.joinToString(",")
        cfg.tailscaleServe = serve
        if (body.has("exitNode")) cfg.tailscaleExitNode = body.optBoolean("exitNode")
        if (body.has("proxy")) cfg.tailscaleProxy = body.optBoolean("proxy")
        // An empty key keeps the saved one; "clearAuthKey" forgets it.
        body.optString("authKey").trim().takeIf { it.isNotEmpty() }?.let { cfg.tailscaleAuthKey = it }
        if (body.optBoolean("clearAuthKey")) cfg.tailscaleAuthKey = ""
        return null
    }

    /**
     * The Updates card's switches: app updates without a prompt (and the daily automatic one), and
     * "Update modules automatically" with its window. Only fields present in the body change.
     * The unattended app install is refused on Android 11 and older, where it does not exist.
     */
    private fun saveUpdateSettings(r: Request): Response = synchronized(cfg) {
        val body = r.json()
        for (key in listOf("silentInstall", "autoUpdate")) {
            if (body.has(key) && body.opt(key) !is Boolean) return Response.error(400, "Invalid update preference")
        }
        val modules = body.optJSONObject("modules")
        if (body.has("modules") && modules == null) return Response.error(400, "Invalid automatic module update settings")
        val schedule = modules?.let { AutoUpdateCore.apply(cfg.modulesAutoUpdate, it) }
        schedule?.second?.let { return Response.error(400, it) }
        val silent = if (body.has("silentInstall")) body.getBoolean("silentInstall") else cfg.appSilentInstall
        val auto = if (body.has("autoUpdate")) body.getBoolean("autoUpdate") else cfg.appAutoUpdate
        if ((silent && !cfg.appSilentInstall || auto && !cfg.appAutoUpdate) && !UpdaterCore.silentSupported(android.os.Build.VERSION.SDK_INT)) {
            return Response.error(400, "Installing updates without asking needs Android 12 or later")
        }
        cfg.appSilentInstall = silent
        // The daily check is an extra of the silent install: switching that off switches it off too.
        cfg.appAutoUpdate = auto && silent
        schedule?.first?.let { cfg.modulesAutoUpdate = it }
        return Response.ok()
    }

    private fun settings() = JSONObject().put("autostart", cfg.autostart).put("cameraEnabled", cfg.cameraEnabled).put("wolEnabled", cfg.wolEnabled).put("irEnabled", cfg.irEnabled && ir.available)
        .put("dashboardPort", cfg.dashboardPort).put("sshPort", cfg.sshPort).put("webPort", cfg.webPort)
        .put("appsDns", cfg.appsDns).put("memoryOnlyLogs", cfg.memoryOnlyLogs)
        .put("customStartupScript", cfg.customStartupScript)
        .put("viewerPasswordSet", cfg.viewerPasswordHash.isNotEmpty())

    private fun saveSettings(r: Request): Response = synchronized(auth) {
        val body = r.json()
        val password = body.optString("password")
        if (password.isNotEmpty()) {
            val result = auth.password(r.client) { passwordMatches(body.optString("currentPassword")) }
            if (!result.accepted) return authError(result, 403)
            if (password.length !in 12..128 || password.any { it.isISOControl() }) {
                return Response.error(400, "Use 12–128 characters without control characters")
            }
            if (ViewerAccessCore.clashesWithViewer(password, cfg.viewerPasswordHash)) {
                return Response.error(400, "The dashboard password must differ from the viewer password")
            }
        }
        if (body.has("autostart") && body.opt("autostart") !is Boolean) return Response.error(400, "Invalid startup preference")
        val memoryOnlyLogs = if (body.has("memoryOnlyLogs")) LogStoreCore.parseSetting(body.opt("memoryOnlyLogs"))
            ?: return Response.error(400, "Invalid log storage preference") else null
        if (body.has("autostart")) cfg.autostart = body.getBoolean("autostart")
        memoryOnlyLogs?.let { ServerService.applyLogStorage(ctx, it) }
        if (body.has("appsDns")) {
            val dns = DnsConfig.parseCustom(body.optString("appsDns"))
                ?: return Response.error(400, "Enter up to three IP addresses, like 1.1.1.1, 9.9.9.9")
            cfg.appsDns = dns.joinToString(", ")
            Thread({ runCatching { Alpine(ctx, paths).refresh() } }, "dns").start()
        }
        if (body.has("customStartupScript")) {
            val script = body.optString("customStartupScript").trim()
            if (script != cfg.customStartupScript) {
                cfg.customStartupScript = script
                ServerService.reconcile(ctx)
            }
        }
        if (body.has("sshPort")) {
            val port = body.optInt("sshPort", -1)
            if (!Config.validPort(port)) return Response.error(400, "Choose a port between 1024 and 65535 that Homedroid doesn't use")
            if (port != cfg.sshPort) {
                if (!portFree(port) || deploys.usesPort(port)) return Response.error(409, "Another app on the phone is already using port $port")
                cfg.sshPort = port
                if (cfg.sshEnabled) ServerService.reconcile(ctx)
            }
        }
        if (password.isNotEmpty()) {
            synchronized(auth) {
                cfg.dashboardPassword = password
                cfg.passwordBearerUsed = 0
                auth.revokeSessions()
                return newSession(r)
            }
        }
        return Response.ok()
    }

    private fun portFree(port: Int) = try {
        java.net.ServerSocket(port).close()
        true
    } catch (_: java.io.IOException) {
        false
    }

    private fun cameraRoute(r: Request, seg: List<String>): Response {
        if (!cfg.cameraEnabled) return Response.error(409, "Enable the IPCam module first")
        val service = CameraService.instance
        val dir = CameraService.directory(ctx)
        if (r.method == "GET" && seg.isEmpty()) {
            val state = service?.request("status")?.let {
                if (it.status == 200) JSONObject(String(it.body)) else null
            } ?: JSONObject().put("armed", false)
            state.put("cameras", jsonArray(CameraService.cameras(ctx)))
            val preferences = CameraPreferences(ctx)
            state.put("storage", JSONObject().put("quotaMb", preferences.quotaMb)
                .put("usedBytes", CaptureStore(dir) { preferences.quotaMb * 1024L * 1024 }.used()))
            state.put("files", jsonArray(dir.listFiles().orEmpty()
                .filter { it.isFile && it.extension in setOf("jpg", "mp4", "wav") }
                .sortedByDescending { it.name }.take(100).map {
                    JSONObject().put("name", it.name).put("bytes", it.length())
                }))
            return Response.json(state)
        }
        if (r.method == "GET" && seg == listOf("audio")) {
            return service?.let { Response.json(it.audio(r.query["after"]?.toLongOrNull() ?: 0)) }
                ?: Response.error(409, "Enable IPCam access in the phone app")
        }
        if (r.method == "GET" && seg.size == 2 && seg[0] == "files") {
            val name = seg[1]
            if (!Regex("[0-9]+-[0-9a-f-]+\\.(jpg|mp4|wav)").matches(name)) return Response.error(404, "No such capture")
            val file = java.io.File(dir, name)
            if (!file.isFile) return Response.error(404, "No such capture")
            return files.download(r, file)
        }
        if (r.method == "GET" && seg == listOf("live", "frame")) {
            val live = service ?: return Response.error(409, "Enable IPCam access in the phone app")
            val (seq, jpeg) = live.nextFrame(r.query["after"]?.toLongOrNull() ?: -1) ?: return Response(204, byteArrayOf())
            return Response(200, jpeg, "image/jpeg", mapOf("X-Frame" to seq.toString(), "Cache-Control" to "no-store"))
        }
        if (r.method == "POST" && seg == listOf("settings") && service == null) {
            return try {
                val body = r.json()
                val id = body.getString("id")
                require(id in ctx.getSystemService(android.hardware.camera2.CameraManager::class.java).cameraIdList) { "Unknown camera" }
                CameraPreferences(ctx).save(id, body)
                Response.json(JSONObject().put("saved", true))
            } catch (e: Exception) { Response.error(400, e.message ?: "Invalid camera settings") }
        }
        if (r.method == "POST" && seg == listOf("storage") && service == null) {
            return try {
                val preferences = CameraPreferences(ctx)
                val quota = r.json().getInt("quotaMb")
                require(quota in 128..102400) { "Storage must be between 128 and 102400 MB" }
                val store = CaptureStore(dir) { preferences.quotaMb * 1024L * 1024 }
                check(store.activeBytes() <= quota * 1024L * 1024) { "Incomplete captures occupy more than the requested quota" }
                preferences.quotaMb = quota
                check(store.reserve(0)) { "Could not free enough capture storage" }
                Response.json(JSONObject().put("saved", true))
            } catch (e: Exception) { Response.error(400, e.message ?: "Invalid storage settings") }
        }
        if (r.method == "POST" && seg.joinToString("/") in setOf("photo", "record", "stop", "torch", "live/start", "live/stop", "microphone/start", "microphone/stop", "announce", "settings", "storage", "monitor/start", "monitor/stop")) {
            return service?.request(seg.joinToString("/"), r.json())
                ?: Response.error(409, "Enable IPCam camera and microphone access in the phone app first")
        }
        return Response.error(404, "No such IPCam endpoint")
    }

    private fun createDeploy(r: Request): Response {
        val d = try {
            deploys.create(r.json())
        } catch (e: IllegalArgumentException) {
            return Response.error(400, e.message ?: "invalid deployment")
        }
        // An uploaded project deploys once its archive arrives.
        if (d.source == "git") ServerService.deploy(ctx, d.id)
        // The hook secrets are shown this once; only the token's hash is kept.
        return Response.json(d.toJson(null).put("token", deploys.issueToken(d.id)).put("webhookSecret", d.webhookSecret))
    }

    private fun deployAction(id: String, action: String): Response {
        deploys.get(id) ?: return Response.error(404, "no deployment $id")
        when (action) {
            "redeploy" -> ServerService.deploy(ctx, id)
            "restart" -> return restart(Deploys.serviceName(id))
            else -> return Response.error(400, "unknown action $action")
        }
        return Response.ok()
    }

    private fun deleteDeploy(id: String): Response {
        deploys.get(id) ?: return Response.error(404, "no deployment $id")
        ServerService.undeploy(ctx, id)
        return Response.ok()
    }

    /** Synchronously applies custom-domain auth gates before services start. */
    fun syncDomainsNow(): String? = domains.syncGatesNow()

    /** Reconciles custom-domain auth gates in the background after login setup completes. */
    fun syncDomainsAsync() = domains.syncAuthGatesAsync(force = true)

    private class Core(val id: String, val name: String, val description: String, val port: Int, val service: String)

    companion object {
        private val PNG_ASSET_RE = Regex("[a-z0-9-]+\\.png")
        @Volatile private var phoneInstance: Dashboard? = null

        /** Issue a normal session only after our own HTTP listener has started. */
        fun sessionForPhone(): String? {
            val live = phoneInstance ?: return null
            return synchronized(live.auth) {
                if (phoneInstance !== live) null else {
                    val token = live.auth.newSession()
                    "$COOKIE=$token; Max-Age=${AuthSecurity.SESSION_MS / 1000}; Path=/; HttpOnly; SameSite=Strict"
                }
            }
        }

        /** The cookie that marks the in-app control panel as the phone itself; see [LoopbackTrustCore]. */
        fun panelCookie(): String = LoopbackTrustCore.panelCookie()

        /** The private, non-exported phone settings screen is already trusted. */
        fun changePasswordFromPhone(ctx: Context, password: String) {
            require(PhoneSettings.validPassword(password)) { "Use 12–128 characters without control characters" }
            require(!ViewerAccessCore.clashesWithViewer(password, Config(ctx).viewerPasswordHash)) { "Must differ from the viewer password" }
            val live = phoneInstance
            if (live != null) synchronized(live.auth) {
                live.cfg.dashboardPassword = password
                live.auth.revokeSessions()
            } else {
                val config = Config(ctx)
                config.dashboardPassword = password
                AuthSecurity(config.dashboardAuth, persist = { config.dashboardAuth = it }).revokeSessions()
            }
        }

        /** True when [password] equals the saved viewer password, so it cannot also be the admin password. */
        fun clashesWithViewerPassword(ctx: Context, password: String) =
            ViewerAccessCore.clashesWithViewer(password, Config(ctx).viewerPasswordHash)

        /** Sets (or, with null, removes) the read-only viewer password from the phone; viewer sessions end. */
        fun changeViewerPasswordFromPhone(ctx: Context, password: String?) {
            val config = Config(ctx)
            require(password == null || ViewerAccessCore.passwordError(password, config.dashboardPassword) == null) {
                "Use 12–128 characters that differ from the dashboard password"
            }
            val live = phoneInstance
            val hash = password?.let(ViewerAccessCore::hashPassword).orEmpty()
            if (live != null) synchronized(live.auth) {
                live.cfg.viewerPasswordHash = hash
                live.auth.revokeViewerSessions()
            } else {
                config.viewerPasswordHash = hash
                AuthSecurity(config.dashboardAuth, persist = { config.dashboardAuth = it }).revokeViewerSessions()
            }
        }

        private const val COOKIE = "homedroid_session"
        private val VENDOR = setOf("xterm.js", "xterm.css", "addon-fit.js", "JetBrainsMono-Regular.woff2")

        private val SECURITY_HEADERS = mapOf(
            "Content-Security-Policy" to "default-src 'self'; img-src 'self' blob:; style-src 'self' 'unsafe-inline'; script-src 'self' 'unsafe-inline'; object-src 'none'; frame-src http: https:; base-uri 'none'; frame-ancestors 'none'; form-action 'self'",
            "X-Frame-Options" to "DENY",
            "Referrer-Policy" to "no-referrer",
        )

        private val CORE = listOf(
            Core("ssh", "SSH & SFTP", "Shell and file transfer, public-key login only.", Config.DEFAULT_SSH_PORT, "sshd"),
            Core("web", "Web hosting", "Caddy web server for ~/www and deployed sites.", 8080, "caddy"),
            Core("tunnel", "Cloudflare Tunnel", "Publishes services on the internet, no port forwarding.", 0, "cloudflared"),
            Core("tailscale", "Tailscale", "Private access from your own devices, anywhere. No VPN slot or root needed.", 0, "tailscaled"),
        )
    }
}
