package dev.homedroid

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.graphics.Color
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.Executors

/** The phone's landing screen: server state, how to connect, vitals and services. */
class MainActivity : MobileActivity() {
    private lateinit var cfg: Config
    private val p get() = design.p

    // Hero
    private lateinit var hero: LinearLayout
    private lateinit var heroBg: GradientDrawable
    private lateinit var status: MobileUi.Pill
    private lateinit var phone: TextView
    private lateinit var summary: TextView
    private lateinit var toggle: UiButton
    private lateinit var connect: LinearLayout
    private lateinit var connectBg: GradientDrawable
    private lateinit var connectLabel: TextView
    private lateinit var url: TextView
    private lateinit var noAddress: TextView
    private val heroTexts = mutableListOf<TextView>()
    private val heroIcons = mutableListOf<IconView>()
    private var heroOnline: Boolean? = null

    // Vitals
    private lateinit var heat: MobileUi.Banner
    private lateinit var doze: MobileUi.Banner
    private lateinit var battery: MobileUi.GaugeTile
    private lateinit var temperature: MobileUi.GaugeTile
    private lateinit var cpu: MobileUi.GaugeTile
    private lateinit var memory: MobileUi.GaugeTile
    private lateinit var storage: MobileUi.GaugeTile
    private lateinit var network: MobileUi.GaugeTile

    // Services
    private lateinit var services: MobileUi.GroupLayout
    private lateinit var servicesEmpty: View
    private val serviceRows = linkedMapOf<String, Pair<MobileUi.ListRow, MobileUi.Pill>>()
    private lateinit var camera: MobileUi.SwitchRow

    // Burn-in protection: a dim, drifting standby view after a while without a touch.
    private var lastTouch = SystemClock.elapsedRealtime()
    private var standby: FrameLayout? = null
    private var standbySince = 0L
    private var standbyStep = -1L
    private var lastBattery = ""
    private var swallowGesture = false

    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var sampling = false
    private val ui = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            checkStandby()
            if (standby == null) refresh()
            sampleVitals() // standby shows the battery too
            ui.postDelayed(this, 2000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cfg = Config(this)
        Paths(this).ensure()
        val page = design.page(MainActivity::class.java, getString(R.string.nav_overview), maxWidth = 1040)
        page.addView(buildHero())

        heat = design.banner(Tone.Warning, Icon.Thermometer, getString(R.string.home_warm_title),
            getString(R.string.home_warm_body))
        heat.view.visibility = View.GONE
        page.addView(heat.view)

        doze = design.banner(Tone.Warning, Icon.Bolt, getString(R.string.home_doze_title),
            getString(R.string.home_doze_body), getString(R.string.home_doze_action)) {
            design.disclose(DisclosureCore.Kind.BATTERY) {
                startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    android.net.Uri.parse("package:$packageName")))
            }
        }
        doze.view.visibility = View.GONE
        page.addView(doze.view)

        page.addView(design.header(getString(R.string.home_vitals)))
        battery = design.gaugeTile(Icon.Battery, getString(R.string.home_battery))
        temperature = design.gaugeTile(Icon.Thermometer, getString(R.string.home_temperature))
        cpu = design.gaugeTile(Icon.Cpu, getString(R.string.home_cpu))
        memory = design.gaugeTile(Icon.Memory, getString(R.string.home_memory))
        storage = design.gaugeTile(Icon.Storage, getString(R.string.home_storage))
        network = design.gaugeTile(Icon.Network, getString(R.string.home_network), ring = false)
        design.grid(page, listOf(battery, temperature, cpu, memory, storage, network).map { it.view })

        services = design.group(page, getString(R.string.home_services))
        servicesEmpty = design.state(Icon.Server, getString(R.string.home_no_services),
            getString(R.string.home_no_services_body))
        servicesEmpty.layoutParams = design.lp()
        page.addView(servicesEmpty)
        val logs = design.group(page)
        logs.item(design.listRow(Icon.Logs, getString(R.string.home_service_logs), getString(R.string.home_service_logs_body)) { showLogs() }.view)
        (logs.layoutParams as LinearLayout.LayoutParams).topMargin = design.dp(Space.SM)

        page.addView(design.header(getString(R.string.home_quick_actions)))
        design.grid(page, listOf(
            design.actionTile(Icon.Tune, getString(R.string.home_control_panel), getString(R.string.home_control_panel_body)) { DashboardActivity.open(this, "overview") },
            design.actionTile(Icon.Folder, getString(R.string.home_files), getString(R.string.home_files_body), tone = Tone.Primary) { DashboardActivity.open(this, "files") },
            design.actionTile(Icon.Sparkle, getString(R.string.home_ai), getString(R.string.home_ai_body)) { DashboardActivity.open(this, "ai") },
            design.actionTile(Icon.Layers, getString(R.string.home_deploys), getString(R.string.home_deploys_body)) { DashboardActivity.open(this, "deploys") },
            design.actionTile(Icon.Nodes, getString(R.string.home_phones), getString(R.string.home_phones_body)) { DashboardActivity.open(this, "cluster") },
            design.actionTile(Icon.Camera, getString(R.string.home_camera), getString(R.string.home_camera_body)) { DashboardActivity.open(this, "camera") },
        ))
        val cameraGroup = design.group(page)
        camera = design.switchRow(Icon.Camera, getString(R.string.home_camera_toggle), getString(R.string.home_camera_toggle_body),
            CameraService.instance != null) { toggleCamera() }
        cameraGroup.item(camera.view)
        page.addView(design.button(getString(R.string.smb_title), ButtonKind.Tonal, Icon.Folder) {
            showNetworkCopy()
        }, design.lp(top = Space.SM))

        page.addView(design.header(getString(R.string.home_tools), getString(R.string.home_tools_body)))
        design.grid(page, listOf(
            design.actionTile(Icon.Dock, getString(R.string.home_dock), getString(R.string.home_dock_body), tone = Tone.Primary, action = { DockActivity.open(this) }),
            design.actionTile(Icon.Keypad, getString(R.string.home_macropads), getString(R.string.home_macropads_body), tone = Tone.Primary, action = { MacroPadActivity.open(this) }),
        ))

        if (savedInstanceState == null) design.enter(page)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        refresh()
    }

    private fun buildHero(): LinearLayout {
        heroBg = design.shape(p.surfaceHigh, Shape.LG)
        hero = design.column().apply {
            background = heroBg
            setPadding(design.dp(Space.MD), design.dp(Space.MD), design.dp(Space.MD), design.dp(Space.MD))
            layoutParams = design.lp()
        }
        val state = design.column()
        val top = design.row()
        status = design.pill(getString(R.string.home_offline), Tone.Neutral)
        top.addView(status.view, design.lp(-2, -2))
        val name = runCatching { android.provider.Settings.Global.getString(contentResolver, android.provider.Settings.Global.DEVICE_NAME) }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"
        phone = design.text(name, TypeStyle.BodySmall, p.onSurfaceVariant).apply {
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; tooltipText = name
            gravity = android.view.Gravity.END
        }
        top.addView(phone, design.lp(0, -2, 1f, start = Space.SM))
        state.addView(top)

        val control = design.row()
        summary = design.text("", TypeStyle.BodyMedium, p.onSurfaceVariant).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        control.addView(summary, design.lp(0, -2, 1f, end = Space.SM))
        toggle = design.button(getString(R.string.home_start_server), ButtonKind.Filled, Icon.Power, compact = true) { onToggle() }
        control.addView(toggle, design.lp(-2, -2))
        state.addView(control, design.lp(top = Space.XS))

        // The address opens the dashboard; the related actions stay together below it.
        connectBg = design.shape(p.alpha(p.onSurface, 0.05f), Shape.MD)
        connect = design.column().apply { background = connectBg }
        val line = design.row().apply {
            minimumHeight = design.dp(48)
            setPadding(design.dp(Space.SM), design.dp(Space.XS), design.dp(Space.SM), design.dp(Space.XS))
            background = design.ripple(null, design.shape(Color.WHITE, Shape.MD))
            isClickable = true; isFocusable = true
            design.role(this, "android.widget.Button")
            setOnClickListener { DashboardActivity.open(this@MainActivity, "overview") }
        }
        val words = design.column()
        connectLabel = design.text(getString(R.string.home_open_dashboard), TypeStyle.BodySmall, p.onSurfaceVariant)
        url = design.text("", TypeStyle.TitleSmall)
        words.addView(connectLabel); words.addView(url)
        line.addView(words, design.lp(0, -2, 1f))
        val openIcon = design.icon(Icon.OpenExternal, p.onSurfaceVariant, 18)
        heroIcons += openIcon
        line.addView(openIcon, design.lp(design.dp(18), design.dp(18), start = Space.SM))
        connect.addView(line)
        val actions = design.row()
        actions.addView(design.button(getString(R.string.common_copy), ButtonKind.Text, compact = true) {
            dashboardUrl()?.let { design.copy(getString(R.string.home_dashboard_address), it) }
        }, design.lp(0, -2, 1f))
        actions.addView(design.button(getString(R.string.home_share), ButtonKind.Text, compact = true) { share() }, design.lp(0, -2, 1f))
        actions.addView(design.button(getString(R.string.common_password), ButtonKind.Text, compact = true) { showCredentials() }, design.lp(0, -2, 1f))
        connect.addView(actions)
        noAddress = design.text(getString(R.string.home_connect_wifi), TypeStyle.BodyMedium, p.onSurfaceVariant)
        heroTexts += url
        val connection = design.column().apply { addView(connect); addView(noAddress) }
        if (resources.configuration.screenWidthDp >= (if (design.largeFont) 720 else 600)) {
            val panes = design.row().apply { gravity = android.view.Gravity.TOP }
            panes.addView(state, design.lp(0, -2, 1f, end = Space.MD))
            panes.addView(connection, design.lp(0, -2, 1f))
            hero.addView(panes)
        } else {
            hero.addView(state)
            hero.addView(connection, design.lp(top = Space.SM))
        }
        return hero
    }

    private fun dashboardUrl(): String? = Device.dashboardIpv4(this)?.let { "http://$it:${cfg.dashboardPort}" }

    private fun share() {
        val address = dashboardUrl() ?: return design.snackbar(getString(R.string.home_connect_wifi_share))
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"; putExtra(Intent.EXTRA_TEXT, getString(R.string.home_share_text, address))
        }, getString(R.string.home_share_title)))
    }

    private fun onToggle() {
        if (ServerService.active) {
            design.confirm(getString(R.string.home_stop_title), getString(R.string.home_stop_body),
                getString(R.string.home_stop_server), destructive = true) {
                ServerService.stop(this); design.haptic(toggle, Haptic.Confirm)
                ui.postDelayed(::refresh, 300)
            }
        } else {
            design.haptic(toggle, Haptic.Confirm)
            ServerService.start(this); ui.postDelayed(::refresh, 300)
        }
    }

    private fun showCredentials() {
        val s = design.sheet(getString(R.string.home_dashboard_login), getString(R.string.home_dashboard_login_body))
        val field = design.field(s.body, getString(R.string.common_password), cfg.dashboardPassword, secret = true)
        field.edit.isFocusable = false; field.edit.isLongClickable = false
        val row = FlowLayout(this, design.dp(Space.SM), 0)
        row.addView(design.button(getString(R.string.home_copy_password), ButtonKind.Tonal, Icon.Copy) { design.copy(getString(R.string.common_password), cfg.dashboardPassword, sensitive = true, host = s.frame) })
        row.addView(design.button(getString(R.string.common_change), ButtonKind.Text) { s.close(); startActivity(Intent(this, SettingsActivity::class.java)) }, design.lp(-2, -2))
        s.body.addView(row, design.lp(top = Space.LG))
        s.done()
        s.show()
    }

    private fun showNetworkCopy() {
        val prefs = getSharedPreferences("network-copy", MODE_PRIVATE)
        val marker = prefs.getString("marker", null) ?: run {
            val name = "homedroid-" + java.util.UUID.randomUUID().toString().take(12) + ".txt"
            prefs.edit().putString("marker", name).apply()
            name
        }
        val s = design.sheet(getString(R.string.smb_title), getString(R.string.smb_body, marker))
        val field = design.field(s.body, getString(R.string.smb_path), prefs.getString("target", "").orEmpty())
        val username = design.field(s.body, getString(R.string.smb_username), prefs.getString("username", "").orEmpty())
        val password = design.field(s.body, getString(R.string.smb_password), SecretStore(prefs).get("password").orEmpty(), secret = true)
        if (prefs.contains("id")) {
            val status = when (prefs.getString("state", "")) {
                "done" -> R.string.smb_done
                "error" -> R.string.smb_error
                "auth" -> R.string.smb_auth
                "running" -> R.string.smb_running
                else -> R.string.smb_wait
            }
            val time = prefs.getLong("time", 0L)
            val stamp = if (time == 0L) "" else java.text.DateFormat.getDateTimeInstance().format(java.util.Date(time))
            s.body.addView(design.text(getString(status) + " " + stamp, TypeStyle.BodySmall, p.onSurfaceVariant))
            s.body.addView(design.button(getString(R.string.settings_turn_off), ButtonKind.Text) {
                prefs.edit().remove("id").remove("state").remove("time").remove("next").apply()
                s.close()
            })
        }
        s.body.addView(design.button(getString(R.string.smb_enable)) {
            val value = field.edit.text.toString().trim()
            val account = username.edit.text.toString()
            val secret = password.edit.text.toString()
            if (NetworkCopyCore.parse(value) == null) {
                field.edit.error = getString(R.string.smb_path)
            } else if (NetworkCopyCore.credentials(account, secret) == null) {
                username.edit.error = getString(R.string.smb_username)
                password.edit.error = getString(R.string.smb_password)
            } else if (!Storage.hasAccess(this)) {
                Storage.requestAccess(this)
            } else {
                if (!SecretStore(prefs).putSealed("password", secret)) {
                    design.snackbar(getString(R.string.smb_keystore_error), long = true)
                    return@button
                }
                prefs.edit().putString("target", value).putString("username", account.trim()).putString("marker", marker)
                    .putString("id", java.util.UUID.randomUUID().toString())
                    .remove("state").remove("time").remove("next").apply()
                s.close()
                design.snackbar(getString(R.string.common_saved))
            }
        }, design.lp(top = Space.SM))
        s.show()
    }

    private fun showLogs() {
        val daemons = ServerService.supervisor?.daemons.orEmpty()
        if (daemons.isEmpty()) { logSheet(getString(R.string.home_service_logs), null); return }
        val options = listOf(getString(R.string.home_logs_all) to null as String?) + daemons.map { serviceName(it.spec.name) to null }
        design.choose(getString(R.string.home_service_logs), options, -1, getString(R.string.home_logs_choose)) { index ->
            logSheet(options[index].first, if (index == 0) null else daemons[index - 1].spec.name)
        }
    }

    /** The recent output of [service], or of all services when null. */
    private fun logSheet(title: String, service: String?) {
        val daemons = ServerService.supervisor?.daemons.orEmpty().filter { service == null || it.spec.name == service }
        val output = daemons.flatMap { d -> d.log.tail(if (service == null) 40 else 120).map { if (service == null) "[${d.spec.name}] $it" else it } }
            .joinToString("\n").ifEmpty { getString(R.string.home_no_activity) }
        val s = design.sheet(title)
        s.body.addView(logBox(output), design.lp(top = Space.SM))
        val r = design.row()
        r.addView(design.button(getString(R.string.common_copy), ButtonKind.Tonal, Icon.Copy) { design.copy(getString(R.string.logs), output, host = s.frame) })
        s.body.addView(r, design.lp(top = Space.MD))
        s.done(); s.show()
    }

    private fun logBox(output: String) = design.text(output, TypeStyle.BodySmall, p.onSurfaceVariant).apply {
        typeface = Typeface.MONOSPACE; textSize = 11.5f; setTextIsSelectable(true)
        background = design.shape(p.surfaceHighest, Shape.MD)
        setPadding(design.dp(Space.MD), design.dp(Space.MD), design.dp(Space.MD), design.dp(Space.MD))
    }

    private fun serviceSheet(name: String) {
        val d = ServerService.supervisor?.daemons?.firstOrNull { it.spec.name == name } ?: return
        val s = design.sheet(serviceName(name))
        val (label, tone) = stateOf(d)
        s.body.addView(design.pill(label, tone).view, design.lp(-2, -2, top = Space.XS))
        if (d.restarts > 0) s.body.addView(design.text(resources.getQuantityString(R.plurals.home_restarted_since, d.restarts, d.restarts),
            TypeStyle.BodyMedium, p.onSurfaceVariant), design.lp(top = Space.MD))
        s.body.addView(design.text(getString(R.string.home_recent_output), TypeStyle.TitleSmall), design.lp(top = Space.LG, bottom = Space.SM))
        s.body.addView(logBox(d.log.tail(60).joinToString("\n").ifEmpty { getString(R.string.home_no_output) }))
        s.actions(getString(R.string.common_restart), ButtonKind.Tonal, getString(R.string.common_close)) {
            ServerService.supervisor?.daemons?.firstOrNull { it.spec.name == name }?.restart()
            design.snackbar(getString(R.string.home_restarting, serviceName(name)))
            true
        }
        s.show()
    }

    private fun toggleCamera() {
        if (CameraService.instance != null) {
            cfg.cameraArmed = false
            CameraService.stop(this)
        } else {
            val permissions = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
            if (permissions.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) armCamera()
            else design.disclose(DisclosureCore.Kind.CAMERA_MIC) { requestPermissions(permissions, 2) }
        }
        ui.postDelayed(::refresh, 400)
    }

    private fun armCamera() {
        cfg.cameraEnabled = true
        cfg.cameraArmed = true
        try { CameraService.arm(this) } catch (e: Exception) { design.snackbar(getString(R.string.home_camera_error, e.message.orEmpty()), long = true) }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 2) {
            if (grantResults.size == 2 && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) armCamera()
            else design.snackbar(getString(R.string.home_camera_permission), getString(R.string.common_settings), long = true) {
                startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName")))
            }
            refresh()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    /** The dashboard asked the phone to open "Install unknown apps": explain first, then open it. */
    private fun maybeAskInstallAccess() {
        if (!intent.getBooleanExtra(Updater.EXTRA_ALLOW_INSTALLS, false)) return
        intent.removeExtra(Updater.EXTRA_ALLOW_INSTALLS)
        getSystemService(android.app.NotificationManager::class.java).cancel(Updater.ALLOW_NOTIFICATION_ID)
        if (!DisclosureCore.needed(!Updater.needsInstallAccess(this))) return
        design.disclose(DisclosureCore.forInstallPackages()) {
            try { startActivity(Updater.installAccessIntent(this)) } catch (_: android.content.ActivityNotFoundException) {
                startActivity(Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS))
            }
        }
    }

    override fun onResumeUnlocked() {
        maybeAskInstallAccess()
        // Holding the screen on is opt-in (Settings → Display); otherwise it times out as usual.
        if (cfg.keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        lastTouch = SystemClock.elapsedRealtime()
        // After a reboot, newer Android only lets the camera come back while Homedroid is on screen.
        if (ServerService.active) CameraService.rearm(this, inForeground = true)
        exitStandby()
        ui.removeCallbacks(tick); ui.post(tick)
    }

    override fun onPause() {
        ui.removeCallbacks(tick)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onPause()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        lastTouch = SystemClock.elapsedRealtime()
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && standby != null) {
            // The tap that wakes the view up shouldn't also press whatever is under it.
            swallowGesture = true
            exitStandby()
        }
        if (swallowGesture) {
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) swallowGesture = false
            return true
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        lastTouch = SystemClock.elapsedRealtime()
        return super.dispatchKeyEvent(event)
    }

    private fun checkStandby() {
        val now = SystemClock.elapsedRealtime()
        // Touches in a bottom sheet go to its own window; an open sheet counts as in use.
        if (design.openSheets > 0) lastTouch = now
        if (standby == null) {
            if (BurnIn.shouldStandby(cfg.burnInProtection, lastTouch, now, cfg.standbyMinutes)) enterStandby()
            return
        }
        val step = BurnIn.step(standbySince, now)
        if (step != standbyStep) { standbyStep = step; drawStandby() }
    }

    /** A black screen with small, dim status text that moves every minute; a tap returns. */
    private fun enterStandby() {
        val root = findViewById<FrameLayout>(android.R.id.content) ?: return
        val overlay = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            isClickable = true; isFocusable = true
            contentDescription = getString(R.string.home_standby_description)
            setOnClickListener { exitStandby() }
        }
        val box = design.column().apply { tag = "box"; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
        box.addView(design.text("", TypeStyle.DisplaySmall, Palette.c("#6E6E6E")).apply { tag = "time"; typeface = weighted(Typeface.SANS_SERIF, 300) })
        box.addView(design.text("", TypeStyle.BodyMedium, Palette.c("#555555")).apply { tag = "status" })
        overlay.addView(box, FrameLayout.LayoutParams(-2, -2))
        // What's underneath is invisible, so screen readers and keyboards mustn't reach it either.
        for (i in 0 until root.childCount) root.getChildAt(i).let {
            it.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            (it as? ViewGroup)?.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        overlay.requestFocus()
        standby = overlay
        standbySince = SystemClock.elapsedRealtime(); standbyStep = 0
        window.attributes = window.attributes.apply { screenBrightness = 0.05f }
        if (Build.VERSION.SDK_INT >= 30) window.insetsController?.let {
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            it.hide(WindowInsets.Type.systemBars())
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = window.decorView.systemUiVisibility or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_FULLSCREEN
        }
        if (Motion.enabled()) { overlay.alpha = 0f; overlay.animate().alpha(1f).setDuration(Motion.LONG).start() }
        overlay.post { drawStandby() }
    }

    private fun drawStandby() {
        val overlay = standby ?: return
        val box = overlay.findViewWithTag<View>("box") ?: return
        overlay.findViewWithTag<TextView>("time")?.setTextIfChanged(android.text.format.DateFormat.getTimeFormat(this).format(java.util.Date()))
        val sv = ServerService.supervisor
        val state = when {
            sv != null -> getString(R.string.home_server_online, sv.daemons.count { it.state == Supervisor.State.RUNNING })
            ServerService.active -> getString(R.string.home_server_starting)
            else -> getString(R.string.home_server_off)
        }
        overlay.findViewWithTag<TextView>("status")?.setTextIfChanged(listOf(state, lastBattery).filter { it.isNotEmpty() }.joinToString(" · "))
        if (overlay.width == 0) return
        box.measure(View.MeasureSpec.makeMeasureSpec(overlay.width, View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val margin = design.dp(24)
        val (x, y) = BurnIn.position(standbyStep, overlay.width - 2 * margin, overlay.height - 2 * margin, box.measuredWidth, box.measuredHeight)
        box.translationX = (x + margin).toFloat(); box.translationY = (y + margin).toFloat()
    }

    private fun exitStandby() {
        val overlay = standby ?: return
        standby = null
        window.attributes = window.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
        if (Build.VERSION.SDK_INT >= 30) window.insetsController?.show(WindowInsets.Type.systemBars())
        else design.applyWindow() // back to the normal (non-immersive) flags
        val root = overlay.parent as? ViewGroup
        root?.removeView(overlay)
        if (root != null) for (i in 0 until root.childCount) root.getChildAt(i).let {
            it.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            (it as? ViewGroup)?.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
        }
        lastTouch = SystemClock.elapsedRealtime()
        refresh(); sampleVitals()
    }
    override fun onDestroy() { worker.shutdownNow(); super.onDestroy() }

    private fun refresh() {
        val sv = ServerService.supervisor
        val daemons = sv?.daemons.orEmpty()
        val online = sv != null
        val running = daemons.count { it.state == Supervisor.State.RUNNING }
        val trouble = daemons.count { it.state == Supervisor.State.BACKOFF }
        when {
            online && trouble > 0 -> status.set(getString(R.string.home_needs_attention), Tone.Warning)
            online -> status.set(getString(R.string.home_online), Tone.Success)
            ServerService.active -> status.set(getString(R.string.state_starting), Tone.Warning)
            else -> status.set(getString(R.string.home_offline), Tone.Neutral)
        }
        summary.setTextIfChanged(when {
            online && daemons.isEmpty() -> getString(R.string.home_summary_none)
            online -> getString(R.string.home_summary_running, running, daemons.size) + if (trouble > 0) " · " + getString(R.string.home_summary_retrying, trouble) else ""
            ServerService.active -> getString(R.string.home_summary_preparing)
            else -> getString(R.string.home_summary_off)
        })
        toggle.setTextIfChanged(if (ServerService.active) getString(R.string.home_stop_server) else getString(R.string.home_start_server))
        paintHero(ServerService.active)

        val address = dashboardUrl()
        connect.setVisibleIfChanged(address != null)
        noAddress.setVisibleIfChanged(address == null)
        if (address != null) url.setTextIfChanged(address)
        if (camera.checked != (CameraService.instance != null)) camera.set(CameraService.instance != null)

        // Services: rebuild the rows only when the set of services changes.
        val names = daemons.map { it.spec.name }
        if (names != serviceRows.keys.toList()) {
            services.removeAllViews(); serviceRows.clear()
            for (d in daemons) {
                val row = design.listRow(iconFor(d.spec.name), serviceName(d.spec.name), null, Trailing.None) { serviceSheet(d.spec.name) }
                val pill = design.pill()
                row.end.addView(pill.view, design.lp(-2, -2, start = Space.SM))
                services.item(row.view)
                serviceRows[d.spec.name] = row to pill
            }
        }
        services.setVisibleIfChanged(daemons.isNotEmpty())
        servicesEmpty.setVisibleIfChanged(daemons.isEmpty())
        for (d in daemons) {
            val (row, pill) = serviceRows[d.spec.name] ?: continue
            val (label, tone) = stateOf(d)
            pill.set(label, tone)
            row.setSupporting(if (d.restarts > 0) resources.getQuantityString(R.plurals.home_restarts_short, d.restarts, d.restarts) else null)
        }
    }

    /** Colours the hero by server state: primary container when on, a neutral surface when off. */
    private fun paintHero(on: Boolean) {
        if (heroOnline == on) return
        val first = heroOnline == null
        heroOnline = on
        val bg = if (on) p.primaryContainer else p.surfaceHigh
        val ink = if (on) p.onPrimaryContainer else p.onSurface
        val soft = if (on) p.alpha(p.onPrimaryContainer, 0.8f) else p.onSurfaceVariant
        fun apply(b: Int, i: Int, s: Int) {
            heroBg.setColor(b)
            heroTexts.forEach { it.setTextColor(i) }
            summary.setTextColor(s); phone.setTextColor(s); connectLabel.setTextColor(s); noAddress.setTextColor(s)
            heroIcons.forEach { it.color = s }
        }
        if (first) apply(bg, ink, soft)
        else {
            val oldBg = if (!on) p.primaryContainer else p.surfaceHigh
            design.animateColor(oldBg, bg) { heroBg.setColor(it) }
            apply(bg, ink, soft)
        }
        connectBg.setColor(p.alpha(ink, 0.06f))
        if (on) toggle.paint(p.onPrimaryContainer, p.primaryContainer) else toggle.paint(ButtonKind.Filled)
        toggle.icon = if (on) Icon.Stop else Icon.Power
    }

    private fun sampleVitals() {
        if (sampling) return
        sampling = true
        try {
            worker.execute {
                val dev = Device(this)
                val m = runCatching { Metrics.sample(this) }.getOrNull()
                runOnUiThread {
                    sampling = false
                    if (!isFinishing && !isDestroyed) showVitals(dev, m)
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) { sampling = false }
    }

    private fun showVitals(dev: Device, m: org.json.JSONObject?) {
        val pct = dev.batteryPercent
        lastBattery = if (pct < 0) "" else if (dev.charging) getString(R.string.home_battery_level_charging, pct) else getString(R.string.home_battery_level, pct)
        battery.set(if (pct < 0) "—" else "$pct%", if (dev.charging) getString(R.string.home_charging) else getString(R.string.home_on_battery), if (pct < 0) 0f else pct / 100f,
            when { dev.charging -> Tone.Success; pct in 0..15 -> Tone.Error; pct in 16..30 -> Tone.Warning; else -> Tone.Primary },
            spoken = if (pct < 0) getString(R.string.common_unknown) else getString(R.string.home_battery_spoken, pct))
        val t = dev.batteryTempC
        val cpuTemp = m?.optDouble("cpuTemp")?.takeIf { !it.isNaN() }
        temperature.set(String.format(uiLocale, "%.0f °C", t), when {
            dev.hot -> getString(R.string.home_too_warm)
            cpuTemp != null -> getString(R.string.home_cpu_temperature, String.format(uiLocale, "%.0f", cpuTemp))
            else -> getString(R.string.home_battery)
        }, (t - 20f) / 30f, when { dev.hot -> Tone.Error; t >= 40f -> Tone.Warning; else -> Tone.Primary }, spoken = getString(R.string.home_temperature_spoken, String.format(uiLocale, "%.0f", t)))
        heat.view.setVisibleIfChanged(dev.hot)
        // Doze drops the network with the screen off unless Homedroid is exempt.
        doze.view.setVisibleIfChanged(ServerService.running &&
            !getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName))

        val load = m?.optDouble("cpu", 0.0) ?: 0.0
        val cores = m?.optInt("cores", Runtime.getRuntime().availableProcessors()) ?: Runtime.getRuntime().availableProcessors()
        cpu.set(String.format(uiLocale, "%.0f%%", load), getString(R.string.home_cores, cores), (load / 100).toFloat(), if (load >= 85) Tone.Warning else Tone.Primary,
            spoken = getString(R.string.home_load_spoken, String.format(uiLocale, "%.0f", load)))

        val ramUsed = 1f - dev.ramFreeMb.toFloat() / dev.ramTotalMb.coerceAtLeast(1)
        memory.set(gb(dev.ramFreeMb), getString(R.string.home_free_of, gb(dev.ramTotalMb, 0)), ramUsed, if (ramUsed >= 0.9f) Tone.Warning else Tone.Primary)
        val diskUsed = 1f - dev.storageFreeMb.toFloat() / dev.storageTotalMb.coerceAtLeast(1)
        storage.set(gb(dev.storageFreeMb), getString(R.string.home_free_of, gb(dev.storageTotalMb, 0)), diskUsed,
            when { diskUsed >= 0.95f -> Tone.Error; diskUsed >= 0.85f -> Tone.Warning; else -> Tone.Primary })
        val rx = m?.optLong("rxBps", 0) ?: 0
        val tx = m?.optLong("txBps", 0) ?: 0
        network.set("↓ ${rate(rx)}", "↑ ${rate(tx)}", null, Tone.Primary, spoken = getString(R.string.home_network_spoken, rate(rx), rate(tx)))
    }

    /** The language this screen is in, for numbers; services and logs keep the phone's own locale. */
    private val uiLocale get() = resources.configuration.locales[0]

    private fun gb(mb: Long, decimals: Int = 1) =
        if (decimals == 0) String.format(uiLocale, "%.0f GB", mb / 1024.0) else String.format(uiLocale, "%.1f GB", mb / 1024.0)

    private fun rate(bps: Long) = when {
        bps >= 1_000_000 -> String.format(uiLocale, "%.1f MB/s", bps / 1_000_000.0)
        bps >= 1_000 -> String.format(uiLocale, "%.0f KB/s", bps / 1_000.0)
        else -> "$bps B/s"
    }

    private fun stateOf(d: Supervisor.Daemon): Pair<String, Tone> = when (d.state) {
        Supervisor.State.RUNNING -> getString(R.string.state_running) to Tone.Success
        Supervisor.State.STARTING -> getString(R.string.state_starting) to Tone.Primary
        Supervisor.State.STOPPED -> getString(R.string.state_stopped) to Tone.Neutral
        Supervisor.State.BACKOFF -> getString(R.string.state_retrying) to Tone.Error
    }

    private fun iconFor(name: String) = when (name) {
        "sshd" -> Icon.Terminal
        "caddy" -> Icon.Globe
        "cloudflared" -> Icon.Cloud
        "tailscaled" -> Icon.Nodes
        "ai-llama" -> Icon.Sparkle
        else -> Icon.Apps
    }

    private val catalog by lazy { runCatching { Apps(this, Paths(this)).catalog }.getOrDefault(emptyList()) }

    /** What people call a service: app names from the catalog, not supervisor ids like "qbittorrent". */
    private fun serviceName(name: String): String {
        when (name) {
            "sshd" -> return getString(R.string.service_ssh)
            "caddy" -> return getString(R.string.service_web)
            "cloudflared" -> return getString(R.string.service_cloudflare)
            "tailscaled" -> return getString(R.string.service_tailscale)
            "ai-llama" -> return getString(R.string.service_ai)
        }
        catalog.firstOrNull { it.id == name }?.let { return it.name }
        // An app with several processes: "seerr-server" is the app itself, the rest are its helpers.
        catalog.firstOrNull { a -> a.services.isNotEmpty() && name.startsWith("${a.id}-") }?.let { a ->
            val part = name.removePrefix("${a.id}-")
            return if (part == "server") a.name else "${a.name} · $part"
        }
        if (name.startsWith("deploy-")) return getString(R.string.home_service_site, name.removePrefix("deploy-"))
        return name.replaceFirstChar { it.uppercase() }
    }
}
