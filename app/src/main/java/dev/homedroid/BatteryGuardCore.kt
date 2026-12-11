package dev.homedroid

import org.json.JSONObject
import java.net.SocketTimeoutException
import java.net.URI
import javax.net.ssl.SSLException

/** Decisions and validation for [BatteryGuard], kept free of Android so they can be tested. */
object BatteryGuardCore {
    const val DEFAULT_LOW = 30
    const val DEFAULT_HIGH = 80
    /** The narrowest band allowed: a plug that flips every few minutes wears out its relay. */
    const val MIN_GAP = 10
    /** How long to wait before asking the plug again when the battery didn't react to the last request. */
    const val RETRY_MS = 120_000L
    val METHODS = listOf("GET", "POST")
    fun safeHeader(value: String) = value.none { it.isISOControl() }

    enum class Action(val id: String) {
        ON("on"), OFF("off");

        companion object { fun of(id: String) = values().firstOrNull { it.id == id } }
    }

    class Settings(val low: Int, val high: Int, val method: String, val onUrl: String, val offUrl: String, val bearerToken: String = "", val onPayload: String = "", val offPayload: String = "", val contentType: String = "application/json") {
        val configured get() = onUrl.isNotEmpty() && offUrl.isNotEmpty()
        fun url(action: Action) = if (action == Action.ON) onUrl else offUrl
    }

    /** A rejected form. [code] is what the dashboard translates; the message is the English fallback. */
    class Invalid(val code: String, message: String) : IllegalArgumentException(message)

    /**
     * How a request to the plug went. [code] is one of answered, refused, redirect, timeout, tls,
     * unreachable; [status] is the HTTP status, or 0 when there was no answer. An outcome never
     * holds the address or an exception's text: both can carry the token in a webhook address.
     */
    class Outcome(val ok: Boolean, val code: String, val status: Int = 0) {
        /** English, for the activity log and as the API's fallback text. */
        val text get() = when (code) {
            "answered" -> "The plug answered HTTP $status"
            "refused" -> "The plug answered HTTP $status, so it did not switch"
            "redirect" -> "The plug answered with a redirect (HTTP $status), which is not followed"
            "timeout" -> "The plug did not answer in time"
            "tls" -> "The secure connection to the plug failed"
            else -> "Couldn't reach the plug"
        }
    }

    /** Only 2xx counts as switched. A redirect is never followed: it could send the token somewhere else. */
    fun outcome(status: Int) = when (status) {
        in 200..299 -> Outcome(true, "answered", status)
        in 300..399 -> Outcome(false, "redirect", status)
        else -> Outcome(false, "refused", status)
    }

    /** A request that got no answer, named by its kind only. */
    fun failure(e: Throwable) = Outcome(false, when (e) {
        is SocketTimeoutException -> "timeout"
        is SSLException -> "tls"
        else -> "unreachable"
    })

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

    /**
     * Whether to send [action] now: at once when it is new, otherwise only after [RETRY_MS].
     * A request that failed, or that the battery didn't react to, is therefore repeated every
     * [RETRY_MS] for as long as the battery still calls for it; there is no limit on attempts,
     * so a plug that was out of reach while it was off is switched on once it answers again.
     */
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

    /**
     * The form of a saved address that may leave the phone: scheme, host and port only. The
     * path, the query and any user:password part can hold a token, so they become "…".
     */
    fun mask(url: String): String {
        if (url.isEmpty()) return ""
        val uri = try { URI(url) } catch (_: Exception) { return "…" }
        val host = uri.host ?: return "…"
        val origin = uri.scheme.lowercase() + "://" + host + (if (uri.port >= 0) ":${uri.port}" else "")
        val rest = !uri.rawPath.isNullOrEmpty() && uri.rawPath != "/" || uri.rawQuery != null || uri.rawFragment != null || uri.rawUserInfo != null
        return if (rest) "$origin/…" else origin
    }

    /**
     * The settings from a dashboard form laid over [current], or an [Invalid]. Absent fields keep
     * their value (the dashboard never has the saved addresses, so it sends one only when it was
     * retyped); an empty address clears it.
     */
    fun settings(o: JSONObject, current: Settings): Result<Settings> {
        fun bad(code: String, message: String) = Result.failure<Settings>(Invalid(code, message))
        val low = if (o.has("low")) o.optInt("low", -1) else current.low
        val high = if (o.has("high")) o.optInt("high", -1) else current.high
        if (low !in 5..90) return bad("low_range", "Start charging between 5% and 90%")
        if (high !in 20..100) return bad("high_range", "Stop charging between 20% and 100%")
        if (high - low < MIN_GAP) return bad("gap", "Leave at least $MIN_GAP% between the two levels, so the plug isn't switched every few minutes")
        val method = if (o.has("method")) o.optString("method").uppercase() else current.method
        if (method !in METHODS) return bad("method", "The request method must be GET or POST")
        fun url(key: String, old: String, what: String): Result<String> {
            if (!o.has(key) || o.isNull(key)) return Result.success(old)
            val raw = o.optString(key).trim()
            if (raw.isEmpty()) return Result.success("")
            return cleanUrl(raw)?.let { Result.success(it) }
                ?: Result.failure(Invalid("${what}_url", "The \"$what\" address should be a web address, like http://192.168.1.50/relay/0?turn=$what"))
        }
        val onUrl = url("onUrl", current.onUrl, "on").getOrElse { return Result.failure(it) }
        val offUrl = url("offUrl", current.offUrl, "off").getOrElse { return Result.failure(it) }
        val token = if (o.optBoolean("clearBearerToken")) "" else o.optString("bearerToken").ifEmpty { current.bearerToken }
        val contentType = if (o.has("contentType")) o.optString("contentType").ifEmpty { "application/json" } else current.contentType
        if (!safeHeader(token) || !safeHeader(contentType)) return bad("headers", "Header values must not contain control characters")
        if (token.isNotEmpty() && listOf(onUrl, offUrl).any { it.isNotEmpty() && URI(it).scheme.lowercase() != "https" })
            return bad("https", "Bearer authentication requires HTTPS for both addresses")
        val onPayload = if (o.has("onPayload")) o.optString("onPayload") else current.onPayload
        val offPayload = if (o.has("offPayload")) o.optString("offPayload") else current.offPayload
        if (onPayload.length > 65536 || offPayload.length > 65536) return bad("payload", "Request bodies must not exceed 65536 characters")
        if (method != "POST" && (onPayload.isNotEmpty() || offPayload.isNotEmpty())) return bad("payload", "Request bodies require POST")
        return Result.success(Settings(low, high, method, onUrl, offUrl, token, onPayload, offPayload, contentType))
    }

    /** One word for the status card: off, needs_setup, charging, holding or waiting. */
    /**
     * The "on" address to call when the guard stops looking after the plug, or null. Turning the
     * guard off, or clearing or replacing its "on" address, could otherwise leave the charger cut
     * and the phone draining until it dies; switching on an outlet that is already on is harmless.
     */
    fun releaseUrl(wasEnabled: Boolean, isEnabled: Boolean, before: Settings, after: Settings): String? = when {
        !wasEnabled || before.onUrl.isEmpty() -> null
        !isEnabled || after.onUrl != before.onUrl -> before.onUrl
        else -> null
    }

    fun state(enabled: Boolean, configured: Boolean, level: Int, charging: Boolean, low: Int, high: Int): String = when {
        !enabled -> "off"
        !configured -> "needs_setup"
        decide(level, charging, low, high) != null -> "waiting"
        charging -> "charging"
        else -> "holding"
    }
}
