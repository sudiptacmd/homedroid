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
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Foreground service that owns the [Supervisor]. It holds a partial wakelock and a Wi-Fi lock
 * so the CPU and radio stay up with the screen off, and a multicast lock so SSDP and mDNS
 * discovery (Jellyfin, DLNA, cluster pairing) keeps working while the server runs.
 */
class ServerService : Service() {
    companion object {
        private const val ACTION_RESTART = "dev.homedroid.RESTART"
        private const val ACTION_RECONCILE = "dev.homedroid.RECONCILE"
        private const val ACTION_INSTALL = "dev.homedroid.INSTALL"
        private const val ACTION_UNINSTALL = "dev.homedroid.UNINSTALL"
        private const val ACTION_CLEAR = "dev.homedroid.CLEAR"
        private const val ACTION_UPDATE = "dev.homedroid.UPDATE"
        private const val ACTION_UPDATE_ALL = "dev.homedroid.UPDATE_ALL"
        private const val ACTION_DEPLOY = "dev.homedroid.DEPLOY"
        private const val ACTION_UNDEPLOY = "dev.homedroid.UNDEPLOY"
        private const val ACTION_STACK_DEPLOY = "dev.homedroid.STACK_DEPLOY"
        private const val ACTION_STACK_REMOVE = "dev.homedroid.STACK_REMOVE"
        private const val EXTRA_STACK = "stack"
        private const val EXTRA_FORCE_PULL = "force_pull"
        private const val ACTION_MINECRAFT_VERSION = "dev.homedroid.MINECRAFT_VERSION"
        private const val ACTION_BACKUP = "dev.homedroid.BACKUP"
        private const val ACTION_RESTORE_BACKUP = "dev.homedroid.RESTORE_BACKUP"
        private const val EXTRA_FILE = "file"
        private const val EXTRA_SCHEDULED = "scheduled"
        private const val BACKUP_CHECK_SECONDS = 30L
        private const val EXTRA_APP = "app"
        private const val EXTRA_APPS = "apps"
        private const val EXTRA_SERVICES = "services"
        private const val EXTRA_VERSION = "version"
        private const val EXTRA_DELETE_DATA = "deleteData"
        private const val EXTRA_DELETE_LIBRARY = "deleteLibrary"
        private const val EXTRA_DEPLOY = "deploy"
        private const val ACTION_MOVE = "dev.homedroid.MOVE"
        private const val EXTRA_KIND = "kind"
        private const val EXTRA_FROM = "from"
        private const val AUTO_DEPLOY_MINUTES = 5L
        private const val CHANNEL = "server"
        private const val NOTIFICATION_ID = 1
        private const val STORAGE_CHANNEL = "storage"
        // Notification ids 1-3 belong to the server's own foreground notice, CameraService (2) and
        // Updater (2, 3, the latter cancelled by MainActivity at launch); the guards sit above
        // DockLauncher (4100) and BatteryGuard (4200) so none of them can overwrite another.
        private const val STORAGE_NOTIFICATION_ID = 4300
        private const val MEMORY_CHANNEL = "memory"
        private const val MEMORY_NOTIFICATION_ID = 4301
        private const val PANIC_STOP_NOTIFICATION_ID = 4302
        // Keep stop/start ordered even if Android creates a new service while the old one stops.
        @Volatile private var workerThread: Thread? = null
        private val worker = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "homedroid-server").also { workerThread = it }
        }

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

        /** Reconciles running daemons with current config; only added, removed, changed, or [forceRestart] daemons cycle. */
        fun reconcile(ctx: Context, forceRestart: Collection<String> = emptyList()) {
            val intent = Intent(ctx, ServerService::class.java).setAction(ACTION_RECONCILE)
            if (forceRestart.isNotEmpty()) intent.putStringArrayListExtra(EXTRA_SERVICES, ArrayList(forceRestart))
            ctx.startForegroundService(intent)
        }

        /**
         * Saves the "keep logs in memory only" setting and applies it without a full restart:
         * service and job logs follow [LogStore] at once, the shell startup file is rewritten
         * (new shells only), and a reconcile restarts just sshd (its session-log argument changes)
         * while Caddy reloads its access-log setting through its admin API.
         */
        fun applyLogStorage(ctx: Context, memoryOnly: Boolean) {
            val cfg = Config(ctx)
            LogStore.setMemoryOnly(memoryOnly)
            if (cfg.memoryOnlyLogs == memoryOnly) return
            cfg.memoryOnlyLogs = memoryOnly
            val app = ctx.applicationContext
            Thread({
                runCatching { Alpine(app, Paths(app)).refreshShellRc() }
                if (active) reconcile(app)
            }, "log-storage").apply { isDaemon = true; start() }
        }

        fun install(ctx: Context, app: AppDef, onlyIfIdle: Boolean = false) =
            startJob(ctx, ACTION_INSTALL, app, onlyIfIdle = onlyIfIdle)

        /** Brings [app] to the newest version: its Alpine packages, images and install script. Data is kept. */
        fun update(ctx: Context, app: AppDef, onlyIfIdle: Boolean = false) =
            startJob(ctx, ACTION_UPDATE, app, onlyIfIdle = onlyIfIdle)

        /** Updates each app in [ids] sequentially, pausing and restarting only the affected apps. */
        fun updateAll(ctx: Context, ids: List<String>, onlyIfIdle: Boolean = false): Boolean {
            if (ids.isEmpty()) return false
            return dispatchJob(ctx, Intent(ctx, ServerService::class.java).setAction(ACTION_UPDATE_ALL)
                .putStringArrayListExtra(EXTRA_APPS, ArrayList(ids)), onlyIfIdle)
        }

        /** Backs up modules [ids] now, as one job queued behind any install or update running. */
        fun backup(ctx: Context, ids: List<String>, scheduled: Boolean) {
            ctx.startForegroundService(
                Intent(ctx, ServerService::class.java).setAction(ACTION_BACKUP)
                    .putStringArrayListExtra(EXTRA_APPS, ArrayList(ids)).putExtra(EXTRA_SCHEDULED, scheduled)
            )
        }

        /** Restores module [id] from its backup file [file] (a name in its backup folder), as a job. */
        fun restoreBackup(ctx: Context, id: String, file: String) {
            ctx.startForegroundService(
                Intent(ctx, ServerService::class.java).setAction(ACTION_RESTORE_BACKUP).putExtra(EXTRA_APP, id).putExtra(EXTRA_FILE, file)
            )
        }

        /** Removes [app]; with [deleteData] also its settings and database, with [deleteLibrary] its library. */
        fun uninstall(
            ctx: Context, app: AppDef, deleteData: Boolean = false, deleteLibrary: Boolean = false,
            onlyIfIdle: Boolean = false,
        ) = startJob(ctx, ACTION_UNINSTALL, app, deleteData, deleteLibrary, onlyIfIdle)

        /** Resets [app] to a fresh install: settings and database go; the library only with [deleteLibrary]. */
        fun clearData(ctx: Context, app: AppDef, deleteLibrary: Boolean, onlyIfIdle: Boolean = false) =
            startJob(ctx, ACTION_CLEAR, app, true, deleteLibrary, onlyIfIdle)

        private fun startJob(
            ctx: Context, action: String, app: AppDef, deleteData: Boolean = false, deleteLibrary: Boolean = false,
            onlyIfIdle: Boolean = false,
        ) = dispatchJob(ctx, Intent(ctx, ServerService::class.java).setAction(action).putExtra(EXTRA_APP, app.id)
            .putExtra(EXTRA_DELETE_DATA, deleteData).putExtra(EXTRA_DELETE_LIBRARY, deleteLibrary), onlyIfIdle)

        /** Takes over app or deployment [id] ([kind] "app" or "deploy") from cluster member [from]. */
        fun move(ctx: Context, kind: String, id: String, from: String, library: Boolean, removeSource: Boolean) =
            dispatchJob(ctx, Intent(ctx, ServerService::class.java).setAction(ACTION_MOVE).putExtra(EXTRA_KIND, kind)
                .putExtra(EXTRA_APP, id).putExtra(EXTRA_FROM, from)
                .putExtra(EXTRA_DELETE_LIBRARY, library).putExtra(EXTRA_DELETE_DATA, removeSource), onlyIfIdle = true)

        @Volatile private var current: ServerService? = null

        private fun dispatchJob(ctx: Context, intent: Intent, onlyIfIdle: Boolean): Boolean {
            if (onlyIfIdle) return current?.enqueueIntent(intent, onlyIfIdle = true) == true
            return ctx.startForegroundService(intent) != null
        }

        /** Runs [block] on the job queue, after any install or deploy already queued; null if the service is off. */
        fun submitJob(onlyIfIdle: Boolean = false, block: () -> Unit): java.util.concurrent.Future<*>? =
            current?.enqueue(onlyIfIdle, block)

        /** Queues a deploy of [id] whose error (or null) can be waited for; null if the service is off. */
        fun deployJob(id: String): java.util.concurrent.Future<String?>? = current?.let { s ->
            s.enqueue { s.runDeployJob(id, true) }
        }

        fun deploy(ctx: Context, id: String) = startDeployJob(ctx, ACTION_DEPLOY, id)

        fun undeploy(ctx: Context, id: String) = startDeployJob(ctx, ACTION_UNDEPLOY, id)

        fun deployStack(ctx: Context, id: String, forcePull: Boolean = false) {
            ctx.startForegroundService(
                Intent(ctx, ServerService::class.java)
                    .setAction(ACTION_STACK_DEPLOY)
                    .putExtra(EXTRA_STACK, id)
                    .putExtra(EXTRA_FORCE_PULL, forcePull)
            )
        }

        fun removeStack(ctx: Context, id: String, deleteData: Boolean = false) {
            ctx.startForegroundService(
                Intent(ctx, ServerService::class.java)
                    .setAction(ACTION_STACK_REMOVE)
                    .putExtra(EXTRA_STACK, id)
                    .putExtra(EXTRA_DELETE_DATA, deleteData)
            )
        }

        /** Installs Paper [version] with its required Java runtime and restarts Minecraft if enabled. */
        fun switchMinecraftVersion(ctx: Context, version: String, onlyIfIdle: Boolean = false) =
            dispatchJob(ctx, Intent(ctx, ServerService::class.java).setAction(ACTION_MINECRAFT_VERSION)
                .putExtra(EXTRA_VERSION, version), onlyIfIdle)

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

    /**
     * TEMPORARY: the one-shot Engram Cloud PostgreSQL migration is tried once per service lifetime.
     * A failed attempt deliberately keeps this true, so a broken run can never loop on boot.
     */
    private val engramPgAutoMigrateAttempted = AtomicBoolean(false)

    // App installs can take many minutes; they run beside the supervisor, one at a time.
    private val installer = Executors.newSingleThreadExecutor()
    private val scheduler = Executors.newSingleThreadScheduledExecutor()

    // Resource guard: per-resource notification state (the level last notified and when), so each
    // warning repeats at most every ResourceGuardCore.REPEAT_MS while it stays full and clears once
    // that resource is back below WARN_PCT. RAM and storage are guarded side by side.
    private class GuardNotice(
        val label: String, val channelNameRes: Int, val channelId: String, val notifyId: Int,
        val warnTitle: Int, val warnBody: Int, val critTitle: Int, val critBody: Int,
    ) {
        var level: ResourceGuardCore.Level? = null
        var at = 0L
    }
    private val memoryNotice = GuardNotice(
        "Memory", R.string.memory_guard_channel, MEMORY_CHANNEL, MEMORY_NOTIFICATION_ID,
        R.string.memory_guard_warn_title, R.string.memory_guard_warn_body,
        R.string.memory_guard_critical_title, R.string.memory_guard_critical_body,
    )
    private val storageNotice = GuardNotice(
        "Storage", R.string.storage_guard_channel, STORAGE_CHANNEL, STORAGE_NOTIFICATION_ID,
        R.string.storage_guard_warn_title, R.string.storage_guard_warn_body,
        R.string.storage_guard_critical_title, R.string.storage_guard_critical_body,
    )
    // Resource guard: the last level seen per resource. The tick stores them so the self-rescheduling
    // loop can pick the next delay (RAM near its limit is re-checked far more often).
    @Volatile private var ramLevel = ResourceGuardCore.Level.OK
    @Volatile private var storageLevel = ResourceGuardCore.Level.OK
    // Where the RAM panic restart stands (armed / cooling down), so a phone hovering at the threshold
    // restarts the marked modules once per episode instead of on every crossing.
    @Volatile private var panicState = ResourceGuardCore.PanicState()

    /** Adds [block] to the job queue; [Jobs.busy] stays true until it ends. */
    private fun <T> enqueue(onlyIfIdle: Boolean = false, block: () -> T): java.util.concurrent.Future<T>? =
        if (stopping) null else Jobs.enqueue(installer, onlyIfIdle, block)
    private var dashboard: Dashboard? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        active = true
        // Install and update output survives the app being killed or updated, unless the user
        // keeps logs in memory only; set that before anything logs.
        LogStore.setMemoryOnly(Config(this).memoryOnlyLogs)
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
        current = this
        dashboard = Dashboard(this).also {
            try {
                it.start()
            } catch (e: java.io.IOException) {
                Jobs.line("dashboard could not start: ${e.message}")
            }
        }
        // IPCam comes back if it was armed when the server last stopped.
        val process = android.app.ActivityManager.RunningAppProcessInfo()
        android.app.ActivityManager.getMyMemoryState(process)
        CameraService.rearm(this, process.importance == android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND)
        worker.execute(::launch)
        scheduler.scheduleWithFixedDelay(::checkAutoDeploys, AUTO_DEPLOY_MINUTES, AUTO_DEPLOY_MINUTES, TimeUnit.MINUTES)
        // Phones joining or leaving change the balancer's upstreams.
        scheduler.scheduleWithFixedDelay({ runCatching { DeployOps(this, Paths(this)).refreshBalancer() } }, 1, AUTO_DEPLOY_MINUTES, TimeUnit.MINUTES)
        // Home-screen widgets, if any are placed. A failure must not cancel the schedule.
        scheduler.scheduleWithFixedDelay({ runCatching { StatusWidget.refresh(this) } }, 5, 60, TimeUnit.SECONDS)
        // Scheduled module backups: only queues the job; it runs behind installs and updates. Stops with the server.
        scheduler.scheduleWithFixedDelay(::checkBackups, 45, BACKUP_CHECK_SECONDS, TimeUnit.SECONDS)
        // Opt-in automatic updates (both off by default); stops with the service like the other schedules.
        scheduler.scheduleWithFixedDelay(::autoUpdateTick, 90, 60, TimeUnit.SECONDS)
        // Resource guard: warns before the phone's RAM or storage fills up and refuses installs and updates when critically full.
        // Self-rescheduling rather than fixed-delay, so a critically full phone is re-checked every 15 s.
        scheduler.schedule(::resourceGuardLoop, 30, TimeUnit.SECONDS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_RESTART -> worker.execute { shutdown(); launch() }
            ACTION_RECONCILE -> {
                val forced = intent.getStringArrayListExtra(EXTRA_SERVICES).orEmpty().toSet()
                worker.execute { reconcileNow(forced) }
            }
            else -> if (intent != null) enqueueIntent(intent)
        }
        return START_STICKY
    }

    private fun enqueueIntent(intent: Intent, onlyIfIdle: Boolean = false): Boolean {
        return when (intent.action) {
            ACTION_INSTALL, ACTION_UNINSTALL, ACTION_CLEAR, ACTION_UPDATE -> {
                val id = intent.getStringExtra(EXTRA_APP)
                val action = intent.action!!
                val deleteData = intent.getBooleanExtra(EXTRA_DELETE_DATA, false)
                val deleteLibrary = intent.getBooleanExtra(EXTRA_DELETE_LIBRARY, false)
                enqueue(onlyIfIdle) { runJob(id, action, deleteData, deleteLibrary) }
            }
            ACTION_UPDATE_ALL -> {
                val ids = intent.getStringArrayListExtra(EXTRA_APPS).orEmpty()
                enqueue(onlyIfIdle) { runUpdateAllJob(ids) }
            }
            ACTION_MOVE -> {
                val id = intent.getStringExtra(EXTRA_APP) ?: return false
                val from = intent.getStringExtra(EXTRA_FROM) ?: return false
                // Reusing the extras: library to copy, and whether to remove it from the source.
                val library = intent.getBooleanExtra(EXTRA_DELETE_LIBRARY, false)
                val removeSource = intent.getBooleanExtra(EXTRA_DELETE_DATA, false)
                if (intent.getStringExtra(EXTRA_KIND) == "deploy") enqueue(onlyIfIdle) { runMoveDeploy(id, from, removeSource) }
                else enqueue(onlyIfIdle) { runMoveApp(id, from, library, removeSource) }
            }
            ACTION_DEPLOY, ACTION_UNDEPLOY -> {
                val id = intent.getStringExtra(EXTRA_DEPLOY)
                val deploy = intent.action == ACTION_DEPLOY
                enqueue(onlyIfIdle) { runDeployJob(id, deploy) }
            }
            ACTION_STACK_DEPLOY -> {
                val id = intent.getStringExtra(EXTRA_STACK)
                val forcePull = intent.getBooleanExtra(EXTRA_FORCE_PULL, false)
                enqueue(onlyIfIdle) { runStackDeployJob(id, forcePull) }
            }
            ACTION_STACK_REMOVE -> {
                val id = intent.getStringExtra(EXTRA_STACK)
                val deleteData = intent.getBooleanExtra(EXTRA_DELETE_DATA, false)
                enqueue(onlyIfIdle) { runStackRemoveJob(id, deleteData) }
            }
            ACTION_BACKUP -> {
                val ids = intent.getStringArrayListExtra(EXTRA_APPS).orEmpty()
                val scheduled = intent.getBooleanExtra(EXTRA_SCHEDULED, false)
                enqueue(onlyIfIdle) { runBackupJob(ids, scheduled) }
            }
            ACTION_RESTORE_BACKUP -> {
                val id = intent.getStringExtra(EXTRA_APP) ?: return false
                val file = intent.getStringExtra(EXTRA_FILE) ?: return false
                enqueue(onlyIfIdle) { runRestoreJob(id, file) }
            }
            ACTION_MINECRAFT_VERSION -> {
                val version = intent.getStringExtra(EXTRA_VERSION) ?: return false
                enqueue(onlyIfIdle) { runMinecraftVersionJob(version) }
            }
            else -> null
        } != null
    }

    override fun onDestroy() {
        DockLauncher.unregister(this)
        stopping = true
        active = false
        if (current === this) current = null
        Jobs.shutdown(installer)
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
        val cfg = Config(this)
        // Before anything talks to or starts a daemon: an orphaned one still holds its ports, locks and sockets.
        Leftovers.sweepOnce(this, paths) { Services.enabled(this, paths, cfg) }
        refreshAlpine(paths, alpine)
        alpine.refreshShellRc()
        val gated = syncDomainsAndGate(paths, alpine, cfg)
        val next = Supervisor(
            paths, Services.enabled(this, paths, cfg, skipAppIds = gated + PausedApps.snapshot()),
            rootSignal = RootChroot.stopHook(this), onExit = RootChroot.exitHook(this),
            beforeStart = RootChroot.handbackHook(this),
            startWaits = Services.startWaits(this, paths, cfg, skipAppIds = gated + PausedApps.snapshot()),
        )
        if (stopping) return
        ownedSupervisor = next
        supervisor = next
        next.start()
        // Root features (opt-in) re-apply themselves in the background; nothing runs su while they're off.
        Root.get(this).refresh()
        // tailscaled keeps its own state, but settings changed while it was off still need applying.
        if (cfg.tailscaleEnabled) Thread({ runCatching { Tailscale(paths, cfg).apply() } }, "tailscale-up").apply { isDaemon = true; start() }
        maybeEnqueueEngramPgMigration()
    }

    /** Forgets [app]'s saved Tailscale Serve/Funnel route; returns whether there was one. */
    private fun removeTailscaleRoute(app: AppDef): Boolean {
        val cfg = Config(this)
        val dropApps = if (app.id == EngramCloudCore.APP_ID) setOf(app.id, EngramCloudCore.CLOUD_DAEMON) else setOf(app.id)
        var had = false
        cfg.editTailscaleAppRoutes { saved ->
            val routes = TailscaleServeCore.parseRoutes(saved)
            had = routes.any { it.app in dropApps }
            if (had) TailscaleServeCore.routesJson(routes.filterNot { it.app in dropApps }) else saved
        }
        return had
    }

    private fun applyTailscaleAsync(paths: Paths) {
        val cfg = Config(this)
        if (cfg.tailscaleEnabled) Thread({ runCatching { Tailscale(paths, cfg).apply() } }, "tailscale-up").apply { isDaemon = true; start() }
    }

    /**
     * Clearing an app with a first-run login resets it to "no admin yet", so its Tailscale route
     * must go too: otherwise the first visitor on the tailnet or internet could claim the admin.
     */
    private fun dropTailscaleRoute(app: AppDef, paths: Paths) {
        if (removeTailscaleRoute(app)) {
            Jobs.line("Removed the Tailscale route for ${app.name}; publish it again after creating its login")
            applyTailscaleAsync(paths)
        }
    }

    private fun refreshAlpine(paths: Paths, alpine: Alpine) {
        if (!alpine.installed) return
        alpine.refresh()
        migrateGentleEngram(paths, alpine)
        val apps = Apps(this, paths)
        for (app in apps.installed()) for (key in app.images.keys) {
            apps.imageDir(app, key).takeIf { it.isDirectory }?.let(alpine::prepareRootfs)
        }
    }

    private fun syncDomainsAndGate(paths: Paths, alpine: Alpine, cfg: Config): Set<String> {
        val domainError = try {
            dashboard?.syncDomainsNow()
        } catch (e: Exception) {
            e.message ?: e.javaClass.simpleName
        }
        return if (domainError != null && alpine.installed) {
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
    }

    private fun reconcileNow(forceRestart: Set<String> = emptySet()) {
        if (stopping) return
        try {
            reconcileSupervisor(forceRestart)
        } catch (e: Exception) {
            Jobs.line("Service reconcile failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun reconcileSync(forceRestart: Set<String> = emptySet()) = submitWorkerSync {
        if (!stopping) reconcileSupervisor(forceRestart)
    }

    private fun removeDaemonsSync(names: Collection<String>) = submitWorkerSync {
        supervisor?.remove(names)
    }

    private fun submitWorkerSync(block: () -> Unit) {
        check(Thread.currentThread() !== workerThread) {
            "reconcileSync/removeDaemonsSync must not run on the worker thread"
        }
        try {
            worker.submit(block).get()
        } catch (e: java.util.concurrent.ExecutionException) {
            throw (e.cause as? Exception ?: e)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("Interrupted while updating services", e)
        }
    }

    private fun migrateGentleEngram(paths: Paths, alpine: Alpine) {
        val sentinel = File(paths.root, "migrations/gentle-engram-split")
        if (sentinel.exists()) return
        val apps = Apps(this, paths)
        val byId = apps.catalog.associateBy { it.id }
        val gs = byId[GentleShellCore.APP_ID] ?: return
        val ge = byId[GentleShellCore.ENGRAM_APP_ID] ?: return
        val engramBin = File(alpine.root, "usr/local/bin/engram")
        if (GentleShellCore.shouldMigrateEngram(
                sentinelExists = false,
                gentleShellInstalled = apps.isInstalled(gs),
                gentleEngramInstalled = apps.isInstalled(ge),
                engramBinaryExists = engramBin.isFile,
            )
        ) {
            apps.markInstalled(ge, true)
        }
        sentinel.parentFile?.mkdirs()
        runCatching { sentinel.writeText("1\n") }
    }

    private fun reconcileSupervisor(forceRestart: Set<String> = emptySet()) {
        val sv = supervisor
        if (sv == null) {
            startSupervisor()
            return
        }
        val paths = Paths(this)
        val alpine = Alpine(this, paths)
        refreshAlpine(paths, alpine)
        val cfg = Config(this)
        val gated = syncDomainsAndGate(paths, alpine, cfg)
        val desired = Services.enabled(this, paths, cfg, skipAppIds = gated + PausedApps.snapshot())
        val plan = sv.reconcile(desired, forceRestart, Services.startWaits(this, paths, cfg, skipAppIds = gated + PausedApps.snapshot()))
        Root.get(this).refresh()
        if (cfg.tailscaleEnabled && plan.toStart.any { it.name == "tailscaled" }) {
            Thread({ runCatching { Tailscale(paths, cfg).apply() } }, "tailscale-up").apply { isDaemon = true; start() }
        }
        maybeEnqueueEngramPgMigration()
    }

    /**
     * TEMPORARY: queues the one-shot move of an existing Engram Cloud database into the shared
     * `postgresql` module once the module is installed and on. It runs on [installer] like any other
     * install job and only once per service lifetime, so it can never fight the supervisor.
     */
    private fun maybeEnqueueEngramPgMigration() {
        if (stopping) return
        // Cheap first: a resolved attempt or a finished migration never rebuilds these objects.
        if (engramPgAutoMigrateAttempted.get()) return
        val paths = Paths(this)
        val alpine = Alpine(this, paths)
        if (!alpine.installed) return
        val cfg = Config(this)
        val apps = Apps(this, paths)
        if (!EngramCloud.shouldAutoMigrate(apps, cfg, alpine)) return
        if (!engramPgAutoMigrateAttempted.compareAndSet(false, true)) return
        // A queue that refuses the job (service stopping) must not burn the only attempt.
        if (enqueue { runEngramPgMigrationJob() } == null) engramPgAutoMigrateAttempted.set(false)
    }

    /**
     * TEMPORARY: moves Engram Cloud's dedicated PostgreSQL database into the shared `postgresql`
     * module. Only Engram's own services stop; the module on :5432 keeps running. Whatever happens,
     * the supervisor reconciles afterwards: on success Cloud starts against :5432, on failure its
     * own :5434 daemon comes right back up with the untouched data.
     */
    private fun runEngramPgMigrationJob() {
        val paths = Paths(this)
        val alpine = Alpine(this, paths)
        val cfg = Config(this)
        val apps = Apps(this, paths)
        if (!EngramCloud.shouldAutoMigrate(apps, cfg, alpine)) return
        val engramApp = apps.catalog.firstOrNull { it.id == EngramCloudCore.APP_ID } ?: return
        val pgApp = apps.catalog.firstOrNull { it.id == EngramCloudCore.SHARED_POSTGRES_APP_ID } ?: return
        Jobs.begin("Migrating Engram Cloud to PostgreSQL", engramApp.name)
        val error = try {
            withAppStopped(engramApp) {
                EngramCloud.migrateLegacyPostgresToShared(paths, apps, alpine, engramApp, pgApp, Jobs::line)
            }
        } catch (e: Exception) {
            e.message ?: e.toString()
        } finally {
            runCatching { reconcileSync() }
                .onFailure { Jobs.line("Couldn't restart ${engramApp.name}: ${it.message ?: it.javaClass.simpleName}") }
        }
        Jobs.finish(error)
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
                reconcileSync()
                deploys.removeFiles(d, alpine)
                null
            }
        } catch (e: Exception) {
            e.message ?: e.toString()
        }
        // A failed build or pipeline keeps the previous version running.
        if (deploy && error == null) {
            error = try {
                reconcileSync(forceRestart = setOf(d.service))
                if (d.replicated) ops.rollout(d) else null
            } catch (e: Exception) {
                e.message ?: e.toString()
            }
        }
        Jobs.finish(error)
        if (!deploy || d.balance != null) runCatching { ops.refreshBalancer() }
        return error
    }

    /** True from starting the module update check for a due window until its result is used (scheduler thread only). */
    private var autoModulesChecking = false
    /** The window the failed-check count below belongs to, and when to check again (scheduler thread only). */
    private var autoModulesDay: java.time.LocalDate? = null
    private var autoModulesAttempts = 0
    private var autoModulesRetryAt: java.time.ZonedDateTime? = null

    /** Once a minute: the daily automatic app update, then the automatic module update window. Failures are logged, never thrown. */
    private fun autoUpdateTick() {
        runCatching { Updater.autoUpdateTick(this)?.let(Jobs::line) }
            .onFailure { Jobs.line("App auto-update: ${it.message ?: it.javaClass.simpleName}") }
        runCatching { autoUpdateModules() }
            .onFailure { autoModulesChecking = false; Jobs.line("Module auto-update: ${it.message ?: it.javaClass.simpleName}") }
    }

    /**
     * "Update modules automatically": inside the user's window, once per day, run the normal update
     * check and, if installed modules are outdated, the same "Update all" job the dashboard starts
     * ([updateAll], so it runs on [installer] with [Jobs] and the restart grouping of
     * [SupervisorCore.updateRestartGroup]). It waits while a job runs or the server is stopped.
     */
    private fun autoUpdateModules() {
        val cfg = Config(this)
        val now = java.time.ZonedDateTime.now()
        val schedule = cfg.modulesAutoUpdate
        val day = AutoUpdateCore.dueDay(now, schedule, cfg.modulesAutoLastDay)
        if (day == null) { autoModulesChecking = false; return }
        if (day != autoModulesDay) {
            autoModulesDay = day
            autoModulesAttempts = 0
            autoModulesRetryAt = null
            // A check from an older day may never finish (an apk process that hangs); don't carry it over.
            autoModulesChecking = false
        }
        // Admitted through Jobs.enqueue below, which counts queued jobs too.
        if (!running || Jobs.busy) return
        if (!autoModulesChecking) {
            if (autoModulesRetryAt?.let { now.isBefore(it) } == true) return
            val started = AppUpdates.maybeCheckAsync(this, force = true)
            // A job that started since the check above means no check ran: look again next tick instead
            // of settling the day with the cache the job just cleared.
            if (!started && Jobs.busy) return
            autoModulesChecking = started
        }
        if (AppUpdates.checking) return
        autoModulesChecking = false
        val paths = Paths(this)
        val alpine = Alpine(this, paths)
        val apps = Apps(this, paths)
        // A failed check says nothing about its app: try again within the window before settling the day.
        val failed = apps.installed().filter { AppUpdates.statusFor(this, apps, alpine, it)?.status == AppUpdatesCore.STATUS_ERROR }
        if (AutoUpdateCore.idsToUpdate(failed.map { it.id to it.update.kind }, alpine.migrationPending()).isNotEmpty()) {
            val retry = AutoUpdateCore.retryAt(now, day, schedule, ++autoModulesAttempts)
            if (retry != null) {
                autoModulesRetryAt = retry
                Jobs.line("Module auto-update: the update check failed, trying again in a while")
                return
            }
        }
        cfg.modulesAutoLastDay = day.toString()
        val eligible = AppUpdates.eligibleApps(this, apps, alpine)
        val ids = AppUpdatesCore.selectUpdateAllIds(
            AutoUpdateCore.idsToUpdate(eligible.map { it.id to it.update.kind }, alpine.migrationPending()), null,
        )
        if (eligible.size > ids.size) Jobs.line("Module auto-update: skipped Alpine package updates until you confirm the Alpine upgrade in the dashboard")
        if (ids.isEmpty()) {
            Jobs.line("Module auto-update: checked, nothing to update")
        } else {
            Jobs.line("Module auto-update: updating ${ids.size} module${if (ids.size == 1) "" else "s"}")
            updateAll(this, ids)
        }
    }

    /** Last reason an auto-deploy check failed per deployment, so a persistent failure is logged once. */
    private val autoDeployFailures = HashMap<String, String>()

    /** Redeploys auto-deploy apps whose branch has new commits. Never throws, so the schedule keeps running. */
    private fun checkAutoDeploys() {
        try {
            if (Jobs.busy) return
            val paths = Paths(this)
            val alpine = Alpine(this, paths)
            if (!alpine.installed) return
            val deploys = Deploys(this, paths)
            val auto = deploys.all().filter { it.autoDeploy }
            autoDeployFailures.keys.retainAll(auto.map { it.id }.toSet())
            // The phone's DNS servers change with the network (Wi-Fi switch); a stale resolv.conf made every check fail.
            if (auto.isNotEmpty()) runCatching { alpine.prepareRootfs(alpine.root) }
            for (d in auto) {
                val result = try {
                    val lines = ArrayList<String>()
                    val rc = alpine.run(deploys.remoteHeadScript(), { lines.add(it) }, deploys.buildEnv(d))
                    GitDeploy.poll(rc, lines, d.branch, deploys.state(d, alpine).commit)
                } catch (e: Exception) {
                    GitDeploy.Poll.Failed(e.message ?: e.toString())
                }
                if (result is GitDeploy.Poll.Failed) {
                    if (autoDeployFailures.put(d.id, result.reason) != result.reason) {
                        Jobs.line("Auto-deploy check for ${d.name} failed: ${result.reason}")
                    }
                } else {
                    autoDeployFailures.remove(d.id)
                    if (result is GitDeploy.Poll.Redeploy) enqueue { runDeployJob(d.id, true) }
                }
            }
        } catch (e: Exception) {
            Jobs.line("Auto-deploy check failed: ${e.message ?: e}")
        }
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
            } + app.name,
            app.name,
        )
        var restartServices: Set<String> = app.serviceNames.toSet()
        val error = try {
            // A phone that runs out of RAM or storage mid-write can die; installs and updates stop before that.
            if (install || action == ACTION_UPDATE) newWorkRefusal()?.let { throw java.io.IOException(it) }
            if (action == ACTION_CLEAR) {
                if (!apps.isInstalled(app)) throw java.io.IOException("${app.name} isn't installed")
                // Before the wipe deletes the login, so a failed or killed clear can't leave the route saved.
                if (app.authSetup != null) dropTailscaleRoute(app, paths)
                try {
                    withAppStopped(app) {
                        wipe(app, apps, alpine, deleteLibrary)
                        // Recreates the default settings the install script writes.
                        val rc = alpine.run(app.install, Jobs::line, progress = true)
                        if (rc == 0) null else "install script exited with $rc"
                    }
                } finally {
                    // Again: it could be saved once more while the login still existed.
                    if (app.authSetup != null) dropTailscaleRoute(app, paths)
                }
            } else if (action == ACTION_UPDATE) {
                if (!apps.isInstalled(app)) throw java.io.IOException("${app.name} isn't installed")
                // Single-app apk upgrades upgrade every apk package on disk and refresh global update
                // state, so group sibling apk apps here just like Update all does.
                val apkUpgrade = app.update.kind == "apk"
                val group = SupervisorCore.updateRestartGroup(
                    apps.installed().map { SupervisorCore.AppGroupInfo(it.id, it.serviceNames, it.update.kind) },
                    setOf(app.id),
                    apkUpgraded = apkUpgrade,
                )
                restartServices = group.serviceNames.toSet()
                // Stop affected apps first: packages and images are replaced under them. They stay
                // installed throughout, even if the update fails half way or Android kills the app.
                withAppsStopped(group.appIds, group.serviceNames) {
                    alpine.ensure(Jobs::line)
                    if (apkUpgrade) {
                        Jobs.line("Upgrading Alpine packages")
                        val rc = alpine.upgradePackages(Jobs::line)
                        if (rc != 0) throw java.io.IOException("apk upgrade exited with $rc")
                    }
                    installApp(app, apps, alpine, paths)
                }
            } else if (install) {
                val byId = apps.catalog.associateBy { it.id }
                val toInstall = Apps.resolveInstallOrder(app, byId) { depId -> byId[depId]?.let(apps::isInstalled) == true }
                var err: String? = null
                for (item in toInstall) {
                    if (item.id != app.id) Jobs.line("── Installing required module: ${item.name}")
                    err = installApp(item, apps, alpine, paths)
                    if (err != null) break
                }
                err
            } else {
                // Stop it before deleting its files.
                apps.markInstalled(app, false)
                if (apps.isInstalled(app)) throw IOException("Could not remove the install marker for ${app.id}")
                Config(this).clearRemovedModuleSettings(app.id)
                val routeRemoved = removeTailscaleRoute(app)
                reconcileSync()
                if (routeRemoved) applyTailscaleAsync(paths)
                val rc = alpine.run(app.uninstall, Jobs::line)
                // Images are just programs; the app's data lives in appdata/ and is kept.
                for (key in app.images.keys) alpine.removeImageDirs(apps.imageDir(app, key))
                if (deleteData) wipe(app, apps, alpine, deleteLibrary)
                if (rc == 0) null else "uninstall script exited with $rc"
            }
        } catch (e: Exception) {
            e.message ?: e.toString()
        }
        Jobs.finish(error)
        val installedTargetOrDep = apps.isInstalled(app) ||
            (install && app.requires.any { depId -> apps.catalog.any { it.id == depId && apps.isInstalled(it) } })
        if (installedTargetOrDep && (install || action == ACTION_CLEAR || action == ACTION_UPDATE)) {
            worker.execute { reconcileNow(forceRestart = restartServices) }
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
    private fun <T> withAppStopped(app: AppDef, block: () -> T): T =
        withAppsStopped(listOf(app.id), app.serviceNames, block)

    private fun <T> withAppsStopped(
        appIds: Collection<String>,
        serviceNames: Collection<String>,
        block: () -> T,
    ): T = PausedApps.during(appIds) {
        removeDaemonsSync(serviceNames)
        block()
    }

    /** Whether this service has settled what an earlier one left unfinished, and the last error logged (scheduler thread only). */
    private var backupsSettled = false
    private var backupScheduleError: String? = null

    /** Queues the scheduled backups that are due; each slot is marked handled first, so it runs once. */
    private fun checkBackups() {
        if (stopping) return
        val due = try {
            val backups = Backups(this)
            if (!backupsSettled) {
                // A stopped service's backup may still be running; wait for it before calling anything interrupted.
                if (Backups.running) return
                backups.abandonPending()
                backupsSettled = true
            }
            backups.due().also { backupScheduleError = null }
        } catch (e: Exception) {
            val reason = e.message ?: e.javaClass.simpleName
            // Once per reason, not once a minute.
            if (reason != backupScheduleError) Jobs.line("Scheduled backups: $reason")
            backupScheduleError = reason
            return
        }
        if (due.isNotEmpty()) enqueue { runBackupJob(due, true) }
    }

    /** Backs up [ids]; each module's own services are stopped only while its archive is written, and always started again. */
    private fun runBackupJob(ids: List<String>, scheduled: Boolean) {
        Backups(this).run(ids, scheduled, pauseOnly())
    }

    /**
     * Runs a block with only that module's services stopped, and starts them again however it ends. A module
     * turned off stays off, but is held too: turning it on meanwhile only takes effect once the block is done.
     */
    private fun pauseOnly(): (AppDef, () -> Unit) -> Unit = { app, block ->
        try {
            withAppStopped(app, block)
        } finally {
            runCatching { reconcileSync() }.onFailure { Jobs.line("Couldn't restart ${app.name}: ${it.message ?: it.javaClass.simpleName}") }
        }
    }

    private fun runRestoreJob(id: String, file: String) {
        val cfg = Config(this)
        val pause = pauseOnly()
        // A backup from before the login was created must not come back published without one.
        val pauseAndCheckLogin = { app: AppDef, block: () -> Unit ->
            pause(app) {
                try {
                    block()
                } finally {
                    val paths = Paths(this)
                    if (!AppAuth.isLoginConfigured(Apps(this, paths), app)) dropTailscaleRoute(app, paths)
                }
            }
        }
        Backups(this).restore(id, file, pauseAndCheckLogin,
            install = { app ->
                val paths = Paths(this)
                installApp(app, Apps(this, paths), Alpine(this, paths), paths)?.let { throw java.io.IOException(it) }
                // Off while the data is put in place, so it never starts on a fresh install's defaults.
                cfg.setDisabled(app.id, true)
                reconcileSync()
            },
            enable = { app -> cfg.setDisabled(app.id, false); reconcileSync() })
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

    /** Updates [requestedIds] one by one, stopping and restarting only the affected group of apps. */
    private fun runUpdateAllJob(requestedIds: List<String>) {
        val paths = Paths(this)
        val apps = Apps(this, paths)
        val requested = requestedIds.toSet()
        val installed = apps.installed()
        val targets = installed.filter { it.id in requested }
        if (targets.isEmpty()) return
        // The batch also runs unattended (auto-update, phone app), so it guards itself like single jobs.
        newWorkRefusal()?.let {
            Jobs.begin("Updating ${targets.size} app${if (targets.size == 1) "" else "s"}")
            Jobs.finish(it)
            return
        }
        val alpine = Alpine(this, paths)
        Jobs.begin("Updating ${targets.size} app${if (targets.size == 1) "" else "s"}")
        val succeeded = mutableListOf<String>()
        val failed = mutableListOf<Pair<String, String>>()
        val apkUpgrade = targets.any { it.update.kind == "apk" }
        val group = SupervisorCore.updateRestartGroup(
            installed.map { SupervisorCore.AppGroupInfo(it.id, it.serviceNames, it.update.kind) },
            targets.map { it.id }.toSet(),
            apkUpgraded = apkUpgrade,
        )
        // They stay installed throughout; only the affected group's services are held stopped.
        PausedApps.during(group.appIds) {
            try {
                removeDaemonsSync(group.serviceNames)
                var apkUpgradeError: String? = null
                if (apkUpgrade) {
                    Jobs.line("Upgrading Alpine packages")
                    try {
                        alpine.ensure(Jobs::line)
                        val rc = alpine.upgradePackages(Jobs::line)
                        if (rc != 0) apkUpgradeError = "apk upgrade exited with $rc"
                    } catch (e: Exception) {
                        apkUpgradeError = e.message ?: e.toString()
                    }
                }
                var pausedReason: String? = null
                targets.forEachIndexed { index, app ->
                    Jobs.step("Updating (${index + 1}/${targets.size}): ${app.name}", app.name)
                    // The batch can cross the line itself: stop handing out new work mid-run, with one clear reason.
                    if (pausedReason == null) newWorkRefusal()?.let { pausedReason = it; Jobs.line("Resource guard: $it") }
                    val err = when {
                        pausedReason != null -> pausedReason
                        app.update.kind == "apk" && apkUpgradeError != null -> {
                            Jobs.line("Skipped ${app.name}: $apkUpgradeError")
                            apkUpgradeError
                        }
                        else -> {
                            try {
                                installApp(app, apps, alpine, paths)
                            } catch (e: Exception) {
                                e.message ?: e.toString()
                            }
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
        worker.execute { reconcileNow(forceRestart = group.serviceNames.toSet()) }
        AppUpdates.invalidate()
        AppUpdates.maybeCheckAsync(this, force = true)
    }

    /** Pulls [app]'s images and runs its install script; returns an error, or null. */
    private fun installApp(app: AppDef, apps: Apps, alpine: Alpine, paths: Paths): String? {
        // A user's tag can move, and an image left by a failed install may predate a digest pin.
        val checkRemoteDigest = app.update.kind == "oci-remote"
        val arch = Oci.archFor(paths.libDir)
        if (app.arches.isNotEmpty() && arch !in app.arches) {
            throw java.io.IOException("${app.name} isn't available for this phone's CPU ($arch)")
        }
        alpine.ensure(Jobs::line)
        val auth = if (app.custom) CustomApps(this).registryAuth(app.id) else null
        for ((key, ref) in app.images) {
            val dir = apps.imageDir(app, key)
            val oci = Oci(arch, zstd = { input -> alpineZstdStream(alpine, input) }, auth = auth)
            val upToDate = Oci.isUpToDate(dir, ref) && (!checkRemoteDigest || run {
                val installedDigest = Oci.installedDigest(dir)
                installedDigest != null && oci.resolveDigest(ref) == installedDigest
            })
            if (upToDate) {
                Jobs.line("$ref already up to date")
            } else {
                Jobs.clearProgress()
                try {
                    oci.pull(ref, dir, Jobs::line) { done, total -> Jobs.reportBytes(done, total) }
                } finally {
                    // Gone already on success; after a failure don't leave half an image filling the phone.
                    alpine.removeGuestHost(File(dir.path + ".partial"))
                }
                Jobs.clearProgress()
            }
            alpine.prepareRootfs(dir)
            if (app.custom) checkCustomImage(app, dir)?.let { return it }
        }
        val rc = alpine.run(app.install, Jobs::line, progress = true)
        if (rc == 0) apps.markInstalled(app, true)
        return if (rc == 0) null else "install script exited with $rc"
    }

    private fun runStackDeployJob(id: String?, forcePull: Boolean) {
        if (id.isNullOrBlank()) return
        val p = Paths(this)
        val stacks = ComposeStacks(this, p)
        val stack = stacks.get(id) ?: return
        val title = if (forcePull) "Pulling ${stack.name}" else "Deploying ${stack.name}"
        Jobs.begin(title, "stack-$id")
        var err: String? = null
        try {
            val alpine = Alpine(this, p)
            val arch = Oci.archFor(p.libDir)
            alpine.ensure(Jobs::line)
            val oci = Oci(arch, zstd = { input -> alpineZstdStream(alpine, input) })
            val resolv = alpine.resolvConfText()
            val unusable = mutableListOf<String>()
            for (svc in stack.services) {
                val dir = stacks.imageDir(stack.id, svc.name)
                if (!forcePull && Oci.isUpToDate(dir, svc.image)) {
                    Jobs.line("${svc.name}: ${svc.image} already up to date")
                } else {
                    Jobs.line("${svc.name}: pulling ${svc.image}")
                    Jobs.clearProgress()
                    oci.pull(svc.image, dir, Jobs::line) { done, total -> Jobs.reportBytes(done, total) }
                    Jobs.clearProgress()
                }
                alpine.prepareRootfs(dir, resolv)
                if (ImageConfig.read(dir)?.let { ComposeCore.startCommand(svc, it) }.isNullOrEmpty()) unusable += svc.name
            }
            val restartNames = if (forcePull) {
                stack.services.map { ComposeCore.daemonName(stack.id, it.name) }.toSet()
            } else {
                emptySet()
            }
            reconcileSync(forceRestart = restartNames)
            if (unusable.isNotEmpty()) err = "No usable start command: ${unusable.joinToString()}. Set command or entrypoint."
        } catch (e: Exception) {
            err = e.message ?: e.javaClass.simpleName
            Jobs.line("Error: $err")
        } finally {
            Jobs.finish(err)
        }
    }

    private fun runStackRemoveJob(id: String?, deleteData: Boolean) {
        if (id.isNullOrBlank()) return
        val p = Paths(this)
        val stacks = ComposeStacks(this, p)
        val stack = stacks.remove(id) ?: return
        Jobs.begin("Removing ${stack.name}", "stack-$id")
        var err: String? = null
        try {
            val alpine = Alpine(this, p)
            reconcileSync()
            for (svc in stack.services) {
                alpine.removeImageDirs(stacks.imageDir(stack.id, svc.name))
            }
            if (deleteData) alpine.removeGuestHost(stacks.stackDir(stack.id))
            Jobs.line("Removed stack ${stack.name}")
        } catch (e: Exception) {
            err = e.message ?: e.javaClass.simpleName
            Jobs.line("Error: $err")
        } finally {
            Jobs.finish(err)
        }
    }

    /** Why a custom container's image cannot be started, or null; also notes variables that had to be dropped. */
    private fun checkCustomImage(app: AppDef, rootfs: File): String? {
        val svc = app.services.single()
        val image = ImageConfig.read(rootfs)
        val argv = CustomAppsCore.resolveArgv(image?.entrypoint.orEmpty(), image?.cmd.orEmpty(), svc.run, svc.args)
        if (CustomAppsCore.safeArgv(argv) != argv) return "The image has no usable start command; set one under Advanced"
        if (RootfsCore.envBinary(rootfs) == null) {
            val env = image?.env.orEmpty() + svc.env
            val dropped = env.keys - RootfsCore.hostSafeEnv(env).keys
            if (dropped.isNotEmpty()) Jobs.line("Not passed to this image (it has no env program): ${dropped.joinToString()}")
        }
        return null
    }

    /** Streams a zstd-compressed layer through Alpine's `zstd -dc` without closing [input]. */
    private fun alpineZstdStream(alpine: Alpine, input: InputStream): InputStream {
        if (!File(alpine.root, "usr/bin/zstd").exists()) {
            val rc = alpine.run("apk add --no-cache zstd", Jobs::line, progress = true)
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
        Jobs.begin("Moving ${app.name} from ${src?.name ?: "another phone"}", app.name)
        var stoppedThere = false
        var replacing = false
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
            reconcileSync()

            Jobs.line("Turning ${app.name} off on ${src.name}")
            call("POST", "/api/modules/${app.id}/disable")
            stoppedThere = true
            val deadline = System.currentTimeMillis() + 120_000
            val svcNames = app.serviceNames.toSet()
            while (true) {
                val overview = call("GET", "/api/overview")
                val m = overview.getJSONObject("modules").getJSONArray("apps")
                    .let { a -> (0 until a.length()).map(a::getJSONObject) }
                    .first { it.getString("id") == app.id }
                val activeServices = overview.optJSONArray("services")?.let { s ->
                    (0 until s.length()).any { s.getJSONObject(it).optString("name") in svcNames }
                } ?: false
                if (m.optString("state") == "stopped" && !activeServices) break
                if (System.currentTimeMillis() > deadline) throw java.io.IOException("${app.name} didn't stop on ${src.name}")
                Thread.sleep(2000)
            }

            Jobs.line("Copying from ${src.name}…")
            val roots = apps.archiveRoots(app, cfg, alpine, library)
            val total = bytes + libraryBytes
            var shown = 0L
            // Longer than the stop above: a backup of the app over there has to finish first.
            val exportDeadline = System.currentTimeMillis() + 15 * 60_000
            while (true) {
                val res = cluster.peerStream(src, "/api/modules/${app.id}/export?library=${if (library) 1 else 0}")
                try {
                    if (res.status == 409 && System.currentTimeMillis() < exportDeadline) {
                        res.close()
                        Thread.sleep(1000)
                        continue
                    }
                    if (res.status != 200) throw java.io.IOException(try { org.json.JSONObject(res.text()).optString("error") } catch (_: Exception) { "" }.ifEmpty { "${src.name} answered ${res.status}" })
                    // Held stopped, so turning it on meanwhile can't start it on half-copied data.
                    withAppStopped(app) {
                        replacing = true
                        // Replace this phone's settings and database; a library is merged, never emptied.
                        for (p in app.data) alpine.removeGuest(p)
                        val lib = apps.libraryDir(app, cfg, alpine)?.canonicalFile
                        apps.dataDir(app).listFiles().orEmpty().filter { lib == null || it.canonicalFile != lib }.forEach(alpine::removeGuestHost)
                        AppArchive.read(roots, res.body, foldersOnly = true) { done ->
                            Jobs.reportBytes(done, total.takeIf { it > 0 }, JobProgressCore.PHASE_COPY)
                            if (done - shown >= maxOf(total / 20, 32L shl 20)) { shown = done; Jobs.line("  ${mb(done)} of ${mb(total)}") }
                        }
                    }
                    break
                } finally {
                    res.close()
                }
            }
            replacing = false
            Jobs.line("Copied ${mb(total)}")

            cfg.setDisabled(app.id, false)
            reconcileSync()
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
            // Turned on during the copy: keep it off, or the next reconcile starts it on partial data.
            if (replacing) cfg.setDisabled(app.id, true)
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
            val refused = LibraryDeleteCore.refuseWipe(library.path, Storage.volumes(this).map { it.root.path })
            if (refused != null) {
                Jobs.line("Kept the library: $refused")
                return
            }
            val sharing = apps.sharing(app).map { it.name }
            Jobs.line("Deleting everything in the library ${library.path}" + if (sharing.isEmpty()) "" else " (also used by ${sharing.joinToString(", ")})")
            library.listFiles().orEmpty().forEach(alpine::removeGuestHost)
        }
    }

    private fun shutdown() {
        val owned = ownedSupervisor ?: return
        try {
            Root.get(this).stop()
            owned.stop()
        } finally {
            ownedSupervisor = null
            if (supervisor === owned) supervisor = null
            // Daemons flush their own logs as they exit; this writes the job log's last lines.
            LogStore.flushAll()
        }
    }

    /**
     * Refusal message when new installs/updates must pause because RAM or storage is critically
     * full; null when work may proceed. An unreadable reading never blocks, like [ResourceGuardCore].
     */
    private fun newWorkRefusal(): String? {
        val d = runCatching { Device.snapshot(this) }.getOrNull() ?: return null
        val memory = ResourceGuardCore.blocksNewWork(ResourceGuardCore.level(d.ramFreeMb, d.ramTotalMb))
        val storage = ResourceGuardCore.blocksNewWork(ResourceGuardCore.level(d.storageFreeMb, d.storageTotalMb))
        return if (memory || storage) ResourceGuardCore.blockedMessage(memory, storage) else null
    }

    /**
     * Resource guard loop: one tick, then the next check scheduled at the interval the levels just seen
     * warrant ([ResourceGuardCore.nextCheckSeconds]). Scheduled here rather than with a fixed delay so
     * a throw inside the tick cannot cancel the schedule for good; the next check is always queued.
     */
    private fun resourceGuardLoop() {
        try {
            resourceGuardTick()
        } finally {
            if (!stopping && !scheduler.isShutdown) {
                try {
                    scheduler.schedule(
                        ::resourceGuardLoop,
                        ResourceGuardCore.nextCheckSeconds(ramLevel, storageLevel),
                        TimeUnit.SECONDS,
                    )
                } catch (_: RejectedExecutionException) {
                    // The service is going away; the next start schedules its own first check.
                }
            }
        }
    }

    /** Resource guard tick: warns while RAM or storage is WARN/CRITICAL full, blocks new work at CRITICAL, and
     *  restarts the modules the user marked when RAM is critically full and the panic state allows it. Never
     *  throws out of the loop: a bad reading or a failing notification is logged and the next tick still runs. */
    private fun resourceGuardTick() {
        if (stopping) return
        runCatching {
            val d = Device.snapshot(this)
            ramLevel = ResourceGuardCore.level(d.ramFreeMb, d.ramTotalMb)
            storageLevel = ResourceGuardCore.level(d.storageFreeMb, d.storageTotalMb)
            guardResource(d.ramFreeMb, d.ramTotalMb, memoryNotice)
            guardResource(d.storageFreeMb, d.storageTotalMb, storageNotice)
            panicStep(ramLevel)
        }.onFailure { Jobs.line("Resource guard: ${it.message ?: it.javaClass.simpleName}") }
    }

    /** One resource's guard step: notify on WARN/CRITICAL (throttled), clear the notice at OK. */
    private fun guardResource(freeMb: Long, totalMb: Long, n: GuardNotice) {
        val level = ResourceGuardCore.level(freeMb, totalMb)
        if (level == ResourceGuardCore.Level.OK) {
            if (n.level != null) {
                n.level = null
                runCatching { getSystemService(NotificationManager::class.java)?.cancel(n.notifyId) }
                Jobs.line("${n.label} guard: back below ${ResourceGuardCore.WARN_PCT}% used again")
            }
            return
        }
        val now = android.os.SystemClock.elapsedRealtime()
        if (!ResourceGuardCore.shouldNotify(level, n.level, n.at, now)) return
        n.level = level
        n.at = now
        val pct = ResourceGuardCore.usedPct(freeMb, totalMb)?.let { String.format(java.util.Locale.US, "%.0f", it) } ?: "?"
        val freeGb = String.format(java.util.Locale.US, "%.1f", freeMb / 1024.0)
        Jobs.line("${n.label} guard: " + (if (level == ResourceGuardCore.Level.CRITICAL) "critically " else "") +
            "full ($pct% used, $freeGb GB free)" + if (ResourceGuardCore.blocksNewWork(level)) "; new installs and updates are paused" else "")
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(n.channelId, getString(n.channelNameRes), NotificationManager.IMPORTANCE_HIGH))
        val (title, body) = when (level) {
            ResourceGuardCore.Level.CRITICAL -> getString(n.critTitle) to getString(n.critBody, pct, freeGb)
            else -> getString(n.warnTitle) to getString(n.warnBody, pct, freeGb)
        }
        val open = packageManager.getLaunchIntentForPackage(packageName)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val tap = open?.let { PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE) }
        nm.notify(n.notifyId, Notification.Builder(this, n.channelId)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .apply { tap?.let { setContentIntent(it) } }
            .build())
    }

    /**
     * RAM panic restart: memory is critically full, so restart the installed modules the user marked to free the
     * memory their processes hold before the phone restarts. A restart kills what is eating RAM — T3 Code's running
     * agents, for example — and brings the module back up, so it stays available instead of being switched off.
     * The Homedroid server and dashboard keep running; only the marked modules cycle.
     *
     * [ResourceGuardCore.decidePanicRestart] owns the hysteresis and the cooldown, so dipping to WARN and back does
     * not restart anything and one mark cannot be cycled more than once per [ResourceGuardCore.PANIC_COOLDOWN_MS].
     * Modules that are off, paused by a job, or not actually running hold no memory to free and are skipped, so a
     * module whose daemons are already down is not restarted over and over while RAM stays critically full.
     */
    private fun panicStep(level: ResourceGuardCore.Level) {
        // Only a critical reading can restart anything, and reading the catalog costs disk I/O on every tick.
        val targets = if (level == ResourceGuardCore.Level.CRITICAL) panicTargets() else emptyList()
        val decision = ResourceGuardCore.decidePanicRestart(
            level, panicState, targets.isNotEmpty(), android.os.SystemClock.elapsedRealtime(),
        )
        panicState = decision.next
        if (!decision.trigger) return
        val services = targets.flatMap { it.services }
        val names = targets.map { it.name }
        if (services.isEmpty() || names.isEmpty()) return
        Jobs.line("Resource guard: RAM critically full; restarting ${names.joinToString()} to free memory")
        // Queued on the worker that owns the supervisor instead of startForegroundService, which this
        // scheduler thread would have to post back through the main thread anyway.
        worker.execute { reconcileNow(services.toSet()) }
        notifyPanicRestart(names.joinToString())
    }

    /** A module the panic restart may cycle: its display name and only the services of it that are running. */
    private class PanicTarget(val name: String, val services: List<String>)

    /** The installed modules whose running services the panic restart may cycle right now, in catalog order. */
    private fun panicTargets(): List<PanicTarget> {
        val cfg = Config(this)
        val installed = Apps(this, Paths(this)).installed()
        val ids = installed.map { it.id }
        val servicesById = installed.associate { it.id to it.serviceNames }
        val running = supervisor?.daemons.orEmpty().map { it.spec.name }.toSet()
        val targets = ResourceGuardCore.panicStopTargets(
            ids,
            ids.filter { cfg.isDisabled(it) }.toSet(),
            ids.filter { cfg.panicStop(it) }.toSet(),
            PausedApps.snapshot(),
            running,
        ) { servicesById[it].orEmpty() }
        val byId = installed.associateBy { it.id }
        return targets.mapNotNull { id ->
            val runningHere = servicesById[id].orEmpty().filter { it in running }
            byId[id]?.let { app -> runningHere.takeIf { it.isNotEmpty() }?.let { PanicTarget(app.name, it) } }
        }
    }

    /** Tells the user the panic restart cycled [names] to save the phone, on the memory channel so it sits beside the RAM warning. */
    private fun notifyPanicRestart(names: String) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(MEMORY_CHANNEL, getString(R.string.memory_guard_channel), NotificationManager.IMPORTANCE_HIGH))
        val body = getString(R.string.panic_stop_body, names)
        val open = packageManager.getLaunchIntentForPackage(packageName)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val tap = open?.let { PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE) }
        nm.notify(PANIC_STOP_NOTIFICATION_ID, Notification.Builder(this, MEMORY_CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(getString(R.string.panic_stop_title))
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .apply { tap?.let { setContentIntent(it) } }
            .build())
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
