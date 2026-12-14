package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** Schedule validation and timing for [RootReboot]; no Android imports. Days are 0 = Sunday to 6 = Saturday. */
object RootRebootCore {
    const val DEFAULT_TIME = "04:00"
    const val DEFAULT_MIN_UPTIME_HOURS = 12
    const val MAX_UPTIME_HOURS = 720
    /** A due time is still honoured this long after it passed (a late tick, a briefly busy phone), never longer. */
    const val GRACE_MS = 10 * 60_000L
    const val HOUR_MS = 3_600_000L

    data class Settings(val hour: Int, val minute: Int, val days: Set<Int>, val minUptimeHours: Int) {
        val time: String get() = "%02d:%02d".format(hour, minute)
        fun json(): JSONObject = JSONObject().put("time", time).put("days", JSONArray(days.sorted())).put("minUptimeHours", minUptimeHours)
    }

    val DEFAULT = Settings(4, 0, (0..6).toSet(), DEFAULT_MIN_UPTIME_HOURS)

    private val TIME = Regex("([01][0-9]|2[0-3]):([0-5][0-9])")

    /** Validates a posted schedule; fields that aren't posted keep their [current] value (or the default). */
    fun parse(posted: JSONObject, current: JSONObject): JSONObject {
        val base = lenient(current)
        var hour = base.hour; var minute = base.minute; var days = base.days; var up = base.minUptimeHours
        if (posted.has("time")) {
            val m = TIME.matchEntire((posted.opt("time") as? String)?.trim() ?: "") ?: throw RootCore.Invalid("invalid_time", "The time is HH:MM, 00:00 to 23:59")
            hour = m.groupValues[1].toInt(); minute = m.groupValues[2].toInt()
        }
        if (posted.has("days")) {
            val a = posted.optJSONArray("days") ?: throw RootCore.Invalid("invalid_days", "days is a list of 0 (Sunday) to 6 (Saturday)")
            val set = HashSet<Int>()
            for (i in 0 until a.length()) {
                val d = (a.opt(i) as? Number)?.toInt()?.takeIf { it in 0..6 && (a.opt(i) as Number).toDouble() == it.toDouble() }
                    ?: throw RootCore.Invalid("invalid_days", "days is a list of 0 (Sunday) to 6 (Saturday)")
                set += d
            }
            if (set.isEmpty()) throw RootCore.Invalid("invalid_days", "Choose at least one day")
            days = set
        }
        if (posted.has("minUptimeHours")) {
            val n = posted.opt("minUptimeHours") as? Number
            up = n?.toInt()?.takeIf { n.toDouble() == it.toDouble() && it in 1..MAX_UPTIME_HOURS }
                ?: throw RootCore.Invalid("invalid_uptime", "minUptimeHours is a whole number of hours from 1 to $MAX_UPTIME_HOURS")
        }
        return Settings(hour, minute, days, up).json()
    }

    /** The saved settings with defaults for anything missing or unusable (never throws). */
    fun lenient(j: JSONObject): Settings {
        val m = TIME.matchEntire(j.optString("time", ""))
        val days = j.optJSONArray("days")?.let { a -> (0 until a.length()).mapNotNull { (a.opt(it) as? Number)?.toInt()?.takeIf { d -> d in 0..6 } }.toSet() }
        val up = j.optInt("minUptimeHours", DEFAULT_MIN_UPTIME_HOURS).takeIf { it in 1..MAX_UPTIME_HOURS } ?: DEFAULT_MIN_UPTIME_HOURS
        return Settings(m?.groupValues?.get(1)?.toInt() ?: DEFAULT.hour, m?.groupValues?.get(2)?.toInt() ?: DEFAULT.minute,
            days?.takeIf { it.isNotEmpty() } ?: DEFAULT.days, up)
    }

    /** 0 = Sunday .. 6 = Saturday for [d]. */
    private fun dayIndex(d: LocalDate) = d.dayOfWeek.let { if (it == DayOfWeek.SUNDAY) 0 else it.value }

    private fun at(d: LocalDate, s: Settings, zone: ZoneId): Long = ZonedDateTime.of(d, LocalTime.of(s.hour, s.minute), zone).toInstant().toEpochMilli()

    /** The first scheduled time after [nowMillis] (epoch milliseconds), or null when no day is chosen. */
    fun nextRun(nowMillis: Long, zone: ZoneId, s: Settings): Long? {
        if (s.days.isEmpty()) return null
        val today = java.time.Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        for (i in 0..8) {
            val d = today.plusDays(i.toLong())
            if (dayIndex(d) !in s.days) continue
            val t = at(d, s, zone)
            if (t > nowMillis) return t
        }
        return null
    }

    /** The latest scheduled time at or before [nowMillis], or null. */
    fun lastScheduled(nowMillis: Long, zone: ZoneId, s: Settings): Long? {
        if (s.days.isEmpty()) return null
        val today = java.time.Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        for (i in 0..8) {
            val d = today.minusDays(i.toLong())
            if (dayIndex(d) !in s.days) continue
            val t = at(d, s, zone)
            if (t <= nowMillis) return t
        }
        return null
    }

    /**
     * Whether to reboot now. True when a scheduled time passed within [GRACE_MS], no reboot was
     * requested since then ([lastRebootRequest], epoch milliseconds, 0 for none), and the phone has run
     * for at least [Settings.minUptimeHours]: that last check is what stops a reboot loop after a
     * reboot lands inside the grace window.
     */
    fun due(nowMillis: Long, uptimeMs: Long, lastRebootRequest: Long, s: Settings, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        val t = lastScheduled(nowMillis, zone, s) ?: return false
        return nowMillis - t < GRACE_MS && lastRebootRequest < t && uptimeMs >= s.minUptimeHours * HOUR_MS
    }

    /** What the reboot command runs: the power service, then plain `reboot`. */
    const val REBOOT_SCRIPT = "svc power reboot || reboot"
}
