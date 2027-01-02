package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

/**
 * Scheduling for "Update modules automatically": a daily window the user picks (start time,
 * length of 1 to 6 hours, days of the week), once per day. Free of Android so it can be tested.
 *
 * Days are ISO numbers, 1 = Monday to 7 = Sunday. A window belongs to the date it starts on, so
 * one that runs past midnight is still "Friday's" on Saturday morning and runs at most once.
 */
object AutoUpdateCore {
    const val MIN_HOURS = 1
    const val MAX_HOURS = 6
    const val DEFAULT_START = "03:00"
    const val DEFAULT_HOURS = 2
    val ALL_DAYS: Set<Int> = (1..7).toSet()
    const val MAX_CHECK_ATTEMPTS = 4
    private val CHECK_RETRY_DELAY = Duration.ofMinutes(15)
    /** A retry this close to the window's end could miss it, and with it the updates already found. */
    private val CHECK_RETRY_MARGIN = Duration.ofMinutes(5)

    class Schedule(val enabled: Boolean, val startMinute: Int, val hours: Int, val days: Set<Int>) {
        fun toJson(): JSONObject = JSONObject().put("enabled", enabled).put("start", formatTime(startMinute))
            .put("hours", hours).put("days", JSONArray(days.sorted()))
    }

    /** "HH:MM" (24 hours) as minutes after midnight, or null. */
    fun parseTime(text: String?): Int? {
        val m = Regex("([01]?\\d|2[0-3]):([0-5]\\d)").matchEntire(text?.trim().orEmpty()) ?: return null
        return m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt()
    }

    fun formatTime(minute: Int) = "%02d:%02d".format(minute / 60, minute % 60)

    fun validHours(hours: Int) = hours in MIN_HOURS..MAX_HOURS

    /** "1,2,5" as a set; anything out of range or not a number is dropped, and an empty or missing list is every day. */
    fun parseDays(text: String?): Set<Int> {
        val days = text.orEmpty().split(',').mapNotNull { it.trim().toIntOrNull() }.filter { it in 1..7 }.toSet()
        return days.ifEmpty { ALL_DAYS }
    }

    fun formatDays(days: Set<Int>) = days.sorted().joinToString(",")

    /** Days from a JSON array; null when it isn't an array of 1..7 or has no day (a window on no day never runs). */
    fun daysFromJson(value: Any?): Set<Int>? {
        val arr = value as? JSONArray ?: return null
        val out = HashSet<Int>()
        for (i in 0 until arr.length()) {
            val d = (arr.opt(i) as? Int) ?: return null
            if (d !in 1..7) return null
            out += d
        }
        return out.takeIf { it.isNotEmpty() }
    }

    /** Builds a schedule from a posted body over [current]; the second value is an error for the user, or null. */
    fun apply(current: Schedule, body: JSONObject): Pair<Schedule, String?> {
        var enabled = current.enabled
        var start = current.startMinute
        var hours = current.hours
        var days = current.days
        if (body.has("enabled")) {
            enabled = body.opt("enabled") as? Boolean ?: return current to "Invalid automatic update preference"
        }
        if (body.has("start")) {
            start = parseTime(body.opt("start") as? String) ?: return current to "Enter the start time as HH:MM, like 03:00"
        }
        if (body.has("hours")) {
            hours = body.opt("hours") as? Int ?: return current to "Choose a window of $MIN_HOURS to $MAX_HOURS hours"
            if (!validHours(hours)) return current to "Choose a window of $MIN_HOURS to $MAX_HOURS hours"
        }
        if (body.has("days")) {
            days = daysFromJson(body.opt("days")) ?: return current to "Choose at least one day"
        }
        return Schedule(enabled, start, hours, days) to null
    }

    /**
     * The date whose window is open at [now] and hasn't run yet ([lastRunDate], an ISO date), or null.
     * Today's and yesterday's windows are both looked at, since a window may cross midnight.
     * The window's start and end are real instants, so a daylight saving change inside it (or at
     * its start time, which then moves to the first valid time after the gap) neither skips the
     * day nor runs it twice.
     */
    fun dueDay(now: ZonedDateTime, s: Schedule, lastRunDate: String?): LocalDate? {
        if (!s.enabled || s.days.isEmpty()) return null
        for (date in listOf(now.toLocalDate(), now.toLocalDate().minusDays(1))) {
            if (date.dayOfWeek.value !in s.days || date.toString() == lastRunDate) continue
            val start = windowStart(date, s, now)
            val end = start.plus(Duration.ofHours(s.hours.toLong()))
            if (!now.isBefore(start) && now.isBefore(end)) return date
        }
        return null
    }

    private fun windowStart(date: LocalDate, s: Schedule, now: ZonedDateTime) =
        ZonedDateTime.of(date, LocalTime.of(s.startMinute / 60, s.startMinute % 60), now.zone)

    /**
     * After the [attempts]th update check of the window of [date] failed: when to check again, or
     * null to go on with what was found (attempts used up, or the window is about to close).
     */
    fun retryAt(now: ZonedDateTime, date: LocalDate, s: Schedule, attempts: Int): ZonedDateTime? {
        if (attempts >= MAX_CHECK_ATTEMPTS) return null
        val end = windowStart(date, s, now).plus(Duration.ofHours(s.hours.toLong()))
        return now.plus(CHECK_RETRY_DELAY).takeIf { it.plus(CHECK_RETRY_MARGIN).isBefore(end) }
    }

    /**
     * Modules to update: the eligible ones as (id, update kind), minus those that need a
     * confirmation nobody is there to give (the Alpine branch migration) and user containers
     * (`oci-remote`): a moved tag is new code from a third party, so the user starts that update.
     */
    fun idsToUpdate(eligible: List<Pair<String, String>>, alpineMigrationPending: Boolean): List<String> =
        eligible.filter { (_, kind) -> kind != "oci-remote" && !AlpineBranchCore.confirmationRequired(alpineMigrationPending, listOf(kind), false) }.map { it.first }
}
