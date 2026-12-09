package dev.homedroid

import android.content.Intent
import android.graphics.Typeface
import android.os.Build
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SearchView
import android.widget.TextView
import java.io.File

/** The app library: install, open, update and remove apps that run inside Alpine. */
class AppsActivity : MobileActivity() {
    private lateinit var apps: Apps
    private lateinit var alpine: Alpine
    private lateinit var cfg: Config
    private val p get() = design.p

    // A location picked before storage access was granted, applied once it is.
    private var pending: Pair<AppDef, File>? = null
    private val cards = mutableListOf<Card>()
    private var query = ""
    private lateinit var noMatches: TextView
    private var filter = 0
    private var subtitle: TextView? = null
    private lateinit var job: MobileUi.Banner
    private lateinit var jobProgress: LinearProgress
    private lateinit var updateAllBanner: MobileUi.Banner
    private lateinit var emptyInstalled: View
    private var errorSeen: String? = null

    private val ui = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() { refresh(); ui.postDelayed(this, 1000) }
    }

    companion object {
        private const val CLEAR_TEXT =
            "Its settings, accounts and database are deleted and it starts like a fresh install."
        private val ERROR = Regex("error|exception|fatal|failed|insufficient|denied", RegexOption.IGNORE_CASE)
    }

    private class Card(
        val app: AppDef,
        val view: LinearLayout,
        val pill: MobileUi.Pill,
        val notice: TextView,
        val progress: LinearProgress,
        val storageRow: View?,
        val storage: TextView?,
        val install: UiButton,
        val open: UiButton,
        val setupLogin: UiButton,
        val turnOn: UiButton,
        val update: UiButton,
        val manage: UiButton,
        var installed: Boolean = false,
        var updateVisualKey: String = "",
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val paths = Paths(this)
        Jobs.log.persistTo(java.io.File(paths.logs, "jobs.log"))
        apps = Apps(this, paths)
        alpine = Alpine(this, paths)
        cfg = Config(this)

        val page = design.page(AppsActivity::class.java, getString(R.string.nav_apps), " ")
        subtitle = page.findViewWithTag("subtitle")
        design.topAction(Icon.Refresh, "Check for updates") { checkUpdates() }
        design.topAction(Icon.Logs, "Installation activity") { activitySheet() }

        job = design.banner(Tone.Primary, Icon.Download, "", "", "View activity") { errorSeen = Jobs.error; activitySheet() }
        job.body.apply { typeface = Typeface.MONOSPACE; textSize = 12f; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }
        jobProgress = LinearProgress(this, p.alpha(p.onPrimaryContainer, 0.2f), p.onPrimaryContainer)
        job.view.addView(jobProgress, 1, design.lp(top = Space.MD, bottom = Space.XS))
        job.view.visibility = View.GONE
        page.addView(job.view)

        updateAllBanner = design.banner(Tone.Primary, Icon.Download, "", "", "Update all") { confirmUpdateAll() }
        updateAllBanner.view.visibility = View.GONE
        page.addView(updateAllBanner.view)

        val modules = design.group(page)
        modules.item(design.listRow(Icon.Tune, "Modules & connections", "SSH, web hosting, tunnels, camera and AI") {
            DashboardActivity.open(this, "modules")
        }.view)

        page.addView(design.header("Library"))
        val seg = design.segmented(listOf("All", "Installed", "Available"), 0) { filter = it; refresh() }
        page.addView(seg.view, design.lp(bottom = Space.MD))
        val search = SearchView(this).apply {
            isIconifiedByDefault = false
            queryHint = getString(R.string.apps_search)
            setOnQueryTextListener(object : SearchView.OnQueryTextListener {
                override fun onQueryTextSubmit(text: String) = false
                override fun onQueryTextChange(text: String): Boolean {
                    this@AppsActivity.query = text.trim()
                    applyFilter()
                    return true
                }
            })
        }
        page.addView(search)
        noMatches = design.text(getString(R.string.apps_no_matches), TypeStyle.BodyMedium).apply { visibility = View.GONE }
        page.addView(noMatches)
        emptyInstalled = design.state(Icon.Apps, "No apps installed yet", "Pick one from the library to get started. Installs run in the background.",
            "Show all apps") { seg.select(0, notify = true) }
        page.addView(emptyInstalled)
        apps.catalog.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }).forEachIndexed { i, app -> page.addView(card(app, i)) }
        if (savedInstanceState == null) design.enter(page)
    }

    override fun onResumeUnlocked() {
        applyPendingIfAllowed()
        AppUpdates.maybeCheckAsync(this, force = false)
        ui.removeCallbacks(tick); ui.post(tick)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        if (requestCode == Storage.REQUEST_CODE) applyPendingIfAllowed()
    }

    override fun onPause() {
        ui.removeCallbacks(tick)
        super.onPause()
    }

    private fun card(app: AppDef, index: Int): View {
        val box = design.card(padding = Space.MD)
        val head = design.row().apply { gravity = Gravity.TOP }
        val (bg, fg) = when (index % 3) {
            0 -> p.primaryContainer to p.onPrimaryContainer
            1 -> p.secondaryContainer to p.onSecondaryContainer
            else -> p.tertiaryContainer to p.onTertiaryContainer
        }
        head.addView(FrameLayout(this).apply {
            background = design.shape(bg, Shape.MD + 2)
            addView(design.text(app.name.take(1).uppercase(), TypeStyle.TitleLarge, fg).apply { gravity = Gravity.CENTER },
                FrameLayout.LayoutParams(-1, -1))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, design.lp(design.dp(40), design.dp(40), end = Space.SM))
        val words = design.column()
        words.addView(design.text(app.name, TypeStyle.TitleMedium).apply { if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true })
        words.addView(design.text("Port ${app.port} · ${app.size}", TypeStyle.BodySmall, p.onSurfaceVariant), design.lp(top = 2))
        head.addView(words, design.lp(0, -2, 1f))
        val pill = design.pill()
        head.addView(pill.view, design.lp(-2, -2, start = Space.SM))
        box.addView(head)

        val description = when (app.id) {
            "mosquitto" -> getString(R.string.apps_mosquitto_description)
            "filex" -> getString(R.string.apps_filex_description)
            "minecraft" -> getString(R.string.apps_minecraft_description)
            "n8n" -> getString(R.string.apps_n8n_description)
            "romm" -> getString(R.string.apps_romm_description)
            "fireshare" -> getString(R.string.apps_fireshare_description)
            else -> appDescription(app).substringBefore(". ").let { if (it.endsWith('.')) it else "$it." }
        }
        box.addView(design.text(description, TypeStyle.BodyMedium, p.onSurfaceVariant),
            design.lp(top = Space.SM))
        ModuleResources.of(this, app.id)?.let { resources ->
            box.addView(design.text(resources.summary, TypeStyle.BodySmall, p.onSurfaceVariant).apply {
                maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                tooltipText = resources.summary
            }, design.lp(top = Space.XS))
        }
        val notice = design.text("", TypeStyle.BodySmall).apply {
            setPadding(design.dp(Space.MD), design.dp(Space.SM + 2), design.dp(Space.MD), design.dp(Space.SM + 2)); visibility = View.GONE
            setTextIsSelectable(true)
        }
        box.addView(notice, design.lp(top = Space.MD))
        val progress = LinearProgress(this, p.secondaryContainer, p.primary).apply { visibility = View.GONE }
        box.addView(progress, design.lp(top = Space.MD))

        var storageRow: View? = null
        var storage: TextView? = null
        if (app.storagePath != null) {
            val r = design.row().apply { minimumHeight = design.dp(48) }
            r.addView(design.icon(Icon.Folder, p.onSurfaceVariant, 18), design.lp(design.dp(18), design.dp(18), end = Space.SM))
            storage = design.text("", TypeStyle.BodySmall, p.onSurfaceVariant).also { r.addView(it, design.lp(0, -2, 1f)) }
            r.addView(design.button("Change", ButtonKind.Text) { chooseStorage(app) }.apply { contentDescription = "Change where ${app.name} keeps its ${storageLabel(app)?.lowercase()}" })
            storageRow = r
            box.addView(r, design.lp(top = Space.XS))
        }

        val actions = design.row()
        val install = design.button("Install", ButtonKind.Filled, compact = true) {
            design.haptic(box, Haptic.Confirm)
            ServerService.install(this, app)
            design.snackbar("Installing ${app.name}. You can leave this screen.")
        }
        val open = design.button("Open", ButtonKind.Filled, compact = true) {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("http://127.0.0.1:${app.port}"))) }
                .onFailure { design.snackbar("Install a browser to open ${app.name}") }
        }
        val setupLogin = design.button(getString(R.string.apps_setup_login), ButtonKind.Filled, compact = true) {
            setupLoginSheet(app)
        }
        val turnOn = design.button("Turn on", ButtonKind.Filled, compact = true) { setDisabled(app, false) }
        val update = design.button("Update", ButtonKind.Tonal, compact = true) { confirmUpdate(app) }
        val manage = design.button("Manage", ButtonKind.Outlined, compact = true) { manageSheet(app) }
        for (b in listOf(install, open, setupLogin, turnOn, update, manage)) {
            actions.addView(b, design.lp(0, -2, 1f, start = Space.XXS, end = Space.XXS))
        }
        box.addView(actions, design.lp(top = Space.SM))
        cards += Card(app, box, pill, notice, progress, storageRow, storage, install, open, setupLogin, turnOn, update, manage)
        return box
    }

    private fun applyFilter() {
        for (c in cards) {
            val visible = AppLibraryCore.matches(c.app.name, c.app.id, query, c.installed, filter)
            c.view.setVisibleIfChanged(visible)
        }
        emptyInstalled.setVisibleIfChanged(query.isEmpty() && filter == 1 && cards.none { it.installed })
        noMatches.setVisibleIfChanged(query.isNotEmpty() && cards.none { it.view.visibility == View.VISIBLE })
    }

    private fun refresh() {
        val busy = Jobs.running
        val running = ServerService.supervisor?.daemons.orEmpty().associateBy { it.spec.name }
        var installedCount = 0
        val eligible = mutableListOf<AppDef>()
        for (c in cards) {
            val app = c.app
            val installed = apps.isInstalled(app)
            if (installed) installedCount++
            val off = cfg.isDisabled(app.id)
            // A multi-service app is as healthy as its least healthy process.
            val d = app.serviceNames.mapNotNull { running[it] }.maxByOrNull { it.state.severity() }
                ?.takeIf { app.serviceNames.all { n -> running.containsKey(n) } }
            val mine = busy && Jobs.title?.endsWith(app.name) == true
            val upd = if (installed) AppUpdates.statusFor(this, apps, alpine, app) else null
            if (installed && upd?.eligible == true) eligible += app
            when {
                mine -> c.pill.set(Jobs.title.orEmpty().substringBefore(' '), Tone.Primary)
                !installed -> c.pill.set("Available", Tone.Neutral)
                off -> c.pill.set("Off", Tone.Neutral)
                d == null -> c.pill.set("Installed", Tone.Neutral)
                d.state == Supervisor.State.RUNNING -> c.pill.set("Running", Tone.Success)
                d.state == Supervisor.State.STARTING -> c.pill.set("Starting", Tone.Primary)
                d.state == Supervisor.State.STOPPED -> c.pill.set("Stopped", Tone.Neutral)
                else -> c.pill.set("Needs attention", Tone.Error)
            }
            c.progress.setVisibleIfChanged(mine)
            // A crash loop is useless without its reason; some apps print something worth showing (a first password).
            val storageDir = cfg.storageDir(app)
            val suppressEulaNotice = app.id == "minecraft" && installed && MinecraftCore.isEulaAccepted(alpine.root, storageDir)
            val problem = if (installed && !off && d?.state == Supervisor.State.BACKOFF) lastError(d) else ""
            val updateWarn = if (installed && upd?.status == AppUpdatesCore.STATUS_ERROR) {
                "Couldn't check for updates: ${upd.error ?: "check failed"}"
            } else ""
            val note = if (installed && d != null && !suppressEulaNotice) notice(app, d) else ""
            val message = listOf(problem, updateWarn, note).filter { it.isNotEmpty() }.joinToString("\n")
            c.notice.setVisibleIfChanged(message.isNotEmpty())
            if (message.isNotEmpty()) {
                c.notice.setTextIfChanged(message)
                val tone = when {
                    problem.isNotEmpty() -> Tone.Error
                    updateWarn.isNotEmpty() -> Tone.Warning
                    else -> Tone.Primary
                }
                if (c.notice.tag != tone) {
                    c.notice.tag = tone
                    c.notice.background = design.shape(design.containerOf(tone), Shape.MD)
                    c.notice.setTextColor(design.onContainerOf(tone))
                }
            }
            c.storageRow?.setVisibleIfChanged(installed)
            c.storage?.setTextIfChanged("${storageLabel(app)}: " + (cfg.storageDir(app) ?: "inside the app"))

            val loginPending = installed && !off && d?.state == Supervisor.State.RUNNING &&
                AppAuth.statusFor(apps, app)?.pending == true
            c.install.setVisibleIfChanged(!installed)
            c.open.setVisibleIfChanged(installed && !off && d?.state == Supervisor.State.RUNNING && app.openable && !loginPending)
            c.setupLogin.setVisibleIfChanged(loginPending)
            c.turnOn.setVisibleIfChanged(installed && off)
            c.update.setVisibleIfChanged(installed)
            c.manage.setVisibleIfChanged(installed)
            if (installed) applyUpdateButton(c, app, upd, busy)
            for (b in listOf(c.install, c.setupLogin, c.turnOn, c.manage)) if (b.isEnabled == busy) b.isEnabled = !busy
            c.installed = installed
        }
        applyFilter()
        val checkingSuffix = if (AppUpdates.checking) " · Checking for updates…" else ""
        subtitle?.setTextIfChanged("$installedCount installed · ${cards.size} in the library$checkingSuffix")

        if (!busy && eligible.isNotEmpty()) {
            updateAllBanner.set(
                Tone.Primary,
                Icon.Download,
                "${eligible.size} app update${if (eligible.size == 1) "" else "s"} available",
                eligible.joinToString { it.name },
            )
            updateAllBanner.view.setVisibleIfChanged(true)
        } else {
            updateAllBanner.view.setVisibleIfChanged(false)
        }

        // The current (or last failed) job.
        val title = Jobs.title
        val error = Jobs.error
        val last = Jobs.log.tail(1).firstOrNull()?.takeUnless { it.startsWith("──") }
        when {
            busy && title != null -> {
                job.set(Tone.Primary, Icon.Download, "$title…", last ?: "Starting…")
                jobProgress.setVisibleIfChanged(true)
                job.view.setVisibleIfChanged(true)
            }
            !busy && error != null && error != errorSeen && title != null -> {
                job.set(Tone.Error, Icon.Alert, "$title didn't finish", error)
                jobProgress.setVisibleIfChanged(false)
                job.view.setVisibleIfChanged(true)
            }
            else -> job.view.setVisibleIfChanged(false)
        }
    }

    private fun setDisabled(app: AppDef, off: Boolean) {
        cfg.setDisabled(app.id, off)
        if (ServerService.running) ServerService.restart(this)
        design.snackbar(if (off) "${app.name} is off. It stays installed." else "Turning ${app.name} on…")
        refresh()
    }

    private fun applyUpdateButton(c: Card, app: AppDef, upd: AppUpdatesCore.UpdateInfo?, busy: Boolean) {
        val status = upd?.status ?: AppUpdatesCore.STATUS_UNKNOWN
        if (c.updateVisualKey != status) {
            c.updateVisualKey = status
            when (status) {
                AppUpdatesCore.STATUS_OUTDATED -> {
                    c.update.setTextIfChanged("Update")
                    c.update.icon = Icon.Refresh
                    c.update.paint(p.primaryContainer, p.onPrimaryContainer)
                }
                AppUpdatesCore.STATUS_CURRENT -> {
                    c.update.setTextIfChanged("Up to date")
                    c.update.icon = Icon.Check
                    c.update.paint(ButtonKind.Outlined)
                }
                AppUpdatesCore.STATUS_CHECKING -> {
                    c.update.setTextIfChanged("Checking…")
                    c.update.icon = null
                    c.update.paint(ButtonKind.Outlined)
                }
                AppUpdatesCore.STATUS_ERROR -> {
                    c.update.setTextIfChanged("Update")
                    c.update.icon = Icon.Warning
                    c.update.paint(p.warningContainer, p.onWarningContainer)
                }
                else -> {
                    c.update.setTextIfChanged("Update")
                    c.update.icon = null
                    c.update.paint(ButtonKind.Tonal)
                }
            }
        }
        val enabled = !busy && status !in setOf(AppUpdatesCore.STATUS_CURRENT, AppUpdatesCore.STATUS_CHECKING)
        if (c.update.isEnabled != enabled) c.update.isEnabled = enabled
        val tip = when (status) {
            AppUpdatesCore.STATUS_OUTDATED -> listOfNotNull(upd?.installedVersion, upd?.availableVersion)
                .joinToString(" → ").ifEmpty { "Update available" }
            AppUpdatesCore.STATUS_CURRENT -> upd?.installedVersion?.let { "Up to date ($it)" } ?: "Up to date"
            AppUpdatesCore.STATUS_CHECKING -> "Checking for updates"
            AppUpdatesCore.STATUS_ERROR -> "Couldn't check for updates: ${upd?.error ?: "check failed"}. Tap to update anyway."
            else -> "Update ${app.name}"
        }
        if (c.update.tooltipText != tip) c.update.tooltipText = tip
        if (c.update.contentDescription != tip) c.update.contentDescription = tip
    }

    private fun checkUpdates() {
        if (Jobs.running) {
            design.snackbar("Wait for the current job to finish")
            return
        }
        val started = AppUpdates.maybeCheckAsync(this, force = true)
        design.snackbar(if (started) "Checking for updates…" else "Install an app first")
        refresh()
    }

    private fun confirmUpdateAll() {
        if (Jobs.running) return
        val eligible = AppUpdates.eligibleApps(this, apps, alpine)
        if (eligible.isEmpty()) return
        design.confirm(
            "Update ${eligible.size} app${if (eligible.size == 1) "" else "s"}?",
            "Updates one by one: ${eligible.joinToString { it.name }}. Settings and data are kept; apps restart when done.",
            "Update all",
        ) {
            ServerService.updateAll(this, eligible.map { it.id })
            design.snackbar("Updating ${eligible.size} app${if (eligible.size == 1) "" else "s"}…")
            refresh()
        }
    }

    private fun appDescription(app: AppDef): String =
        if (app.id == "audiobookshelf") getString(R.string.module_audiobookshelf_description) else app.description

    private fun storageLabel(app: AppDef): String? =
        if (app.id == "audiobookshelf") getString(R.string.module_audiobookshelf_library) else app.storageLabel

    private fun setupLoginSheet(app: AppDef) {
        val s = design.sheet(
            getString(R.string.apps_setup_login_title, app.name),
            getString(R.string.apps_setup_login_hint, app.name, app.port),
        )
        val userField = design.field(s.body, getString(R.string.apps_setup_login_username), "root")
        val passField = design.field(s.body, getString(R.string.apps_setup_login_password), "", secret = true)
        val confirmField = design.field(s.body, getString(R.string.apps_setup_login_confirm_password), "", secret = true)
        var closed = false
        var submitting = false
        s.onClosed = {
            closed = true
            passField.edit.setText("")
            confirmField.edit.setText("")
        }
        val cancelBtn = design.button(getString(R.string.common_cancel), ButtonKind.Text) {
            if (!submitting) s.close()
        }
        lateinit var submitBtn: UiButton
        submitBtn = design.button(getString(R.string.apps_setup_login_submit), ButtonKind.Filled) {
            if (submitting) return@button
            userField.error(null); passField.error(null); confirmField.error(null)
            val rawUser = userField.value
            val password = passField.value
            val confirm = confirmField.value
            if (rawUser.any { it.code < 0x20 || it.code == 0x7f }) {
                userField.error(getString(R.string.apps_setup_login_err_username_chars)); return@button
            }
            val username = rawUser.trim()
            if (username.isEmpty()) {
                userField.error(getString(R.string.apps_setup_login_err_username)); return@button
            }
            if (username.length > 64) {
                userField.error(getString(R.string.apps_setup_login_err_username_long)); return@button
            }
            if (password.length < 8) {
                passField.error(getString(R.string.apps_setup_login_err_password_short)); return@button
            }
            if (password.length > 128) {
                passField.error(getString(R.string.apps_setup_login_err_password_long)); return@button
            }
            if (password.any { it.code < 0x20 || it.code == 0x7f }) {
                passField.error(getString(R.string.apps_setup_login_err_password_chars)); return@button
            }
            if (password != confirm) {
                confirmField.error(getString(R.string.apps_setup_login_err_mismatch)); return@button
            }

            submitting = true
            s.dismissible = false
            submitBtn.isEnabled = false
            cancelBtn.isEnabled = false
            submitBtn.setTextIfChanged(getString(R.string.apps_setup_login_saving))
            s.dialog.setCancelable(false)
            Thread({
                val res = AppAuth.setupLogin(
                    apps = apps,
                    app = app,
                    username = username,
                    password = password,
                    confirmPassword = confirm,
                    onRestartFallback = { ServerService.restartAppServices(app) },
                )
                if (res.status == 200) ServerService.syncAuthGates()
                ui.post {
                    if (isFinishing || isDestroyed) return@post
                    submitting = false
                    s.dismissible = true
                    s.dialog.setCancelable(true)
                    submitBtn.isEnabled = true
                    cancelBtn.isEnabled = true
                    submitBtn.setTextIfChanged(getString(R.string.apps_setup_login_submit))
                    if (res.status == 200) {
                        val ready = res.body.optBoolean("ready", false)
                        val msg = getString(
                            if (ready) R.string.apps_setup_login_ready else R.string.apps_setup_login_restarting,
                            app.name,
                        )
                        if (!closed) s.close()
                        design.snackbar(msg, long = true)
                        refresh()
                    } else {
                        val msg = setupLoginError(app, res)
                        if (!closed) s.snackbar(msg) else design.snackbar(msg, long = true)
                        if (res.errorKey == AppAuthCore.ERR_ALREADY_CONFIGURED) refresh()
                    }
                }
            }, "app-setup-login").apply { isDaemon = true; start() }
        }
        val row = design.row().apply { gravity = Gravity.END }
        row.addView(cancelBtn, design.lp(0, -2, 1f, end = Space.SM))
        row.addView(submitBtn, design.lp(0, -2, 1f))
        s.body.addView(row, design.lp(top = Space.XXL))
        s.show()
    }

    private fun setupLoginError(app: AppDef, res: AppAuth.SetupResult): String = when (res.errorKey) {
        AppAuthCore.ERR_ALREADY_CONFIGURED -> getString(R.string.apps_setup_login_err_already_configured, app.name)
        AppAuthCore.ERR_UNREACHABLE -> getString(R.string.apps_setup_login_err_unreachable, app.name)
        AppAuthCore.ERR_UNEXPECTED -> getString(R.string.apps_setup_login_err_unexpected, app.name)
        AppAuthCore.ERR_REJECTED, AppAuthCore.ERR_VALIDATION -> getString(R.string.apps_setup_login_err_rejected, app.name)
        AppAuthCore.ERR_UNSUPPORTED -> getString(R.string.apps_setup_login_err_unsupported, app.name)
        else -> getString(R.string.common_something_wrong)
    }

    private fun confirmUpdate(app: AppDef) {
        design.confirm("Update ${app.name}?", "Downloads the newest version. Its settings and data are kept; it restarts when the update is done.",
            "Update") {
            ServerService.update(this, app)
            design.snackbar("Updating ${app.name}…")
        }
    }

    /** Less frequent and destructive actions for an installed app. */
    private fun manageSheet(app: AppDef) {
        val s = design.sheet(app.name, "Port ${app.port} · ${app.size}")
        app.connection?.let { connection ->
            connection.password(alpine.root, apps.dataDir(app))?.let { password ->
                s.body.addView(design.text(getString(R.string.apps_connection_details, app.port, connection.username, password), TypeStyle.BodyMedium).apply {
                    setTextIsSelectable(true)
                }, design.lp(bottom = Space.MD))
            }
        }
        ModuleResources.of(this, app.id)?.let { resources ->
            s.body.addView(design.text(resources.summary, TypeStyle.BodyMedium, p.onSurfaceVariant), design.lp(bottom = Space.XS))
            val note = when (app.id) {
                "audiobookshelf" -> getString(R.string.module_audiobookshelf_resources)
                "mosquitto" -> getString(R.string.apps_mosquitto_resource_note)
                "filex" -> getString(R.string.apps_filex_resource_note)
                "minecraft" -> getString(R.string.apps_minecraft_resource_note)
                "n8n" -> getString(R.string.apps_n8n_resource_note)
                "romm" -> getString(R.string.apps_romm_resource_note)
                "fireshare" -> getString(R.string.apps_fireshare_resource_note)
                else -> resources.note
            }
            if (note.isNotBlank()) s.body.addView(design.text(note, TypeStyle.BodySmall, p.onSurfaceVariant),
                design.lp(bottom = Space.MD))
        }
        val busy = Jobs.running
        val g = design.group(s.body)
        val run = design.switchRow(Icon.Power, "Run this app", "When it's off, it stays installed but doesn't start", !cfg.isDisabled(app.id)) { on ->
            setDisabled(app, !on)
        }
        g.item(run.view)
        if (app.id == "minecraft") {
            val storageDir = cfg.storageDir(app)
            val paper = MinecraftCore.state(alpine.root, storageDir)
            if (!paper.eula) {
                g.item(design.listRow(Icon.Shield, getString(R.string.minecraft_eula_row),
                    getString(R.string.minecraft_eula_row_supporting, MinecraftCore.EULA_URL)) {
                    design.confirm(
                        getString(R.string.minecraft_eula_confirm_title),
                        getString(R.string.minecraft_eula_confirm_message, MinecraftCore.EULA_URL),
                        getString(R.string.minecraft_eula_confirm_action),
                    ) {
                        MinecraftCore.apply(alpine.root, storageDir, acceptEula = true)
                        s.close()
                        design.snackbar(getString(R.string.minecraft_eula_accepted))
                        refresh()
                    }
                }.view)
            }
            g.item(design.listRow(Icon.Server, getString(R.string.minecraft_settings_row),
                getString(R.string.minecraft_settings_row_supporting)) {
                s.close()
                minecraftSettings(app, storageDir, paper)
            }.view)
            val versionSub = paper.version?.let {
                getString(R.string.minecraft_version_row_supporting, it, paper.javaMajor)
            } ?: getString(R.string.minecraft_version_row_default, paper.javaMajor)
            g.item(design.listRow(Icon.Refresh, getString(R.string.minecraft_version_row), versionSub) {
                s.close()
                pickMinecraftVersion(paper)
            }.also { it.setEnabled(!busy) }.view)
        } else {
            val upd = AppUpdates.statusFor(this, apps, alpine, app)
            val (updTitle, updSub, updEnabled) = when (upd?.status) {
                AppUpdatesCore.STATUS_OUTDATED -> Triple(
                    "Update",
                    listOfNotNull(upd.installedVersion, upd.availableVersion).joinToString(" → ")
                        .ifEmpty { "Newer version available; data is kept" },
                    !busy,
                )
                AppUpdatesCore.STATUS_CURRENT -> Triple(
                    "Up to date",
                    upd.installedVersion?.let { "Version $it is installed" } ?: "Already on the newest version",
                    false,
                )
                AppUpdatesCore.STATUS_CHECKING -> Triple("Checking for updates…", "Checking whether a newer version is available", false)
                AppUpdatesCore.STATUS_ERROR -> Triple(
                    "Update",
                    "Check failed (${upd.error ?: "error"}); tap to update anyway",
                    !busy,
                )
                else -> Triple("Update", "Get the newest version; data is kept", !busy)
            }
            g.item(design.listRow(Icon.Refresh, updTitle, updSub) { s.close(); confirmUpdate(app) }.also { it.setEnabled(updEnabled) }.view)
        }
        if (app.storagePath != null) g.item(design.listRow(Icon.Folder, "${storageLabel(app)} location", cfg.storageDir(app) ?: "Inside the app") {
            s.close(); chooseStorage(app)
        }.view)
        val danger = design.group(s.body)
        (danger.layoutParams as? LinearLayout.LayoutParams)?.topMargin = design.dp(Space.MD)
        danger.item(design.listRow(Icon.Trash, "Clear data", "Start over like a fresh install", Trailing.None) { s.close(); confirmClear(app) }.also { it.setEnabled(!busy) }.view)
        danger.item(design.listRow(Icon.Close, "Remove", "Uninstall ${app.name}", Trailing.None) { s.close(); confirmRemove(app) }.also {
            it.title.setTextColor(p.error); it.setEnabled(!busy)
        }.view)
        s.done()
        s.show()
    }

    /**
     * Fetches supported Paper release versions from PaperMC Fill v3 off the main thread and lets
     * the user install or switch releases, automatically matching Java 17/21/25.
     */
    private fun pickMinecraftVersion(paper: MinecraftCore.State) {
        design.snackbar(getString(R.string.minecraft_version_loading))
        Thread {
            val result = runCatching { MinecraftPaper.listVersions() }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                result.onFailure { err ->
                    design.snackbar(getString(R.string.minecraft_version_fetch_failed, err.message ?: "error"), long = true)
                }.onSuccess { versions ->
                    val currentMc = MinecraftCore.minecraftVersion(paper.version)
                    val options = versions.map { v ->
                        "Paper $v" to if (v == currentMc) getString(R.string.minecraft_version_installed) else null
                    }
                    val selected = versions.indexOfFirst { it == currentMc }.coerceAtLeast(0)
                    val supporting = getString(
                        R.string.minecraft_version_supporting,
                        currentMc ?: "Paper",
                        paper.javaMajor,
                    )
                    design.choose(getString(R.string.minecraft_version_title), options, selected, supporting) { i ->
                        val chosen = versions[i]
                        if (chosen == currentMc) {
                            design.snackbar(getString(R.string.minecraft_settings_unchanged))
                            return@choose
                        }
                        val startSwitch = {
                            ServerService.switchMinecraftVersion(this, chosen)
                            design.snackbar(getString(R.string.minecraft_version_switching, chosen))
                            refresh()
                        }
                        if (paper.hasWorld) {
                            val downgrade = MinecraftCore.isDowngrade(paper.version, chosen)
                            val title = if (downgrade) {
                                getString(R.string.minecraft_version_downgrade_title, chosen)
                            } else {
                                getString(R.string.minecraft_version_confirm_title, chosen)
                            }
                            val msg = if (downgrade) {
                                getString(R.string.minecraft_version_downgrade_message, currentMc ?: paper.version.orEmpty(), chosen)
                            } else {
                                getString(R.string.minecraft_version_confirm_message, chosen)
                            }
                            design.confirm(
                                title,
                                msg,
                                getString(R.string.minecraft_version_confirm_action),
                                destructive = downgrade,
                            ) { startSwitch() }
                        } else {
                            startSwitch()
                        }
                    }
                }
            }
        }.start()
    }

    /**
     * The Paper server's settings, so nobody has to hand-edit server.properties or homedroid.txt.
     * Only what changed is written, and only a running Minecraft daemon is restarted so it picks
     * the change up without interrupting other services on the phone.
     */
    private fun minecraftSettings(app: AppDef, storageDir: String?, paper: MinecraftCore.State) {
        val address = Device.localIps().firstOrNull() ?: getString(R.string.minecraft_settings_address_unknown)
        val sheet = design.sheet(
            getString(R.string.minecraft_settings_title),
            getString(R.string.minecraft_settings_join, address, app.port),
        )
        paper.version?.let { version ->
            sheet.body.addView(
                design.text(getString(R.string.minecraft_settings_version, version, paper.javaMajor), TypeStyle.BodySmall, p.onSurfaceVariant),
                design.lp(bottom = Space.MD),
            )
        }
        val steps = (MinecraftCore.MEMORY_MIN_MB..MinecraftCore.MEMORY_MAX_MB step 256).toList()
        var memory = paper.memoryMb
        val group = design.group(sheet.body)
        lateinit var memoryRow: MobileUi.ListRow
        memoryRow = design.listRow(
            Icon.Memory,
            getString(R.string.minecraft_settings_memory),
            getString(R.string.minecraft_settings_memory_supporting, MinecraftCore.MEMORY_MIN_MB, MinecraftCore.MEMORY_MAX_MB),
            value = getString(R.string.minecraft_settings_memory_value, memory),
        ) {
            design.choose(
                getString(R.string.minecraft_settings_memory),
                steps.map { getString(R.string.minecraft_settings_memory_value, it) to null },
                steps.indexOfFirst { it >= memory }.coerceAtLeast(0),
                getString(R.string.minecraft_settings_memory_help),
            ) { i ->
                memory = steps[i]
                memoryRow.setValue(getString(R.string.minecraft_settings_memory_value, memory))
            }
        }
        group.item(memoryRow.view)
        val online = design.switchRow(
            Icon.Key,
            getString(R.string.minecraft_settings_online),
            getString(R.string.minecraft_settings_online_supporting),
            paper.onlineMode,
        ) {}
        group.item(online.view)
        val name = design.field(
            sheet.body,
            getString(R.string.minecraft_settings_motd),
            paper.motd.orEmpty(),
            supporting = getString(R.string.minecraft_settings_motd_supporting, MinecraftCore.MOTD_MAX),
        )
        name.edit.filters = arrayOf(InputFilter.LengthFilter(MinecraftCore.MOTD_MAX))
        val playersField = design.field(
            sheet.body,
            getString(R.string.minecraft_settings_players),
            paper.players.toString(),
            numeric = true,
            supporting = getString(R.string.minecraft_settings_players_supporting, MinecraftCore.PLAYERS_MAX),
        )
        sheet.actions(getString(R.string.minecraft_settings_save)) {
            val players = playersField.value.trim().toIntOrNull()
            if (players == null || players !in 1..MinecraftCore.PLAYERS_MAX) {
                playersField.error(getString(R.string.minecraft_settings_players_error, 1, MinecraftCore.PLAYERS_MAX))
                return@actions false
            }
            val memoryDelta = memory.takeIf { it != paper.memoryMb }
            val playersDelta = players.takeIf { it != paper.players }
            val onlineDelta = online.checked.takeIf { it != paper.onlineMode }
            val motdDelta = name.value.takeIf { it.trim() != paper.motd.orEmpty() }
            if (memoryDelta == null && playersDelta == null && onlineDelta == null && motdDelta == null) {
                sheet.close()
                design.snackbar(getString(R.string.minecraft_settings_unchanged))
                return@actions true
            }
            try {
                MinecraftCore.apply(
                    alpine.root,
                    storageDir,
                    memoryMb = memoryDelta,
                    players = playersDelta,
                    onlineMode = onlineDelta,
                    motd = motdDelta,
                )
            } catch (e: IllegalArgumentException) {
                sheet.snackbar(e.message ?: getString(R.string.minecraft_settings_invalid))
                return@actions false
            }
            val runningDaemons = ServerService.supervisor?.daemons.orEmpty().filter {
                it.spec.name in app.serviceNames && it.state == Supervisor.State.RUNNING
            }
            runningDaemons.forEach { it.restart() }
            sheet.close()
            design.snackbar(getString(if (runningDaemons.isNotEmpty()) R.string.minecraft_settings_saved_restart else R.string.minecraft_settings_saved))
            refresh()
            true
        }
        sheet.show()
    }

    private fun activitySheet() {
        val s = design.sheet("Installation activity", Jobs.title?.let { if (Jobs.running) "$it…" else it })
        val output = Jobs.log.tail(80).joinToString("\n").ifEmpty { "No installation activity yet." }
        s.body.addView(design.text(output, TypeStyle.BodySmall, p.onSurfaceVariant).apply {
            typeface = Typeface.MONOSPACE; textSize = 11.5f; setTextIsSelectable(true)
            background = design.shape(p.surfaceHighest, Shape.MD)
            setPadding(design.dp(Space.MD), design.dp(Space.MD), design.dp(Space.MD), design.dp(Space.MD))
        }, design.lp(top = Space.SM))
        val r = design.row()
        r.addView(design.button("Copy", ButtonKind.Tonal, Icon.Copy) { design.copy("Installation activity", output, host = s.frame) })
        s.body.addView(r, design.lp(top = Space.MD))
        s.done(); s.show()
    }

    private fun chooseStorage(app: AppDef) {
        val volumes = Storage.volumes(this)
        val current = cfg.storageDir(app)
        val options = listOf<Pair<String, String?>>("Inside the app" to "Default · no permission needed") +
            volumes.map { it.label to "${formatSize(it.free)} free" + if (it.appDirOnly) " · deleted if Homedroid is uninstalled" else "" }
        val selected = if (current == null) 0 else volumes.indexOfFirst { Storage.folderOn(it, app).path == current }.let { if (it < 0) -1 else it + 1 }
        design.choose("${storageLabel(app)} location", options, selected, "Where ${app.name} keeps its ${storageLabel(app)?.lowercase()}. Existing files are not moved.") { i ->
            if (i == 0) { setStorage(app, null); return@choose }
            val volume = volumes[i - 1]
            val dir = Storage.folderOn(volume, app)
            if (!Storage.needsAccess(volume) || Storage.hasAccess(this)) {
                setStorage(app, dir)
            } else {
                pending = app to dir
                design.snackbar("Allow file access so ${app.name} can use $dir", long = true)
                Storage.requestAccess(this)
            }
        }
    }

    private fun applyPendingIfAllowed() {
        val (app, dir) = pending ?: return
        if (!Storage.hasAccess(this)) return
        pending = null
        setStorage(app, dir)
    }

    private fun setStorage(app: AppDef, dir: File?) {
        if (dir != null && !dir.isDirectory && !dir.mkdirs()) {
            design.snackbar("Couldn't create $dir", long = true)
            return
        }
        cfg.setStorageDir(app, dir?.path)
        if (ServerService.running) ServerService.restart(this)
        val sharing = apps.catalog.filter { it.storageKey == app.storageKey && it != app }.joinToString { it.name }
        design.snackbar("${app.name}${if (sharing.isEmpty()) "" else " and $sharing"} now use ${dir ?: "app storage"}. Existing files were not moved.", long = true)
    }

    private fun confirmRemove(app: AppDef) {
        val checks = listOf("Also delete its settings and database") + listOfNotNull(libraryOption(app))
        design.confirm("Remove ${app.name}?", "Keep its settings to pick up where you left off if you install it again.", "Remove",
            destructive = true, checks = checks) { checked ->
            val library = checked.getOrElse(1) { false }
            val go = {
                ServerService.uninstall(this, app, deleteData = checked[0] || library, deleteLibrary = library)
                design.snackbar("Removing ${app.name}…")
            }
            if (library) confirmLibraryDelete(app, "Remove and delete", go) else go()
        }
    }

    /** Resets an app to a fresh install, like Android's "Clear storage". */
    private fun confirmClear(app: AppDef) {
        design.confirm("Clear ${app.name}'s data?", CLEAR_TEXT, "Clear data", destructive = true,
            checks = listOfNotNull(libraryOption(app))) { checked ->
            val library = checked.getOrElse(0) { false }
            val go = {
                ServerService.clearData(this, app, library)
                design.snackbar("Clearing ${app.name}'s data…")
            }
            if (library) confirmLibraryDelete(app, "Clear and delete", go) else go()
        }
    }

    /**
     * Second step before an app's library is deleted: it may hold hundreds of gigabytes and be
     * shared by other apps, so the user types [LibraryDeleteCore.PHRASE] to go ahead.
     */
    private fun confirmLibraryDelete(app: AppDef, confirmLabel: String, go: () -> Unit) {
        val label = storageLabel(app) ?: "Library"
        val s = design.sheet("Delete the ${label.lowercase()}?")
        s.body.addView(design.text(LibraryDeleteCore.warning(label, cfg.storageDir(app), apps.sharing(app).map { it.name }),
            TypeStyle.BodyLarge, p.onSurfaceVariant), design.lp(top = Space.XS))
        val field = design.field(s.body, "Type \"${LibraryDeleteCore.PHRASE}\" to confirm", "", hint = LibraryDeleteCore.PHRASE)
        s.actions(confirmLabel, ButtonKind.Danger) {
            if (!LibraryDeleteCore.confirmed(field.value)) { field.error("Type \"${LibraryDeleteCore.PHRASE}\", or cancel to keep the files"); false }
            else { go(); true }
        }
        s.show()
    }

    /** The checkbox label for deleting [app]'s library, naming apps that share it; null if it has none. */
    private fun libraryOption(app: AppDef): String? {
        val label = storageLabel(app)?.lowercase() ?: return null
        val sharing = apps.sharing(app).joinToString { it.name }
        return "Also delete everything in the $label" + if (sharing.isEmpty()) "" else " (also used by $sharing)"
    }

    private fun Supervisor.State.severity() = when (this) {
        Supervisor.State.RUNNING -> 0
        Supervisor.State.STARTING -> 1
        Supervisor.State.STOPPED -> 2
        Supervisor.State.BACKOFF -> 3
    }

    /** The app's notice (see [AppDef.noticePattern]) from its recent output, if any. */
    private fun notice(app: AppDef, d: Supervisor.Daemon): String {
        val pattern = app.noticePattern ?: return ""
        val match = d.log.tail(400).asReversed().firstNotNullOfOrNull { pattern.find(it) } ?: return ""
        val captured = match.groupValues.getOrElse(1) { "" }
        if (app.id == "audiobookshelf") {
            return when {
                "First-run setup" in captured ->
                    getString(R.string.module_audiobookshelf_notice_local_setup)
                "Admin account created" in captured ->
                    getString(R.string.module_audiobookshelf_notice_lan_ready)
                else -> app.noticeText.orEmpty().replace("$1", captured)
            }
        }
        return app.noticeText.orEmpty().replace("$1", captured)
    }

    /** The most telling recent log line of a crash-looping daemon. */
    private fun lastError(d: Supervisor.Daemon): String {
        val lines = d.log.tail(40).filterNot { it.startsWith("! ") || it.startsWith("proot ") || it.startsWith("   at ") }
        return lines.lastOrNull { ERROR.containsMatchIn(it) } ?: lines.lastOrNull().orEmpty()
    }

    private fun formatSize(bytes: Long) =
        if (bytes >= 1L shl 30) "%.1f GB".format(bytes / (1L shl 30).toDouble()) else "${bytes shr 20} MB"
}
