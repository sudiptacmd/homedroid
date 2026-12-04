package dev.homedroid

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Keeps a phone that lives on its charger out of the range that ages (and swells) batteries.
 * Android can't stop charging without root, so the charger is plugged into a smart plug and
 * the guard asks it to switch: off when the battery reaches the upper level, on again at the
 * lower one. The two requests are plain web addresses the user enters (a Shelly or Tasmota
 * plug on the network, a Home Assistant webhook); nothing else is contacted.
 *
 * Runs while the server does. Reading the status never touches the network: only the clock
 * and the "test" action talk to the plug.
 */
class BatteryGuard(context: Context, private val cfg: Config) {
    private val ctx: Context = context.applicationContext
    private var clock: ScheduledExecutorService? = null

    private class Sent(val action: BatteryGuardCore.Action, val at: Long, val ok: Boolean, val detail: String)
    @Volatile private var last: Sent? = null

    @Synchronized fun start() {
        if (clock != null) return
        clock = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "battery-guard").apply { isDaemon = true } }
            .also { it.scheduleWithFixedDelay(::tick, 20, 60, TimeUnit.SECONDS) }
    }

    @Synchronized fun stop() { clock?.shutdownNow(); clock = null }

    private fun settings() = BatteryGuardCore.Settings(cfg.batteryGuardLow, cfg.batteryGuardHigh, cfg.batteryGuardMethod, cfg.batteryGuardOnUrl, cfg.batteryGuardOffUrl)

    private fun tick() {
        try {
            if (!cfg.batteryGuardEnabled) return
            val s = settings()
            if (!s.configured) return
            val d = Device(ctx)
            val action = BatteryGuardCore.decide(d.batteryPercent, d.charging, s.low, s.high) ?: return
            val now = System.currentTimeMillis()
            if (!BatteryGuardCore.due(action, last?.action, last?.at ?: 0, now)) return
            val repeat = last?.action == action
            val sent = send(action, s)
            if (!repeat || !sent.ok) Jobs.line("Battery guard: ${d.batteryPercent}%, asked the plug to switch ${action.id}" + if (sent.ok) "" else " (${sent.detail})")
        } catch (_: Exception) {
            // A failed check is tried again on the next tick.
        }
    }

    /** Sends the request for [action] and records how it went. */
    private fun send(action: BatteryGuardCore.Action, s: BatteryGuardCore.Settings): Sent {
        val url = if (action == BatteryGuardCore.Action.ON) s.onUrl else s.offUrl
        val sent = try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000; readTimeout = 8_000
                requestMethod = s.method
                setRequestProperty("User-Agent", "Homedroid")
                if (s.method == "POST") { doOutput = true; setFixedLengthStreamingMode(0) }
            }
            try {
                if (s.method == "POST") conn.outputStream.close()
                val code = conn.responseCode
                Sent(action, System.currentTimeMillis(), code in 200..399, "The plug answered HTTP $code")
            } finally { conn.disconnect() }
        } catch (e: Exception) {
            Sent(action, System.currentTimeMillis(), false, "Couldn't reach the plug: ${e.message ?: e.javaClass.simpleName}")
        }
        last = sent
        return sent
    }

    // --- the API (/api/battery-guard) ------------------------------------------------------

    fun json(): JSONObject {
        val s = settings()
        val d = Device(ctx)
        val l = last
        return JSONObject()
            .put("enabled", cfg.batteryGuardEnabled)
            .put("state", BatteryGuardCore.state(cfg.batteryGuardEnabled, s.configured, d.batteryPercent, d.charging, s.low, s.high))
            .put("battery", JSONObject().put("level", d.batteryPercent).put("charging", d.charging).put("tempC", d.batteryTempC.toDouble()))
            .put("low", s.low).put("high", s.high).put("method", s.method)
            .put("onUrl", s.onUrl).put("offUrl", s.offUrl)
            .put("last", if (l == null) JSONObject.NULL else JSONObject().put("action", l.action.id).put("time", l.at / 1000).put("ok", l.ok).put("detail", l.detail))
    }

    fun handle(r: Request, seg: List<String>): Response {
        return when {
            r.method == "GET" && seg.isEmpty() -> Response.json(json())
            r.method == "POST" && seg.isEmpty() -> {
                val o = r.json()
                val s = BatteryGuardCore.settings(o, settings()).getOrElse { return Response.error(400, it.message ?: "Invalid settings") }
                if (o.has("enabled")) cfg.batteryGuardEnabled = o.optBoolean("enabled")
                cfg.batteryGuardLow = s.low; cfg.batteryGuardHigh = s.high; cfg.batteryGuardMethod = s.method
                cfg.batteryGuardOnUrl = s.onUrl; cfg.batteryGuardOffUrl = s.offUrl
                // New addresses or levels: let the next tick act at once instead of waiting out a retry.
                last = null
                Response.json(json())
            }
            r.method == "POST" && seg == listOf("test") -> {
                val action = BatteryGuardCore.Action.of(r.json().optString("action")) ?: return Response.error(400, "Test \"on\" or \"off\"")
                val s = settings()
                if ((if (action == BatteryGuardCore.Action.ON) s.onUrl else s.offUrl).isEmpty()) return Response.error(409, "Save the \"${action.id}\" address first")
                val sent = send(action, s)
                if (sent.ok) Response.json(json()) else Response.json(json().put("error", sent.detail), 502)
            }
            else -> Response.error(404, "No such battery guard endpoint")
        }
    }
}
