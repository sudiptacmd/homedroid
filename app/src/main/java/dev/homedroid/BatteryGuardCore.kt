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
    const val CONTROL_PLUG = "plug"
    const val CONTROL_ROOT = "root"
    val CONTROLS = listOf(CONTROL_PLUG, CONTROL_ROOT)

    /**
     * A kernel file that stops and resumes charging while the cable stays plugged in: [stop] is
     * written to [path] to pause charging and [resume] to let it charge again. Known from the
     * charging drivers of Samsung, Qualcomm (and phones built on it) and MediaTek; a phone has
     * zero or a few of them and the first present, in this order, is used.
     */
    class ChargeControl(val path: String, val stop: String, val resume: String) {
        fun value(action: Action) = if (action == Action.OFF) stop else resume
    }

    val CHARGE_CONTROLS = listOf(
        ChargeControl("/sys/class/power_supply/battery/batt_slate_mode", "1", "0"),
        ChargeControl("/sys/class/power_supply/battery/input_suspend", "1", "0"),
        ChargeControl("/sys/class/power_supply/battery/charging_enabled", "0", "1"),
        ChargeControl("/sys/class/power_supply/battery/battery_charging_enabled", "0", "1"),
        ChargeControl("/sys/class/power_supply/battery/charge_disable", "1", "0"),
        ChargeControl("/sys/class/power_supply/charger/charge_disable", "1", "0"),
        ChargeControl("/proc/mtk_battery_cmd/current_cmd", "0 1", "0 0"),
    )

    enum class Action(val id: String) {
        ON("on"), OFF("off");

        companion object { fun of(id: String) = values().firstOrNull { it.id == id } }
    }

    class Settings(val low: Int, val high: Int, val method: String, val onUrl: String, val offUrl: String, val control: String = CONTROL_PLUG) {
        val root get() = control == CONTROL_ROOT
        /** A plug needs both addresses; root control needs nothing saved. */
        val configured get() = root || (onUrl.isNotEmpty() && offUrl.isNotEmpty())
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
            "written" -> "The charging control accepted the value"
            "write_failed" -> "Writing to the charging control failed"
            "root_timeout" -> "The root shell did not answer in time"
            "root_off" -> "Root access isn't available"
            else -> "Couldn't reach the plug"
        }
    }

    /** Only 2xx counts as switched. A redirect is never followed: it could send the token somewhere else. */
    fun outcome(status: Int) = when (status) {
        in 200..299 -> Outcome(true, "answered", status)
        in 300..399 -> Outcome(false, "redirect", status)
        else -> Outcome(false, "refused", status)
    }

    /** How a write to the charging control went, from the root shell's exit code ([RootCore.TIMEOUT_CODE], [RootCore.NO_SHELL_CODE]). */
    fun writeOutcome(code: Int) = when (code) {
        0 -> Outcome(true, "written")
        RootCore.TIMEOUT_CODE -> Outcome(false, "root_timeout")
        RootCore.NO_SHELL_CODE -> Outcome(false, "root_off")
        else -> Outcome(false, "write_failed")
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
     * The same decision for root control. The phone stays plugged in, so "charging" from
     * BatteryManager says nothing about whether charging is allowed; [allowed] is what we last
     * wrote successfully (true: charging allowed, false: stopped, null: not known, for instance
     * after a restart). [Action.OFF] stops charging at [high], [Action.ON] resumes it at [low]; in
     * between nothing changes, except that an unknown state is first set to "charging allowed" so
     * a stop left over from an earlier run can't keep the phone from charging.
     */
    fun decideRoot(level: Int, allowed: Boolean?, low: Int, high: Int): Action? = when {
        level !in 0..100 -> null
        level >= high -> if (allowed == false) null else Action.OFF
        level <= low -> if (allowed == true) null else Action.ON
        else -> if (allowed == null) Action.ON else null
    }

    /** The script that writes [action]'s value to [control]. No trailing newline: Android's printf splits it into a second write() that some sysfs drivers reject with EINVAL. */
    fun writeScript(control: ChargeControl, action: Action): String =
        "printf '%s' ${RootCore.quote(control.value(action))} > ${RootCore.quote(control.path)}"

    /** The script that prints [control]'s current value. Quoted for the root shell. */
    fun readScript(control: ChargeControl): String =
        "cat ${RootCore.quote(control.path)}"

    /**
     * Whether charging is currently allowed according to [readScript]'s [output], or null when the
     * output does not match either [ChargeControl.resume] or [ChargeControl.stop] (for instance a
     * write-only node or an unexpected format).
     */
    fun parseControl(control: ChargeControl, output: String): Boolean? = when (output.trim()) {
        control.resume -> true
        control.stop -> false
        else -> null
    }

    /**
     * Whether a stop the guard is holding was undone behind its back: between the levels or above,
     * it believes charging is stopped ([allowed] false) but the control reads "charge" ([actual]),
     * as some drivers reset it when USB is replugged (Pixel 4 XL). The stop is then written again.
     * The remembered state is not changed on the strength of a read: a node that doesn't read back
     * what was written would otherwise make the guard forget to resume at [low], and the phone would
     * drain with charging switched off. At [low] and under, [decideRoot] resumes as usual.
     */
    fun stopWasUndone(level: Int, allowed: Boolean?, actual: Boolean?, low: Int): Boolean =
        level in (low + 1)..100 && allowed == false && actual == true

    /** The script that prints which of the known control files exist on this phone, one per line. */
    fun detectScript(): String = CHARGE_CONTROLS.joinToString("\n") { "if [ -e ${RootCore.quote(it.path)} ]; then echo ${RootCore.quote(it.path)}; fi" }

    /** The control to use from [detectScript]'s output: the first of [CHARGE_CONTROLS] that was listed, or null. */
    fun pickControl(output: String): ChargeControl? {
        val found = output.lines().map { it.trim() }.toSet()
        return CHARGE_CONTROLS.firstOrNull { it.path in found }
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
    fun settings(o: JSONObject, current: Settings, rootReady: Boolean = true, controlFile: String? = null): Result<Settings> {
        fun bad(code: String, message: String) = Result.failure<Settings>(Invalid(code, message))
        val control = if (o.has("control")) o.optString("control") else current.control
        if (control !in CONTROLS) return bad("control", "Choose \"plug\" or \"root\" as the charging control")
        // Only the step to root is checked, so a guard whose root went away can still be switched back or off.
        if (control == CONTROL_ROOT && current.control != CONTROL_ROOT) {
            if (!rootReady) return bad("no_root", "Turn on root features and grant root access first")
            if (controlFile == "") return bad("no_control_file", "No charging control file that the guard knows was found on this phone")
        }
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
        return Result.success(Settings(low, high, method, onUrl, offUrl, control))
    }

    /** One word for the status card: off, needs_setup, charging, holding or waiting. */
    /**
     * The "on" address to call when the guard stops looking after the plug, or null. Turning the
     * guard off, or clearing or replacing its "on" address, could otherwise leave the charger cut
     * and the phone draining until it dies; switching on an outlet that is already on is harmless.
     */
    fun releaseUrl(wasEnabled: Boolean, isEnabled: Boolean, before: Settings, after: Settings): String? = when {
        !wasEnabled || before.root || before.onUrl.isEmpty() -> null
        !isEnabled || after.root || after.onUrl != before.onUrl -> before.onUrl
        else -> null
    }

    fun state(enabled: Boolean, configured: Boolean, level: Int, charging: Boolean, low: Int, high: Int): String = when {
        !enabled -> "off"
        !configured -> "needs_setup"
        decide(level, charging, low, high) != null -> "waiting"
        charging -> "charging"
        else -> "holding"
    }

    /**
     * Whether charging must be resumed because the guard lets go of root control: it was on with
     * root control and is now off or controls through the plug. Resuming when it is already
     * allowed is harmless, so this doesn't depend on what was last written.
     */
    fun releaseRoot(wasEnabled: Boolean, before: Settings, isEnabled: Boolean, after: Settings): Boolean =
        wasEnabled && before.root && (!isEnabled || !after.root)

    /**
     * The status word with root control: off, needs_root (root isn't on or granted), no_control_file
     * (none of the known files exists; [controlFile] "" means looked and found none, null not looked
     * yet), waiting (a stop or resume is due), holding (charging is stopped) or charging.
     */
    fun rootState(enabled: Boolean, rootReady: Boolean, controlFile: String?, level: Int, allowed: Boolean?, low: Int, high: Int): String = when {
        !enabled -> "off"
        !rootReady -> "needs_root"
        controlFile == "" -> "no_control_file"
        decideRoot(level, allowed, low, high) != null -> "waiting"
        allowed == false -> "holding"
        else -> "charging"
    }

    /** How long the charger may stay off once the guard asked for it, before that is reported. */
    const val WARN_AFTER_MS = 10 * 60_000L
    /** Below this, an unplugged phone is reported whatever the guard asked for. */
    const val CRITICAL_LEVEL = 10
    private const val BELOW_LOW = 3
    /** How often a warning that still holds is repeated. */
    const val REPEAT_MS = 60 * 60_000L

    /** Why the user should look at the charger now. */
    enum class Warning(val id: String) { NOT_CHARGING("not_charging"), CRITICAL("critical") }

    /**
     * A phone that should be charging but isn't: the guard has wanted the charger on since
     * [onSince] (null when it hasn't) and [WARN_AFTER_MS] have passed, or the battery is down to
     * [CRITICAL_LEVEL] without power. Either way the plug didn't switch, or the charger has no
     * power, and the phone will run flat and take the server with it unless someone looks.
     */
    fun warning(level: Int, charging: Boolean, onSince: Long?, now: Long, low: Int = 100): Warning? = when {
        charging || level !in 0..100 -> null
        // With the lower level [low] set this far down, the guard leaves the charger off on purpose
        // until then, so only well below it is the missing power a fault.
        level <= (if (low > CRITICAL_LEVEL) CRITICAL_LEVEL else low - BELOW_LOW) -> Warning.CRITICAL
        onSince != null && now - onSince >= WARN_AFTER_MS -> Warning.NOT_CHARGING
        else -> null
    }

    /** Whether to show [now]'s warning: a new or different one at once, the same one again after [REPEAT_MS]. */
    fun shouldNotify(warning: Warning, last: Warning?, lastAt: Long, now: Long): Boolean =
        warning != last || now - lastAt >= REPEAT_MS
}
