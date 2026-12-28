package dev.homedroid

import android.app.ActivityManager
import android.content.Intent
import android.graphics.Typeface
import android.os.Build
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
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
    private var filter = AppLibraryCore.Filter.ALL
    /** The list as drawn (see [AppLibraryCore.arrange]); empty until the next refresh rebuilds it. */
    private var shown = emptyList<String>()
    private var subtitle: TextView? = null
    private lateinit var job: MobileUi.Banner
    private lateinit var jobProgress: LinearProgress
    private lateinit var updateAllBanner: MobileUi.Banner
    private lateinit var emptyInstalled: View
    private lateinit var emptyRunning: View
    private lateinit var list: LinearLayout
    private var errorSeen: String? = null

    // Asked once: the phone's RAM can't change while the app runs.
    private var lowRam: Boolean? = null

    // Where a .jar the system picker returns belongs; cleared as soon as it is delivered.
    private var pluginPick: ((Uri) -> Unit)? = null

    /** Keeps a one-line field one line, whatever the keyboard sends. */
    private val noNewlines = InputFilter { source, _, _, _, _, _ -> source.replace(Regex("[\\r\\n]+"), " ") }

    private val ui = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() { refresh(); ui.postDelayed(this, 1000) }
    }

    /** Apps whose card isn't built yet, in the order they are shown, with the position that picks their color. */
    private val waiting = ArrayDeque<IndexedValue<AppDef>>()
    /** Builds the cards in short slices: all at once, a slow phone stops responding for seconds. */
    private val buildCards = object : Runnable {
        override fun run() {
            val until = SystemClock.uptimeMillis() + BUILD_SLICE_MS
            do addNextCard() while (waiting.isNotEmpty() && SystemClock.uptimeMillis() < until)
            if (waiting.isEmpty()) refresh() else ui.postDelayed(this, BUILD_PAUSE_MS)
        }
    }

    companion object {
        /** Enough to fill a phone's screen. */
        private const val FIRST_CARDS = 5
        private const val BUILD_SLICE_MS = 30L
        private const val BUILD_PAUSE_MS = 8L
        private const val CLEAR_TEXT =
            "Its settings, accounts and database are deleted and it starts like a fresh install."
        private const val SHA1_LENGTH = 40
        private const val PICK_PLUGIN_JAR = 76

        /** What the plugin picker accepts: a jar, a provider that calls it octet-stream, or anything. */
        private val PLUGIN_MIME_TYPES =
            arrayOf("application/java-archive", "application/octet-stream", "*/*")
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
        val startsAfter: TextView,
        val setupRow: View,
        val install: UiButton,
        val open: UiButton,
        val setupLogin: UiButton,
        val turnOn: UiButton,
        val update: UiButton,
        val manage: UiButton,
        var stage: AppLibraryCore.Stage? = null,
        var updateVisualKey: String = "",
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val paths = Paths(this)
        LogStore.setMemoryOnly(Config(this).memoryOnlyLogs)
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
        val prefs = getSharedPreferences("apps", MODE_PRIVATE)
        filter = AppLibraryCore.Filter.of(prefs.getString("filter", null))
        val filters = AppLibraryCore.Filter.values()
        val labels = listOf(R.string.apps_filter_all, R.string.apps_filter_running, R.string.apps_filter_installed)
        val seg = design.segmented(labels.map { getString(it) }, filter.ordinal) {
            filter = filters[it]
            prefs.edit().putString("filter", filter.key).apply()
            shown = emptyList()
            refresh()
        }
        // Each segment starts at its own label's width, so long translations fit a narrow phone.
        for (i in 0 until seg.view.childCount) seg.view.getChildAt(i).layoutParams.width = -2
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
        val showAll = { seg.select(AppLibraryCore.Filter.ALL.ordinal, notify = true) }
        emptyInstalled = design.state(Icon.Apps, getString(R.string.apps_empty_installed_title),
            getString(R.string.apps_empty_installed_body), getString(R.string.apps_show_all), action = showAll)
        emptyRunning = design.state(Icon.Apps, getString(R.string.apps_empty_running_title),
            getString(R.string.apps_empty_running_body), getString(R.string.apps_show_all), action = showAll)
        for (v in listOf(emptyInstalled, emptyRunning)) {
            v.visibility = View.GONE
            page.addView(v)
        }
        list = design.column()
        page.addView(list)
        val running = ServerService.supervisor?.daemons.orEmpty().associateBy { it.spec.name }
        waiting += apps.catalog.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }).withIndex()
            .sortedBy { (_, app) -> stageOf(app, apps.isInstalled(app), running) }
        repeat(FIRST_CARDS) { addNextCard() }
        ui.post(buildCards)
        if (savedInstanceState == null) design.enter(page)
    }

    override fun onResumeUnlocked() {
        applyPendingIfAllowed()
        shown = emptyList()
        // Its first step reads the package database, which is too slow for the main thread.
        val app = applicationContext
        Thread({ runCatching { AppUpdates.maybeCheckAsync(app, force = false) } }, "apps-update-check").start()
        ui.removeCallbacks(tick); ui.post(tick)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        if (requestCode == Storage.REQUEST_CODE) applyPendingIfAllowed()
    }

    override fun onPause() {
        ui.removeCallbacks(tick)
        super.onPause()
    }

    override fun onDestroy() {
        ui.removeCallbacks(buildCards)
        super.onDestroy()
    }

    /** Hidden until the next [refresh] fills it in. */
    private fun addNextCard() {
        val (index, app) = waiting.removeFirstOrNull() ?: return
        list.addView(card(app, index).apply { visibility = View.GONE })
    }

    private fun stageOf(app: AppDef, installed: Boolean, running: Map<String, Supervisor.Daemon>) =
        AppLibraryCore.stage(installed, cfg.isDisabled(app.id),
            SupervisorCore.aggregateAppState(apps.activeServiceNames(app, cfg, alpine).map { running[it]?.state?.name?.lowercase() }))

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
        words.addView(design.text(if (app.custom && app.port == 0) "" else if (app.custom) "Port ${app.port}" else "Port ${app.port} · ${app.size}", TypeStyle.BodySmall, p.onSurfaceVariant), design.lp(top = 2))
        head.addView(words, design.lp(0, -2, 1f))
        val pill = design.pill()
        head.addView(pill.view, design.lp(-2, -2, start = Space.SM))
        box.addView(head)

        val description = when (app.id) {
            "mosquitto" -> getString(R.string.apps_mosquitto_description)
            "postgresql" -> getString(R.string.apps_postgresql_description)
            "filex" -> getString(R.string.apps_filex_description)
            "minecraft" -> getString(R.string.apps_minecraft_description)
            "n8n" -> getString(R.string.apps_n8n_description)
            "node-red" -> getString(R.string.apps_node_red_description)
            "romm" -> getString(R.string.apps_romm_description)
            "fireshare" -> getString(R.string.apps_fireshare_description)
            "opentubex-sync" -> getString(R.string.apps_opentubex_sync_description)
            "ytptube" -> getString(R.string.apps_ytptube_description)
            "opencode" -> getString(R.string.apps_opencode_description)
            "brightbean" -> getString(R.string.apps_brightbean_description)
            "holyarrs" -> getString(R.string.apps_holyarrs_description)
            "mongodb" -> getString(R.string.apps_mongodb_description)
            else -> if (app.custom) app.description else appDescription(app).substringBefore(". ").let { if (it.endsWith('.')) it else "$it." }
        }
        if (description.isNotEmpty()) box.addView(design.text(description, TypeStyle.BodyMedium, p.onSurfaceVariant),
            design.lp(top = Space.SM))
        if (app.custom) box.addView(design.text(getString(R.string.apps_custom_not_isolated), TypeStyle.BodySmall, p.onSurfaceVariant),
            design.lp(top = Space.XS))
        ModuleResources.of(this, app.id)?.let { resources ->
            box.addView(design.text(resources.summary, TypeStyle.BodySmall, p.onSurfaceVariant).apply {
                maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                tooltipText = resources.summary
            }, design.lp(top = Space.XS))
        }
        val startsAfter = design.text("", TypeStyle.BodySmall, p.onSurfaceVariant).apply { visibility = View.GONE }
        box.addView(startsAfter, design.lp(top = Space.XS))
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

        val setupRow = design.column().apply { visibility = View.GONE }
        setupRow.addView(design.text(getString(R.string.apps_setup_notice, app.name), TypeStyle.BodySmall).apply {
            setPadding(design.dp(Space.MD), design.dp(Space.SM + 2), design.dp(Space.MD), design.dp(Space.SM + 2))
            background = design.shape(design.containerOf(Tone.Warning), Shape.MD)
            setTextColor(design.onContainerOf(Tone.Warning))
        })
        setupRow.addView(design.button(getString(R.string.apps_setup_notice_dismiss), ButtonKind.Text, compact = true) {
            SetupNoticeCore.dismiss(apps.dataDir(app))
            refresh()
        }, design.lp(-2, -2))
        box.addView(setupRow, design.lp(top = Space.SM))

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
        cards += Card(app, box, pill, notice, progress, storageRow, storage, startsAfter, setupRow, install, open, setupLogin, turnOn, update, manage)
        return box
    }

    private fun applyFilter() {
        val entries = cards.map { AppLibraryCore.Entry(it.app.id, it.app.name, it.stage ?: return) }
        shown = AppLibraryCore.arrange(shown, entries, filter)
        val byId = cards.associateBy { it.app.id }
        // Only a card that is out of place is moved, so a refresh leaves focus and scroll alone.
        shown.forEachIndexed { i, id ->
            val view = byId.getValue(id).view
            if (list.getChildAt(i) !== view) {
                list.removeView(view)
                list.addView(view, i)
            }
        }
        val onScreen = shown.toHashSet()
        for (c in cards) {
            c.view.setVisibleIfChanged(c.app.id in onScreen && AppLibraryCore.matches(c.app.name, c.app.id, query))
        }
        val nothing = waiting.isEmpty() && cards.none { it.view.visibility == View.VISIBLE }
        emptyInstalled.setVisibleIfChanged(query.isEmpty() && filter == AppLibraryCore.Filter.INSTALLED && nothing)
        emptyRunning.setVisibleIfChanged(query.isEmpty() && filter == AppLibraryCore.Filter.RUNNING && nothing)
        noMatches.setVisibleIfChanged(query.isNotEmpty() && nothing)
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
            val activeServices = apps.activeServiceNames(app, cfg, alpine)
            val d = activeServices.mapNotNull { running[it] }.maxByOrNull { it.state.severity() }
                ?.takeIf { activeServices.all { n -> running.containsKey(n) } }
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
            c.setupRow.setVisibleIfChanged(SetupNoticeCore.visible(app.setupNotice, installed, apps.dataDir(app)))
            c.storageRow?.setVisibleIfChanged(installed)
            val waitsFor = if (installed) (app.after + cfg.startAfter(app.id)).distinct().filter { it != app.id }
                .mapNotNull { id -> apps.catalog.firstOrNull { it.id == id }?.name } else emptyList()
            c.startsAfter.setTextIfChanged(if (waitsFor.isEmpty()) "" else getString(R.string.apps_starts_after, waitsFor.joinToString(", ")))
            c.startsAfter.setVisibleIfChanged(waitsFor.isNotEmpty())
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
            c.stage = stageOf(app, installed, running)
        }
        applyFilter()
        val checkingSuffix = if (AppUpdates.checking) " · Checking for updates…" else ""
        subtitle?.setTextIfChanged("$installedCount installed · ${cards.size + waiting.size} in the library$checkingSuffix")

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
                // A download or package install that reports how far it is shows a determinate bar and
                // "Downloading AdGuard Home · 12.4 MB / 31.0 MB"; anything else keeps the indeterminate bar and the last log line.
                val progress = Jobs.progress
                job.set(Tone.Primary, Icon.Download, "$title…", progress?.let(::progressText) ?: last ?: "Starting…")
                jobProgress.fraction = progress?.fraction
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

    /** "Downloading AdGuard Home · 12.4 MB / 31.0 MB", "Installing packages · 40%"; sizes follow the screen's language. */
    private fun progressText(p: JobProgressCore.Progress): String {
        val subject = p.subject
        val label = when (p.phase) {
            JobProgressCore.PHASE_PACKAGES_DOWNLOAD -> getString(R.string.job_progress_packages_download)
            JobProgressCore.PHASE_PACKAGES_INSTALL -> getString(R.string.job_progress_packages_install)
            JobProgressCore.PHASE_COPY -> if (subject != null) getString(R.string.job_progress_copy, subject) else getString(R.string.job_progress_copy_plain)
            else -> if (subject != null) getString(R.string.job_progress_download, subject) else getString(R.string.job_progress_download_plain)
        }
        val detail = when {
            p.unit == JobProgressCore.UNIT_BYTES -> {
                val (done, total) = JobProgressCore.formatPair(p.done, p.total, resources.configuration.locales[0])
                if (total != null) getString(R.string.job_progress_pair, done, total) else done
            }
            else -> p.percent?.let { getString(R.string.job_progress_percent, it) }
        }
        return if (detail == null) label else getString(R.string.job_progress_line, label, detail)
    }

    private fun setDisabled(app: AppDef, off: Boolean) {
        if (!cfg.setInstalledModuleDisabled(app.id, off) { apps.isInstalled(app) }) return
        if (ServerService.running) ServerService.reconcile(this)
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

    /**
     * The first apk update on a phone still on an older Alpine release moves it to this build's
     * release and upgrades every package. Asks first (instead of the usual update question) and
     * returns true when it did; [go] runs only after the user agrees.
     */
    private fun confirmAlpineMove(targets: List<AppDef>, go: () -> Unit): Boolean {
        if (!AlpineBranchCore.confirmationRequired(alpine.migrationPending(), targets.map { it.update.kind }, false)) return false
        val to = AlpineBranchCore.TARGET
        val jumps = AlpineBranchCore.bigJumps(apps.installed().map { it.id }).map {
            when (it) {
                "jellyfin" -> getString(R.string.apps_alpine_move_jump_jellyfin)
                "adguard" -> getString(R.string.apps_alpine_move_jump_adguard)
                else -> getString(R.string.apps_alpine_move_jump_ffmpeg)
            }
        }
        val message = buildString {
            append(getString(R.string.apps_alpine_move_body, to))
            if (jumps.isNotEmpty()) append("\n\n").append(getString(R.string.apps_alpine_move_heading)).append(jumps.joinToString("") { "\n• $it" })
            append("\n\n").append(getString(R.string.apps_alpine_move_backup))
        }
        design.confirm(getString(R.string.apps_alpine_move_title, to), message, getString(R.string.apps_alpine_move_confirm, to)) { go() }
        return true
    }

    private fun confirmUpdateAll() {
        if (Jobs.running) return
        val eligible = AppUpdates.eligibleApps(this, apps, alpine)
        if (eligible.isEmpty()) return
        if (confirmAlpineMove(eligible) {
            ServerService.updateAll(this, eligible.map { it.id })
            design.snackbar("Updating ${eligible.size} app${if (eligible.size == 1) "" else "s"}…")
            refresh()
        }) return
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
        when (app.id) {
            "navidrome" -> getString(R.string.module_navidrome_description)
            "audiobookshelf" -> getString(R.string.module_audiobookshelf_description)
            else -> app.description
        }

    private fun storageLabel(app: AppDef): String? =
        when (app.id) {
            "navidrome" -> getString(R.string.module_navidrome_library)
            "audiobookshelf" -> getString(R.string.module_audiobookshelf_library)
            else -> app.storageLabel
        }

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
        if (confirmAlpineMove(listOf(app)) {
            ServerService.update(this, app)
            design.snackbar("Updating ${app.name}…")
        }) return
        design.confirm("Update ${app.name}?", "Downloads the newest version. Its settings and data are kept; it restarts when the update is done.",
            "Update") {
            ServerService.update(this, app)
            design.snackbar("Updating ${app.name}…")
        }
    }

    /** Engram Cloud server, Tailscale private access, allowed projects, local autosync, and credentials. */
    private fun engramCloudRows(app: AppDef, s: MobileUi.Sheet, g: MobileUi.GroupLayout) {
        val paths = Paths(this)
        fun dns() = if (cfg.tailscaleEnabled && EngramCloudCore.tailnetOn(cfg.tailscaleAppRoutes)) {
            Tailscale(paths, cfg).status().optString("dnsName").takeIf { it.isNotBlank() }
        } else null
        lateinit var syncRows: (Boolean) -> Unit

        val cloudRow = design.switchRow(
            Icon.Cloud,
            getString(R.string.engram_cloud_row),
            getString(R.string.engram_cloud_row_supporting),
            cfg.engramCloudEnabled,
        ) { on ->
            syncRows(true)
            if (!on) {
                cfg.engramCloudEnabled = false
                cfg.engramCloudLocalAutosync = false
                Thread({
                    EngramCloud.clearTailscaleRoute(paths, cfg)
                    ServerService.reconcile(applicationContext)
                    ui.post {
                        if (isFinishing || isDestroyed) return@post
                        syncRows(false)
                        design.snackbar(getString(R.string.engram_cloud_disabled), host = s.frame)
                    }
                }, "app-engram-cloud").apply { isDaemon = true; start() }
            } else {
                Thread({
                    cfg.engramCloudEnabled = true
                    val ready = EngramCloud.ensureSecrets(apps, app) != null
                    // Record the shared server on this explicit toggle, never from status polling.
                    if (EngramCloud.postgresMode(apps, cfg, alpine, app) == EngramCloudCore.PostgresMode.SHARED) {
                        EngramCloud.markSharedPostgres(apps, app)
                    }
                    ServerService.reconcile(applicationContext)
                    ui.post {
                        if (isFinishing || isDestroyed) return@post
                        syncRows(false)
                        design.snackbar(getString(if (ready) R.string.engram_cloud_enabled else R.string.engram_cloud_secrets_unavailable), host = s.frame)
                    }
                }, "app-engram-cloud-enable").apply { isDaemon = true; start() }
            }
        }

        val tailscaleRow = design.switchRow(
            Icon.Globe,
            "Tailscale",
            getString(R.string.engram_cloud_tailscale_supporting),
            cfg.engramCloudEnabled && EngramCloudCore.tailnetOn(cfg.tailscaleAppRoutes),
        ) { on ->
            syncRows(true)
            Thread({
                val err = EngramCloud.setTailscale(paths, cfg, on)
                ui.post {
                    if (isFinishing || isDestroyed) return@post
                    syncRows(false)
                    if (err != null) design.snackbar(err, host = s.frame)
                    else design.snackbar(
                        getString(if (on) R.string.engram_cloud_tailscale_enabled else R.string.engram_cloud_tailscale_disabled),
                        host = s.frame,
                    )
                }
            }, "app-engram-cloud-ts").apply { isDaemon = true; start() }
        }

        val projectsRow = design.listRow(
            Icon.Layers,
            getString(R.string.engram_cloud_projects_row),
            cfg.engramCloudAllowedProjects,
        ) {
            val ask = design.sheet(getString(R.string.engram_cloud_projects_row), getString(R.string.engram_cloud_projects_hint))
            val field = design.field(ask.body, getString(R.string.engram_cloud_projects_label), cfg.engramCloudAllowedProjects, hint = "test-sync")
            ask.body.addView(design.button(getString(R.string.common_save), ButtonKind.Filled) {
                val normalized = EngramCloudCore.normalizeAllowedProjects(field.value)
                if (normalized == null) return@button field.error(getString(R.string.engram_cloud_projects_invalid))
                cfg.engramCloudAllowedProjects = normalized
                ServerService.reconcile(this)
                ask.close()
                syncRows(false)
                design.snackbar(getString(R.string.engram_cloud_projects_saved), host = s.frame)
            }, design.lp(top = Space.LG))
            ask.show()
        }

        val autosyncRow = design.switchRow(
            Icon.Refresh,
            getString(R.string.engram_cloud_autosync_row),
            getString(R.string.engram_cloud_autosync_supporting),
            cfg.engramCloudEnabled && EngramCloudCore.tailnetOn(cfg.tailscaleAppRoutes) && cfg.engramCloudLocalAutosync,
        ) { on ->
            if (on && !EngramCloudCore.tailnetOn(cfg.tailscaleAppRoutes)) {
                syncRows(false)
                return@switchRow
            }
            cfg.engramCloudLocalAutosync = on
            if (on && !cfg.tailscaleProxy) cfg.tailscaleProxy = true
            ServerService.reconcile(this)
            syncRows(false)
            design.snackbar(
                getString(if (on) R.string.engram_cloud_autosync_enabled else R.string.engram_cloud_autosync_disabled),
                host = s.frame,
            )
        }

        val credsRow = design.listRow(
            Icon.Key,
            getString(R.string.engram_cloud_creds_row),
            getString(R.string.engram_cloud_creds_supporting),
        ) {
            Thread({
                val creds = EngramCloud.credentials(cfg, apps, app, dns())
                ui.post {
                    if (isFinishing || isDestroyed) return@post
                    fun showCreds(c: EngramCloudCore.Credentials) {
                        val cs = design.sheet(getString(R.string.engram_cloud_creds_row), getString(R.string.engram_cloud_creds_hint))
                        cs.body.addView(design.text(c.serverUrl, TypeStyle.BodyMedium).apply { setTextIsSelectable(true) }, design.lp(top = Space.SM))
                        cs.body.addView(design.button(getString(R.string.engram_cloud_copy_token), ButtonKind.Filled) {
                            design.copy(getString(R.string.engram_cloud_sync_token), c.cloudToken, sensitive = true, host = cs.frame)
                        }, design.lp(top = Space.MD))
                        cs.body.addView(design.button(getString(R.string.engram_cloud_copy_admin), ButtonKind.Tonal) {
                            design.copy(getString(R.string.engram_cloud_admin_token), c.adminToken, sensitive = true, host = cs.frame)
                        }, design.lp(top = Space.SM))
                        cs.body.addView(design.button(getString(R.string.engram_cloud_copy_setup), ButtonKind.Tonal) {
                            design.copy(getString(R.string.engram_cloud_setup_commands), c.cliSetup, sensitive = true, host = cs.frame)
                        }, design.lp(top = Space.SM))
                        if (c.tailscaleUrl != null) {
                            cs.body.addView(design.button(getString(R.string.engram_cloud_open_dashboard), ButtonKind.Outlined) {
                                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(c.dashboardUrl))) }
                            }, design.lp(top = Space.SM))
                        }
                        cs.body.addView(design.button(getString(R.string.engram_cloud_rotate_token), ButtonKind.Text) {
                            Thread({
                                val rotated = EngramCloud.rotateSecrets(apps, app, rotateAdmin = false) != null
                                if (rotated) ServerService.reconcile(applicationContext)
                                ui.post {
                                    if (isFinishing || isDestroyed) return@post
                                    cs.close()
                                    design.snackbar(getString(if (rotated) R.string.engram_cloud_rotated else R.string.engram_cloud_secrets_unavailable), host = s.frame)
                                }
                            }, "app-engram-cloud-rotate").apply { isDaemon = true; start() }
                        }, design.lp(top = Space.SM))
                        cs.show()
                    }
                    if (creds == null) design.snackbar(getString(R.string.engram_cloud_secrets_unavailable), host = s.frame)
                    else showCreds(creds)
                }
            }, "app-engram-cloud-creds").apply { isDaemon = true; start() }
        }

        syncRows = { busy ->
            val on = cfg.engramCloudEnabled
            val tsOn = on && EngramCloudCore.tailnetOn(cfg.tailscaleAppRoutes)
            cloudRow.checked = on
            cloudRow.setEnabled(!busy)
            tailscaleRow.checked = tsOn
            tailscaleRow.setEnabled(!busy && on)
            tailscaleRow.view.alpha = if (on) 1f else 0.5f
            projectsRow.setSupporting(cfg.engramCloudAllowedProjects)
            projectsRow.setEnabled(!busy && on)
            projectsRow.view.alpha = if (on) 1f else 0.5f
            autosyncRow.checked = on && tsOn && cfg.engramCloudLocalAutosync
            autosyncRow.setEnabled(!busy && on && tsOn)
            autosyncRow.view.alpha = if (on && tsOn) 1f else 0.5f
            credsRow.setVisible(on)
            credsRow.setEnabled(!busy && on)
        }
        syncRows(false)
        for (view in listOf(cloudRow.view, tailscaleRow.view, projectsRow.view, autosyncRow.view, credsRow.view)) g.item(view)
    }

    /** T3 Code's ways in, one switch each like on its dashboard card; Pair shows once there is an address to pair with. */
    private fun t3CodeRows(app: AppDef, s: MobileUi.Sheet, g: MobileUi.GroupLayout) {
        val paths = Paths(this)
        fun dns() = if (cfg.tailscaleEnabled && T3CodeCore.tailnetOn(cfg.tailscaleAppRoutes)) Tailscale(paths, cfg).status().optString("dnsName") else null
        var last = T3CodeCore.Status()
        lateinit var show: (T3CodeCore.Status?) -> Unit

        /** Runs [block] off the main thread with every switch locked, then shows where things really stand. */
        fun work(block: () -> T3CodeCore.Status, then: (T3CodeCore.Status) -> Unit = {}) {
            show(null)
            Thread({
                val st = runCatching(block).getOrElse { last.copy(error = it.message ?: it.javaClass.simpleName) }
                ui.post {
                    if (isFinishing || isDestroyed) return@post
                    show(st)
                    if (st.error != null) design.snackbar(st.error, host = s.frame) else then(st)
                }
            }, "app-t3code").apply { isDaemon = true; start() }
        }
        fun code(title: String, hint: String, code: String?, actions: MobileUi.Sheet.() -> Unit = {}) {
            val c = design.sheet(title, hint)
            if (code != null) c.body.addView(design.text(code, TypeStyle.HeadlineSmall).apply { setTextIsSelectable(true) }, design.lp(top = Space.MD))
            c.actions()
            c.show()
        }
        val pair = design.listRow(Icon.Key, getString(R.string.t3code_pair), getString(R.string.t3code_pair_supporting)) {
            work({ T3Code.createPairing(alpine, apps, app, dns()) }) { st ->
                val link = st.pairUrl ?: return@work
                code(getString(R.string.t3code_pair), getString(R.string.t3code_pair_hint), st.pairToken) {
                    body.addView(design.text(link.substringBefore("/pair"), TypeStyle.BodyMedium, p.onSurfaceVariant), design.lp(top = Space.SM))
                    body.addView(design.button(getString(R.string.t3code_copy_link), ButtonKind.Filled) {
                        design.copy(getString(R.string.t3code_link), link, sensitive = true, host = frame)
                    }, design.lp(top = Space.LG))
                }
            }
        }
        val tailscale = design.switchRow(Icon.Globe, "Tailscale", getString(R.string.t3code_tailscale_supporting), false) { on ->
            work({
                val prevProxy = cfg.tailscaleProxy
                val err = T3Code.setTailscale(paths, cfg, on)
                if (err == null && cfg.tailscaleProxy != prevProxy) ServerService.reconcile(applicationContext)
                err?.let { last.copy(error = it) } ?: last.copy(error = null)
            })
        }
        val push = design.switchRow(Icon.Bell, getString(R.string.t3code_push), getString(R.string.t3code_push_supporting), false) { on ->
            work({
                T3Code.setPush(alpine, apps, app, on, dns()) {
                    ServerService.reconcile(applicationContext, forceRestart = setOf(T3CodeCore.SERVICE_NAME))
                }
            }) { st ->
                val url = st.publishAuthUrl ?: return@work
                code(getString(R.string.t3code_push), getString(R.string.t3code_push_sign_in), st.publishAuthCode) {
                    body.addView(design.button(getString(R.string.t3code_open_sign_in), ButtonKind.Filled) {
                        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                    }, design.lp(top = Space.LG))
                }
            }
        }
        val connect = design.switchRow(Icon.Cloud, "T3 Connect", getString(R.string.t3code_connect_supporting), false) { on ->
            if (!on) return@switchRow work({ T3Code.setConnect(alpine, apps, app, null, dns()) })
            show(last)
            val ask = design.sheet("T3 Connect", getString(R.string.t3code_connect_hint))
            val field = design.field(ask.body, getString(R.string.t3code_email), "", hint = "you@example.com")
            ask.body.addView(design.button(getString(R.string.t3code_send), ButtonKind.Filled) {
                val email = T3CodeCore.normalizeEmail(field.value)
                if (email == null) return@button field.error(getString(R.string.t3code_email_invalid))
                ask.close()
                work({ T3Code.setConnect(alpine, apps, app, email, dns()) }) { st ->
                    if (st.requestCode != null) code(getString(R.string.t3code_approve), getString(R.string.t3code_approve_hint), st.requestCode)
                }
            }, design.lp(top = Space.LG))
            ask.show()
        }
        val tools = design.switchRow(Icon.Terminal, getString(R.string.t3code_agent_tools), getString(R.string.t3code_agent_tools_supporting), cfg.t3CodeAgentToolsEnabled) { on ->
            work({
                T3Code.setAgentTools(alpine, apps, app, cfg, on, dns()) {
                    ui.post { if (!isFinishing && !isDestroyed) show(last) }
                }
            })
        }
        show = { st ->
            if (st != null) last = st
            val ready = st != null
            val tailnet = T3CodeCore.tailnetOn(cfg.tailscaleAppRoutes)
            tailscale.checked = tailnet || !ready && tailscale.checked
            tailscale.setEnabled(ready)
            tailscale.row.setSupporting(getString(if (ready) R.string.t3code_tailscale_supporting else R.string.t3code_working))
            pair.setVisible(tailnet)
            pair.setEnabled(ready)
            if (ready) { push.checked = last.pushOn(); connect.checked = last.connectOn() }
            push.setEnabled(ready && tailnet && !last.connectOn() || ready && last.pushOn())
            connect.setEnabled(ready)
            val (toolsOn, toolsState, toolsError) = T3Code.agentToolsSnapshot(apps, app, cfg.t3CodeAgentToolsEnabled)
            tools.checked = toolsOn || !ready && tools.checked
            tools.setEnabled(ready)
            tools.row.setSupporting(
                when {
                    !ready -> getString(R.string.t3code_working)
                    !toolsOn -> getString(R.string.t3code_agent_tools_supporting)
                    toolsState == "installing" -> getString(R.string.t3code_agent_tools_installing)
                    toolsState == "error" && !toolsError.isNullOrBlank() -> getString(R.string.t3code_agent_tools_error, toolsError)
                    else -> getString(R.string.t3code_agent_tools_ready)
                },
            )
        }
        for (view in listOf(tailscale.view, pair.view, push.view, connect.view, tools.view)) g.item(view)
        val running = ServerService.supervisor?.daemons.orEmpty().any { it.spec.name == T3CodeCore.SERVICE_NAME && it.state == Supervisor.State.RUNNING }
        if (running) work({ T3Code.status(alpine, apps, app, dns()) })
        else {
            show(null)
            tailscale.row.setSupporting(getString(R.string.t3code_not_running))
            tools.row.setSupporting(getString(R.string.t3code_agent_tools_supporting))
        }
    }

    /** Less frequent and destructive actions for an installed app. */
    private fun manageSheet(app: AppDef) {
        val s = design.sheet(app.name, if (app.custom) (if (app.port > 0) "Port ${app.port}" else app.images["server"].orEmpty()) else "Port ${app.port} · ${app.size}")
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
                "navidrome" -> getString(R.string.module_navidrome_resources)
                "audiobookshelf" -> getString(R.string.module_audiobookshelf_resources)
                "mosquitto" -> getString(R.string.apps_mosquitto_resource_note)
                "postgresql" -> getString(R.string.apps_postgresql_resource_note)
                "filex" -> getString(R.string.apps_filex_resource_note)
                "minecraft" -> getString(R.string.apps_minecraft_resource_note)
                "n8n" -> getString(R.string.apps_n8n_resource_note)
                "node-red" -> getString(R.string.apps_node_red_resource_note)
                "romm" -> getString(R.string.apps_romm_resource_note)
                "fireshare" -> getString(R.string.apps_fireshare_resource_note)
                "opentubex-sync" -> getString(R.string.apps_opentubex_sync_resource_note)
                "ytptube" -> getString(R.string.apps_ytptube_resource_note)
                "opencode" -> getString(R.string.apps_opencode_resource_note)
                "brightbean" -> getString(R.string.apps_brightbean_resource_note)
                "holyarrs" -> getString(R.string.apps_holyarrs_resource_note)
                "mongodb" -> getString(R.string.apps_mongodb_resource_note)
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
        if (app.id == GentleShellCore.APP_ID) {
            fun applyGentleShellServer(serverOn: Boolean, phoneOn: Boolean, msgRes: Int) {
                cfg.gentleShellServerEnabled = serverOn
                cfg.gentleShellPhoneAccess = phoneOn
                cfg.editTailscaleAppRoutes(GentleShellCore::stripGenericTailscaleRoute)
                ServerService.reconcile(this)
                if (!(serverOn && phoneOn) && cfg.tailscaleEnabled) {
                    Thread({ Tailscale(Paths(this), cfg).apply() }, "homedroid-gs-tailscale").start()
                }
                design.snackbar(getString(msgRes))
            }
            val phoneRow = design.switchRow(
                Icon.Globe,
                getString(R.string.gentle_shell_phone_access_row),
                getString(R.string.gentle_shell_phone_access_row_supporting),
                cfg.gentleShellPhoneAccess,
            ) { on ->
                applyGentleShellServer(
                    cfg.gentleShellServerEnabled,
                    on,
                    if (on) R.string.gentle_shell_phone_access_enabled else R.string.gentle_shell_phone_access_disabled,
                )
            }
            phoneRow.view.isEnabled = cfg.gentleShellServerEnabled
            phoneRow.view.alpha = if (cfg.gentleShellServerEnabled) 1f else 0.5f
            val gss = design.switchRow(
                Icon.Server,
                getString(R.string.gentle_shell_server_row),
                getString(R.string.gentle_shell_server_row_supporting),
                cfg.gentleShellServerEnabled,
            ) { on ->
                phoneRow.view.isEnabled = on
                phoneRow.view.alpha = if (on) 1f else 0.5f
                applyGentleShellServer(
                    on,
                    cfg.gentleShellPhoneAccess,
                    if (on) R.string.gentle_shell_server_enabled else R.string.gentle_shell_server_disabled,
                )
            }
            g.item(gss.view)
            g.item(phoneRow.view)
        }
        if (app.id == EngramCloudCore.APP_ID) engramCloudRows(app, s, g)
        if (app.id == T3CodeCore.APP_ID) t3CodeRows(app, s, g)
        // Built inside the Minecraft branch, attached once the simple rows are in place.
        var advanced: LinearLayout? = null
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
            // The two decisions a first run makes stay at the top of the sheet, in the order it makes them.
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

            // Everything else hides behind one Advanced row, attached below the location row so the
            // simple rows keep the top of the sheet.
            val packName = MinecraftCore.resourcePackName(paper.resourcePack)
            val packSub = if (packName.isEmpty()) {
                getString(R.string.minecraft_pack_none)
            } else {
                getString(R.string.minecraft_pack_active, packName)
            }
            val advBody = design.group().apply { visibility = View.GONE }
            advBody.item(design.listRow(Icon.Cpu, getString(R.string.minecraft_performance_row),
                getString(R.string.minecraft_performance_row_supporting)) {
                s.close()
                minecraftPerformance(storageDir)
            }.view)
            advBody.item(design.listRow(Icon.Layers, getString(R.string.minecraft_pack_row), packSub) {
                s.close()
                minecraftResourcePack(storageDir)
            }.view)
            advBody.item(design.listRow(Icon.Plug, getString(R.string.minecraft_plugins_row),
                getString(R.string.minecraft_plugins_row_supporting)) {
                s.close()
                minecraftPlugins(app, storageDir)
            }.view)
            var advChevron: View? = null
            fun toggleAdvanced() {
                val open = advBody.visibility == View.GONE
                advBody.visibility = if (open) View.VISIBLE else View.GONE
                advChevron?.rotation = if (open) 90f else if (design.rtl) 180f else 0f
            }
            val advRow = design.listRow(Icon.Tune, getString(R.string.minecraft_advanced_row),
                getString(R.string.minecraft_advanced_row_supporting)) { toggleAdvanced() }
            advChevron = advRow.end.getChildAt(advRow.end.childCount - 1)
            val advGroup = design.group()
            advGroup.item(advRow.view)
            advGroup.addView(advBody, design.lp())
            advanced = advGroup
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
        advanced?.let { s.body.addView(it, design.lp()) }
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

    /** Total RAM as Android reports it, so the load estimate knows what kind of phone this is. */
    private fun lowRamPhone(): Boolean {
        lowRam?.let { return it }
        val memory = ActivityManager.MemoryInfo()
        getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
        val low = MinecraftCore.isLowRamPhone(memory.totalMem / (1024L * 1024L))
        lowRam = low
        return low
    }

    private fun profileLabel(profile: String) = when (profile) {
        MinecraftCore.PROFILE_LOW_RAM -> getString(R.string.minecraft_perf_profile_low_ram)
        MinecraftCore.PROFILE_BALANCED -> getString(R.string.minecraft_perf_profile_balanced)
        else -> getString(R.string.minecraft_perf_profile_custom)
    }

    private fun entityLabel(density: String) = when (density) {
        MinecraftCore.ENTITY_DENSITY_MINIMAL -> getString(R.string.minecraft_perf_entity_minimal)
        MinecraftCore.ENTITY_DENSITY_REDUCED -> getString(R.string.minecraft_perf_entity_reduced)
        else -> getString(R.string.minecraft_perf_entity_default)
    }

    private fun compressionLabel(threshold: Int) = if (threshold == MinecraftCore.NET_COMPRESSION_UNSET) {
        getString(R.string.minecraft_perf_compression_off)
    } else threshold.toString()

    private fun cpuLabel(tier: String) = when (tier) {
        "high" -> getString(R.string.minecraft_perf_cpu_high)
        "medium" -> getString(R.string.minecraft_perf_cpu_medium)
        else -> getString(R.string.minecraft_perf_cpu_low)
    }

    private fun tipLabel(tip: String) = when (tip) {
        "memory" -> R.string.minecraft_perf_tip_memory
        "nether" -> R.string.minecraft_perf_tip_nether
        else -> R.string.minecraft_perf_tip_view_distance
    }

    /** The live load meter: RAM and CPU bars, plus the tips that apply to this phone. */
    private inner class LoadMeter {
        val view = design.card(padding = Space.MD)
        private val ram = design.text("", TypeStyle.BodySmall, p.onSurfaceVariant)
        private val ramBar = LinearProgress(this@AppsActivity, p.secondaryContainer, p.primary)
        private val cpu = design.text("", TypeStyle.BodySmall, p.onSurfaceVariant)
        private val cpuBar = LinearProgress(this@AppsActivity, p.secondaryContainer, p.primary)
        private val tips = listOf("memory", "nether", "viewDistance").map { id ->
            id to design.text("", TypeStyle.BodySmall, p.onSurfaceVariant).apply { visibility = View.GONE }
        }

        init {
            view.addView(design.text(getString(R.string.minecraft_perf_load), TypeStyle.TitleSmall))
            view.addView(ram, design.lp(top = Space.SM))
            view.addView(ramBar, design.lp(top = Space.XS))
            view.addView(cpu, design.lp(top = Space.SM))
            view.addView(cpuBar, design.lp(top = Space.XS))
            for ((_, tip) in tips) view.addView(tip, design.lp(top = Space.SM))
        }

        fun show(state: MinecraftCore.State, lowRam: Boolean) {
            val load = MinecraftCore.estimateLoad(state, lowRam)
            ram.setTextIfChanged(getString(R.string.minecraft_perf_load_ram, load.estimatedMb))
            ramBar.fraction = load.estimatedMb / (MinecraftCore.MEMORY_MAX_MB + 512).toFloat()
            cpu.setTextIfChanged(getString(R.string.minecraft_perf_load_cpu, cpuLabel(load.cpuTier)))
            cpuBar.fraction = when (load.cpuTier) {
                "high" -> 0.9f
                "medium" -> 0.55f
                else -> 0.25f
            }
            for ((id, tip) in tips) {
                val on = id in load.tips
                tip.setVisibleIfChanged(on)
                if (on) tip.setTextIfChanged(getString(tipLabel(id)))
            }
        }
    }

    /**
     * Performance presets and the knobs behind them, with the load estimate updating as they
     * change. Each control writes only its own setting, so a manual change only makes the profile
     * "Custom" and never overwrites the other values.
     */
    private fun minecraftPerformance(storageDir: String?) {
        var paper = MinecraftCore.state(alpine.root, storageDir)
        val lowRam = lowRamPhone()
        val sheet = design.sheet(getString(R.string.minecraft_perf_title))
        val meter = LoadMeter()
        sheet.body.addView(meter.view)
        lateinit var profileRow: MobileUi.ListRow
        lateinit var viewDistanceRow: MobileUi.ListRow
        lateinit var simulationRow: MobileUi.ListRow
        lateinit var compressionRow: MobileUi.ListRow
        lateinit var entityRow: MobileUi.ListRow
        lateinit var netherRow: MobileUi.SwitchRow
        lateinit var gcRow: MobileUi.SwitchRow

        fun draw() {
            meter.show(paper, lowRam)
            profileRow.setSupporting("${profileLabel(paper.performanceProfile)} · ${getString(R.string.minecraft_perf_profile_supporting)}")
            viewDistanceRow.setValue(getString(R.string.minecraft_perf_view_distance_value, paper.viewDistance))
            simulationRow.setValue(getString(R.string.minecraft_perf_view_distance_value, paper.simulationDistance))
            compressionRow.setValue(compressionLabel(paper.networkCompressionThreshold))
            entityRow.setValue(entityLabel(paper.entityDensity))
            netherRow.set(paper.allowNether, animate = false)
            gcRow.set(paper.gcProfile == MinecraftCore.GC_PROFILE_LOW_RAM_G1GC, animate = false)
        }

        // Settings apply on the next start: baking a restart into every tap would interrupt players.
        fun save(change: () -> MinecraftCore.State): Boolean {
            val ok = try {
                paper = change()
                true
            } catch (e: IllegalArgumentException) {
                sheet.snackbar(e.message ?: getString(R.string.minecraft_settings_invalid))
                false
            }
            draw()
            return ok
        }

        val profiles = listOf(
            MinecraftCore.PROFILE_LOW_RAM,
            MinecraftCore.PROFILE_BALANCED,
            MinecraftCore.PROFILE_CUSTOM,
        )
        val group = design.group(sheet.body)
        profileRow = design.listRow(
            Icon.Tune,
            getString(R.string.minecraft_perf_profile),
            getString(R.string.minecraft_perf_profile_supporting),
            value = null,
        ) {
            design.choose(
                getString(R.string.minecraft_perf_profile),
                listOf(
                    getString(R.string.minecraft_perf_profile_low_ram) to getString(R.string.minecraft_perf_profile_low_ram_supporting),
                    getString(R.string.minecraft_perf_profile_balanced) to getString(R.string.minecraft_perf_profile_balanced_supporting),
                    getString(R.string.minecraft_perf_profile_custom) to getString(R.string.minecraft_perf_profile_custom_supporting),
                ),
                profiles.indexOf(paper.performanceProfile).coerceAtLeast(0),
            ) { i ->
                val chosen = profiles[i]
                if (chosen == MinecraftCore.PROFILE_CUSTOM) {
                    sheet.snackbar(getString(R.string.minecraft_perf_profile_custom_supporting))
                    return@choose
                }
                if (save { MinecraftCore.apply(alpine.root, storageDir, performanceProfile = chosen) }) {
                    sheet.snackbar(getString(R.string.minecraft_perf_profile_applied, profileLabel(chosen)))
                }
            }
        }
        group.item(profileRow.view)

        val viewSteps = (MinecraftCore.VIEW_DISTANCE_MIN..MinecraftCore.VIEW_DISTANCE_MAX).toList()
        viewDistanceRow = design.listRow(
            Icon.Globe,
            getString(R.string.minecraft_perf_view_distance),
            getString(R.string.minecraft_perf_view_distance_supporting),
            value = getString(R.string.minecraft_perf_view_distance_value, paper.viewDistance),
        ) {
            design.choose(
                getString(R.string.minecraft_perf_view_distance),
                viewSteps.map { getString(R.string.minecraft_perf_view_distance_value, it) to null },
                viewSteps.indexOf(paper.viewDistance).coerceAtLeast(0),
            ) { i -> save { MinecraftCore.apply(alpine.root, storageDir, viewDistance = viewSteps[i]) } }
        }
        group.item(viewDistanceRow.view)

        val simSteps = (MinecraftCore.SIMULATION_DISTANCE_MIN..MinecraftCore.SIMULATION_DISTANCE_MAX).toList()
        simulationRow = design.listRow(
            Icon.Cpu,
            getString(R.string.minecraft_perf_simulation_distance),
            getString(R.string.minecraft_perf_simulation_distance_supporting),
            value = getString(R.string.minecraft_perf_view_distance_value, paper.simulationDistance),
        ) {
            design.choose(
                getString(R.string.minecraft_perf_simulation_distance),
                simSteps.map { getString(R.string.minecraft_perf_view_distance_value, it) to null },
                simSteps.indexOf(paper.simulationDistance).coerceAtLeast(0),
            ) { i -> save { MinecraftCore.apply(alpine.root, storageDir, simulationDistance = simSteps[i]) } }
        }
        group.item(simulationRow.view)

        netherRow = design.switchRow(
            Icon.Layers,
            getString(R.string.minecraft_perf_allow_nether),
            getString(R.string.minecraft_perf_allow_nether_supporting),
            paper.allowNether,
        ) { on -> save { MinecraftCore.apply(alpine.root, storageDir, allowNether = on) } }
        group.item(netherRow.view)

        val compressionSteps = listOf(MinecraftCore.NET_COMPRESSION_UNSET, 64, 128, 256, 512, 1024)
        compressionRow = design.listRow(
            Icon.Network,
            getString(R.string.minecraft_perf_compression),
            getString(R.string.minecraft_perf_compression_supporting),
            value = compressionLabel(paper.networkCompressionThreshold),
        ) {
            design.choose(
                getString(R.string.minecraft_perf_compression),
                compressionSteps.map { compressionLabel(it) to null },
                compressionSteps.indexOfFirst { it >= paper.networkCompressionThreshold }.coerceAtLeast(0),
            ) { i ->
                save { MinecraftCore.apply(alpine.root, storageDir, networkCompressionThreshold = compressionSteps[i]) }
            }
        }
        group.item(compressionRow.view)

        gcRow = design.switchRow(
            Icon.Bolt,
            getString(R.string.minecraft_perf_gc),
            getString(R.string.minecraft_perf_gc_supporting),
            paper.gcProfile == MinecraftCore.GC_PROFILE_LOW_RAM_G1GC,
        ) { on ->
            save {
                MinecraftCore.apply(
                    alpine.root,
                    storageDir,
                    gcProfile = if (on) MinecraftCore.GC_PROFILE_LOW_RAM_G1GC else MinecraftCore.GC_PROFILE_DEFAULT,
                )
            }
        }
        group.item(gcRow.view)

        val densities = listOf(
            MinecraftCore.ENTITY_DENSITY_MINIMAL,
            MinecraftCore.ENTITY_DENSITY_REDUCED,
            MinecraftCore.ENTITY_DENSITY_DEFAULT,
        )
        entityRow = design.listRow(
            Icon.Nodes,
            getString(R.string.minecraft_perf_entity),
            getString(R.string.minecraft_perf_entity_supporting),
            value = entityLabel(paper.entityDensity),
        ) {
            design.choose(
                getString(R.string.minecraft_perf_entity),
                densities.map { entityLabel(it) to null },
                densities.indexOf(paper.entityDensity).coerceAtLeast(0),
            ) { i -> save { MinecraftCore.apply(alpine.root, storageDir, entityDensity = densities[i]) } }
        }
        group.item(entityRow.view)

        draw()
        sheet.done()
        sheet.show()
    }

    /** The pack the server hands to joining players; an untouched field keeps its value. */
    private fun minecraftResourcePack(storageDir: String?) {
        val paper = MinecraftCore.state(alpine.root, storageDir)
        val sheet = design.sheet(getString(R.string.minecraft_pack_title))
        // What players download right now, so a configured pack is obvious before anything is edited.
        val packName = MinecraftCore.resourcePackName(paper.resourcePack)
        if (packName.isEmpty()) {
            sheet.body.addView(
                design.text(getString(R.string.minecraft_pack_none), TypeStyle.BodySmall, p.onSurfaceVariant),
                design.lp(bottom = Space.MD),
            )
        } else {
            sheet.body.addView(
                design.pill(getString(R.string.minecraft_pack_active, packName), Tone.Success).view,
                design.lp(-2, -2, bottom = Space.MD),
            )
        }
        val url = design.field(
            sheet.body,
            getString(R.string.minecraft_pack_url),
            paper.resourcePack.orEmpty(),
            supporting = getString(R.string.minecraft_pack_url_supporting),
        )
        url.edit.filters = arrayOf(InputFilter.LengthFilter(MinecraftCore.RESOURCE_PACK_URL_MAX))
        val sha1 = design.field(
            sheet.body,
            getString(R.string.minecraft_pack_sha1),
            paper.resourcePackSha1.orEmpty(),
            supporting = getString(R.string.minecraft_pack_sha1_supporting),
        )
        sha1.edit.filters = arrayOf(InputFilter.LengthFilter(SHA1_LENGTH))
        val require = design.switchRow(
            Icon.Lock,
            getString(R.string.minecraft_pack_require),
            getString(R.string.minecraft_pack_require_supporting),
            paper.requireResourcePack,
        ) {}
        sheet.body.addView(require.view)
        val prompt = design.field(
            sheet.body,
            getString(R.string.minecraft_pack_prompt),
            paper.resourcePackPrompt.orEmpty(),
            supporting = getString(R.string.minecraft_pack_prompt_supporting),
        )
        prompt.edit.filters = arrayOf(InputFilter.LengthFilter(MinecraftCore.RESOURCE_PACK_PROMPT_MAX), noNewlines)
        // One tap drops the link, the checksum, the prompt and the requirement together.
        if (packName.isNotEmpty()) {
            val remove = design.listRow(
                Icon.Trash,
                getString(R.string.minecraft_pack_remove),
                packName,
                Trailing.None,
            ) {
                try {
                    MinecraftCore.apply(alpine.root, storageDir, resourcePack = "", requireResourcePack = false)
                } catch (e: IllegalArgumentException) {
                    sheet.snackbar(e.message ?: getString(R.string.minecraft_settings_invalid))
                    return@listRow
                }
                sheet.close()
                design.snackbar(getString(R.string.minecraft_pack_removed))
                refresh()
            }
            remove.title.setTextColor(p.error)
            sheet.body.addView(remove.view, design.lp(top = Space.MD))
        }
        sheet.actions(getString(R.string.minecraft_settings_save)) {
            val link = url.value.trim().takeIf { it != paper.resourcePack.orEmpty() }
            val checksum = sha1.value.trim().takeIf { it != paper.resourcePackSha1.orEmpty() }
            val required = require.checked.takeIf { it != paper.requireResourcePack }
            val message = prompt.value.replace(Regex("[\\r\\n]+"), " ").trim().takeIf { it != paper.resourcePackPrompt.orEmpty() }
            if (link == null && checksum == null && required == null && message == null) {
                sheet.close()
                design.snackbar(getString(R.string.minecraft_settings_unchanged))
                return@actions true
            }
            try {
                MinecraftCore.apply(
                    alpine.root,
                    storageDir,
                    resourcePack = link,
                    resourcePackSha1 = checksum,
                    requireResourcePack = required,
                    resourcePackPrompt = message,
                )
            } catch (e: IllegalArgumentException) {
                sheet.snackbar(e.message ?: getString(R.string.minecraft_settings_invalid))
                return@actions false
            }
            design.snackbar(getString(R.string.minecraft_pack_saved))
            refresh()
            true
        }
        sheet.show()
    }

    /**
     * The .jar plugins in the module's plugins folder, with a quick add and a remove on every row.
     * A toggle is the same rename a user would do by hand.
     */
    private fun minecraftPlugins(app: AppDef, storageDir: String?) {
        val sheet = design.sheet(getString(R.string.minecraft_plugins_title))
        sheet.body.addView(
            design.text(getString(R.string.minecraft_plugins_note), TypeStyle.BodyMedium, p.onSurfaceVariant),
            design.lp(bottom = Space.MD),
        )
        val list = design.column()
        sheet.body.addView(list)
        val empty = design.text(getString(R.string.minecraft_plugins_empty), TypeStyle.BodyMedium, p.onSurfaceVariant)
        sheet.body.addView(empty, design.lp(top = Space.SM))

        fun draw() {
            list.removeAllViews()
            val plugins = MinecraftCore.listPlugins(alpine.root, storageDir)
            empty.setVisibleIfChanged(plugins.isEmpty())
            for (plugin in plugins) {
                val action = getString(if (plugin.enabled) R.string.minecraft_plugin_disable else R.string.minecraft_plugin_enable)
                val row = design.listRow(
                    Icon.Plug,
                    plugin.name,
                    getString(R.string.minecraft_plugin_size, action, plugin.sizeBytes / 1024),
                    trailing = Trailing.None,
                ) {
                    val toggled = runCatching {
                        MinecraftCore.togglePlugin(alpine.root, storageDir, plugin.name, !plugin.enabled)
                    }
                    toggled.onFailure { e ->
                        sheet.snackbar(e.message ?: getString(R.string.minecraft_settings_invalid))
                    }
                    // Plugin changes apply on the next start, so warn while the server is up.
                    if (toggled.isSuccess && minecraftRunning(app)) {
                        sheet.snackbar(getString(R.string.minecraft_plugins_restart_running))
                    }
                    draw()
                }
                row.title.typeface = Typeface.MONOSPACE
                row.end.addView(
                    design.button(getString(R.string.minecraft_plugin_remove), ButtonKind.DangerText) {
                        design.confirm(
                            getString(R.string.minecraft_plugin_remove_title, plugin.name),
                            getString(R.string.minecraft_plugin_remove_message),
                            getString(R.string.minecraft_plugin_remove),
                            destructive = true,
                        ) {
                            val deleted = runCatching {
                                MinecraftCore.deletePlugin(alpine.root, storageDir, plugin.name)
                            }
                            deleted.onFailure { e ->
                                sheet.snackbar(e.message ?: getString(R.string.minecraft_settings_invalid))
                            }
                            deleted.onSuccess {
                                sheet.snackbar(getString(R.string.minecraft_plugin_removed, plugin.name))
                                draw()
                            }
                        }
                    },
                    design.lp(start = Space.XS),
                )
                list.addView(row.view)
            }
        }
        draw()
        val add = design.button(getString(R.string.minecraft_plugin_add), ButtonKind.Tonal, Icon.Plus) {
            pickPluginJar(app, storageDir) { draw() }
        }
        sheet.body.addView(add, design.lp(top = Space.MD))
        sheet.body.addView(
            design.text(getString(R.string.minecraft_plugin_add_supporting), TypeStyle.BodySmall, p.onSurfaceVariant),
            design.lp(top = Space.XS),
        )
        sheet.body.addView(
            design.text(getString(R.string.minecraft_plugins_restart_note), TypeStyle.BodySmall, p.onSurfaceVariant),
            design.lp(top = Space.MD),
        )
        sheet.done()
        sheet.show()
    }

    /** Whether any of [app]'s daemons is up, so a settings change can say a restart is needed. */
    private fun minecraftRunning(app: AppDef): Boolean =
        ServerService.supervisor?.daemons.orEmpty()
            .any { it.spec.name in app.serviceNames && it.state == Supervisor.State.RUNNING }

    /** Opens the system picker for a plugin `.jar`, accepting anything a provider calls a jar. */
    private fun pickPluginJar(app: AppDef, storageDir: String?, done: () -> Unit) {
        pluginPick = { uri -> savePluginJar(app, storageDir, uri, done) }
        try {
            startActivityForResult(
                Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/java-archive")
                    .putExtra(Intent.EXTRA_MIME_TYPES, PLUGIN_MIME_TYPES),
                PICK_PLUGIN_JAR,
            )
        } catch (_: Exception) {
            pluginPick = null
            design.snackbar(getString(R.string.minecraft_plugin_no_picker))
        }
    }

    /** Copies the picked `.jar` into the plugins folder off the main thread, then refreshes the sheet. */
    private fun savePluginJar(app: AppDef, storageDir: String?, uri: Uri, done: () -> Unit) {
        val name = (displayName(uri) ?: uri.lastPathSegment.orEmpty().substringAfterLast('/')).trim()
        if (!name.endsWith(".jar")) {
            design.snackbar(getString(R.string.minecraft_plugin_choose_jar))
            return
        }
        design.snackbar(getString(R.string.minecraft_plugin_adding, name))
        Thread({
            val result = runCatching {
                contentResolver.openInputStream(uri)?.use { stream ->
                    MinecraftCore.savePlugin(alpine.root, storageDir, name, stream)
                } ?: throw IllegalArgumentException(getString(R.string.minecraft_plugin_unreadable))
            }
            ui.post {
                if (isFinishing || isDestroyed) return@post
                result.onFailure { e ->
                    design.snackbar(e.message ?: getString(R.string.minecraft_plugin_add_failed))
                }
                result.onSuccess { plugin ->
                    design.snackbar(getString(R.string.minecraft_plugin_added, plugin.name))
                    done()
                    // A new jar loads on the next start, so warn while the server is up.
                    if (minecraftRunning(app)) design.snackbar(getString(R.string.minecraft_plugins_restart_running))
                }
            }
        }, "minecraft-plugin").apply { isDaemon = true; start() }
    }

    /** The file name the picker shows, or null when the provider does not offer one. */
    private fun displayName(uri: Uri): String? = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK_PLUGIN_JAR) return
        val then = pluginPick
        pluginPick = null
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null || then == null) return
        then(uri)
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
                design.disclose(DisclosureCore.Kind.STORAGE) { Storage.requestAccess(this) }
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
        if (ServerService.running) ServerService.reconcile(this)
        val sharing = apps.catalog.filter { it.storageKey == app.storageKey && it.id != app.id }.joinToString { it.name }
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
        apps.fileNotice(app, alpine.root)?.let { return it }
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
