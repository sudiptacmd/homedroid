package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Pure scheduling rules for quiet hours (scheduled server or module shutdown/restart).
 * Free of Android imports so every window, day-boundary, validation and DST case runs on the JVM.
 *
 * Days use ISO numbering: 1 = Monday to 7 = Sunday.
 * An overnight window (where [Config.startTime] is before [Config.stopTime], such as 23:00 -> 07:00)
 * belongs to the day it stops on: Monday 23:00 ends Tuesday 07:00.
 */
object ServerScheduleCore {
    val DEFAULT_STOP: LocalTime = LocalTime.of(23, 0)
    val DEFAULT_START: LocalTime = LocalTime.of(7, 0)
    val ALL_DAYS: Set<DayOfWeek> = DayOfWeek.entries.toSet()

    /** Maximum early RTC jitter still treated as having reached the scheduled transition. */
    const val EARLY_JITTER_MS = 60_000L

    private val TIME_REGEX = Regex("([01]\\d|2[0-3]):([0-5]\\d)")

    enum class Mode(val wire: String) {
        SERVER("server"),
        MODULES("modules");

        companion object {
            fun fromWire(value: String?): Mode? = when (value?.trim()?.lowercase()) {
                SERVER.wire -> SERVER
                MODULES.wire -> MODULES
                else -> null
            }
        }
    }

    enum class Action(val wire: String) {
        STOP("stop"),
        START("start");

        companion object {
            fun fromWire(value: String?): Action? = when (value?.trim()?.lowercase()) {
                STOP.wire -> STOP
                START.wire -> START
                else -> null
            }
        }
    }

    data class Transition(val action: Action, val at: Instant) {
        fun toJson(): JSONObject = JSONObject()
            .put("action", action.wire)
            .put("at", at.epochSecond)
    }

    data class Config(
        val enabled: Boolean = false,
        val mode: Mode = Mode.SERVER,
        val modules: List<String> = emptyList(),
        val stopTime: LocalTime = DEFAULT_STOP,
        val startTime: LocalTime = DEFAULT_START,
        val days: Set<DayOfWeek> = ALL_DAYS,
    ) {
        fun isQuiet(now: Instant, zone: ZoneId): Boolean = isQuiet(now, zone, this)
        fun nextTransition(now: Instant, zone: ZoneId): Transition? = nextTransition(now, zone, this)

        fun toJson(): JSONObject = JSONObject()
            .put("enabled", enabled)
            .put("mode", mode.wire)
            .put("modules", JSONArray(modules))
            .put("stopTime", formatTime(stopTime))
            .put("startTime", formatTime(startTime))
            .put("days", JSONArray(days.map { it.value }.sorted()))
    }

    val DEFAULT = Config()

    private data class Window(val start: Instant, val end: Instant)

    /** Strict 24-hour "HH:MM" parser (00:00..23:59). */
    fun parseTime(raw: String?): LocalTime? {
        val m = TIME_REGEX.matchEntire(raw?.trim().orEmpty()) ?: return null
        return LocalTime.of(m.groupValues[1].toInt(), m.groupValues[2].toInt())
    }

    fun formatTime(time: LocalTime): String = "%02d:%02d".format(time.hour, time.minute)

    /** Returns a user-facing error message if [config] is invalid, or null when valid. */
    fun validate(config: Config, knownModuleIds: Set<String>? = null): String? {
        if (config.stopTime == config.startTime) {
            return "Stop and start times must be different"
        }
        if (config.enabled && config.days.isEmpty()) {
            return "Choose at least one day"
        }
        if (config.modules.any { it.isBlank() || it.any(Char::isISOControl) }) {
            return "Invalid module ID"
        }
        if (knownModuleIds != null) {
            val unknown = config.modules.firstOrNull { it !in knownModuleIds }
            if (unknown != null) return "Unknown module: $unknown"
        }
        if (config.mode == Mode.MODULES && config.modules.isEmpty()) {
            return "Choose at least one module"
        }
        return null
    }

    /**
     * Parses a partial or full schedule JSON object over [current].
     * Returns `(config, null)` on success, or `(current, errorMessage)` on invalid input.
     */
    fun parse(
        posted: JSONObject,
        current: Config = DEFAULT,
        knownModuleIds: Set<String>? = null,
    ): Pair<Config, String?> {
        var enabled = current.enabled
        var mode = current.mode
        var modules = current.modules
        var stopTime = current.stopTime
        var startTime = current.startTime
        var days = current.days

        if (posted.has("enabled")) {
            enabled = posted.opt("enabled") as? Boolean
                ?: return current to "Invalid schedule enabled flag"
        }
        if (posted.has("mode")) {
            val raw = posted.opt("mode") as? String
            mode = Mode.fromWire(raw) ?: return current to "Invalid schedule mode"
        }
        if (posted.has("stopTime")) {
            val raw = posted.opt("stopTime") as? String
            stopTime = parseTime(raw) ?: return current to "Enter stop time as HH:MM"
        }
        if (posted.has("startTime")) {
            val raw = posted.opt("startTime") as? String
            startTime = parseTime(raw) ?: return current to "Enter start time as HH:MM"
        }
        if (posted.has("days")) {
            val arr = posted.opt("days") as? JSONArray
                ?: return current to "days must be a list of 1 (Monday) to 7 (Sunday)"
            val parsedDays = LinkedHashSet<DayOfWeek>()
            for (i in 0 until arr.length()) {
                val raw = arr.opt(i)
                val n = when (raw) {
                    is Int -> raw
                    is Long -> raw.takeIf { it in 1L..7L }?.toInt()
                    else -> null
                } ?: return current to "days must contain integers from 1 (Monday) to 7 (Sunday)"
                if (n !in 1..7) return current to "days must contain integers from 1 (Monday) to 7 (Sunday)"
                parsedDays += DayOfWeek.of(n)
            }
            if (parsedDays.isEmpty()) return current to "Choose at least one day"
            days = parsedDays.toSet()
        }
        if (posted.has("modules")) {
            val arr = posted.opt("modules") as? JSONArray
                ?: return current to "modules must be a list of module IDs"
            val parsedModules = LinkedHashSet<String>()
            for (i in 0 until arr.length()) {
                val id = arr.opt(i) as? String ?: return current to "modules must contain only strings"
                val trimmed = id.trim()
                if (trimmed.isEmpty() || trimmed.any(Char::isISOControl)) {
                    return current to "Invalid module ID"
                }
                parsedModules += trimmed
            }
            modules = parsedModules.toList()
        }

        val candidate = Config(
            enabled = enabled,
            mode = mode,
            modules = modules,
            stopTime = stopTime,
            startTime = startTime,
            days = days,
        )
        val err = validate(candidate, knownModuleIds)
        if (err != null) return current to err
        return candidate to null
    }

    /** Parses stored JSON without throwing, falling back to [DEFAULT] for missing or corrupt fields. */
    fun lenient(rawJson: String?): Config {
        val j = try {
            if (rawJson.isNullOrBlank()) JSONObject() else JSONObject(rawJson)
        } catch (_: Exception) {
            return DEFAULT
        }
        val enabled = j.opt("enabled") as? Boolean ?: false
        val mode = Mode.fromWire(j.opt("mode") as? String) ?: Mode.SERVER
        val stopTime = parseTime(j.opt("stopTime") as? String) ?: DEFAULT_STOP
        val startTime = parseTime(j.opt("startTime") as? String) ?: DEFAULT_START
        val days = (j.opt("days") as? JSONArray)?.let { arr ->
            buildSet {
                for (i in 0 until arr.length()) {
                    val v = (arr.opt(i) as? Int)
                    if (v != null && v in 1..7) add(DayOfWeek.of(v))
                }
            }
        }?.takeIf { it.isNotEmpty() } ?: ALL_DAYS
        val modules = (j.opt("modules") as? JSONArray)?.let { arr ->
            LinkedHashSet<String>().apply {
                for (i in 0 until arr.length()) {
                    val id = (arr.opt(i) as? String)?.trim().orEmpty()
                    if (id.isNotEmpty() && id.none(Char::isISOControl)) add(id)
                }
            }.toList()
        }.orEmpty()
        val finalStop = if (stopTime == startTime) DEFAULT_STOP else stopTime
        val finalStart = if (stopTime == startTime) DEFAULT_START else startTime
        val finalEnabled = enabled && !(mode == Mode.MODULES && modules.isEmpty())
        return Config(finalEnabled, mode, modules, finalStop, finalStart, days)
    }

    /**
     * Converts a local date + time in [zone] to an exact [Instant].
     * - During a DST spring-forward gap, picks the transition instant right after the gap
     *   (the first valid clock time).
     * - During a DST fall-back overlap, picks the earlier offset deterministically.
     */
    fun resolveLocalTime(date: LocalDate, time: LocalTime, zone: ZoneId): Instant {
        val ldt = LocalDateTime.of(date, time)
        val transition = zone.rules.getTransition(ldt)
        if (transition != null && transition.isGap) {
            return transition.instant
        }
        return ZonedDateTime.of(ldt, zone).toInstant()
    }

    private fun windowsAround(now: Instant, zone: ZoneId, config: Config): List<Window> {
        if (!config.enabled || config.days.isEmpty() || config.stopTime == config.startTime) return emptyList()
        val center = now.atZone(zone).toLocalDate()
        val overnight = config.startTime.isBefore(config.stopTime)
        val raw = ArrayList<Window>(12)
        for (offset in -2L..9L) {
            val d = center.plusDays(offset)
            if (d.dayOfWeek !in config.days) continue
            val start = resolveLocalTime(d, config.stopTime, zone)
            val endDate = if (overnight) d.plusDays(1) else d
            val end = resolveLocalTime(endDate, config.startTime, zone)
            if (end.isAfter(start)) raw += Window(start, end)
        }
        if (raw.isEmpty()) return emptyList()
        raw.sortBy { it.start }
        val merged = ArrayList<Window>(raw.size)
        for (w in raw) {
            val last = merged.lastOrNull()
            if (last != null && !w.start.isAfter(last.end)) {
                merged[merged.lastIndex] = Window(last.start, if (w.end.isAfter(last.end)) w.end else last.end)
            } else {
                merged += w
            }
        }
        return merged
    }

    /** True when [now] lies inside an active quiet window `[stop, start)`. */
    fun isQuiet(now: Instant, zone: ZoneId, config: Config): Boolean =
        windowsAround(now, zone, config).any { !now.isBefore(it.start) && now.isBefore(it.end) }

    /** The next scheduled transition strictly after [now], or null when disabled. */
    fun nextTransition(now: Instant, zone: ZoneId, config: Config): Transition? {
        val windows = windowsAround(now, zone, config)
        if (windows.isEmpty()) return null
        val active = windows.firstOrNull { !now.isBefore(it.start) && now.isBefore(it.end) }
        if (active != null) return Transition(Action.START, active.end)
        val upcoming = windows.firstOrNull { it.start.isAfter(now) } ?: return null
        return Transition(Action.STOP, upcoming.start)
    }

    /**
     * Adjusts slightly early alarm deliveries (up to [EARLY_JITTER_MS]) to the scheduled boundary
     * so RTC jitter does not re-arm the same instant in a tight loop; leaves stale alarms at [now].
     */
    fun effectiveAlarmNow(now: Instant, expectedAtMillis: Long): Instant {
        val nowMs = now.toEpochMilli()
        return if (expectedAtMillis > nowMs && expectedAtMillis - nowMs <= EARLY_JITTER_MS) {
            Instant.ofEpochMilli(expectedAtMillis)
        } else {
            now
        }
    }

    /** Modules that should be held paused right now during a [Mode.MODULES] quiet window. */
    fun modulesToPause(
        config: Config,
        installedIds: Set<String>,
        manuallyDisabledIds: Set<String>,
    ): Set<String> {
        if (!config.enabled || config.mode != Mode.MODULES) return emptySet()
        return config.modules.filterTo(LinkedHashSet()) { it in installedIds && it !in manuallyDisabledIds }
    }

    /** True when boot/update autostart should stay paused because a [Mode.SERVER] quiet window is active. */
    fun shouldHoldServerAtBoot(config: Config, now: Instant, zone: ZoneId): Boolean =
        config.enabled && config.mode == Mode.SERVER && isQuiet(now, zone, config)
}
