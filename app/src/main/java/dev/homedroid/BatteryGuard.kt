package dev.homedroid

import android.content.Context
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

    private class Sent(val action: BatteryGuardCore.Action, val at: Long, val outcome: BatteryGuardCore.Outcome)
    /** Guards the saved settings, [generation] and [last]. */
    private val lock = Any()
    /** Counts saves, so the result of a request made with older settings is not recorded over newer ones. */
    private var generation = 0
    private var last: Sent? = null

    @Synchronized fun start() {
        if (clock != null) return
        clock = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "battery-guard").apply { isDaemon = true } }
            .also { it.scheduleWithFixedDelay(::tick, 20, 60, TimeUnit.SECONDS) }
    }

    @Synchronized fun stop() { clock?.shutdownNow(); clock = null }

    @Synchronized private fun running() = clock

    private fun settings() = BatteryGuardCore.Settings(cfg.batteryGuardLow, cfg.batteryGuardHigh, cfg.batteryGuardMethod, cfg.batteryGuardOnUrl, cfg.batteryGuardOffUrl)

    private fun tick() {
        try {
            if (!cfg.batteryGuardEnabled) return
            val s = synchronized(lock) { settings() }
            if (!s.configured) return
            val d = Device(ctx)
            val action = BatteryGuardCore.decide(d.batteryPercent, d.charging, s.low, s.high) ?: return
            val before = synchronized(lock) { last }
            if (!BatteryGuardCore.due(action, before?.action, before?.at ?: 0, System.currentTimeMillis())) return
            val sent = send(action) ?: return
            if (before?.action != action || !sent.outcome.ok)
                Jobs.line("Battery guard: ${d.batteryPercent}%, asked the plug to switch ${action.id}" + if (sent.outcome.ok) "" else " (${sent.outcome.text})")
        } catch (_: Exception) {
            // A failed check is tried again on the next tick.
        }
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
        return JSONObject()
            .put("enabled", cfg.batteryGuardEnabled)
            .put("state", BatteryGuardCore.state(cfg.batteryGuardEnabled, s.configured, d.batteryPercent, d.charging, s.low, s.high))
            .put("battery", JSONObject().put("level", d.batteryPercent).put("charging", d.charging).put("tempC", d.batteryTempC.toDouble()))
            .put("low", s.low).put("high", s.high).put("method", s.method)
            .put("onUrl", BatteryGuardCore.mask(s.onUrl)).put("offUrl", BatteryGuardCore.mask(s.offUrl))
            .put("last", if (l == null) JSONObject.NULL else JSONObject().put("action", l.action.id).put("time", l.at / 1000)
                .put("ok", l.outcome.ok).put("code", l.outcome.code).put("status", l.outcome.status))
    }

    private fun error(status: Int, code: String, message: String) = Response.json(JSONObject().put("error", message).put("code", code), status)

    fun handle(r: Request, seg: List<String>): Response {
        return when {
            r.method == "GET" && seg.isEmpty() -> Response.json(json())
            r.method == "POST" && seg.isEmpty() -> {
                val o = r.json()
                synchronized(lock) {
                    val s = BatteryGuardCore.settings(o, settings()).getOrElse {
                        return error(400, (it as? BatteryGuardCore.Invalid)?.code ?: "invalid", it.message ?: "Invalid settings")
                    }
                    if (o.has("enabled")) cfg.batteryGuardEnabled = o.optBoolean("enabled")
                    cfg.batteryGuardLow = s.low; cfg.batteryGuardHigh = s.high; cfg.batteryGuardMethod = s.method
                    cfg.batteryGuardOnUrl = s.onUrl; cfg.batteryGuardOffUrl = s.offUrl
                    // New addresses or levels: the next tick acts at once instead of waiting out a retry,
                    // and a request still in flight with the old ones no longer reports here.
                    generation++; last = null
                }
                Response.json(json())
            }
            r.method == "POST" && seg == listOf("test") -> {
                val action = BatteryGuardCore.Action.of(r.json().optString("action")) ?: return error(400, "action", "Test \"on\" or \"off\"")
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

    private companion object {
        /** Long enough for a test to wait out one request already in flight and then make its own. */
        const val TEST_WAIT_S = 2L * (BatteryGuardPlug.CONNECT_MS + BatteryGuardPlug.READ_MS) / 1000 + 2
    }
}
