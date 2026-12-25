package dev.homedroid

import java.text.DateFormatSymbols
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * The small part of java.time Homedroid uses for schedules and UTC file names, kept free of
 * Android and built on java.util.TimeZone and plain civil-date arithmetic. java.time only
 * arrived in Android 8 (API 26), while the app also runs on Android 7.1.
 *
 * Wall times that do not exist because clocks go forward move on by the gap, and a wall time
 * that happens twice because clocks go back resolves to the earlier occurrence, matching
 * ZonedDateTime.of.
 */
object TimeCore {
    const val DAY_MS = 86_400_000L
    private const val HOUR_MS = 3_600_000L

    /** A calendar date (proleptic Gregorian); month is 1..12. */
    data class Date(val year: Int, val month: Int, val day: Int) : Comparable<Date> {
        init {
            require(month in 1..12 && day in 1..TimeCore.daysInMonth(year, month)) { "Invalid date $year-$month-$day" }
        }

        /** ISO day of the week: 1 = Monday .. 7 = Sunday. */
        val dayOfWeek: Int get() = TimeCore.dayOfWeek(this)
        val epochDay: Long get() = TimeCore.daysFromCivil(year, month, day)

        fun plusDays(days: Int): Date = TimeCore.fromEpochDay(epochDay + days)
        fun minusDays(days: Int): Date = plusDays(-days)

        override fun compareTo(other: Date): Int = compareValuesBy(this, other, { it.year }, { it.month }, { it.day })
        override fun toString(): String = "${pad(year, 4)}-${pad(month, 2)}-${pad(day, 2)}"

        companion object {
            fun of(year: Int, month: Int, day: Int) = Date(year, month, day)
        }
    }

    fun isLeapYear(year: Int): Boolean = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)

    fun daysInMonth(year: Int, month: Int): Int = when (month) {
        1, 3, 5, 7, 8, 10, 12 -> 31
        4, 6, 9, 11 -> 30
        2 -> if (isLeapYear(year)) 29 else 28
        else -> 0
    }

    /** Days from 1970-01-01 to [year]-[month]-[day] (Howard Hinnant's algorithm). */
    fun daysFromCivil(year: Int, month: Int, day: Int): Long {
        val y = if (month <= 2) year - 1L else year.toLong()
        val era = (if (y >= 0) y else y - 399) / 400
        val yoe = y - era * 400
        val mp = if (month > 2) month - 3 else month + 9
        val doy = (153 * mp + 2) / 5 + day - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146097 + doe - 719468
    }

    fun fromEpochDay(epochDay: Long): Date {
        val z = epochDay + 719468
        val era = (if (z >= 0) z else z - 146096) / 146097
        val doe = (z - era * 146097).toInt()
        val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
        val y = yoe.toLong() + era * 400
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val d = doy - (153 * mp + 2) / 5 + 1
        val m = if (mp < 10) mp + 3 else mp - 9
        val year = if (m <= 2) y + 1 else y
        return Date(year.toInt(), m, d)
    }

    /** 1 = Monday .. 7 = Sunday. */
    fun dayOfWeek(date: Date): Int = floorMod(date.epochDay + 3, 7).toInt() + 1

    private fun floorDiv(a: Long, b: Long): Long {
        var q = a / b
        if ((a xor b) < 0 && q * b != a) q--
        return q
    }

    private fun floorMod(a: Long, b: Long): Long = a - floorDiv(a, b) * b

    /** The local date at epoch millisecond [epochMillis] in [zone]. */
    fun localDate(epochMillis: Long, zone: TimeZone): Date {
        val local = epochMillis + zone.getOffset(epochMillis)
        return fromEpochDay(floorDiv(local, DAY_MS))
    }

    /**
     * The epoch milliseconds of local [date] at [hour]:[minute] in [zone]. A time in a
     * spring-forward gap moves forward by the gap; one in a fall-back overlap resolves to the
     * earlier occurrence.
     */
    fun at(date: Date, hour: Int, minute: Int, zone: TimeZone): Long {
        val pseudo = date.epochDay * DAY_MS + hour * HOUR_MS + minute * 60_000L
        val offsets = LinkedHashSet<Int>().apply {
            add(zone.getOffset(pseudo - DAY_MS))
            add(zone.getOffset(pseudo))
            add(zone.getOffset(pseudo + DAY_MS))
        }
        var earliest: Long? = null
        var afterTarget: Long? = null
        var afterDiff = Long.MAX_VALUE
        for (offset in offsets) {
            val candidate = pseudo - offset
            val local = candidate + zone.getOffset(candidate)
            if (local == pseudo) {
                if (earliest == null || candidate < earliest) earliest = candidate
            } else if (local > pseudo) {
                val diff = local - pseudo
                if (afterTarget == null || diff < afterDiff) {
                    afterTarget = candidate
                    afterDiff = diff
                }
            }
        }
        if (earliest != null) return earliest
        if (afterTarget != null) return afterTarget
        // A zone with no offset change around the target: use the offset at the wall time.
        return pseudo - zone.getOffset(pseudo)
    }

    /** UTC `yyyyMMdd'T'HHmmss'Z'`, to the second (fractions are dropped). */
    fun formatUtcStamp(epochMillis: Long): String {
        val date = fromEpochDay(floorDiv(epochMillis, DAY_MS))
        val second = floorMod(epochMillis, DAY_MS) / 1000
        val hour = second / 3600
        val minute = second % 3600 / 60
        val sec = second % 60
        return "${pad(date.year, 4)}${pad(date.month, 2)}${pad(date.day, 2)}T" +
            "${pad(hour.toInt(), 2)}${pad(minute.toInt(), 2)}${pad(sec.toInt(), 2)}Z"
    }

    /** Epoch milliseconds of a strict UTC `yyyyMMdd'T'HHmmss'Z'` stamp, or null. */
    fun parseUtcStamp(text: String): Long? {
        val m = STAMP.matchEntire(text) ?: return null
        val year = m.groupValues[1].toInt()
        val month = m.groupValues[2].toInt()
        val day = m.groupValues[3].toInt()
        val hour = m.groupValues[4].toInt()
        val minute = m.groupValues[5].toInt()
        val sec = m.groupValues[6].toInt()
        if (month !in 1..12 || day !in 1..daysInMonth(year, month) || hour !in 0..23 || minute !in 0..59 || sec !in 0..59) return null
        return daysFromCivil(year, month, day) * DAY_MS + hour * HOUR_MS + minute * 60_000L + sec * 1000L
    }

    private val STAMP = Regex("(\\d{4})(\\d{2})(\\d{2})T(\\d{2})(\\d{2})(\\d{2})Z")

    /** The locale's short weekday name for ISO day [isoDay] (1 = Monday .. 7 = Sunday). */
    fun shortWeekday(isoDay: Int, locale: Locale = Locale.getDefault()): String {
        require(isoDay in 1..7)
        val calendarDay = if (isoDay == 7) Calendar.SUNDAY else isoDay + 1
        return DateFormatSymbols(locale).shortWeekdays[calendarDay]
    }

    private fun pad(n: Int, width: Int): String = n.toString().padStart(width, '0')
}

/** A time of day, standing in for java.time.LocalTime on Android 7. */
class ClockTime(val hour: Int, val minute: Int) {
    init { require(hour in 0..23 && minute in 0..59) { "Enter a time like 07:00" } }
    override fun equals(other: Any?) = other is ClockTime && other.hour == hour && other.minute == minute
    override fun hashCode() = hour * 60 + minute
    override fun toString(): String = "${hour.toString().padStart(2, '0')}:${minute.toString().padStart(2, '0')}"
}
