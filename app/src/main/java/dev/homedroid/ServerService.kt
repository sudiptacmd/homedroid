package dev.homedroid

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Foreground service that owns the [Supervisor]. It holds a partial wakelock and a Wi-Fi lock
 * so the CPU and radio stay up with the screen off, and a multicast lock so SSDP and mDNS
 * discovery (Jellyfin, DLNA, cluster pairing) keeps working while the server runs.
 */
class ServerService : Service() {
    companion object {
        private const val ACTION_RESTART = "dev.homedroid.RESTART"
        private const val ACTION_INSTALL = "dev.homedroid.INSTALL"
        private const val ACTION_UNINSTALL = "dev.homedroid.UNINSTALL"
        private const val ACTION_CLEAR = "dev.homedroid.CLEAR"
        private const val ACTION_UPDATE = "dev.homedroid.UPDATE"
        private const val ACTION_UPDATE_ALL = "dev.homedroid.UPDATE_ALL"
        private const val ACTION_DEPLOY = "dev.homedroid.DEPLOY"
        private const val ACTION_UNDEPLOY = "dev.homedroid.UNDEPLOY"
        private const val ACTION_MINECRAFT_VERSION = "dev.homedroid.MINECRAFT_VERSION"
        private const val EXTRA_APP = "app"
        private const val EXTRA_APPS = "apps"
        private const val EXTRA_VERSION = "version"
        private const val EXTRA_DELETE_DATA = "deleteData"
        private const val EXTRA_DELETE_LIBRARY = "deleteLibrary"
        private const val EXTRA_DEPLOY = "deploy"
        private const val ACTION_MOVE = "dev.homedroid.MOVE"
        private const val EXTRA_KIND = "kind"
        private const val EXTRA_FROM = "from"
        private const val AUTO_DEPLOY_MINUTES = 5L
        // The auto-update schedule is checked once a minute; the interval itself is the user's.
        private const val AUTO_UPDATE_TICK_SECONDS = 60L
        private const val AUTO_UPDATE_CHECK_TIMEOUT_MS = 5 * 60_000L
        private const val AUTO_UPDATE_VERIFY_TIMEOUT_MS = 120_000L
        // A module that stays up this long after an update has really started, not just launched.
        private const val AUTO_UPDATE_STABLE_MS = 20_000L
        private const val CHANNEL = "server"
        private const val NOTIFICATION_ID = 1
        // Keep stop/start ordered even if Android creates a new service while the old one stops.
        private val worker = Executors.newSingleThreadExecutor()

        @Volatile
        var supervisor: Supervisor? = null
            private set

        val running get() = supervisor != null

        /** Includes startup/restarts, while the supervisor may be temporarily absent. */
        @Volatile var active = false
            private set

        fun start(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, ServerService::class.java))
        }

        fun restart(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, ServerService::class.java).setAction(ACTION_RESTART))
        }

        fun install(ctx: Context, app: AppDef) = startJob(ctx, ACTION_INSTALL, app)

        /** Brings [app] to the newest version: its Alpine packages, images and install script. Data is kept. */
        fun update(ctx: Context, app: AppDef) = startJob(ctx, ACTION_UPDATE, app)

        /** Updates each app in [ids] sequentially inside a single batched server restart. */
        fun updateAll(ctx: Context, ids: List<String>) {
            if (ids.isEmpty()) return
            ctx.startForegroundService(
                Intent(ctx, ServerService::class.java).setAction(ACTION_UPDATE_ALL)
                    .putStringArrayListExtra(EXTRA_APPS, ArrayList(ids))
            )
        }

        /** Removes [app]; with [deleteData] also its settings and database, with [deleteLibrary] its library. */
        fun uninstall(ctx: Context, app: AppDef, deleteData: Boolean = false, deleteLibrary: Boolean = false) =
            startJob(ctx, ACTION_UNINSTALL, app, deleteData, deleteLibrary)

        /** Resets [app] to a fresh install: settings and database go; the library only with [deleteLibrary]. */
        fun clearData(ctx: Context, app: AppDef, deleteLibrary: Boolean) =
            startJob(ctx, ACTION_CLEAR, app, true, deleteLibrary)

        private fun startJob(
            ctx: Context, action: String, app: AppDef, deleteData: Boolean = false, deleteLibrary: Boolean = false,
        ) {
            ctx.startForegroundService(
                Intent(ctx, ServerService::class.java).setAction(action).putExtra(EXTRA_APP, app.id)
                    .putExtra(EXTRA_DELETE_DATA, deleteData).putExtra(EXTRA_DELETE_LIBRARY, deleteLibrary)
            )
        }

        /** Takes over app or deployment [id] ([kind] "app" or "deploy") from cluster member [from]. */
        fun move(ctx: Context, kind: String, id: String, from: String, library: Boolean, removeSource: Boolean) {
            ctx.startForegroundService(
                Intent(ctx, ServerService::class.java).setAction(ACTION_MOVE).putExtra(EXTRA_KIND, kind)
                    .putExtra(EXTRA_APP, id).putExtra(EXTRA_FROM, from)
                    .putExtra(EXTRA_DELETE_LIBRARY, library).putExtra(EXTRA_DELETE_DATA, removeSource)
            )
        }

        @Volatile private var current: ServerService? = null

        /** Runs [block] on the job queue; null if the service is off. */
        fun submitJob(block: () -> Unit): java.util.concurrent.Future<*>? = submit(block)

        /** Runs [block] on the job queue and hands back its result; null if the service is off. */
        fun <T> submit(block: () -> T): java.util.concurrent.Future<T>? =
            current?.installer?.let { try { it.submit(block) } catch (_: java.util.concurrent.RejectedExecutionException) { null } }

        /** Queues a deploy of [id] whose error (or null) can be waited for; null if the service is off. */
        fun deployJob(id: String): java.util.concurrent.Future<String?>? = current?.let { s ->
            try { s.installer.submit<String?> { s.runDeployJob(id, true) } } catch (_: java.util.concurrent.RejectedExecutionException) { null }
        }

        fun deploy(ctx: Context, id: String) = startDeployJob(ctx, ACTION_DEPLOY, id)

        fun undeploy(ctx: Context, id: String) = startDeployJob(ctx, ACTION_UNDEPLOY, id)

        /** Installs Paper [version] with its required Java runtime and restarts Minecraft if enabled. */
        fun switchMinecraftVersion(ctx: Context, version: String) {
            ctx.startForegroundService(
                Intent(ctx, ServerService::class.java).setAction(ACTION_MINECRAFT_VERSION).putExtra(EXTRA_VERSION, version)
            )
        }

        private fun startDeployJob(ctx: Context, action: String, id: String) {
            ctx.startForegroundService(
                Intent(ctx, ServerService::class.java).setAction(action).putExtra(EXTRA_DEPLOY, id)
            )
        }

        fun syncAuthGates() {
            current?.dashboard?.syncDomainsAsync()
        }

        fun restartAppServices(app: AppDef) {
            val daemons = supervisor?.daemons ?: return
            app.serviceNames.mapNotNull { name -> daemons.firstOrNull { it.spec.name == name } }.lastOrNull()?.restart()
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, ServerService::class.java))
        }
    }

    @Volatile private var stopping = false
    private var ownedSupervisor: Supervisor? = null
    @Volatile private var autoUpdateBusy = false

    // App installs can take many minutes; they run beside the supervisor, one at a time.
    private val installer = Executors.newSingleThreadExecutor()
    private val scheduler = Executors.newSingleThreadScheduledExecutor()
    private var dashboard: Dashboard? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        active = true
        // Install and update output survives the app being killed or updated.
        Jobs.log.persistTo(java.io.File(Paths(this).logs, "jobs.log"))
        startInForeground()
        // Dock mode's "open when charging" listens for the charger while the server runs.
        DockLauncher.register(this)
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "homedroid:server")
            .apply { setReferenceCounted(false); acquire() }
        @Suppress("DEPRECATION")
        wifiLock = getSystemService(WifiManager::class.java)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "homedroid:server")
            .apply { setReferenceCounted(false); acquire() }
        // Without this, Wi-Fi drivers drop multicast and broadcast frames, so SSDP and mDNS
        // clients only find Jellyfin and other services intermittently.
        multicastLock = getSystemService(WifiManager::class.java)
            .createMulticastLock("homedroid:discovery")
            .apply { setReferenceCounted(false); acquire() }
        dashboard = Dashboard(this).also {
            try {
                it.start()
            } catch (e: java.io.IOException) {
                Jobs.line("dashboard could not start: ${e.message}")
            }
        }
        current = this
        worker.execute(::launch)
        scheduler.scheduleWithFixedDelay(::checkAutoDeploys, AUTO_DEPLOY_MINUTES, AUTO_DEPLOY_MINUTES, TimeUnit.MINUTES)
        // Optional and off by default; it only queues work when the user turned it on.
        scheduler.scheduleWithFixedDelay({ runCatching { autoUpdateTick() } }, AUTO_UPDATE_TICK_SECONDS, AUTO_UPDATE_TICK_SECONDS, TimeUnit.SECONDS)
        // Phones joining or leaving change the balancer's upstreams.
        scheduler.scheduleWithFixedDelay({ runCatching { DeployOps(this, Paths(this)).refreshBalancer() } }, 1, AUTO_DEPLOY_MINUTES, TimeUnit.MINUTES)
        // Home-screen widgets, if any are placed. A failure must not cancel the schedule.
        scheduler.scheduleWithFixedDelay({ runCatching { StatusWidget.refresh(this) } }, 5, 60, TimeUnit.SECONDS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_RESTART -> worker.execute { shutdown(); launch() }
            ACTION_INSTALL, ACTION_UNINSTALL, ACTION_CLEAR, ACTION_UPDATE -> {
                val id = intent.getStringExtra(EXTRA_APP)
                val action = intent.action!!
                val deleteData = intent.getBooleanExtra(EXTRA_DELETE_DATA, false)
                val deleteLibrary = intent.getBooleanExtra(EXTRA_DELETE_LIBRARY, false)
                installer.execute { runJob(id, action, deleteData, deleteLibrary) }
            }
            ACTION_UPDATE_ALL -> {
                val ids = intent.getStringArrayListExtra(EXTRA_APPS).orEmpty()
                installer.execute { runUpdateAllJob(ids) }
            }
            ACTION_MOVE -> {
                val id = intent.getStringExtra(EXTRA_APP) ?: return START_STICKY
                val from = intent.getStringExtra(EXTRA_FROM) ?: return START_STICKY
                // Reusing the extras: library to copy, and whether to remove it from the source.
                val library = intent.getBooleanExtra(EXTRA_DELETE_LIBRARY, false)
                val removeSource = intent.getBooleanExtra(EXTRA_DELETE_DATA, false)
                if (intent.getStringExtra(EXTRA_KIND) == "deploy") installer.execute { runMoveDeploy(id, from, removeSource) }
                else installer.execute { runMoveApp(id, from, library, removeSource) }
            }
            ACTION_DEPLOY, ACTION_UNDEPLOY -> {
                val id = intent.getStringExtra(EXTRA_DEPLOY)
                val deploy = intent.action == ACTION_DEPLOY
                installer.execute { runDeployJob(id, deploy) }
            }
            ACTION_MINECRAFT_VERSION -> {
                val version = intent.getStringExtra(EXTRA_VERSION) ?: return START_STICKY
                installer.execute { runMinecraftVersionJob(version) }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        DockLauncher.unregister(this)
        stopping = true
        active = false
        if (current === this) current = null
        installer.shutdownNow()
        scheduler.shutdownNow()
        worker.execute(::shutdown)
        CameraService.stop(this)
        dashboard?.stop()
        val app = applicationContext
        Thread({ runCatching { StatusWidget.refresh(app) } }, "widget").start()
        multicastLock?.release()
        wifiLock?.release()
        wakeLock?.release()
        super.onDestroy()
    }

    private fun launch() {
        if (stopping) return
        try {
            startSupervisor()
        } catch (e: Exception) {
            Jobs.line("Server startup failed: ${e.message ?: e.javaClass.simpleName}")
            stopSelf()
        }
    }

    private fun startSupervisor() {
        val paths = Paths(this).also { it.ensure() }
        val alpine = Alpine(this, paths)
        if (alpine.installed) {
            alpine.refresh()
            val apps = Apps(this, paths)
            for (app in apps.installed()) for (key in app.images.keys) {
                apps.imageDir(app, key).takeIf { it.isDirectory }?.let(alpine::prepareRootfs)
            }
        }
        alpine.refreshShellRc()
        val cfg = Config(this)
        val domainError = try {
            dashboard?.syncDomainsNow()
        } catch (e: Exception) {
            e.message ?: e.javaClass.simpleName
        }
        val gated = if (domainError != null && alpine.installed) {
            val apps = Apps(this, paths)
            val blocked = apps.installed()
                .filter { !cfg.isDisabled(it.id) && it.authSetup != null && !AppAuth.isLoginConfigured(apps, it) }
                .map { it.id }
                .toSet()
            if (blocked.isNotEmpty()) {
                Jobs.line("Skipping unconfigured apps while domain gate failed: $domainError")
            }
            blocked
        } else emptySet()
        val next = Supervisor(paths, Services.enabled(this, paths, cfg, skipAppIds = gated + PausedApps.snapshot()))
        if (stopping) return
        ownedSupervisor = next
        supervisor = next
        next.start()
        // tailscaled keeps its own state, but settings changed while it was off still need applying.
        if (cfg.tailscaleEnabled) Thread({ Tailscale(paths, cfg).apply() }, "tailscale-up").apply { isDaemon = true; start() }
    }

    /** Builds (and pipelines, and rolls out) or deletes deployment [id]; returns the error, or null. */
    private fun runDeployJob(id: String?, deploy: Boolean): String? {
        val paths = Paths(this)
        val deploys = Deploys(this, paths)
        val d = deploys.all().firstOrNull { it.id == id } ?: return "no deployment $id"
        val alpine = Alpine(this, paths)
        val ops = DeployOps(this, paths)
        Jobs.begin((if (deploy) "Deploying " else "Deleting ") + d.name)
        var error = try {
            if (deploy) {
                alpine.ensure(Jobs::line)
                val rev = if (d.source == "upload") ops.stageUpload(d) else ""
                val rc = alpine.run(deploys.buildScript(d), Jobs::line, deploys.buildEnv(d, rev))
                if (rc == 0) ops.runPipeline(d, "deploy") else "build exited with $rc"
            } else {
                deploys.remove(d.id)
                worker.submit { shutdown(); launch() }.get()
                deploys.removeFiles(d, alpine)
                null
            }
        } catch (e: Exception) {
            e.message ?: e.toString()
        }
        // A failed build or pipeline keeps the previous version running.
        if (deploy && error == null) {
            val running = supervisor?.daemons?.firstOrNull { it.spec.name == d.service }
            if (running != null) running.restart() else worker.execute { shutdown(); launch() }
            if (d.replicated) error = ops.rollout(d)
        }
        Jobs.finish(error)
        if (!deploy || d.balance != null) runCatching { ops.refreshBalancer() }
        return error
    }

    /** Redeploys auto-deploy apps whose branch has new commits. */
    private fun checkAutoDeploys() {
        if (Jobs.running) return
        val paths = Paths(this)
        val alpine = Alpine(this, paths)
        if (!alpine.installed) return
        val deploys = Deploys(this, paths)
        for (d in deploys.all().filter { it.autoDeploy }) {
            val head = StringBuilder()
            val rc = try {
                alpine.run(deploys.remoteHeadScript(), { head.append(it.trim()) }, deploys.buildEnv(d))
            } catch (_: Exception) {
                continue
            }
            val current = deploys.state(d, alpine).commit
            if (rc == 0 && head.length == 40 && head.toString() != current) {
                installer.execute { runDeployJob(d.id, true) }
            }
        }
    }

    /**
     * Optional auto-update: checks the user's schedule once a minute. The work itself waits for
     * the next interval and runs off this thread, and the updates are queued on [installer], so
     * polling the dashboard or starting a job is never held up by it.
     */
    private fun autoUpdateTick() {
        if (stopping || Jobs.running || autoUpdateBusy) return
        val cfg = Config(this)
        if (!cfg.autoUpdateEnabled) return
        val now = System.currentTimeMillis()
        if (!AutoUpdatesCore.due(cfg.autoUpdateLastCheckMs, now, cfg.autoUpdateIntervalMinutes)) return
        // Recorded before the work starts, so a phone that restarts often still keeps the schedule.
        cfg.autoUpdateLastCheckMs = now
        autoUpdateBusy = true
        Thread({ runAutoUpdateCycle() }, "auto-update").apply { isDaemon = true; start() }
    }

    /** Finds outdated modules, keeps the idle ones, and queues their update as one job. */
    private fun runAutoUpdateCycle() {
        try {
            val paths = Paths(this)
            if (!Alpine(this, paths).installed) return
            AppUpdates.maybeCheckAsync(this, force = true)
            // The online drivers check in the background; give them time before deciding.
            val deadline = System.currentTimeMillis() + AUTO_UPDATE_CHECK_TIMEOUT_MS
            while (AppUpdates.checking && System.currentTimeMillis() < deadline) Thread.sleep(1_000)
            if (Jobs.running) return
            val apps = Apps(this, paths)
            val alpine = Alpine(this, paths)
            val cfg = Config(this)
            // Switched-off modules keep their update waiting: the user turned them off for a reason.
            val outdated = apps.installed().filter {
                !cfg.isDisabled(it.id) && AppUpdates.statusFor(this, apps, alpine, it)?.eligible == true
            }
            if (outdated.isEmpty()) return
            val probes = outdated.associateWith(::probeIdle)
            val idle = probes.filterValues { it == AutoUpdatesCore.Probe.IDLE }.keys.toList()
            if (idle.isEmpty()) {
                val busy = probes.count { it.value == AutoUpdatesCore.Probe.BUSY }
                val unchecked = probes.size - busy
                Jobs.line("Auto-update: ${outdated.size} update(s) waiting · $busy in use" +
                    (if (unchecked > 0) ", $unchecked couldn't be checked" else ""))
                return
            }
            // Queued behind any running job; the schedule records this check, so it runs once.
            submit { runAutoUpdateJob(idle.map { it.id }) }
        } catch (e: Exception) {
            Jobs.line("Auto-update stopped: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            autoUpdateBusy = false
        }
    }

    /** Probes [app] on the job queue, so the probe never runs beside another proot command. */
    private fun probeIdle(app: AppDef): AutoUpdatesCore.Probe {
        val alpine = Alpine(this, Paths(this))
        val answer = submit { AutoUpdate.probe(alpine, app) } ?: return AutoUpdatesCore.Probe.UNKNOWN
        return try {
            answer.get(2, TimeUnit.MINUTES)
        } catch (e: Exception) {
            AutoUpdatesCore.Probe.UNKNOWN
        }
    }

    /**
     * Updates each of [ids] on its own, one module at a time: snapshot its settings and version,
     * stop only that module's services, update it, start it again and check it stays up. A module
     * that doesn't come back gets its snapshot restored. Every other service keeps running.
     */
    private fun runAutoUpdateJob(ids: List<String>) {
        val paths = Paths(this)
        val apps = Apps(this, paths)
        val alpine = Alpine(this, paths)
        val cfg = Config(this)
        val targets = ids.mapNotNull { id -> apps.catalog.firstOrNull { it.id == id } }
            .filter { apps.isInstalled(it) && !cfg.isDisabled(it.id) }
        if (targets.isEmpty()) return
        Jobs.begin("Auto-updating ${targets.size} module${if (targets.size == 1) "" else "s"}")
        val succeeded = mutableListOf<String>()
        val failed = mutableListOf<Pair<String, String>>()
        for ((index, app) in targets.withIndex()) {
            Jobs.step("Updating (${index + 1}/${targets.size}): ${app.name}")
            val error = try {
                autoUpdateApp(app, apps, alpine, paths, cfg)
            } catch (e: Exception) {
                e.message ?: e.toString()
            }
            if (error == null) {
                succeeded += app.name
                AppUpdates.invalidate(app.id)
            } else {
                Jobs.line("${app.name} failed: $error")
                failed += app.name to error
            }
        }
        Jobs.finish(AppUpdatesCore.formatBatchSummary(targets.size, succeeded, failed))
        AppUpdates.invalidate()
        AppUpdates.maybeCheckAsync(this, force = true)
    }

    /** Returns an error message, or null once [app] runs on the new version. */
    private fun autoUpdateApp(app: AppDef, apps: Apps, alpine: Alpine, paths: Paths, cfg: Config): String? {
        val status = AppUpdates.statusFor(this, apps, alpine, app) ?: return "its update status is unavailable"
        if (!status.eligible) return "it is up to date"
        // Snapshot and update with only this module's services stopped: its database is copied
        // while nothing writes to it, and every other service keeps running.
        var backup: File? = null
        val updateError = PausedApps.during(listOf(app.id)) {
            worker.submit { supervisor?.remove(app.serviceNames) }.get()
            try {
                val dir = AutoUpdate.snapshot(this, apps, alpine, cfg, app, status)
                backup = dir
                Jobs.line("Backed up ${app.name}'s settings and database (${AutoUpdatesCore.sizeLabel(AutoUpdate.size(dir))})")
                alpine.ensure(Jobs::line)
                if (app.update.kind == "apk") {
                    Jobs.line("Upgrading Alpine packages")
                    val rc = alpine.run("apk update && apk upgrade --no-cache", Jobs::line)
                    if (rc != 0) "apk upgrade exited with $rc" else installApp(app, apps, alpine, paths)
                } else {
                    installApp(app, apps, alpine, paths)
                }
            } catch (e: Exception) {
                e.message ?: e.toString()
            }
        }
        val snapshot = backup
        if (updateError == null && snapshot != null && restartAndVerify(app)) return null
        Jobs.line("${app.name} did not start" + if (updateError != null) " ($updateError)" else "")
        var restoreError: String? = null
        if (snapshot != null) {
            Jobs.step("Restoring ${app.name}'s backup")
            restoreError = PausedApps.during(listOf(app.id)) {
                worker.submit { supervisor?.remove(app.serviceNames) }.get()
                AutoUpdate.restore(apps, alpine, cfg, app, snapshot)
            }
            if (restoreError != null) Jobs.line("Couldn't restore ${app.name}'s settings: $restoreError")
        }
        // The module runs again on the new release with its old settings: an update can't be
        // downgraded on the phone, so a broken release stays visible as a restarting service.
        startAppServices(app)
        val reason = updateError ?: "it did not stay up after updating"
        return if (restoreError == null) reason else "$reason; its settings could not be restored"
    }

    /** Starts [app]'s services from fresh specs and waits for them to stay up. */
    private fun restartAndVerify(app: AppDef): Boolean {
        if (!Config(this).isDisabled(app.id)) worker.submit { startAppServicesNow(app) }.get()
        val names = app.serviceNames
        val deadline = System.currentTimeMillis() + AUTO_UPDATE_VERIFY_TIMEOUT_MS
        var upSince = 0L
        while (System.currentTimeMillis() < deadline) {
            val states = names.mapNotNull { name -> supervisor?.daemons?.firstOrNull { it.spec.name == name } }
                .map { it.state.name.lowercase() }
            val up = System.currentTimeMillis()
            when (AutoUpdatesCore.health(states, names.size)) {
                AutoUpdatesCore.Health.FAILED -> return false
                AutoUpdatesCore.Health.WAITING -> upSince = 0L
                AutoUpdatesCore.Health.RUNNING -> {
                    if (upSince == 0L) upSince = up
                    else if (up - upSince >= AUTO_UPDATE_STABLE_MS) return true
                }
            }
            Thread.sleep(1_000)
        }
        return false
    }

    private fun runJob(id: String?, action: String, deleteData: Boolean, deleteLibrary: Boolean) {
        val paths = Paths(this)
        val apps = Apps(this, paths)
        val app = apps.catalog.firstOrNull { it.id == id } ?: return
        val alpine = Alpine(this, paths)
        val install = action == ACTION_INSTALL
        Jobs.begin(
            when (action) {
                ACTION_INSTALL -> "Installing "
                ACTION_CLEAR -> "Clearing data of "
                ACTION_UPDATE -> "Updating "
                else -> "Removing "
            } + app.name
        )
        val error = try {
            if (action == ACTION_CLEAR) {
                if (!apps.isInstalled(app)) throw java.io.IOException("${app.name} isn't installed")
                withAppStopped(app) {
                    wipe(app, apps, alpine, deleteLibrary)
                    // Recreates the default settings the install script writes.
                    val rc = alpine.run(app.install, Jobs::line)
                    if (rc == 0) null else "install script exited with $rc"
                }
            } else if (action == ACTION_UPDATE) {
                if (!apps.isInstalled(app)) throw java.io.IOException("${app.name} isn't installed")
                // Stop it first: packages and images are replaced under it. It stays installed
                // throughout, even if the update fails half way or Android kills the app.
                withAppStopped(app) {
                    alpine.ensure(Jobs::line)
                    if (app.update.kind == "apk") {
                        Jobs.line("Upgrading Alpine packages")
                        val rc = alpine.run("apk update && apk upgrade --no-cache", Jobs::line)
                        if (rc != 0) throw java.io.IOException("apk upgrade exited with $rc")
                    }
                    installApp(app, apps, alpine, paths)
                }
            } else if (install) {
                installApp(app, apps, alpine, paths)
            } else {
                // Stop it before deleting its files.
                apps.markInstalled(app, false)
                worker.submit { shutdown(); launch() }.get()
                val rc = alpine.run(app.uninstall, Jobs::line)
                // Images are just programs; the app's data lives in appdata/ and is kept.
                for (key in app.images.keys) alpine.removeGuestHost(apps.imageDir(app, key))
                if (deleteData) wipe(app, apps, alpine, deleteLibrary)
                if (rc == 0) null else "uninstall script exited with $rc"
            }
        } catch (e: Exception) {
            e.message ?: e.toString()
        }
        Jobs.finish(error)
        if (apps.isInstalled(app)) {
            // A new app may need routes and a domain sync; an updated or cleared one only its own services.
            if (install) worker.execute { shutdown(); launch() }
            else if (action == ACTION_CLEAR || action == ACTION_UPDATE) startAppServices(app)
        }
        when (action) {
            ACTION_UPDATE -> {
                AppUpdates.invalidate()
                AppUpdates.maybeCheckAsync(this, force = true)
            }
            ACTION_INSTALL, ACTION_UNINSTALL, ACTION_CLEAR -> AppUpdates.invalidate(app.id)
        }
    }

    /**
     * Runs [block] with only [app]'s services stopped; the rest of the server keeps running.
     * [PausedApps] keeps a relaunch in the meantime from starting them again.
     */
    private fun <T> withAppStopped(app: AppDef, block: () -> T): T = PausedApps.during(listOf(app.id)) {
        worker.submit { supervisor?.remove(app.serviceNames) }.get()
        block()
    }

    /** Starts [app]'s services again after [withAppStopped], from fresh specs: an update can change them. */
    private fun startAppServices(app: AppDef) = worker.execute { startAppServicesNow(app) }

    /** The body of [startAppServices], for callers already on the worker thread that wait for it. */
    private fun startAppServicesNow(app: AppDef) {
        val sv = supervisor
        val paths = Paths(this)
        // The domain gate is worked out by a full launch, so leave unconfigured login apps to it.
        if (sv == null || (app.authSetup != null && !AppAuth.isLoginConfigured(Apps(this, paths), app))) {
            shutdown(); launch()
            return
        }
        val names = app.serviceNames.toSet()
        sv.add(Services.enabled(this, paths, Config(this), skipAppIds = PausedApps.snapshot()).filter { it.name in names })
    }

    private fun runMinecraftVersionJob(version: String) {
        val paths = Paths(this)
        val apps = Apps(this, paths)
        val app = apps.catalog.firstOrNull { it.id == "minecraft" } ?: return
        val alpine = Alpine(this, paths)
        Jobs.begin("Switching Minecraft to Paper $version")
        val error = try {
            if (!apps.isInstalled(app)) throw java.io.IOException("${app.name} isn't installed")
            Jobs.step("Resolving Paper $version")
            val build = MinecraftPaper.resolveLatestBuild(version)
            Jobs.line("Resolved Paper ${build.stamp} (Java ${build.javaMajor})")
            Jobs.step("Installing Java ${build.javaMajor} and Paper ${build.stamp}")
            alpine.ensure(Jobs::line)
            val rc = alpine.run(MinecraftCore.installBuildScript(build), Jobs::line)
            if (rc != 0) throw java.io.IOException("Paper install exited with $rc")
            null
        } catch (e: Exception) {
            e.message ?: e.toString()
        }
        Jobs.finish(error)
        if (error == null && apps.isInstalled(app) && !Config(this).isDisabled(app.id)) {
            supervisor?.daemons?.filter { it.spec.name in app.serviceNames }?.forEach { it.restart() }
        }
    }

    /** Updates [requestedIds] one by one, batching the supervisor stop/start around the whole run. */
    private fun runUpdateAllJob(requestedIds: List<String>) {
        val paths = Paths(this)
        val apps = Apps(this, paths)
        val requested = requestedIds.toSet()
        val targets = apps.installed().filter { it.id in requested }
        if (targets.isEmpty()) return
        val alpine = Alpine(this, paths)
        Jobs.begin("Updating ${targets.size} app${if (targets.size == 1) "" else "s"}")
        val succeeded = mutableListOf<String>()
        val failed = mutableListOf<Pair<String, String>>()
        // They stay installed throughout; only their services are held stopped.
        PausedApps.during(targets.map { it.id }) {
            try {
                worker.submit { shutdown(); launch() }.get()
                var apkUpgradeError: String? = null
                if (targets.any { it.update.kind == "apk" }) {
                    Jobs.line("Upgrading Alpine packages")
                    try {
                        alpine.ensure(Jobs::line)
                        val rc = alpine.run("apk update && apk upgrade --no-cache", Jobs::line)
                        if (rc != 0) apkUpgradeError = "apk upgrade exited with $rc"
                    } catch (e: Exception) {
                        apkUpgradeError = e.message ?: e.toString()
                    }
                }
                targets.forEachIndexed { index, app ->
                    Jobs.step("Updating (${index + 1}/${targets.size}): ${app.name}")
                    val err = if (app.update.kind == "apk" && apkUpgradeError != null) {
                        Jobs.line("Skipped ${app.name}: $apkUpgradeError")
                        apkUpgradeError
                    } else {
                        try {
                            installApp(app, apps, alpine, paths)
                        } catch (e: Exception) {
                            e.message ?: e.toString()
                        }
                    }
                    if (err == null) {
                        succeeded += app.name
                    } else {
                        Jobs.line("${app.name} failed: $err")
                        failed += app.name to err
                    }
                }
            } catch (e: Exception) {
                val msg = e.message ?: e.toString()
                for (app in targets) {
                    if (app.name !in succeeded && failed.none { it.first == app.name }) {
                        failed += app.name to msg
                    }
                }
            }
        }
        Jobs.finish(AppUpdatesCore.formatBatchSummary(targets.size, succeeded, failed))
        worker.execute { shutdown(); launch() }
        AppUpdates.invalidate()
        AppUpdates.maybeCheckAsync(this, force = true)
    }

    /** Pulls [app]'s images and runs its install script; returns an error, or null. */
    private fun installApp(app: AppDef, apps: Apps, alpine: Alpine, paths: Paths): String? {
        val arch = Oci.archFor(paths.libDir)
        if (app.arches.isNotEmpty() && arch !in app.arches) {
            throw java.io.IOException("${app.name} isn't available for this phone's CPU ($arch)")
        }
        alpine.ensure(Jobs::line)
        for ((key, ref) in app.images) {
            val dir = apps.imageDir(app, key)
            if (Oci.isUpToDate(dir, ref)) {
                Jobs.line("$ref already up to date")
            } else {
                Oci(arch, zstd = { input -> alpineZstdStream(alpine, input) }).pull(ref, dir, Jobs::line)
            }
            alpine.prepareRootfs(dir)
        }
        val rc = alpine.run(app.install, Jobs::line)
        if (rc == 0) apps.markInstalled(app, true)
        return if (rc == 0) null else "install script exited with $rc"
    }

    /** Streams a zstd-compressed layer through Alpine's `zstd -dc` without closing [input]. */
    private fun alpineZstdStream(alpine: Alpine, input: InputStream): InputStream {
        if (!File(alpine.root, "usr/bin/zstd").exists()) {
            val rc = alpine.run("apk add --no-cache zstd", Jobs::line)
            if (rc != 0) throw IOException("apk add zstd exited with $rc")
        }
        val pb = ProcessBuilder(alpine.command(listOf("/usr/bin/zstd", "-dc")))
            .directory(alpine.root)
        pb.environment().putAll(alpine.processEnv())
        val process = pb.start()
        val pumpError = AtomicReference<IOException?>(null)
        val pump = Thread({
            try {
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    process.outputStream.write(buf, 0, n)
                }
            } catch (e: IOException) {
                pumpError.set(e)
            } finally {
                runCatching { process.outputStream.close() }
            }
        }, "oci-zstd-in").apply { isDaemon = true; start() }
        val stderr = StringBuilder()
        val errReader = Thread({
            runCatching {
                val buf = ByteArray(1024)
                while (true) {
                    val n = process.errorStream.read(buf)
                    if (n < 0) break
                    if (stderr.length < 8192) stderr.append(String(buf, 0, n, Charsets.UTF_8))
                }
            }
        }, "oci-zstd-err").apply { isDaemon = true; start() }
        return object : FilterInputStream(process.inputStream) {
            private var closed = false
            override fun close() {
                if (closed) return
                closed = true
                // Drain trailing tar padding so zstd exits cleanly rather than hitting SIGPIPE.
                val discard = ByteArray(1 shl 14)
                runCatching { while (`in`.read(discard) >= 0) Unit }
                runCatching { super.close() }
                pump.join()
                errReader.join()
                val rc = process.waitFor()
                if (rc != 0) {
                    val detail = stderr.toString().trim()
                    throw IOException(if (detail.isEmpty()) "zstd exited with $rc" else "zstd exited with $rc: $detail")
                }
                pumpError.get()?.let { throw it }
            }
        }
    }

    private fun restartNow() = worker.submit { shutdown(); launch() }.get()

    /**
     * Takes over app [id] from cluster member [from]: installs it here if needed, turns it off
     * there, copies its data (and with [library] its library) straight from that phone, and
     * starts it here. If anything fails once it was turned off there, it's turned back on there.
     */
    private fun runMoveApp(id: String, from: String, library: Boolean, removeSource: Boolean) {
        val paths = Paths(this)
        val apps = Apps(this, paths)
        val app = apps.catalog.firstOrNull { it.id == id } ?: return
        val alpine = Alpine(this, paths)
        val cfg = Config(this)
        val cluster = Cluster.instance
        val src = cluster?.state?.peer(from)
        Jobs.begin("Moving ${app.name} from ${src?.name ?: "another phone"}")
        var stoppedThere = false
        val error = try {
            if (cluster == null || src == null) throw java.io.IOException("That phone left the cluster")
            fun call(method: String, path: String, body: org.json.JSONObject? = null): org.json.JSONObject {
                val (status, o) = cluster.peerJson(src, method, path, body)
                if (status != 200) throw java.io.IOException(o.optString("error", "${src.name} answered $status"))
                return o
            }
            val size = call("GET", "/api/modules/${app.id}/export?size=1&library=${if (library) 1 else 0}")
            val bytes = size.optLong("bytes")
            val libraryBytes = if (library) size.optLong("libraryBytes") else 0
            Jobs.line("${app.name} has ${mb(bytes)} of settings and data" + if (library) " and ${mb(libraryBytes)} in its library" else "")
            val room = paths.root.usableSpace - (256L shl 20)
            val libRoom = apps.libraryDir(app, cfg, alpine)?.let { generateSequence(it) { f -> f.parentFile }.firstOrNull(File::exists)?.usableSpace }
            if (bytes + (if (libRoom == null) libraryBytes else 0) > room) throw java.io.IOException("Not enough space here: needs ${mb(bytes)}, ${mb(room)} free")
            if (libRoom != null && libraryBytes > libRoom) throw java.io.IOException("Not enough space for the library here: needs ${mb(libraryBytes)}, ${mb(libRoom)} free")

            if (!apps.isInstalled(app)) {
                Jobs.line("Installing ${app.name} on this phone first")
                installApp(app, apps, alpine, paths)?.let { throw java.io.IOException(it) }
            }
            // Off here too, so the copy doesn't race the fresh install.
            cfg.setDisabled(app.id, true)
            restartNow()

            Jobs.line("Turning ${app.name} off on ${src.name}")
            call("POST", "/api/modules/${app.id}/disable")
            stoppedThere = true
            val deadline = System.currentTimeMillis() + 120_000
            while (true) {
                val m = call("GET", "/api/modules").getJSONArray("apps").let { a -> (0 until a.length()).map(a::getJSONObject) }.first { it.getString("id") == app.id }
                if (m.optString("state") == "stopped") break
                if (System.currentTimeMillis() > deadline) throw java.io.IOException("${app.name} didn't stop on ${src.name}")
                Thread.sleep(2000)
            }

            Jobs.line("Copying from ${src.name}…")
            val roots = apps.archiveRoots(app, cfg, alpine, library)
            // Replace this phone's settings and database; a library is merged, never emptied.
            for (p in app.data) alpine.removeGuest(p)
            val lib = apps.libraryDir(app, cfg, alpine)?.canonicalFile
            apps.dataDir(app).listFiles().orEmpty().filter { lib == null || it.canonicalFile != lib }.forEach(alpine::removeGuestHost)
            val total = bytes + libraryBytes
            var shown = 0L
            cluster.peerStream(src, "/api/modules/${app.id}/export?library=${if (library) 1 else 0}").use { res ->
                if (res.status != 200) throw java.io.IOException(try { org.json.JSONObject(res.text()).optString("error") } catch (_: Exception) { "" }.ifEmpty { "${src.name} answered ${res.status}" })
                AppArchive.read(roots, res.body) { done ->
                    if (done - shown >= maxOf(total / 20, 32L shl 20)) { shown = done; Jobs.line("  ${mb(done)} of ${mb(total)}") }
                }
            }
            Jobs.line("Copied ${mb(total)}")

            cfg.setDisabled(app.id, false)
            restartNow()
            Jobs.line("${app.name} now runs on this phone")
            if (removeSource) {
                // Never empty a library another app on that phone still uses.
                val deleteLibrary = library && (size.optJSONArray("sharedWith")?.length() ?: 0) == 0
                Jobs.line("Removing ${app.name} from ${src.name}" + if (library && !deleteLibrary) " (its library stays: other apps there use it)" else "")
                try { call("POST", "/api/modules/${app.id}/remove", org.json.JSONObject().put("deleteData", true).put("deleteLibrary", deleteLibrary)
                    // The user chose to move the library here, so the copy left behind may go.
                    .apply { if (deleteLibrary) put(LibraryDeleteCore.FIELD, LibraryDeleteCore.PHRASE) }) }
                catch (e: Exception) { Jobs.line("Couldn't remove it there: ${e.message}. Remove it from ${src.name}'s Modules page.") }
            }
            null
        } catch (e: Exception) {
            if (stoppedThere && cluster != null && src != null) {
                Jobs.line("Turning ${app.name} back on on ${src.name}")
                try { cluster.peerJson(src, "POST", "/api/modules/${app.id}/enable") } catch (_: Exception) {}
            }
            e.message ?: e.toString()
        }
        Jobs.finish(error)
    }

    /** Re-creates deployment [id] from cluster member [from] here (built from Git), then deletes it there. */
    private fun runMoveDeploy(id: String, from: String, removeSource: Boolean) {
        val paths = Paths(this)
        val cluster = Cluster.instance
        val src = cluster?.state?.peer(from)
        val created = try {
            if (cluster == null || src == null) throw java.io.IOException("That phone left the cluster")
            val (status, o) = cluster.peerJson(src, "GET", "/api/deploys/$id/config")
            if (status != 200) throw java.io.IOException(o.optString("error", "${src.name} answered $status"))
            if (o.optString("source") == "upload") throw java.io.IOException("Uploaded deployments can't be moved yet: create it here and upload the project")
            Deploys(this, paths).create(o, imported = true)
        } catch (e: Exception) {
            Jobs.begin("Moving deployment $id")
            Jobs.finish(e.message ?: e.toString())
            return
        }
        runDeployJob(created.id, true)
        if (Jobs.error == null && removeSource) {
            try { cluster!!.peerJson(src!!, "DELETE", "/api/deploys/$id") } catch (e: Exception) {
                Jobs.line("Couldn't delete it on ${src!!.name}: ${e.message}")
            }
            Jobs.line("${created.name} moved from ${src.name}")
        }
    }

    private fun mb(bytes: Long) = if (bytes >= 1L shl 30) "%.1f GB".format(bytes / 1073741824.0) else "${(bytes shr 20).coerceAtLeast(if (bytes > 0) 1 else 0)} MB"

    /**
     * Deletes [app]'s settings and database (in Alpine and in appdata/) and, with
     * [deleteLibrary], the contents of its library folder. The library folder itself stays, as
     * it may be one the user picked.
     */
    private fun wipe(app: AppDef, apps: Apps, alpine: Alpine, deleteLibrary: Boolean) {
        val library = apps.libraryDir(app, Config(this), alpine)?.canonicalFile
        for (p in app.data) {
            Jobs.line("Deleting $p")
            alpine.removeGuest(p)
        }
        apps.dataDir(app).listFiles().orEmpty()
            .filter { library == null || it.canonicalFile != library }
            .forEach {
                Jobs.line("Deleting ${it.name}")
                alpine.removeGuestHost(it)
            }
        if (deleteLibrary && library != null && library.isDirectory) {
            Jobs.line("Deleting everything in the library")
            library.listFiles().orEmpty().forEach(alpine::removeGuestHost)
        }
    }

    private fun shutdown() {
        val owned = ownedSupervisor ?: return
        try {
            owned.stop()
        } finally {
            ownedSupervisor = null
            if (supervisor === owned) supervisor = null
        }
    }

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Server", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Homedroid server running")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }
}
