package dev.homedroid

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.CheckBox
import org.json.JSONObject
import java.io.File
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/** Phone settings, grouped by topic; edits happen in bottom sheets and apply when saved. */
class SettingsActivity : MobileActivity() {
    private lateinit var cfg: Config
    private val p get() = design.p
    private val ui = Handler(Looper.getMainLooper())

    private lateinit var keepOn: MobileUi.SwitchRow
    private lateinit var burnIn: MobileUi.SwitchRow
    private lateinit var standbyAfter: MobileUi.ListRow
    private lateinit var autostart: MobileUi.SwitchRow
    private lateinit var memoryLogs: MobileUi.SwitchRow
    private lateinit var schedule: MobileUi.ListRow
    private lateinit var ssh: MobileUi.SwitchRow
    private lateinit var sshPort: MobileUi.ListRow
    private lateinit var web: MobileUi.SwitchRow
    private lateinit var tailscale: MobileUi.SwitchRow
    private lateinit var tunnel: MobileUi.ListRow
    private lateinit var repeater: MobileUi.SwitchRow
    private lateinit var repeaterInfo: MobileUi.ListRow
    private lateinit var dns: MobileUi.ListRow
    private lateinit var mcp: MobileUi.SwitchRow
    private lateinit var mcpWrite: MobileUi.SwitchRow
    private lateinit var mcpToken: MobileUi.ListRow
    private lateinit var lock: MobileUi.SwitchRow
    private lateinit var changePin: MobileUi.ListRow
    private var biometric: MobileUi.SwitchRow? = null
    private lateinit var lockAfter: MobileUi.ListRow
    private lateinit var background: MobileUi.ListRow
    private lateinit var backgroundPill: MobileUi.Pill
    private lateinit var root: MobileUi.SwitchRow
    private lateinit var rootManage: MobileUi.ListRow
    private lateinit var appSilent: MobileUi.SwitchRow
    private lateinit var appAuto: MobileUi.SwitchRow
    private lateinit var modulesAuto: MobileUi.SwitchRow
    private lateinit var modulesWindow: MobileUi.ListRow
    private lateinit var modulesDays: MobileUi.ListRow

    /** Seconds before the app lock asks for the PIN again, in the order the sheet shows them. */
    private val lockTimes = listOf(0, 60, 300, 900)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cfg = Config(this)
        val page = design.page(SettingsActivity::class.java, getString(R.string.nav_settings))

        // The dashboard follows the browser locale.
        val language = design.group(page, getString(R.string.settings_language))
        language.item(design.listRow(Icon.Globe, getString(R.string.settings_language),
            value = languageName(cfg.language)) {
            val values = LocaleCore.offered
            val follows = if (LocaleCore.pinned(cfg.language)) null else
                getString(R.string.settings_language_follows, languageName(LocaleCore.effective(cfg.language, Locale.getDefault())))
            val subtitle = listOfNotNull(follows, getString(R.string.settings_language_note)).joinToString("\n\n")
            design.choose(getString(R.string.settings_language), values.map { languageName(it) to null },
                values.indexOf(cfg.language), subtitle) { i ->
                cfg.language = values[i]
                ui.postDelayed({ recreate() }, 180)
            }
        }.view)

        // Display
        val look = design.group(page, getString(R.string.settings_display))
        look.item(design.column().apply {
            setPadding(design.dp(Space.MD), design.dp(Space.SM), design.dp(Space.MD), design.dp(Space.SM))
            val head = design.row()
            head.addView(design.iconBadge(Icon.Contrast, sizeDp = 32), design.lp(design.dp(32), design.dp(32), end = Space.MD))
            val words = design.column()
            words.addView(design.text(getString(R.string.settings_theme), TypeStyle.BodyLarge))
            words.addView(design.text(getString(R.string.settings_theme_body), TypeStyle.BodyMedium, p.onSurfaceVariant))
            head.addView(words, design.lp(0, -2, 1f))
            addView(head)
            val values = listOf("system", "light", "dark", "oled")
            addView(design.segmented(listOf(getString(R.string.settings_theme_auto), getString(R.string.settings_theme_light),
                getString(R.string.settings_theme_dark), getString(R.string.settings_theme_oled)), values.indexOf(cfg.appearance).coerceAtLeast(0)) { i ->
                cfg.appearance = values[i]; ui.postDelayed({ recreate() }, 180)
            }.view, design.lp(top = Space.SM))
        })
        if (Palette.dynamicAvailable()) look.item(design.switchRow(Icon.Swatch, getString(R.string.settings_wallpaper), getString(R.string.settings_wallpaper_body), cfg.dynamicColor) {
            cfg.dynamicColor = it; ui.postDelayed({ recreate() }, 250)
        }.view)
        keepOn = design.switchRow(Icon.Phone, getString(R.string.settings_keep_on), getString(R.string.settings_keep_on_body),
            cfg.keepScreenOn) { cfg.keepScreenOn = it }
        look.item(keepOn.view)
        burnIn = design.switchRow(Icon.Shield, getString(R.string.settings_burn_in), "", cfg.burnInProtection) { cfg.burnInProtection = it; bind() }
        look.item(burnIn.view)
        standbyAfter = design.listRow(Icon.Clock, getString(R.string.settings_standby), getString(R.string.settings_standby_body)) {
            design.choose(getString(R.string.settings_standby), BurnIn.MINUTES.map { getString(R.string.settings_minutes_short, it) to null },
                BurnIn.MINUTES.indexOf(cfg.standbyMinutes)) { i -> cfg.standbyMinutes = BurnIn.MINUTES[i]; bind() }
        }
        look.item(standbyAfter.view)
        page.addView(design.text(getString(R.string.settings_dock_note),
            TypeStyle.BodySmall, p.onSurfaceVariant), design.lp(top = Space.SM, start = Space.LG, end = Space.LG))

        // Server
        val server = design.group(page, getString(R.string.settings_server))
        autostart = design.switchRow(Icon.Power, getString(R.string.settings_start_on_boot), getString(R.string.settings_start_on_boot_body), cfg.autostart) { cfg.autostart = it }
        server.item(autostart.view)
        memoryLogs = design.switchRow(Icon.Logs, getString(R.string.settings_memory_logs), getString(R.string.settings_memory_logs_body), cfg.memoryOnlyLogs) {
            ServerService.applyLogStorage(this, it)
        }
        server.item(memoryLogs.view)
        schedule = design.listRow(Icon.Calendar, getString(R.string.settings_schedule), getString(R.string.settings_schedule_body)) {
            editSchedule()
        }
        server.item(schedule.view)

        // Services & connections
        val services = design.group(page, getString(R.string.settings_services), getString(R.string.settings_services_body))
        ssh = design.switchRow(Icon.Terminal, getString(R.string.service_ssh), "", cfg.sshEnabled) { cfg.sshEnabled = it; applyServices() }
        services.item(ssh.view)
        sshPort = design.listRow(Icon.Plug, getString(R.string.settings_ssh_port), getString(R.string.settings_ssh_port_body)) { editSshPort() }
        services.item(sshPort.view)
        web = design.switchRow(Icon.Globe, getString(R.string.service_web), getString(R.string.settings_web_body, cfg.webPort), cfg.webEnabled) { cfg.webEnabled = it; applyServices() }
        services.item(web.view)
        tailscale = design.switchRow(Icon.Nodes, getString(R.string.service_tailscale), getString(R.string.settings_tailscale_body), cfg.tailscaleEnabled) { cfg.tailscaleEnabled = it; applyServices() }
        services.item(tailscale.view)
        services.item(design.listRow(Icon.Key, getString(R.string.settings_tailscale_setup), getString(R.string.settings_tailscale_setup_body)) { editTailscale() }.view)
        repeater = design.switchRow(Icon.Wifi, getString(R.string.settings_repeater), "", cfg.repeaterEnabled) { setRepeater(it) }
        services.item(repeater.view)
        repeaterInfo = design.listRow(Icon.Key, getString(R.string.settings_repeater_network), getString(R.string.settings_repeater_network_body)) { repeaterSheet() }
        services.item(repeaterInfo.view)
        tunnel = design.listRow(Icon.Cloud, getString(R.string.service_cloudflare), getString(R.string.settings_tunnel_body)) { editTunnel() }
        services.item(tunnel.view)
        dns = design.listRow(Icon.Server, getString(R.string.settings_dns), getString(R.string.settings_dns_body)) { editDns() }
        services.item(dns.view)
        services.item(design.listRow(Icon.Tune, getString(R.string.settings_all_modules), getString(R.string.settings_all_modules_body), Trailing.External) {
            DashboardActivity.open(this, "modules")
        }.view)
        services.item(design.listRow(Icon.Download, getString(R.string.settings_backups), getString(R.string.settings_backups_body), Trailing.External) {
            DashboardActivity.open(this, "backups")
        }.view)
        services.item(design.listRow(Icon.Nodes, getString(R.string.settings_port_forwarding), getString(R.string.settings_port_forwarding_body), Trailing.External) {
            DashboardActivity.open(this, "port-forwarding")
        }.view)

        // MCP server
        val ai = design.group(page, getString(R.string.settings_mcp), getString(R.string.settings_mcp_body))
        mcp = design.switchRow(Icon.Sparkle, getString(R.string.settings_mcp), "", cfg.mcpEnabled) { on ->
            cfg.mcpEnabled = on; bind()
            if (on) design.snackbar(getString(R.string.settings_mcp_on_snackbar), getString(R.string.settings_token)) { tokenSheet() }
        }
        ai.item(mcp.view)
        mcpWrite = design.switchRow(Icon.Shield, getString(R.string.settings_mcp_write), "", cfg.mcpAllowWrite) { cfg.mcpAllowWrite = it; bind() }
        ai.item(mcpWrite.view)
        mcpToken = design.listRow(Icon.Key, getString(R.string.settings_mcp_token), getString(R.string.settings_mcp_token_body)) { tokenSheet() }
        ai.item(mcpToken.view)

        // App lock
        val security = design.group(page, getString(R.string.settings_app_lock), getString(R.string.settings_app_lock_body))
        lock = design.switchRow(Icon.Lock, getString(R.string.settings_pin_lock), getString(R.string.settings_pin_lock_body), AppLock.enabled(this)) { on -> if (on) setPin(change = false) else removePin() }
        security.item(lock.view)
        changePin = design.listRow(Icon.Key, getString(R.string.settings_change_pin), null) { setPin(change = true) }
        security.item(changePin.view)
        if (AppLock.biometricAvailable(this)) {
            biometric = design.switchRow(Icon.Fingerprint, getString(R.string.settings_biometric), getString(R.string.settings_biometric_body), AppLock.biometricEnabled(this)) {
                AppLock.setBiometricEnabled(this, it)
            }.also { security.item(it.view) }
        }
        lockAfter = design.listRow(Icon.Clock, getString(R.string.settings_lock_after), getString(R.string.settings_lock_after_body)) {
            val current = lockTimes.indexOf(AppLock.timeoutSeconds(this))
            design.choose(getString(R.string.settings_lock_after), lockTimes.map { lockLabel(it) to null }, current) { i ->
                AppLock.setTimeoutSeconds(this, lockTimes[i]); bind()
            }
        }
        security.item(lockAfter.view)

        // Access & security
        val access = design.group(page, getString(R.string.settings_access))
        access.item(design.listRow(Icon.Key, getString(R.string.settings_dashboard_password), getString(R.string.settings_dashboard_password_body)) { editPassword() }.view)
        access.item(design.listRow(Icon.Eye, getString(R.string.settings_viewer_password), getString(R.string.settings_viewer_password_body)) { editViewerPassword() }.view)
        access.item(design.listRow(Icon.Trash, getString(R.string.settings_viewer_password_remove), getString(R.string.settings_viewer_password_remove_body)) { removeViewerPassword() }.view)
        access.item(design.listRow(Icon.Shield, getString(R.string.settings_ssh_keys), getString(R.string.settings_ssh_keys_body)) { editKeys() }.view)
        access.item(design.listRow(Icon.Terminal, getString(R.string.settings_terminal), getString(R.string.settings_terminal_body), Trailing.External) {
            DashboardActivity.open(this, "ssh")
        }.view)

        // Phone & permissions
        val phone = design.group(page, getString(R.string.settings_phone))
        background = design.listRow(Icon.Bolt, getString(R.string.settings_background), "") {
            val pm = getSystemService(PowerManager::class.java)
            if (pm.isIgnoringBatteryOptimizations(packageName)) systemSettings(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            else design.disclose(DisclosureCore.Kind.BATTERY) {
                systemSettings(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            }
        }
        backgroundPill = design.pill()
        background.end.addView(backgroundPill.view, 0, design.lp(-2, -2, start = Space.SM))
        phone.item(background.view)
        phone.item(design.listRow(Icon.Bell, getString(R.string.settings_permissions), getString(R.string.settings_permissions_body), Trailing.External) {
            systemSettings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }.view)
        phone.item(design.listRow(Icon.Folder, getString(R.string.settings_storage), getString(R.string.settings_storage_body), Trailing.External) {
            if (Storage.hasAccess(this)) Storage.requestAccess(this) else design.disclose(DisclosureCore.Kind.STORAGE) { Storage.requestAccess(this) }
        }.view)
        if (Build.VERSION.SDK_INT >= 31) phone.item(design.listRow(Icon.Info, getString(R.string.settings_phantom), getString(R.string.settings_phantom_body)) {
            val s = design.sheet(getString(R.string.settings_phantom), getString(R.string.settings_phantom_sheet_body))
            s.body.addView(design.text(getString(R.string.phantom_tip), TypeStyle.BodyMedium, p.onSurfaceVariant).apply {
                setTextIsSelectable(true); background = design.shape(p.surfaceHighest, Shape.MD)
                setPadding(design.dp(Space.MD), design.dp(Space.MD), design.dp(Space.MD), design.dp(Space.MD))
            }, design.lp(top = Space.SM))
            s.done(); s.show()
        }.view)

        // Root (opt-in; su is never run until this is on)
        val rootGroup = design.group(page, getString(R.string.settings_root), getString(R.string.settings_root_body))
        root = design.switchRow(Icon.Shield, getString(R.string.settings_root_switch), "", cfg.rootEnabled) { setRoot(it) }
        rootGroup.item(root.view)
        rootManage = design.listRow(Icon.Tune, getString(R.string.settings_root_manage), getString(R.string.settings_root_manage_body), Trailing.External) {
            DashboardActivity.open(this, "root")
        }
        rootGroup.item(rootManage.view)

        // About
        val about = design.group(page, getString(R.string.settings_about))
        about.item(design.listRow(Icon.Download, getString(R.string.settings_updates), getString(R.string.settings_updates_body), Trailing.External) { DashboardActivity.open(this, "settings") }.view)
        // Automatic updates are opt-in and off by default; the app ones exist from Android 12.
        appSilent = design.switchRow(Icon.Download, getString(R.string.settings_app_silent), getString(R.string.settings_app_silent_body), cfg.appSilentInstall) {
            cfg.appSilentInstall = it
            if (!it) cfg.appAutoUpdate = false
            bind()
        }
        appAuto = design.switchRow(Icon.Refresh, getString(R.string.settings_app_auto), getString(R.string.settings_app_auto_body), cfg.appAutoUpdate) { cfg.appAutoUpdate = it }
        if (UpdaterCore.silentSupported(Build.VERSION.SDK_INT)) { about.item(appSilent.view); about.item(appAuto.view) }
        modulesAuto = design.switchRow(Icon.Refresh, getString(R.string.settings_modules_auto), getString(R.string.settings_modules_auto_body), cfg.modulesAutoUpdate.enabled) {
            cfg.modulesAutoUpdate = cfg.modulesAutoUpdate.let { s -> AutoUpdateCore.Schedule(it, s.startMinute, s.hours, s.days) }
            bind()
        }
        about.item(modulesAuto.view)
        modulesWindow = design.listRow(Icon.Clock, getString(R.string.settings_modules_window), null) { editUpdateWindow() }
        about.item(modulesWindow.view)
        modulesDays = design.listRow(Icon.Calendar, getString(R.string.settings_modules_days), null) { editUpdateDays() }
        about.item(modulesDays.view)
        val version = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
        page.addView(design.text(getString(R.string.settings_version, version), TypeStyle.BodySmall, p.onSurfaceVariant).apply {
            gravity = android.view.Gravity.CENTER
        }, design.lp(top = Space.MD))

        bind()
        if (savedInstanceState == null) design.enter(page)
    }

    override fun onResumeUnlocked() = bind()

    /** Shows the current values; settings can also change from the web dashboard. */
    private fun bind() {
        keepOn.set(cfg.keepScreenOn, animate = false)
        burnIn.set(cfg.burnInProtection, animate = false)
        burnIn.row.setSupporting(if (cfg.burnInProtection) getString(R.string.settings_burn_in_on_body)
            else getString(R.string.settings_burn_in_off_body))
        standbyAfter.setVisible(cfg.burnInProtection)
        standbyAfter.setValue(getString(R.string.settings_minutes_short, cfg.standbyMinutes))
        autostart.set(cfg.autostart, animate = false)
        memoryLogs.set(cfg.memoryOnlyLogs, animate = false)
        val sch = ServerSchedule.load(this)
        schedule.setValue(
            if (sch.enabled) getString(R.string.settings_schedule_value, ServerScheduleCore.formatTime(sch.stopTime), ServerScheduleCore.formatTime(sch.startTime))
            else getString(R.string.settings_schedule_off)
        )
        schedule.setSupporting(
            if (!sch.enabled) getString(R.string.settings_schedule_body)
            else {
                val dayText = daysLabel(sch.days.map { it.value }.toSet())
                val base = if (sch.mode == ServerScheduleCore.Mode.SERVER) {
                    getString(R.string.settings_schedule_server_summary, dayText)
                } else {
                    resources.getQuantityString(R.plurals.settings_schedule_modules_summary, sch.modules.size, sch.modules.size, dayText)
                }
                if (sch.isQuiet(Instant.now(), ZoneId.systemDefault())) getString(R.string.settings_schedule_quiet_now, base) else base
            }
        )
        appSilent.set(cfg.appSilentInstall, animate = false)
        appAuto.set(cfg.appAutoUpdate, animate = false)
        appAuto.setEnabled(cfg.appSilentInstall)
        val window = cfg.modulesAutoUpdate
        modulesAuto.set(window.enabled, animate = false)
        modulesWindow.setValue(getString(R.string.settings_modules_window_value, AutoUpdateCore.formatTime(window.startMinute), window.hours))
        modulesDays.setValue(daysLabel(window.days))
        modulesWindow.setVisible(window.enabled)
        modulesDays.setVisible(window.enabled)
        ssh.set(cfg.sshEnabled, animate = false)
        ssh.row.setSupporting(getString(R.string.settings_ssh_support, cfg.sshPort))
        sshPort.setValue(cfg.sshPort.toString())
        web.set(cfg.webEnabled, animate = false)
        tailscale.set(cfg.tailscaleEnabled, animate = false)
        val rep = WifiRepeater.get(this).json()
        repeater.set(cfg.repeaterEnabled, animate = false)
        repeater.row.setSupporting(repeaterStatus(rep))
        repeaterInfo.setVisible(cfg.repeaterEnabled)
        tunnel.setValue(if (cfg.tunnelToken.isNotEmpty()) getString(R.string.settings_tunnel_connected) else getString(R.string.settings_tunnel_off))
        dns.setValue(cfg.appsDns.ifEmpty { getString(R.string.settings_automatic) })

        mcp.set(cfg.mcpEnabled, animate = false)
        val ip = Device.localIps().firstOrNull()
        mcp.row.setSupporting(if (!cfg.mcpEnabled) getString(R.string.settings_mcp_off_body) else if (ip != null) getString(R.string.settings_mcp_on_body, ip, cfg.dashboardPort) else getString(R.string.settings_mcp_no_ip))
        mcpWrite.set(cfg.mcpAllowWrite, animate = false)
        mcpWrite.setEnabled(cfg.mcpEnabled)
        mcpWrite.row.setSupporting(if (cfg.mcpAllowWrite) getString(R.string.settings_mcp_write_body) else getString(R.string.settings_mcp_readonly_body))
        mcpToken.setEnabled(cfg.mcpEnabled)

        val locked = AppLock.enabled(this)
        lock.set(locked, animate = false)
        changePin.setVisible(locked)
        lockAfter.setVisible(locked)
        lockAfter.setValue(lockValue(AppLock.timeoutSeconds(this)))
        biometric?.let { it.row.setVisible(locked); it.set(AppLock.biometricEnabled(this), animate = false) }

        root.set(cfg.rootEnabled, animate = false)
        root.row.setSupporting(rootStatus(Root.get(this).state()))
        rootManage.setVisible(cfg.rootEnabled)

        val allowed = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        background.setSupporting(if (allowed) getString(R.string.settings_battery_ok) else getString(R.string.settings_battery_action))
        backgroundPill.set(if (allowed) getString(R.string.settings_allowed) else getString(R.string.settings_action_needed), if (allowed) Tone.Success else Tone.Warning)
    }

    private fun rootStatus(state: RootCore.State): String = getString(when (state) {
        RootCore.State.UNAVAILABLE -> R.string.settings_root_unavailable
        RootCore.State.OFF -> R.string.settings_root_off
        RootCore.State.PENDING -> R.string.settings_root_pending
        RootCore.State.GRANTED -> R.string.settings_root_granted
        RootCore.State.DENIED -> R.string.settings_root_denied
    })

    /** Turning root on asks the root manager in the background; off undoes every root feature, so it runs off the UI thread too. */
    private fun setRoot(on: Boolean) {
        Thread({
            Root.get(this).setEnabled(on)
            ui.post { if (!isDestroyed) bind() }
        }, "root-switch").apply { isDaemon = true }.start()
        root.row.setSupporting(getString(if (on) R.string.settings_root_pending else R.string.settings_root_off))
        // The grant arrives once the user answers the root manager.
        for (delay in listOf(3_000L, 8_000L, 20_000L, 35_000L)) ui.postDelayed({ if (!isDestroyed) bind() }, delay)
    }

    /** A language preference as the label shown in Settings. */
    private fun languageName(pref: String): String = when (LocaleCore.normalize(pref)) {
        LocaleCore.ENGLISH -> getString(R.string.settings_language_english)
        LocaleCore.GERMAN -> getString(R.string.settings_language_german)
        LocaleCore.PORTUGUESE_BRAZIL -> getString(R.string.settings_language_portuguese)
        LocaleCore.ARABIC -> getString(R.string.settings_language_arabic)
        LocaleCore.TRADITIONAL_CHINESE -> getString(R.string.settings_language_chinese)
        LocaleCore.SIMPLIFIED_CHINESE -> getString(R.string.settings_language_chinese_simplified)
        LocaleCore.SPANISH -> getString(R.string.settings_language_spanish)
        LocaleCore.RUSSIAN -> getString(R.string.settings_language_russian)
        LocaleCore.UKRAINIAN -> getString(R.string.settings_language_ukrainian)
        LocaleCore.KOREAN -> getString(R.string.settings_language_korean)
        else -> getString(R.string.settings_language_system)
    }

    /** "Immediately" or "After 5 minutes", for the lock-after sheet. */
    private fun lockLabel(seconds: Int): String {
        if (seconds == 0) return getString(R.string.settings_lock_immediately)
        val minutes = seconds / 60
        return resources.getQuantityString(R.plurals.settings_lock_after_minutes, minutes, minutes)
    }

    /** The compact value shown on the lock-after row. */
    private fun lockValue(seconds: Int): String = when {
        seconds == 0 -> getString(R.string.settings_lock_immediately)
        seconds % 60 == 0 -> getString(R.string.settings_lock_minutes_value, seconds / 60)
        else -> getString(R.string.settings_lock_seconds_value, seconds)
    }

    private fun systemSettings(intent: Intent) {
        try { startActivity(intent) } catch (_: android.content.ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
    }

    private var repeaterPending = false

    private fun setRepeater(on: Boolean) {
        val r = WifiRepeater.get(this)
        if (on && !r.hasPermission()) {
            design.disclose(DisclosureCore.Kind.NEARBY_WIFI) {
                repeaterPending = true
                requestPermissions(arrayOf(WifiRepeater.permission()), REQUEST_REPEATER)
            }
            return
        }
        applyRepeater(on)
    }

    private fun repeaterStatus(rep: JSONObject): String = when (rep.getString("state")) {
        "running" -> getString(R.string.settings_repeater_on, rep.getJSONObject("network").getString("name"), rep.getJSONObject("clients").getInt("count"))
        "off" -> getString(if (cfg.repeaterEnabled) R.string.settings_repeater_on_snackbar else R.string.settings_repeater_off_body)
        "waiting" -> getString(R.string.settings_repeater_on_snackbar)
        "unsupported" -> getString(R.string.settings_repeater_unsupported)
        "needs_permission" -> getString(R.string.settings_repeater_permission)
        "starting" -> getString(R.string.settings_repeater_creating)
        "error" -> getString(R.string.settings_repeater_error)
        else -> getString(R.string.settings_starting)
    }

    private fun applyRepeater(on: Boolean) {
        val repeater = WifiRepeater.get(this)
        val problem = repeater.setEnabled(on)
        if (problem != null) design.snackbar(repeaterStatus(repeater.json()))
        else if (on) design.snackbar(if (ServerService.active) getString(R.string.settings_repeater_creating) else getString(R.string.settings_repeater_on_snackbar))
        ui.postDelayed({ bind() }, 1500)
        bind()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_REPEATER || !repeaterPending) return
        repeaterPending = false
        if (grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) applyRepeater(true)
        else { repeater.set(false); design.snackbar(getString(R.string.settings_repeater_permission)) }
    }

    private fun repeaterSheet() {
        val j = WifiRepeater.get(this).json()
        val net = j.getJSONObject("network")
        val proxy = j.getJSONObject("proxy")
        val s = design.sheet(getString(R.string.settings_repeater_network), getString(R.string.settings_repeater_join))
        val text = getString(R.string.settings_repeater_details, net.getString("name"), net.getString("passphrase"),
            proxy.getString("http"), proxy.getString("socks"), proxy.getString("pac"))
        s.body.addView(design.text(text, TypeStyle.BodyMedium, p.onSurface).apply {
            setTextIsSelectable(true); background = design.shape(p.surfaceHighest, Shape.MD)
            setPadding(design.dp(Space.MD), design.dp(Space.MD), design.dp(Space.MD), design.dp(Space.MD))
        }, design.lp(top = Space.SM))
        s.done(); s.show()
    }

    private fun applyServices() { if (ServerService.active) ServerService.reconcile(this) }

    private fun saved(message: String = getString(R.string.common_saved)) = design.snackbar(if (ServerService.active) getString(R.string.common_saved_restarting, message) else message)

    /** A bottom sheet with fields; [save] returns true when the input was valid and applied. */
    private fun editor(title: String, subtitle: String?, action: String = getString(R.string.common_save), build: (MobileUi.Sheet) -> (() -> Boolean)) {
        val s = design.sheet(title, subtitle)
        val save = build(s)
        s.actions(action) { save() }
        s.show()
    }

    // --- services ---------------------------------------------------------------------------

    private fun editSshPort() = editor(getString(R.string.settings_ssh_port), getString(R.string.settings_ssh_port_sheet_body, DEFAULT_SSH)) { s ->
        val port = design.field(s.body, getString(R.string.settings_port), cfg.sshPort.toString(), numeric = true, supporting = getString(R.string.settings_port_support))
        val save: () -> Boolean = save@{
            port.error(null)
            val value = port.value.trim().toIntOrNull()
            if (value == null || !Config.validPort(value)) { port.error(getString(R.string.settings_port_error)); return@save false }
            if (value != cfg.sshPort) {
                if (!portFree(value) || Deploys(this, Paths(this)).usesPort(value)) { port.error(getString(R.string.settings_port_taken, value)); return@save false }
                cfg.sshPort = value
                if (cfg.sshEnabled && ServerService.active) ServerService.reconcile(this)
                design.snackbar(getString(R.string.settings_ssh_port_changed, value) + if (cfg.sshEnabled && ServerService.active) getString(R.string.settings_restarting_suffix) else ".")
            }
            bind(); true
        }
        save
    }

    private val dayPresets get() = listOf(
        AutoUpdateCore.ALL_DAYS to getString(R.string.settings_days_every),
        setOf(1, 2, 3, 4, 5) to getString(R.string.settings_days_weekdays),
        setOf(6, 7) to getString(R.string.settings_days_weekends),
    )

    /** "Every day", "Weekdays", "Weekends", or the short day names the user picked in the dashboard. */
    private fun daysLabel(days: Set<Int>): String = dayPresets.firstOrNull { it.first == days }?.second
        ?: days.sorted().joinToString(", ") { java.time.DayOfWeek.of(it).getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.getDefault()) }

    private fun editUpdateWindow() = editor(getString(R.string.settings_modules_window), getString(R.string.settings_modules_window_sheet_body)) { s ->
        val now = cfg.modulesAutoUpdate
        val start = design.field(s.body, getString(R.string.settings_modules_start), AutoUpdateCore.formatTime(now.startMinute))
        val hours = design.field(s.body, getString(R.string.settings_modules_hours), now.hours.toString(), numeric = true)
        val save: () -> Boolean = save@{
            start.error(null); hours.error(null)
            val minute = AutoUpdateCore.parseTime(start.value)
            val length = hours.value.trim().toIntOrNull()
            if (minute == null) { start.error(getString(R.string.settings_modules_start_error)); return@save false }
            if (length == null || !AutoUpdateCore.validHours(length)) { hours.error(getString(R.string.settings_modules_hours_error)); return@save false }
            cfg.modulesAutoUpdate = AutoUpdateCore.Schedule(now.enabled, minute, length, now.days)
            design.snackbar(getString(R.string.settings_modules_window_saved))
            bind(); true
        }
        save
    }

    private fun editUpdateDays() {
        val presets = dayPresets
        val days = cfg.modulesAutoUpdate.days
        design.choose(getString(R.string.settings_modules_days), presets.map { it.second to null }, presets.indexOfFirst { it.first == days }) { i ->
            cfg.modulesAutoUpdate = cfg.modulesAutoUpdate.let { s -> AutoUpdateCore.Schedule(s.enabled, s.startMinute, s.hours, presets[i].first) }
            bind()
        }
    }

    private fun editSchedule() = editor(getString(R.string.settings_schedule), getString(R.string.settings_schedule_sheet_body)) { s ->
        val cur = ServerSchedule.load(this)
        var enabled = cur.enabled
        var mode = cur.mode
        val locale = resources.configuration.locales[0]

        val enabledRow = design.switchRow(Icon.Power, getString(R.string.settings_schedule_enabled), null, enabled) { enabled = it }
        s.body.addView(enabledRow.view)

        s.body.addView(design.text(getString(R.string.settings_schedule_mode), TypeStyle.LabelLarge, p.onSurfaceVariant), design.lp(top = Space.MD))
        val modulesBox = design.column()
        val modeSeg = design.segmented(
            listOf(getString(R.string.settings_schedule_mode_server), getString(R.string.settings_schedule_mode_modules)),
            if (mode == ServerScheduleCore.Mode.MODULES) 1 else 0,
        ) { idx ->
            mode = if (idx == 1) ServerScheduleCore.Mode.MODULES else ServerScheduleCore.Mode.SERVER
            modulesBox.visibility = if (mode == ServerScheduleCore.Mode.MODULES) View.VISIBLE else View.GONE
        }
        s.body.addView(modeSeg.view, design.lp(top = Space.XS))

        val stopField = design.field(s.body, getString(R.string.settings_schedule_stop), ServerScheduleCore.formatTime(cur.stopTime), hint = "23:00")
        val startField = design.field(s.body, getString(R.string.settings_schedule_start), ServerScheduleCore.formatTime(cur.startTime), hint = "07:00")

        s.body.addView(design.text(getString(R.string.settings_schedule_days), TypeStyle.LabelLarge, p.onSurfaceVariant), design.lp(top = Space.MD))
        val dayChecks = LinkedHashMap<DayOfWeek, CheckBox>()
        val presetRow = FlowLayout(this, design.dp(Space.SM), design.dp(Space.XS))
        dayPresets.forEach { (presetDays, label) ->
            presetRow.addView(design.chip(label) {
                dayChecks.forEach { (d, box) -> box.isChecked = d.value in presetDays }
            })
        }
        s.body.addView(presetRow, design.lp(top = Space.XS))
        val daysList = design.column()
        DayOfWeek.entries.forEach { d ->
            val box = CheckBox(this).apply {
                text = d.getDisplayName(TextStyle.FULL, locale)
                setTextColor(p.onSurface)
                isChecked = d in cur.days
            }
            dayChecks[d] = box
            daysList.addView(box)
        }
        s.body.addView(daysList, design.lp(top = Space.XS))

        val apps = Apps(this, Paths(this))
        val byId = apps.catalog.associateBy { it.id }
        val installed = apps.installed().sortedBy { it.name.lowercase() }
        val moduleChecks = LinkedHashMap<String, CheckBox>()
        modulesBox.addView(design.text(getString(R.string.settings_schedule_modules), TypeStyle.LabelLarge, p.onSurfaceVariant), design.lp(top = Space.MD))
        val moduleEntries = LinkedHashMap<String, String>()
        installed.forEach { moduleEntries[it.id] = it.name }
        cur.modules.forEach { id -> if (id !in moduleEntries) moduleEntries[id] = byId[id]?.name ?: id }
        if (moduleEntries.isEmpty()) {
            modulesBox.addView(design.text(getString(R.string.settings_schedule_no_modules), TypeStyle.BodyMedium, p.onSurfaceVariant), design.lp(top = Space.XS))
        } else {
            moduleEntries.forEach { (id, name) ->
                val box = CheckBox(this).apply {
                    text = name
                    setTextColor(p.onSurface)
                    isChecked = id in cur.modules
                }
                moduleChecks[id] = box
                modulesBox.addView(box)
            }
        }
        modulesBox.visibility = if (mode == ServerScheduleCore.Mode.MODULES) View.VISIBLE else View.GONE
        s.body.addView(modulesBox)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !ServerSchedule.exactAlarmAllowed(this)) {
            s.body.addView(design.text(getString(R.string.settings_schedule_exact_alarm_note), TypeStyle.BodySmall, p.warning), design.lp(top = Space.MD))
            s.body.addView(design.button(getString(R.string.settings_schedule_exact_alarm_btn), ButtonKind.Tonal, Icon.Clock) {
                systemSettings(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
            }, design.lp(top = Space.XS))
        }

        val save: () -> Boolean = save@{
            stopField.error(null); startField.error(null)
            val stop = ServerScheduleCore.parseTime(stopField.value)
            val start = ServerScheduleCore.parseTime(startField.value)
            if (stop == null) { stopField.error(getString(R.string.settings_schedule_time_error)); return@save false }
            if (start == null) { startField.error(getString(R.string.settings_schedule_time_error)); return@save false }
            if (stop == start) { startField.error(getString(R.string.settings_schedule_same_time_error)); return@save false }
            val chosenDays = dayChecks.filterValues { it.isChecked }.keys
            if (enabled && chosenDays.isEmpty()) {
                s.snackbar(getString(R.string.settings_schedule_days_error))
                return@save false
            }
            val chosenModules = moduleChecks.filterValues { it.isChecked }.keys.toList()
            if (mode == ServerScheduleCore.Mode.MODULES && chosenModules.isEmpty()) {
                s.snackbar(getString(R.string.settings_schedule_modules_error))
                return@save false
            }
            val next = ServerScheduleCore.Config(
                enabled = enabled,
                mode = mode,
                modules = chosenModules,
                stopTime = stop,
                startTime = start,
                days = chosenDays.ifEmpty { cur.days },
            )
            ServerSchedule.saveConfig(this, next)
            design.snackbar(getString(R.string.settings_schedule_saved))
            bind(); true
        }
        save
    }

    private fun portFree(port: Int) = try { java.net.ServerSocket(port).close(); true } catch (_: java.io.IOException) { false }

    private fun editDns() = editor(getString(R.string.settings_dns),
        getString(R.string.settings_dns_sheet_body)) { s ->
        val field = design.field(s.body, getString(R.string.settings_dns_servers), cfg.appsDns, hint = getString(R.string.settings_automatic),
            supporting = getString(R.string.settings_dns_support))
        val presets = FlowLayout(this, design.dp(Space.SM), 0)
        listOf("Cloudflare" to "1.1.1.1, 1.0.0.1", "Google" to "8.8.8.8, 8.8.4.4", "Quad9" to "9.9.9.9, 149.112.112.112", getString(R.string.settings_automatic) to "").forEach { (name, value) ->
            presets.addView(design.chip(name, if (value.isEmpty()) Icon.Refresh else Icon.Server) { field.edit.setText(value); field.error(null) })
        }
        s.body.addView(presets, design.lp(top = Space.SM))
        val save: () -> Boolean = save@{
            field.error(null)
            val list = DnsConfig.parseCustom(field.value) ?: run { field.error(getString(R.string.settings_dns_error)); return@save false }
            cfg.appsDns = list.joinToString(", ")
            val ctx = applicationContext
            Thread({ runCatching { Alpine(ctx, Paths(ctx)).refresh() } }, "dns").start()
            design.snackbar(if (list.isEmpty()) getString(R.string.settings_dns_auto_saved) else getString(R.string.settings_dns_saved, cfg.appsDns))
            bind(); true
        }
        save
    }

    private fun editTunnel() = editor(getString(R.string.service_cloudflare), getString(R.string.settings_tunnel_sheet_body)) { s ->
        val token = design.field(s.body, getString(R.string.settings_tunnel_token), cfg.tunnelToken, secret = true, supporting = getString(R.string.settings_tunnel_support))
        val save: () -> Boolean = { cfg.tunnelToken = token.value.trim(); applyServices(); saved(if (cfg.tunnelToken.isEmpty()) getString(R.string.settings_tunnel_disconnected) else getString(R.string.settings_tunnel_saved)); bind(); true }
        save
    }

    private fun editTailscale() = editor(getString(R.string.settings_tailscale_setup), getString(R.string.settings_tailscale_sheet_body)) { s ->
        val host = design.field(s.body, getString(R.string.settings_device_name), cfg.tailscaleHostname)
        val key = design.field(s.body, getString(R.string.settings_auth_key), cfg.tailscaleAuthKey, secret = true)
        val server = design.field(s.body, getString(R.string.settings_login_server), cfg.tailscaleLoginServer, supporting = getString(R.string.settings_login_server_support))
        val save: () -> Boolean = {
            host.error(null); server.error(null)
            val value = host.value.trim().lowercase()
            val loginServer = TailscaleLoginCore.normalize(server.value)
            if (!PhoneSettings.validHostname(value)) { host.error(getString(R.string.settings_hostname_error)); false }
            else if (loginServer == null) { server.error(getString(R.string.settings_login_server_error)); false }
            else {
                cfg.tailscaleHostname = value; cfg.tailscaleLoginServer = loginServer; cfg.tailscaleAuthKey = key.value.trim()
                if (ServerService.active && cfg.tailscaleEnabled) {
                    val appCtx = applicationContext
                    Thread({ runCatching { Tailscale(Paths(appCtx), Config(appCtx)).apply() } }, "tailscale-up")
                        .apply { isDaemon = true; start() }
                }
                design.snackbar(getString(R.string.common_saved)); bind(); true
            }
        }
        save
    }

    // --- MCP --------------------------------------------------------------------------------

    private fun tokenSheet() {
        val s = design.sheet(getString(R.string.settings_mcp_token), getString(R.string.settings_mcp_token_sheet_body))
        val token = design.field(s.body, getString(R.string.settings_token), cfg.mcpToken, secret = true, mono = true)
        token.edit.isFocusable = false; token.edit.isLongClickable = false
        val ip = Device.localIps().firstOrNull()
        val endpoint = ip?.let { "http://$it:${cfg.dashboardPort}/mcp" }
        if (endpoint != null) {
            s.body.addView(design.text(getString(R.string.settings_endpoint), TypeStyle.LabelLarge, p.onSurfaceVariant), design.lp(top = Space.LG, start = 4))
            s.body.addView(design.text(endpoint, TypeStyle.BodyLarge).apply { setTextIsSelectable(true) }, design.lp(top = Space.XS, start = 4))
        }
        val actions = FlowLayout(this, design.dp(Space.SM), 0)
        actions.addView(design.button(getString(R.string.settings_copy_token), ButtonKind.Tonal, Icon.Copy) { design.copy(getString(R.string.settings_mcp_token), cfg.mcpToken, sensitive = true, host = s.frame) })
        if (endpoint != null) actions.addView(design.button(getString(R.string.settings_copy_endpoint), ButtonKind.Outlined, Icon.Copy) { design.copy(getString(R.string.settings_endpoint), endpoint, host = s.frame) })
        actions.addView(design.button(getString(R.string.settings_new_token), ButtonKind.DangerText, Icon.Refresh) {
            design.confirm(getString(R.string.settings_new_token_title), getString(R.string.settings_new_token_body), getString(R.string.settings_new_token), destructive = true) {
                cfg.mcpToken = McpCore.newToken()
                token.edit.setText(cfg.mcpToken)
                s.snackbar(getString(R.string.settings_new_token_made))
            }
        })
        s.body.addView(actions, design.lp(top = Space.LG))
        s.done()
        s.show()
    }

    // --- app lock ---------------------------------------------------------------------------

    private fun setPin(change: Boolean) {
        val s = design.sheet(if (change) getString(R.string.settings_change_pin) else getString(R.string.settings_set_pin), getString(R.string.settings_pin_sheet_body))
        val current = if (change) design.field(s.body, getString(R.string.settings_current_pin), "", secret = true, numeric = true) else null
        val pin = design.field(s.body, getString(R.string.settings_new_pin), "", secret = true, numeric = true)
        val again = design.field(s.body, getString(R.string.settings_confirm_pin), "", secret = true, numeric = true)
        var done = false
        s.actions(if (change) getString(R.string.settings_change_pin) else getString(R.string.settings_turn_on)) {
            listOfNotNull(current, pin, again).forEach { it.error(null) }
            val wait = AppLock.waitMs(this)
            when {
                current != null && wait > 0 -> { current.error(getString(R.string.settings_pin_wait, (wait + 999) / 1000)); false }
                current != null && !AppLock.tryPin(this, current.value) -> { current.error(getString(R.string.settings_wrong_pin)); current.edit.setText(""); false }
                !AppLockCore.validPin(pin.value) -> { pin.error(getString(R.string.settings_pin_format)); false }
                pin.value != again.value -> { again.error(getString(R.string.settings_pin_mismatch)); again.edit.setText(""); false }
                else -> {
                    AppLock.setPin(this, pin.value)
                    done = true
                    design.snackbar(if (change) getString(R.string.settings_pin_changed) else getString(R.string.settings_app_lock_on))
                    true
                }
            }
        }
        s.onClosed = { bind(); if (!done && !change) lock.set(false) }
        s.show()
    }

    private fun removePin() {
        val s = design.sheet(getString(R.string.settings_lock_off_title), getString(R.string.settings_lock_off_body))
        val pin = design.field(s.body, getString(R.string.settings_pin), "", secret = true, numeric = true)
        s.actions(getString(R.string.settings_turn_off), ButtonKind.Danger) {
            pin.error(null)
            val wait = AppLock.waitMs(this)
            when {
                wait > 0 -> { pin.error(getString(R.string.settings_pin_wait, (wait + 999) / 1000)); false }
                !AppLock.tryPin(this, pin.value) -> { pin.error(getString(R.string.settings_wrong_pin)); pin.edit.setText(""); false }
                else -> { AppLock.clearPin(this); design.snackbar(getString(R.string.settings_app_lock_off)); true }
            }
        }
        s.onClosed = { bind() }
        s.show()
    }

    // --- access -----------------------------------------------------------------------------

    private fun editPassword() = editor(getString(R.string.settings_dashboard_password), getString(R.string.settings_password_sheet_body)) { s ->
        val password = design.field(s.body, getString(R.string.settings_new_password), "", secret = true, supporting = getString(R.string.settings_password_support))
        val confirm = design.field(s.body, getString(R.string.settings_confirm_password), "", secret = true)
        val save: () -> Boolean = {
            listOf(password, confirm).forEach { it.error(null) }
            val value = password.value
            when {
                !PhoneSettings.validPassword(value) -> { password.error(getString(R.string.settings_password_error)); false }
                value != confirm.value -> { confirm.error(getString(R.string.settings_password_mismatch)); false }
                Dashboard.clashesWithViewerPassword(this, value) -> { password.error(getString(R.string.settings_password_viewer_clash)); false }
                else -> { Dashboard.changePasswordFromPhone(this, value); design.snackbar(getString(R.string.settings_password_changed)); true }
            }
        }
        save
    }

    /** The optional read-only password for the web dashboard; only a hash is kept. */
    private fun editViewerPassword() = editor(getString(R.string.settings_viewer_password), getString(R.string.settings_viewer_password_sheet_body)) { s ->
        val password = design.field(s.body, getString(R.string.settings_new_password), "", secret = true, supporting = getString(R.string.settings_password_support))
        val confirm = design.field(s.body, getString(R.string.settings_confirm_password), "", secret = true)
        val save: () -> Boolean = {
            listOf(password, confirm).forEach { it.error(null) }
            val value = password.value
            when {
                !PhoneSettings.validPassword(value) -> { password.error(getString(R.string.settings_password_error)); false }
                value != confirm.value -> { confirm.error(getString(R.string.settings_password_mismatch)); false }
                value == cfg.dashboardPassword -> { password.error(getString(R.string.settings_viewer_password_same)); false }
                else -> { Dashboard.changeViewerPasswordFromPhone(this, value); design.snackbar(getString(R.string.settings_viewer_password_changed)); true }
            }
        }
        save
    }

    private fun removeViewerPassword() {
        val s = design.sheet(getString(R.string.settings_viewer_password_remove), getString(R.string.settings_viewer_password_remove_sheet_body))
        s.actions(getString(R.string.settings_viewer_password_remove), ButtonKind.Danger) {
            Dashboard.changeViewerPasswordFromPhone(this, null)
            design.snackbar(getString(R.string.settings_viewer_password_removed))
            true
        }
        s.show()
    }

    private fun editKeys() = editor(getString(R.string.settings_ssh_keys), getString(R.string.settings_ssh_keys_sheet_body)) { s ->
        val paths = Paths(this)
        val keys = design.field(s.body, getString(R.string.settings_authorized_keys), paths.authorizedKeys.takeIf { it.exists() }?.readText().orEmpty(),
            multiline = true, mono = true, hint = "ssh-ed25519 AAAA… you@laptop", supporting = getString(R.string.settings_keys_support))
        val save: () -> Boolean = save@{
            keys.error(null)
            val value = keys.value.trim()
            if (value.contains("PRIVATE KEY")) { keys.error(getString(R.string.settings_keys_private)); return@save false }
            paths.authorizedKeys.parentFile!!.mkdirs()
            val tmp = File(paths.authorizedKeys.path + ".phone.tmp")
            tmp.writeText(if (value.isEmpty()) "" else "$value\n")
            check(tmp.renameTo(paths.authorizedKeys)) { getString(R.string.settings_keys_error) }
            design.snackbar(getString(R.string.settings_keys_saved))
            true
        }
        save
    }

    private companion object {
        const val DEFAULT_SSH = Config.DEFAULT_SSH_PORT
        const val REQUEST_REPEATER = 77
    }

    override fun onDestroy() { ui.removeCallbacksAndMessages(null); super.onDestroy() }

}
