package dev.homedroid

import android.content.Context

/** User settings, persisted in private SharedPreferences. */
class Config(ctx: Context) {
    private val appContext = ctx.applicationContext
    private val prefs = ctx.getSharedPreferences("config", Context.MODE_PRIVATE)
    /** Tokens and passwords, encrypted with a keystore key (older plaintext values move over on read). */
    private val secrets = SecretStore(prefs)

    /**
     * App language: [LocaleCore.SYSTEM] follows the phone, [LocaleCore.ENGLISH] and
     * [LocaleCore.PORTUGUESE_BRAZIL] and [LocaleCore.ARABIC] pin it. Read by [MobileActivity] before the screen is built.
     */
    var language: String
        get() = LocaleCore.normalize(prefs.getString("language", LocaleCore.DEFAULT))
        set(v) = prefs.edit().putString("language", LocaleCore.normalize(v)).apply()

    /** Native phone interface only: system, light, dark or oled (true black for OLED screens). */
    var appearance: String
        get() = prefs.getString("appearance", "system")!!
        set(v) = prefs.edit().putString("appearance", v).apply()

    /** Native phone interface only: colours from the wallpaper on Android 12+. */
    var dynamicColor: Boolean
        get() = prefs.getBoolean("dynamic_color", true)
        set(v) = prefs.edit().putBoolean("dynamic_color", v).apply()

    /** Overview only: hold the screen on, for a phone used as a status display. Off lets it time out. */
    var keepScreenOn: Boolean
        get() = prefs.getBoolean("keep_screen_on", false)
        set(v) = prefs.edit().putBoolean("keep_screen_on", v).apply()

    /** Switch an untouched Overview to a dim, drifting standby view (see [BurnIn]). */
    var burnInProtection: Boolean
        get() = prefs.getBoolean("burn_in", true)
        set(v) = prefs.edit().putBoolean("burn_in", v).apply()

    /** Minutes without a touch before the standby view. */
    var standbyMinutes: Int
        get() = prefs.getInt("standby_minutes", BurnIn.DEFAULT_MINUTES).coerceIn(1, 60)
        set(v) = prefs.edit().putInt("standby_minutes", v.coerceIn(1, 60)).apply()

    var cameraEnabled: Boolean
        get() = prefs.getBoolean("camera", false)
        set(v) = prefs.edit().putBoolean("camera", v).apply()

    /** IPCam was armed on the phone and not turned off since, so it comes back with the server (see [CameraArmCore]). */
    var cameraArmed: Boolean
        get() = prefs.getBoolean("camera_armed", false)
        set(v) = prefs.edit().putBoolean("camera_armed", v).apply()

    var wolEnabled: Boolean
        get() = prefs.getBoolean("wol", false)
        set(v) = prefs.edit().putBoolean("wol", v).apply()

    /** IR blaster (see [IrBlaster]): sends infrared codes through the phone's emitter. */
    var irEnabled: Boolean
        get() = prefs.getBoolean("ir", false)
        set(v) = prefs.edit().putBoolean("ir", v).apply()

    /** Battery guard (see [BatteryGuard]): switches a smart plug to keep the battery between two levels. */
    var batteryGuardEnabled: Boolean
        get() = prefs.getBoolean("battery_guard", false)
        set(v) = prefs.edit().putBoolean("battery_guard", v).apply()

    /** The master switch for root features ([Root]). Off by default: `su` is never called until it's on. */
    var rootEnabled: Boolean
        get() = prefs.getBoolean("root_enabled", false)
        set(v) = prefs.edit().putBoolean("root_enabled", v).apply()

    /** Whether the root feature [id] is switched on. */
    fun rootFeatureEnabled(id: String) = prefs.getBoolean("root_feature_$id", false)
    fun setRootFeatureEnabled(id: String, on: Boolean) = prefs.edit().putBoolean("root_feature_$id", on).apply()

    /** The saved settings of root feature [id] as JSON text; "{}" when none were saved. Never holds secrets. */
    fun rootFeatureSettings(id: String): String = prefs.getString("root_settings_$id", null) ?: "{}"
    fun setRootFeatureSettings(id: String, json: String) = prefs.edit().putString("root_settings_$id", json).apply()

    var batteryGuardLow: Int
        get() = prefs.getInt("battery_guard_low", BatteryGuardCore.DEFAULT_LOW)
        set(v) = prefs.edit().putInt("battery_guard_low", v).apply()

    var batteryGuardHigh: Int
        get() = prefs.getInt("battery_guard_high", BatteryGuardCore.DEFAULT_HIGH)
        set(v) = prefs.edit().putInt("battery_guard_high", v).apply()

    var batteryGuardMethod: String
        get() = prefs.getString("battery_guard_method", "GET")!!
        set(v) = prefs.edit().putString("battery_guard_method", v).apply()

    /** The plug's addresses can carry a token (a Home Assistant webhook id), so they are kept with the secrets. */
    var batteryGuardOnUrl: String
        get() = secrets.get("battery_guard_on").orEmpty()
        set(v) = secrets.put("battery_guard_on", v)

    var batteryGuardOffUrl: String
        get() = secrets.get("battery_guard_off").orEmpty()
        set(v) = secrets.put("battery_guard_off", v)

    /** "plug" (the smart plug, default) or "root" (stop charging through the kernel, see [BatteryGuardCore.CHARGE_CONTROLS]). */
    var batteryGuardControl: String
        get() = prefs.getString("battery_guard_control", BatteryGuardCore.CONTROL_PLUG)!!
        set(v) = prefs.edit().putString("battery_guard_control", v).apply()

    /** The Cloudflare solver (see [Solver]): a FlareSolverr-compatible service for Prowlarr, on this phone only. */
    var solverEnabled: Boolean
        get() = prefs.getBoolean("solver", false)
        set(v) = prefs.edit().putBoolean("solver", v).apply()

    /** The Wi-Fi repeater (see [WifiRepeater]); it starts and stops with the server while this is on. */
    var repeaterEnabled: Boolean
        get() = prefs.getBoolean("repeater", false)
        set(v) = prefs.edit().putBoolean("repeater", v).apply()

    var repeaterName: String
        get() = RepeaterCore.networkName(prefs.getString("repeater_name", "").orEmpty())
        set(v) = prefs.edit().putString("repeater_name", RepeaterCore.networkName(v)).apply()

    /** The group's WPA2 passphrase, made on first use. */
    var repeaterPassphrase: String
        get() = secrets.get("repeater_passphrase")?.takeIf(RepeaterCore::validPassphrase)
            ?: RepeaterCore.newPassphrase().also { secrets.put("repeater_passphrase", it) }
        set(v) = secrets.put("repeater_passphrase", v)

    /** "auto", "2.4" or "5". */
    var repeaterBand: String
        get() = prefs.getString("repeater_band", "auto")!!.let { RepeaterCore.bandName(RepeaterCore.bandCode(it) ?: 0) }
        set(v) = prefs.edit().putString("repeater_band", RepeaterCore.bandName(RepeaterCore.bandCode(v) ?: 0)).apply()

    /** Whether repeater clients may also reach devices on the home network (they only reach the internet otherwise). */
    var repeaterAllowLan: Boolean
        get() = prefs.getBoolean("repeater_lan", false)
        set(v) = prefs.edit().putBoolean("repeater_lan", v).apply()

    /** Set while an update from the dashboard installs, so the server comes back afterwards. */
    var resumeAfterUpdate: Boolean
        get() = prefs.getBoolean("resume_after_update", false)
        // commit(), not apply(): the process is killed as soon as the update installs.
        set(v) { prefs.edit().putBoolean("resume_after_update", v).commit() }

    /** "Install app updates without asking" (Android 12+): the in-app update asks Android for no confirmation prompt. Off by default. */
    var appSilentInstall: Boolean
        get() = prefs.getBoolean("app_silent_install", false)
        set(v) = prefs.edit().putBoolean("app_silent_install", v).apply()

    /** "Check for app updates daily and install them": only acts together with [appSilentInstall]. Off by default. */
    var appAutoUpdate: Boolean
        get() = prefs.getBoolean("app_auto_update", false)
        set(v) = prefs.edit().putBoolean("app_auto_update", v).apply()

    /** When the daily automatic app update check last ran (epoch millis), 0 for never. */
    var appAutoCheckedAt: Long
        get() = prefs.getLong("app_auto_checked_at", 0L)
        set(v) = prefs.edit().putLong("app_auto_checked_at", v).apply()

    /** "Update modules automatically" (off by default), its daily window and the date its window last ran (see [AutoUpdateCore]). */
    var modulesAutoUpdate: AutoUpdateCore.Schedule
        get() = AutoUpdateCore.Schedule(
            prefs.getBoolean("modules_auto", false),
            AutoUpdateCore.parseTime(prefs.getString("modules_auto_start", AutoUpdateCore.DEFAULT_START)) ?: AutoUpdateCore.parseTime(AutoUpdateCore.DEFAULT_START)!!,
            prefs.getInt("modules_auto_hours", AutoUpdateCore.DEFAULT_HOURS).takeIf(AutoUpdateCore::validHours) ?: AutoUpdateCore.DEFAULT_HOURS,
            AutoUpdateCore.parseDays(prefs.getString("modules_auto_days", "")),
        )
        set(v) = prefs.edit().putBoolean("modules_auto", v.enabled).putString("modules_auto_start", AutoUpdateCore.formatTime(v.startMinute))
            .putInt("modules_auto_hours", v.hours).putString("modules_auto_days", AutoUpdateCore.formatDays(v.days)).apply()

    var modulesAutoLastDay: String
        get() = prefs.getString("modules_auto_last_day", "").orEmpty()
        set(v) = prefs.edit().putString("modules_auto_last_day", v).apply()

    /**
     * Keep Homedroid's own logs (service output, install jobs, the web access log, SSH session
     * and shell history, the MCP audit log) in memory only, to spare the phone's flash storage.
     * Off by default. Change it through [ServerService.applyLogStorage], which also updates [LogStore].
     */
    var memoryOnlyLogs: Boolean
        get() = prefs.getBoolean("memory_only_logs", false)
        set(v) = prefs.edit().putBoolean("memory_only_logs", v).apply()

    var autostart: Boolean
        get() = prefs.getBoolean("autostart", true)
        set(v) = prefs.edit().putBoolean("autostart", v).apply()

    var sshEnabled: Boolean
        get() = prefs.getBoolean("ssh", true)
        set(v) = prefs.edit().putBoolean("ssh", v).apply()

    var webEnabled: Boolean
        get() = prefs.getBoolean("web", true)
        set(v) = prefs.edit().putBoolean("web", v).apply()

    var tunnelToken: String
        get() = secrets.get("tunnel_token").orEmpty()
        set(v) = secrets.put("tunnel_token", v)

    var tailscaleEnabled: Boolean
        get() = prefs.getBoolean("tailscale", false)
        set(v) = prefs.edit().putBoolean("tailscale", v).apply()

    /** Optional; without one, the dashboard shows a login link instead. */
    var tailscaleAuthKey: String
        get() = secrets.get("tailscale_authkey").orEmpty()
        set(v) = secrets.put("tailscale_authkey", v)

    /** Optional Headscale-style login server (https URL); empty is Tailscale's own. See TailscaleLoginCore. */
    var tailscaleLoginServer: String
        get() = prefs.getString("tailscale_login_server", "")!!
        set(v) = prefs.edit().putString("tailscale_login_server", v).apply()

    /** The login server the node was last brought up with, to know when a change needs a fresh login. */
    var tailscaleLoginServerApplied: String
        get() = prefs.getString("tailscale_login_server_applied", "")!!
        set(v) = prefs.edit().putString("tailscale_login_server_applied", v).apply()

    var tailscaleHostname: String
        get() = prefs.getString("tailscale_hostname", null) ?: "homedroid"
        set(v) = prefs.edit().putString("tailscale_hostname", v).apply()

    var tailscaleExitNode: Boolean
        get() = prefs.getBoolean("tailscale_exit_node", false)
        set(v) = prefs.edit().putBoolean("tailscale_exit_node", v).apply()

    /** Subnets to advertise, comma-separated CIDRs, e.g. the home LAN. */
    var tailscaleRoutes: String
        get() = prefs.getString("tailscale_routes", "")!!
        set(v) = prefs.edit().putString("tailscale_routes", v).apply()

    var tailscaleTags: String
        get() = prefs.getString("tailscale_tags", "")!!
        set(v) = prefs.edit().putString("tailscale_tags", v).apply()

    /** How the dashboard is published over HTTPS: "off", "tailnet" (Serve) or "funnel". */
    var tailscaleServe: String
        get() = prefs.getString("tailscale_serve", "off")!!
        set(v) = prefs.edit().putString("tailscale_serve", v).apply()

    /** A SOCKS5 and HTTP proxy on localhost so programs on the phone can reach the tailnet. */
    var tailscaleProxy: Boolean
        get() = prefs.getBoolean("tailscale_proxy", false)
        set(v) = prefs.edit().putBoolean("tailscale_proxy", v).apply()

    /** Per-app Serve/Funnel routes as JSON ({appId: {mode, port, listen}}); see TailscaleServeCore. */
    var tailscaleAppRoutes: String
        get() = prefs.getString("tailscale_app_routes", "{}")!!
        private set(v) = prefs.edit().putString("tailscale_app_routes", v).apply()

    /** Host folder for an app's bulk data, or null to keep it inside Alpine. */
    fun storageDir(app: AppDef): String? = prefs.getString("storage.${app.storageKey}", null)

    fun setStorageDir(app: AppDef, dir: String?) =
        prefs.edit().apply {
            if (dir == null) remove("storage.${app.storageKey}") else putString("storage.${app.storageKey}", dir)
        }.apply()

    /** Installed apps the user switched off; they stay installed but don't run. */
    fun isDisabled(id: String) = prefs.getBoolean("disabled.$id", false)

    fun setDisabled(id: String, off: Boolean) = prefs.edit().putBoolean("disabled.$id", off).apply()

    /** Modules the RAM panic restart may cycle when memory turns critically full; opt-in per module, off by default. */
    fun panicStop(id: String) = prefs.getBoolean("panic_stop.$id", false)

    fun setPanicStop(id: String, on: Boolean) = prefs.edit().putBoolean("panic_stop.$id", on).apply()

    /** Modules [id] waits for before it starts (the user's choice, on top of the catalog's); see [StartOrderCore]. */
    fun startAfter(id: String): List<String> = StartOrderCore.parse(prefs.getString("startafter.$id", null))

    fun setStartAfter(id: String, ids: List<String>) =
        prefs.edit().apply {
            if (ids.isEmpty()) remove("startafter.$id") else putString("startafter.$id", StartOrderCore.encode(ids))
        }.apply()

    /** Password for the web dashboard, generated on first use. */
    var dashboardPassword: String
        // An unreadable one is not replaced: no password matches "" until the keystore recovers
        // or the user sets a new password on the phone.
        get() = secrets.get("dashboard_password")
            ?: if (secrets.unreadable("dashboard_password")) "" else randomPassword().also { secrets.put("dashboard_password", it) }
        set(value) = secrets.put("dashboard_password", value)

    /**
     * Salted hash of the optional read-only viewer password (see [ViewerAccessCore]); empty when
     * there is none. Only the hash is stored, so the phone cannot show the viewer password again.
     */
    var viewerPasswordHash: String
        get() = secrets.get("viewer_password_hash").orEmpty()
        set(value) = secrets.put("viewer_password_hash", value)

    private fun randomPassword(): String {
        val alphabet = "abcdefghijkmnpqrstuvwxyz23456789"
        val rnd = java.security.SecureRandom()
        return (1..12).map { alphabet[rnd.nextInt(alphabet.length)] }.chunked(4)
            .joinToString("-") { it.joinToString("") }
    }

    /** Expiring hashed sessions and failed-password counters. Legacy sessions require a new login. */
    var dashboardAuth: String
        get() = prefs.getString("dashboard_auth_v2", "{}")!!
        set(v) {
            // Persist before accepting a new session or another attempt, including across process death.
            check(prefs.edit().remove("dashboard_sessions").putString("dashboard_auth_v2", v).commit()) {
                "Could not persist authentication state"
            }
        }

    /** The built-in MCP server (see [Mcp]); off until the user turns it on. */
    var mcpEnabled: Boolean
        get() = prefs.getBoolean("mcp", false)
        set(v) = prefs.edit().putBoolean("mcp", v).apply()

    /** Lets MCP clients use tools that change things (restarts, redeploys, wake on LAN). */
    var mcpAllowWrite: Boolean
        get() = prefs.getBoolean("mcp_write", false)
        set(v) = prefs.edit().putBoolean("mcp_write", v).apply()

    /** Apps whose Homedroid login (see [AppGate]) the user turned off. */
    val gateOff: Set<String>
        get() = prefs.getStringSet("gate_off", null)?.toSet().orEmpty()

    fun setModuleGateOff(id: String, off: Boolean, installed: () -> Boolean): Boolean = synchronized(MODULE_SETTINGS_LOCK) {
        if (!installed()) return@synchronized false
        prefs.edit().putStringSet("gate_off", if (off) gateOff + id else gateOff - id).apply()
        true
    }

    fun setInstalledModuleDisabled(id: String, off: Boolean, installed: () -> Boolean): Boolean = synchronized(MODULE_SETTINGS_LOCK) {
        if (!installed()) return@synchronized false
        setDisabled(id, off)
        true
    }

    /** Drops run and gate overrides after the install marker has been removed. */
    fun clearRemovedModuleSettings(id: String) = synchronized(MODULE_SETTINGS_LOCK) {
        prefs.edit().remove("disabled.$id").putStringSet("gate_off", gateOff - id).apply()
    }

    /** When the dashboard password was last used as a Bearer token (deprecated); 0 never. */
    var passwordBearerUsed: Long
        get() = prefs.getLong("password_bearer_used", 0)
        set(v) = prefs.edit().putLong("password_bearer_used", v).apply()

    /** API tokens for scripts, as stored by [ApiTokensCore] (hashes only, never the tokens). */
    var apiTokens: String
        get() = prefs.getString("api_tokens", "[]")!!
        set(v) = check(prefs.edit().putString("api_tokens", v).commit()) { "could not save API tokens" }

    /** The MCP clients' bearer token, made on first use. */
    var mcpToken: String
        get() = secrets.get("mcp_token")
            ?: if (secrets.unreadable("mcp_token")) "" else McpCore.newToken().also { secrets.put("mcp_token", it) }
        set(v) = secrets.put("mcp_token", v)

    val dashboardPort: Int get() = 8800

    /** DNS servers for Alpine and apps, comma-separated; empty uses the network's (see [DnsConfig]). */
    var appsDns: String
        get() = prefs.getString("apps_dns", "")!!
        set(v) = prefs.edit().putString("apps_dns", v).apply()

    /** Optional script run as a supervised service on every server start (see [CustomStartup]). */
    var customStartupScript: String
        get() = prefs.getString("custom_startup_script", "")!!
        set(v) = prefs.edit().putString("custom_startup_script", v).apply()

    /** Changes the saved Tailscale app routes in one step, so two screens saving at once can't drop each other's route. */
    fun editTailscaleAppRoutes(change: (String) -> String) = synchronized(ROUTES_LOCK) {
        val old = tailscaleAppRoutes
        change(old).let { if (it != old) tailscaleAppRoutes = it }
    }

    /** Whether the gentle-shell-server daemon and SSH bridge (:2222) run alongside the gentle-shell module. */
    var gentleShellServerEnabled: Boolean
        get() = prefs.getBoolean("gentle_shell_server_enabled", true)
        set(v) = prefs.edit().putBoolean("gentle_shell_server_enabled", v).apply()

    /** Whether gentle-shell-server also exposes phone web access (--web=47472 + Tailscale Serve :8443). */
    var gentleShellPhoneAccess: Boolean
        get() = prefs.getBoolean("gentle_shell_phone_access", false)
        set(v) = prefs.edit().putBoolean("gentle_shell_phone_access", v).apply()

    /** Whether Gentle Engram also hosts an Engram Cloud server (`engram cloud serve` + PostgreSQL). */
    var engramCloudEnabled: Boolean
        get() = prefs.getBoolean("engram_cloud_enabled", false)
        set(v) = prefs.edit().putBoolean("engram_cloud_enabled", v).apply()

    /** Comma-separated project allowlist (or `*`) for `ENGRAM_CLOUD_ALLOWED_PROJECTS`. */
    var engramCloudAllowedProjects: String
        get() = prefs.getString("engram_cloud_allowed_projects", EngramCloudCore.DEFAULT_ALLOWED_PROJECTS)
            ?.takeIf { it.isNotBlank() } ?: EngramCloudCore.DEFAULT_ALLOWED_PROJECTS
        set(v) = prefs.edit().putString("engram_cloud_allowed_projects", v).apply()

    /** Whether this phone's own local `gentle-engram` daemon (`engram serve`) auto-syncs with Engram Cloud. */
    var engramCloudLocalAutosync: Boolean
        get() = prefs.getBoolean("engram_cloud_local_autosync", false)
        set(v) = prefs.edit().putBoolean("engram_cloud_local_autosync", v).apply()

    /** Whether T3 Code installs the optional Debian agent tools and phone environment guide. */
    var t3CodeAgentToolsEnabled: Boolean
        get() = prefs.getBoolean("t3code_agent_tools_enabled", false)
        set(v) = prefs.edit().putBoolean("t3code_agent_tools_enabled", v).apply()

    /** Another SSH server on the phone (Termux's, for one) may already hold 8022. */
    var sshPort: Int
        get() = prefs.getInt("ssh_port", DEFAULT_SSH_PORT).takeIf { validPort(it) } ?: DEFAULT_SSH_PORT
        set(v) {
            require(validPort(v)) { "port must be between 1024 and 65535" }
            require(PortsCore.available(v, sshPort, reservedPorts())) { "port $v is already used" }
            prefs.edit().putInt("ssh_port", v).apply()
        }
    val webPort: Int get() = 8080

    internal fun reservedPorts(): Set<Int> = synchronized(PORTS_LOCK) {
        cachedReservedPorts ?: appContext.assets.open("apps.json").bufferedReader().use {
            PortsCore.reservedPorts(it.readText())
        }.also { cachedReservedPorts = it }
    }

    companion object {
        private val ROUTES_LOCK = Any()
        private val MODULE_SETTINGS_LOCK = Any()
        private val PORTS_LOCK = Any()
        private var cachedReservedPorts: Set<Int>? = null

        const val DEFAULT_SSH_PORT = 8022

        /** Ports an app may listen on, minus the ones Homedroid itself uses. */
        fun validPort(port: Int) = port in 1024..65535 && port != 8800 && port != 8801 && port != 8080
    }
}
