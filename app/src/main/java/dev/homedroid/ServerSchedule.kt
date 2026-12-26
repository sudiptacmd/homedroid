package dev.homedroid

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId

/**
 * Quiet-hours scheduler backed by [AlarmManager] (no root required).
 *
 * Keeps its own persisted `paused_modules` set separate from [Config.isDisabled] so user-disabled
 * modules stay off across wake-ups and disabling/changing the schedule restores only modules that
 * the schedule paused.
 */
object ServerSchedule {
    const val ACTION_TRANSITION = "dev.homedroid.SCHEDULE_TRANSITION"
    const val EXTRA_ACTION = "action"
    const val EXTRA_AT = "at"

    private const val TAG = "ServerSchedule"
    private const val PREFS = "schedule"
    private const val KEY_CONFIG = "config"
    private const val KEY_PAUSED_SERVER = "paused_server"
    private const val KEY_PAUSED_MODULES = "paused_modules"
    private const val REQUEST_CODE = 3901
    private const val CHANNEL = "schedule"
    private const val NOTIFICATION_ID = 3901

    private val lock = Any()
    @Volatile private var cachedPausedModules: Set<String>? = null
    @Volatile private var cachedPausedServer: Boolean? = null

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(ctx: Context): ServerScheduleCore.Config = synchronized(lock) {
        ServerScheduleCore.lenient(prefs(ctx).getString(KEY_CONFIG, null))
    }

    fun isPausedBySchedule(ctx: Context): Boolean {
        cachedPausedServer?.let { return it }
        return synchronized(lock) {
            cachedPausedServer ?: prefs(ctx).getBoolean(KEY_PAUSED_SERVER, false).also { cachedPausedServer = it }
        }
    }

    /** Fast non-blocking read for status polls and [Services.enabled]. */
    fun pausedModules(ctx: Context): Set<String> {
        cachedPausedModules?.let { return it }
        return synchronized(lock) {
            cachedPausedModules ?: prefs(ctx).getStringSet(KEY_PAUSED_MODULES, null)?.toSet().orEmpty()
                .also { cachedPausedModules = it }
        }
    }

    private fun setPausedState(ctx: Context, server: Boolean, modules: Set<String>) {
        synchronized(lock) {
            prefs(ctx).edit()
                .putBoolean(KEY_PAUSED_SERVER, server)
                .putStringSet(KEY_PAUSED_MODULES, modules.toSet())
                .commit()
            cachedPausedServer = server
            cachedPausedModules = modules.toSet()
        }
    }

    /** Called when the server starts (including manually) so stale pause state clears. */
    fun clearPausedBySchedule(ctx: Context) {
        if (!isPausedBySchedule(ctx)) return
        synchronized(lock) {
            prefs(ctx).edit().putBoolean(KEY_PAUSED_SERVER, false).commit()
            cachedPausedServer = false
        }
    }

    /** Called when the user manually enables or disables a module, lifting any schedule hold on it. */
    fun unpauseModule(ctx: Context, id: String) {
        val current = pausedModules(ctx)
        if (id !in current) return
        synchronized(lock) {
            val latest = prefs(ctx).getStringSet(KEY_PAUSED_MODULES, null)?.toMutableSet() ?: return
            if (!latest.remove(id)) return
            prefs(ctx).edit().putStringSet(KEY_PAUSED_MODULES, latest).commit()
            cachedPausedModules = latest.toSet()
        }
    }

    fun exactAlarmAllowed(ctx: Context): Boolean {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) am.canScheduleExactAlarms() else true
    }

    fun batteryOptimizationIgnored(ctx: Context): Boolean {
        val pm = ctx.getSystemService(PowerManager::class.java) ?: return false
        return pm.isIgnoringBatteryOptimizations(ctx.packageName)
    }

    fun statusJson(
        ctx: Context,
        apps: Apps? = null,
        appCfg: Config? = null,
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): JSONObject {
        val config = load(ctx)
        val quiet = config.isQuiet(now, zone)
        val next = config.nextTransition(now, zone)
        val pausedMods = pausedModules(ctx).sorted()
        val cfg = appCfg ?: Config(ctx)
        val catalogApps = apps ?: Apps(ctx, Paths(ctx))
        val byId = catalogApps.catalog.associateBy { it.id }
        val installed = catalogApps.installed().sortedBy { it.name.lowercase() }
        val available = JSONArray()
        val seen = HashSet<String>()
        for (app in installed) {
            seen += app.id
            available.put(
                JSONObject()
                    .put("id", app.id)
                    .put("name", app.name)
                    .put("installed", true)
                    .put("enabled", !cfg.isDisabled(app.id))
            )
        }
        for (savedId in config.modules) {
            if (!seen.add(savedId)) continue
            val app = byId[savedId]
            available.put(
                JSONObject()
                    .put("id", savedId)
                    .put("name", app?.name ?: savedId)
                    .put("installed", false)
                    .put("enabled", false)
            )
        }
        return config.toJson()
            .put("quiet", quiet)
            .put("pausedBySchedule", isPausedBySchedule(ctx))
            .put("pausedModules", JSONArray(pausedMods))
            .put("nextTransition", next?.toJson() ?: JSONObject.NULL)
            .put("exactAlarmAllowed", exactAlarmAllowed(ctx))
            .put("batteryOptimizationIgnored", batteryOptimizationIgnored(ctx))
            .put("timezone", zone.id)
            .put("availableModules", available)
    }

    /** Validates, persists, applies immediately and arms the next alarm. Returns `(status, null)` or `(null, error)`. */
    fun save(
        ctx: Context,
        posted: JSONObject,
        knownModuleIds: Set<String>,
        delayServerStopMs: Long = 0L,
    ): Pair<JSONObject?, String?> {
        val app = ctx.applicationContext
        val current = load(app)
        val (next, err) = ServerScheduleCore.parse(posted, current, knownModuleIds)
        if (err != null) return null to err
        saveConfig(app, next, delayServerStopMs)
        return statusJson(app) to null
    }

    fun saveConfig(ctx: Context, config: ServerScheduleCore.Config, delayServerStopMs: Long = 0L) {
        val app = ctx.applicationContext
        synchronized(lock) {
            prefs(app).edit().putString(KEY_CONFIG, config.toJson().toString()).commit()
        }
        applyNow(app, config, Instant.now(), ZoneId.systemDefault(), delayServerStopMs)
    }

    /** Re-arms the next transition alarm (boot, app update, clock or time-zone change). */
    fun reschedule(ctx: Context) {
        val app = ctx.applicationContext
        val config = load(app)
        if (!config.enabled) {
            cancelAlarm(app)
            return
        }
        val now = Instant.now()
        val zone = ZoneId.systemDefault()
        if (config.mode == ServerScheduleCore.Mode.MODULES) {
            val quiet = config.isQuiet(now, zone)
            val desired = if (quiet) computeModulesToPause(app, config) else emptySet()
            val prev = pausedModules(app)
            if (prev != desired || isPausedBySchedule(app)) {
                setPausedState(app, server = false, modules = desired)
                if (ServerService.active) ServerService.reconcile(app)
            }
        }
        armNext(app, config, now, zone)
    }

    /** Called by [BootReceiver] on boot/update; holds autostart if a SERVER quiet window is active. */
    fun shouldHoldServerAtBoot(ctx: Context): Boolean {
        val app = ctx.applicationContext
        val config = load(app)
        val hold = ServerScheduleCore.shouldHoldServerAtBoot(config, Instant.now(), ZoneId.systemDefault())
        if (hold) setPausedState(app, server = true, modules = emptySet())
        return hold
    }

    /** Handles a scheduled alarm transition and immediately arms the following transition. */
    fun handleAlarm(ctx: Context, expectedAction: String?, expectedAtMillis: Long) {
        val app = ctx.applicationContext
        val config = load(app)
        if (!config.enabled) {
            val hadPaused = isPausedBySchedule(app) || pausedModules(app).isNotEmpty()
            setPausedState(app, server = false, modules = emptySet())
            cancelAlarm(app)
            if (hadPaused && ServerService.active) ServerService.reconcile(app)
            return
        }
        val zone = ZoneId.systemDefault()
        val now = ServerScheduleCore.effectiveAlarmNow(Instant.now(), expectedAtMillis)
        val quiet = config.isQuiet(now, zone)
        if (quiet) {
            if (config.mode == ServerScheduleCore.Mode.SERVER) {
                setPausedState(app, server = true, modules = emptySet())
                if (ServerService.active) ServerService.stop(app)
                Jobs.line("Server schedule: quiet hours started, stopping server")
            } else {
                val toPause = computeModulesToPause(app, config)
                setPausedState(app, server = false, modules = toPause)
                if (ServerService.active) ServerService.reconcile(app)
                Jobs.line("Server schedule: quiet hours started, paused ${toPause.size} module(s)")
            }
        } else {
            val wasServerPaused = isPausedBySchedule(app)
            val hadPausedModules = pausedModules(app).isNotEmpty()
            setPausedState(app, server = false, modules = emptySet())
            if (config.mode == ServerScheduleCore.Mode.SERVER) {
                if ((wasServerPaused || expectedAction == ServerScheduleCore.Action.START.wire) && !ServerService.active) {
                    runCatching {
                        ServerService.start(app)
                        Jobs.line("Server schedule: quiet hours ended, starting server")
                    }.onFailure { err ->
                        val msg = err.message ?: err.javaClass.simpleName
                        Log.w(TAG, "Scheduled server start blocked by Android: $msg", err)
                        Jobs.line("Server schedule: could not start server automatically ($msg)")
                        notifyStartBlocked(app)
                    }
                }
            } else if (hadPausedModules && ServerService.active) {
                ServerService.reconcile(app)
                Jobs.line("Server schedule: quiet hours ended, resumed scheduled modules")
            }
        }
        armNext(app, config, now, zone)
    }

    private fun applyNow(
        ctx: Context,
        config: ServerScheduleCore.Config,
        now: Instant,
        zone: ZoneId,
        delayServerStopMs: Long,
    ) {
        if (!config.enabled) {
            val hadModules = pausedModules(ctx).isNotEmpty()
            setPausedState(ctx, server = false, modules = emptySet())
            cancelAlarm(ctx)
            if (hadModules && ServerService.active) ServerService.reconcile(ctx)
            return
        }
        val quiet = config.isQuiet(now, zone)
        if (!quiet) {
            val hadModules = pausedModules(ctx).isNotEmpty()
            setPausedState(ctx, server = false, modules = emptySet())
            if (hadModules && ServerService.active) ServerService.reconcile(ctx)
        } else if (config.mode == ServerScheduleCore.Mode.SERVER) {
            setPausedState(ctx, server = true, modules = emptySet())
            if (ServerService.active) {
                if (delayServerStopMs > 0L) {
                    Thread({
                        try {
                            Thread.sleep(delayServerStopMs)
                        } catch (_: InterruptedException) {
                            return@Thread
                        }
                        if (isPausedBySchedule(ctx) && ServerService.active) {
                            ServerService.stop(ctx)
                        }
                    }, "schedule-stop").apply { isDaemon = true; start() }
                } else {
                    ServerService.stop(ctx)
                }
            }
        } else {
            val toPause = computeModulesToPause(ctx, config)
            val prev = pausedModules(ctx)
            setPausedState(ctx, server = false, modules = toPause)
            if (prev != toPause && ServerService.active) ServerService.reconcile(ctx)
        }
        armNext(ctx, config, now, zone)
    }

    private fun computeModulesToPause(ctx: Context, config: ServerScheduleCore.Config): Set<String> {
        val paths = Paths(ctx)
        val apps = Apps(ctx, paths)
        val cfg = Config(ctx)
        val installed = apps.installed().map { it.id }.toSet()
        val disabled = installed.filter { cfg.isDisabled(it) }.toSet()
        return ServerScheduleCore.modulesToPause(config, installed, disabled)
    }

    private fun pendingIntent(ctx: Context, transition: ServerScheduleCore.Transition? = null): PendingIntent {
        val intent = Intent(ctx, ScheduleReceiver::class.java).setAction(ACTION_TRANSITION)
        if (transition != null) {
            intent.putExtra(EXTRA_ACTION, transition.action.wire)
            intent.putExtra(EXTRA_AT, transition.at.toEpochMilli())
        }
        return PendingIntent.getBroadcast(
            ctx,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun armNext(ctx: Context, config: ServerScheduleCore.Config, now: Instant, zone: ZoneId) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val next = config.nextTransition(now, zone)
        if (next == null) {
            cancelAlarm(ctx)
            return
        }
        val pi = pendingIntent(ctx, next)
        val atMs = next.at.toEpochMilli()
        val useExact = exactAlarmAllowed(ctx)
        if (useExact) {
            try {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pi)
                return
            } catch (e: SecurityException) {
                Log.w(TAG, "Exact alarm denied, falling back to inexact alarm", e)
            }
        }
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pi)
    }

    private fun cancelAlarm(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        am.cancel(pendingIntent(ctx))
    }

    private fun notifyStartBlocked(ctx: Context) {
        runCatching {
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL,
                    ctx.getString(R.string.schedule_channel_name),
                    NotificationManager.IMPORTANCE_DEFAULT,
                )
            )
            val open = PendingIntent.getActivity(
                ctx,
                0,
                Intent(ctx, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )
            val notification = Notification.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(ctx.getString(R.string.schedule_notify_start_blocked_title))
                .setContentText(ctx.getString(R.string.schedule_notify_start_blocked_body))
                .setStyle(Notification.BigTextStyle().bigText(ctx.getString(R.string.schedule_notify_start_blocked_body)))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            nm.notify(NOTIFICATION_ID, notification)
        }.onFailure { err ->
            Log.w(TAG, "Could not post schedule notification: ${err.message ?: err.javaClass.simpleName}")
        }
    }
}
