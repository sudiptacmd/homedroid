package dev.homedroid

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.app.PendingIntent
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Keeps a phone that lives on its charger out of the range that ages (and swells) batteries.
 * Android can't stop charging without root, so the charger is plugged into a smart plug and
 * the guard asks it to switch: off when the battery reaches the upper level, on again at the
 * lower one. The two requests are plain web addresses the user enters (a Shelly or Tasmota
 * plug on the network, a Home Assistant webhook); nothing else is contacted.
 *
 * With the "root" control the phone stays plugged in and the guard writes the kernel's own
 * charging switch instead ([BatteryGuardCore.CHARGE_CONTROLS]) through [Root]; it never writes
 * unless root features are on and granted, and it always writes "charge" again when it lets go
 * (turned off, switched back to the plug, server stopped, or root about to be turned off).
 *
 * Runs while the server does. Reading the status never touches the network. Every request to
 * the plug, from the clock or from a "test" button, runs on the one [clock] thread, so two
 * requests never race and each reads the settings when it starts, not when it was queued.
 *
 * The addresses can carry a token. They are stored with the secrets and never leave the phone
 * again: the API returns [BatteryGuardCore.mask]ed forms, and results are named by kind.
 */
class BatteryGuard(context: Context, private val cfg: Config) {
    private val ctx: Context = context.applicationContext
    private var clock: ScheduledExecutorService? = null

    private class Sent(val action: BatteryGuardCore.Action, val at: Long, val outcome: BatteryGuardCore.Outcome, val again: Boolean = false)
    /** Guards the saved settings, [generation] and [last]. */
    private val lock = Any()
    /** Counts saves, so the result of a request made with older settings is not recorded over newer ones. */
    private var generation = 0
    private var last: Sent? = null
    /** Root control: whether charging is allowed as last written (null: not known). Under [lock]. */
    private var allowed: Boolean? = null
    /** The detected control file, "" when the phone has none; null until looked (and again when root is off). Under [lock]. */
    private var controlFile: String? = null

    /** Since when the guard has wanted the charger on without the phone charging; only the clock thread uses these. */
    private var onSince: Long? = null
    private var warned: BatteryGuardCore.Warning? = null
    private var warnedAt = 0L

    /** A notification that the phone isn't getting power, repeated at most hourly; cleared once it charges. */
    private fun warn(w: BatteryGuardCore.Warning?, level: Int, now: Long) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (w == null) {
            // Unconditionally: a warning shown before the app restarted is still on screen.
            nm.cancel(NOTIFICATION_ID)
            warned = null
            return
        }
        if (!BatteryGuardCore.shouldNotify(w, warned, warnedAt, now)) return
        warned = w; warnedAt = now
        val (title, body) = when (w) {
            BatteryGuardCore.Warning.CRITICAL -> ctx.getString(R.string.battery_guard_critical_title, level) to
                ctx.getString(R.string.battery_guard_critical_body)
            BatteryGuardCore.Warning.NOT_CHARGING -> ctx.getString(R.string.battery_guard_not_charging_title) to
                ctx.getString(R.string.battery_guard_not_charging_body, (BatteryGuardCore.WARN_AFTER_MS / 60_000).toInt(), level)
        }
        Jobs.line("Battery guard: " + if (w == BatteryGuardCore.Warning.CRITICAL) "battery at $level% and not charging" else "charging hasn't resumed ($level%)")
        nm.createNotificationChannel(NotificationChannel(CHANNEL, ctx.getString(R.string.battery_guard_channel), NotificationManager.IMPORTANCE_HIGH))
        val open = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val tap = open?.let { PendingIntent.getActivity(ctx, 0, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE) }
        nm.notify(NOTIFICATION_ID, Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .apply { tap?.let { setContentIntent(it) } }
            .setAutoCancel(true)
            .build())
    }

    @Synchronized fun start() {
        instance = this
        if (clock != null) return
        clock = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "battery-guard").apply { isDaemon = true } }
            .also { it.scheduleWithFixedDelay(::tick, 20, 60, TimeUnit.SECONDS) }
    }

    /** Stops the clock. A guard that was on asks the plug to switch on first, so a stopped server never leaves the charger cut. */
    @Synchronized fun stop() {
        val s = synchronized(lock) { settings() }
        release(BatteryGuardCore.releaseUrl(cfg.batteryGuardEnabled, false, s, s), s.method)
        val c = clock
        clock = null
        if (instance === this) instance = null
        val root = BatteryGuardCore.releaseRoot(cfg.batteryGuardEnabled, s, false, s)
        if (c == null) { if (root) releaseRoot(); return }
        // Queued behind a tick that is writing right now, so the last write is always "charge".
        if (root) try { c.submit { releaseRoot() } } catch (_: Exception) { releaseRoot() }
        c.shutdown()
        try { if (!c.awaitTermination(RELEASE_WAIT_S, TimeUnit.SECONDS)) c.shutdownNow() } catch (_: InterruptedException) { c.shutdownNow() }
    }

    /** Turns the guard on or off (the module card's switch), switching the plug on when it goes off. */
    fun setEnabled(on: Boolean) {
        val (url, method, root) = synchronized(lock) {
            val s = settings()
            val url = BatteryGuardCore.releaseUrl(cfg.batteryGuardEnabled, on, s, s)
            val root = BatteryGuardCore.releaseRoot(cfg.batteryGuardEnabled, s, on, s)
            cfg.batteryGuardEnabled = on
            if (url != null || root) { generation++; last = null }
            Triple(url, s.method, root)
        }
        release(url, method)
        if (root) releaseRootSoon()
    }

    /**
     * Root is about to be turned off (the shell closes right after): charging is resumed first, and
     * we wait for it, because afterwards nothing could write the control any more.
     */
    private fun beforeRootOff() {
        val s = synchronized(lock) { settings() }
        if (!BatteryGuardCore.releaseRoot(cfg.batteryGuardEnabled, s, false, s)) return
        val c = running()
        if (c == null) { releaseRoot(); return }
        try { c.submit { releaseRoot() }.get(RELEASE_WAIT_S, TimeUnit.SECONDS) } catch (_: Exception) { }
    }

    /** Resumes charging on the clock thread when it runs (after any write in flight), else on a thread of its own. */
    private fun releaseRootSoon() {
        val c = running()
        try { if (c != null) { c.execute { releaseRoot() }; return } } catch (_: Exception) { }
        Thread({ releaseRoot() }, "battery-guard-release").apply { isDaemon = true }.start()
    }

    /**
     * Writes "charge" to the control file, if root is ready. Nothing is written when root is off,
     * which can't be fixed from here: the log says so.
     */
    private fun releaseRoot() {
        synchronized(lock) { allowed = null }
        val root = Root.get(ctx)
        if (!root.ready) { Jobs.line("Battery guard: stopped, but root isn't available to resume charging; if the phone isn't charging, unplug and replug it"); return }
        val file = locate()
        if (file.isEmpty()) return
        val control = BatteryGuardCore.CHARGE_CONTROLS.first { it.path == file }
        val o = BatteryGuardCore.writeOutcome(root.run(BatteryGuardCore.writeScript(control, BatteryGuardCore.Action.ON)).code)
        if (o.ok) synchronized(lock) { allowed = true }
        Jobs.line("Battery guard: stopped, resumed charging" + if (o.ok) "" else " (${o.text}); check that the phone charges")
    }

    /** The control file to use: cached, else looked up through root. "" when none exists, or when root couldn't say. */
    private fun locate(): String {
        synchronized(lock) { controlFile }?.let { return it }
        val r = Root.get(ctx).run(BatteryGuardCore.detectScript())
        if (r.code != 0) return ""
        val found = BatteryGuardCore.pickControl(r.output)?.path ?: ""
        synchronized(lock) { controlFile = found }
        return found
    }

    /**
     * Best effort, off the caller's thread: asks the plug at [url] to switch on. Runs on its own
     * thread rather than the clock, which may be shutting down.
     */
    private fun release(url: String?, method: String) {
        if (url == null) return
        Thread({
            val outcome = BatteryGuardPlug.request(url, method)
            Jobs.line("Battery guard: stopped, asked the plug to switch on" + if (outcome.ok) "" else " (${outcome.text}); check that the charger has power")
        }, "battery-guard-release").apply { isDaemon = true }.start()
    }

    @Synchronized private fun running() = clock

    private fun settings() = BatteryGuardCore.Settings(cfg.batteryGuardLow, cfg.batteryGuardHigh, cfg.batteryGuardMethod, cfg.batteryGuardOnUrl, cfg.batteryGuardOffUrl, cfg.batteryGuardControl)

    private fun tick() {
        try {
            if (!cfg.batteryGuardEnabled) { onSince = null; warn(null, 0, 0); return }
            val s = synchronized(lock) { settings() }
            if (!s.configured) return
            val d = Device(ctx)
            val now = System.currentTimeMillis()
            // With root control only the low-battery warning applies: the not-charging one is about the plug.
            if (s.root) { onSince = null; warn(BatteryGuardCore.warning(d.batteryPercent, d.charging, null, now, s.low), d.batteryPercent, now); tickRoot(s, d.batteryPercent); return }
            val wanted = BatteryGuardCore.decide(d.batteryPercent, d.charging, s.low, s.high)
            onSince = when {
                d.charging -> null
                wanted == BatteryGuardCore.Action.ON -> onSince ?: now
                else -> onSince
            }
            warn(BatteryGuardCore.warning(d.batteryPercent, d.charging, onSince, now, s.low), d.batteryPercent, now)
            val action = wanted ?: return
            val before = synchronized(lock) { last }
            if (!BatteryGuardCore.due(action, before?.action, before?.at ?: 0, System.currentTimeMillis())) return
            val sent = send(action) ?: return
            if (before?.action != action || !sent.outcome.ok)
                Jobs.line("Battery guard: ${d.batteryPercent}%, asked the plug to switch ${action.id}" + if (sent.outcome.ok) "" else " (${sent.outcome.text})")
        } catch (_: Exception) {
            // A failed check is tried again on the next tick.
        }
    }

    /** One check with root control. Only called on the [clock] thread. A failed write is simply decided again on the next tick. */
    private fun tickRoot(s: BatteryGuardCore.Settings, level: Int) {
        if (!Root.get(ctx).ready) { synchronized(lock) { controlFile = null }; return }
        val file = locate()
        if (file.isEmpty()) return
        val control = BatteryGuardCore.CHARGE_CONTROLS.first { it.path == file }
        val (known, made) = synchronized(lock) { allowed to generation }
        val due = BatteryGuardCore.decideRoot(level, known, s.low, s.high)
        // Some drivers (sm8150_bms on Pixel 4 XL) reset the control to "charge" on USB replug, so
        // while we hold a stop the file is read back. A failed read or an unknown format changes nothing.
        val again = due == null && known == false && Root.get(ctx).run(BatteryGuardCore.readScript(control)).let {
            it.code == 0 && BatteryGuardCore.stopWasUndone(level, known, BatteryGuardCore.parseControl(control, it.output), s.low)
        }
        val action = due ?: if (again) BatteryGuardCore.Action.OFF else return
        val before = synchronized(lock) { last }
        val sent = Sent(action, System.currentTimeMillis(), BatteryGuardCore.writeOutcome(Root.get(ctx).run(BatteryGuardCore.writeScript(control, action)).code), again)
        synchronized(lock) {
            // What the hardware does is recorded whatever happened to the settings meanwhile; a release
            // queued behind this tick writes "charge" after it.
            if (sent.outcome.ok) allowed = action == BatteryGuardCore.Action.ON
            if (made == generation) last = sent
        }
        // Logged once, not every minute, even for a control that keeps reading "charge".
        if (before?.action != action || before.outcome.ok != sent.outcome.ok || (again && !before.again))
            Jobs.line("Battery guard: $level%, ${if (again) "charging came back on by itself; stopped" else if (action == BatteryGuardCore.Action.OFF) "stopped" else "resumed"} charging" + if (sent.outcome.ok) "" else " (${sent.outcome.text}); trying again next minute")
    }

    /**
     * Sends the request for [action] with the settings as they are now and records how it went,
     * unless the settings were saved meanwhile. Null when that address isn't saved. Only called
     * on the [clock] thread.
     */
    private fun send(action: BatteryGuardCore.Action): Sent? {
        val (s, made) = synchronized(lock) { settings() to generation }
        val url = s.url(action)
        if (url.isEmpty()) return null
        val sent = Sent(action, System.currentTimeMillis(), BatteryGuardPlug.request(url, s.method))
        synchronized(lock) { if (made == generation) last = sent }
        return sent
    }

    // --- the API (/api/battery-guard) ------------------------------------------------------

    fun json(): JSONObject {
        val (s, l) = synchronized(lock) { settings() to last }
        val d = Device(ctx)
        val (known, file) = synchronized(lock) { allowed to controlFile }
        val ready = Root.get(ctx).ready
        val state = if (s.root) BatteryGuardCore.rootState(cfg.batteryGuardEnabled, ready, file, d.batteryPercent, known, s.low, s.high)
            else BatteryGuardCore.state(cfg.batteryGuardEnabled, s.configured, d.batteryPercent, d.charging, s.low, s.high)
        return JSONObject()
            .put("enabled", cfg.batteryGuardEnabled)
            .put("state", state)
            .put("control", s.control).put("rootReady", ready).put("controlFile", file ?: JSONObject.NULL)
            .put("battery", JSONObject().put("level", d.batteryPercent).put("charging", d.charging).put("tempC", d.batteryTempC.toDouble()))
            .put("low", s.low).put("high", s.high).put("method", s.method)
            .put("onUrl", BatteryGuardCore.mask(s.onUrl)).put("offUrl", BatteryGuardCore.mask(s.offUrl))
            .put("last", if (l == null) JSONObject.NULL else JSONObject().put("action", l.action.id).put("time", l.at / 1000)
                .put("ok", l.outcome.ok).put("code", l.outcome.code).put("status", l.outcome.status))
    }

    private fun error(status: Int, code: String, message: String) = Response.json(JSONObject().put("error", message).put("code", code), status)

    fun handle(r: Request, seg: List<String>, fromPeer: Boolean = false): Response {
        return when {
            r.method == "GET" && seg.isEmpty() -> Response.json(json())
            r.method == "POST" && seg.isEmpty() -> {
                val o = r.json()
                // Root control writes the kernel's charging switch: like the other root features it is only changed on this phone.
                if (fromPeer && (o.optString("control") == BatteryGuardCore.CONTROL_ROOT || cfg.batteryGuardControl == BatteryGuardCore.CONTROL_ROOT))
                    return error(403, "peer", "Root features can only be changed on this phone")
                val ready = Root.get(ctx).ready
                // Looked up before taking the lock: going to root is checked against the files this phone has.
                val file = if (o.optString("control") == BatteryGuardCore.CONTROL_ROOT && ready) detectNow() else null
                val (released, method, releasedRoot) = synchronized(lock) {
                    val before = settings()
                    val wasEnabled = cfg.batteryGuardEnabled
                    val s = BatteryGuardCore.settings(o, before, ready, file ?: controlFile).getOrElse {
                        return error(400, (it as? BatteryGuardCore.Invalid)?.code ?: "invalid", it.message ?: "Invalid settings")
                    }
                    if (o.has("enabled")) cfg.batteryGuardEnabled = o.optBoolean("enabled")
                    cfg.batteryGuardLow = s.low; cfg.batteryGuardHigh = s.high; cfg.batteryGuardMethod = s.method
                    cfg.batteryGuardOnUrl = s.onUrl; cfg.batteryGuardOffUrl = s.offUrl; cfg.batteryGuardControl = s.control
                    // New addresses or levels: the next tick acts at once instead of waiting out a retry,
                    // and a request still in flight with the old ones no longer reports here.
                    generation++; last = null
                    Triple(BatteryGuardCore.releaseUrl(wasEnabled, cfg.batteryGuardEnabled, before, s), before.method,
                        BatteryGuardCore.releaseRoot(wasEnabled, before, cfg.batteryGuardEnabled, s))
                }
                release(released, method)
                if (releasedRoot) releaseRootSoon()
                Response.json(json())
            }
            r.method == "POST" && seg == listOf("test") -> {
                val action = BatteryGuardCore.Action.of(r.json().optString("action")) ?: return error(400, "action", "Test \"on\" or \"off\"")
                if (cfg.batteryGuardControl == BatteryGuardCore.CONTROL_ROOT) return error(409, "control", "The charging control is root, not a smart plug")
                fun unset() = error(409, "no_${action.id}_url", "Save the \"${action.id}\" address first")
                if (synchronized(lock) { settings() }.url(action).isEmpty()) return unset()
                val clock = running() ?: return error(503, "stopped", "Battery guard isn't running")
                val queued = try { clock.submit<Sent?> { send(action) } } catch (_: Exception) { return error(503, "stopped", "Battery guard isn't running") }
                val sent = try {
                    queued.get(TEST_WAIT_S, TimeUnit.SECONDS)
                } catch (_: TimeoutException) {
                    queued.cancel(false)
                    return error(503, "busy", "The plug is still answering an earlier request. Try again in a moment")
                } catch (_: Exception) {
                    return error(503, "stopped", "Battery guard isn't running")
                } ?: return unset()
                if (sent.outcome.ok) Response.json(json()) else Response.json(json().put("error", sent.outcome.text).put("code", sent.outcome.code), 502)
            }
            else -> error(404, "not_found", "No such battery guard endpoint")
        }
    }

    /** Looks the control file up on the clock thread, so it can't overlap a write. Null when that took too long. */
    private fun detectNow(): String? {
        val c = running() ?: return null
        return try { c.submit<String> { locate() }.get(DETECT_WAIT_S, TimeUnit.SECONDS) } catch (_: Exception) { null }
    }

    companion object {
        @Volatile private var instance: BatteryGuard? = null
        /** Called before root features are turned off, while root can still write: resumes charging if the guard held it back. */
        fun beforeRootOff() { instance?.beforeRootOff() }

        private const val RELEASE_WAIT_S = 8L
        private const val DETECT_WAIT_S = 25L
        /** Long enough for a test to wait out one request already in flight and then make its own. */
        private const val TEST_WAIT_S = 2L * (BatteryGuardPlug.CONNECT_MS + BatteryGuardPlug.READ_MS) / 1000 + 2
        const val CHANNEL = "battery-guard"
        const val NOTIFICATION_ID = 4200
    }
}
