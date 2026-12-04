package dev.homedroid

import org.json.JSONObject
import java.net.URI

/** Decisions and validation for [BatteryGuard], kept free of Android so they can be tested. */
object BatteryGuardCore {
    const val DEFAULT_LOW = 30
    const val DEFAULT_HIGH = 80
    /** The narrowest band allowed: a plug that flips every few minutes wears out its relay. */
    const val MIN_GAP = 10
    /** How long to wait before asking the plug again when the battery didn't react to the last request. */
    const val RETRY_MS = 120_000L
    val METHODS = listOf("GET", "POST")

    enum class Action(val id: String) {
        ON("on"), OFF("off");

        companion object { fun of(id: String) = values().firstOrNull { it.id == id } }
    }

    class Settings(val low: Int, val high: Int, val method: String, val onUrl: String, val offUrl: String) {
        val configured get() = onUrl.isNotEmpty() && offUrl.isNotEmpty()
    }

    /**
     * What the charger should do now, or null to leave it alone. Power is cut once a charging
     * phone reaches [high] and restored once a discharging one falls to [low]; in between the
     * plug stays as it is, so the battery cycles inside the band instead of sitting at 100%.
     */
    fun decide(level: Int, charging: Boolean, low: Int, high: Int): Action? = when {
        level !in 0..100 -> null
        charging && level >= high -> Action.OFF
        !charging && level <= low -> Action.ON
        else -> null
    }

    /** Whether to send [action] now: at once when it is new, otherwise only after [RETRY_MS]. */
    fun due(action: Action, last: Action?, lastAt: Long, now: Long) =
        action != last || now - lastAt >= RETRY_MS || now < lastAt

    /** An http(s) URL with a host and nothing a request line can't carry, or null. */
    fun cleanUrl(s: String): String? {
        val url = s.trim()
        if (url.isEmpty() || url.length > 2000 || url.any { it.isWhitespace() || it.isISOControl() }) return null
        val uri = try { URI(url) } catch (_: Exception) { return null }
        if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.host.isNullOrEmpty()) return null
        return url
    }

    /** The settings from a dashboard form laid over [current], or an error message. Absent fields keep their value. */
    fun settings(o: JSONObject, current: Settings): Result<Settings> {
        fun bad(message: String) = Result.failure<Settings>(IllegalArgumentException(message))
        val low = if (o.has("low")) o.optInt("low", -1) else current.low
        val high = if (o.has("high")) o.optInt("high", -1) else current.high
        if (low !in 5..90) return bad("Start charging between 5% and 90%")
        if (high !in 20..100) return bad("Stop charging between 20% and 100%")
        if (high - low < MIN_GAP) return bad("Leave at least $MIN_GAP% between the two levels, so the plug isn't switched every few minutes")
        val method = if (o.has("method")) o.optString("method").uppercase() else current.method
        if (method !in METHODS) return bad("The request method must be GET or POST")
        fun url(key: String, old: String, what: String): Result<String> {
            if (!o.has(key)) return Result.success(old)
            val raw = o.optString(key).trim()
            if (raw.isEmpty()) return Result.success("")
            return cleanUrl(raw)?.let { Result.success(it) }
                ?: Result.failure(IllegalArgumentException("The \"$what\" address should be a web address, like http://192.168.1.50/relay/0?turn=$what"))
        }
        val onUrl = url("onUrl", current.onUrl, "on").getOrElse { return Result.failure(it) }
        val offUrl = url("offUrl", current.offUrl, "off").getOrElse { return Result.failure(it) }
        return Result.success(Settings(low, high, method, onUrl, offUrl))
    }

    /** One word for the status card: off, needs_setup, charging, holding or waiting. */
    fun state(enabled: Boolean, configured: Boolean, level: Int, charging: Boolean, low: Int, high: Int): String = when {
        !enabled -> "off"
        !configured -> "needs_setup"
        decide(level, charging, low, high) != null -> "waiting"
        charging -> "charging"
        else -> "holding"
    }
}
