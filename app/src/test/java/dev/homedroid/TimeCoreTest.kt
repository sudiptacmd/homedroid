package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.TextStyle
import java.util.Locale
import java.util.TimeZone

class TimeCoreTest {
    @Test fun civilDateMatchesJavaTimeAcrossLeapYearsAndBoundaries() {
        val dates = listOf(
            LocalDate.of(1970, 1, 1),
            LocalDate.of(1969, 12, 31),
            LocalDate.of(2000, 2, 29),
            LocalDate.of(2024, 2, 29),
            LocalDate.of(2026, 3, 1),
            LocalDate.of(2026, 12, 31),
            LocalDate.of(2100, 3, 1),
        )
        for (d in dates) {
            val t = TimeCore.Date.of(d.year, d.monthValue, d.dayOfMonth)
            assertEquals(d.toEpochDay(), t.epochDay)
            assertEquals(t, TimeCore.fromEpochDay(d.toEpochDay()))
            assertEquals(d.dayOfWeek.value, t.dayOfWeek)
            assertEquals(d.toString(), t.toString())
        }
        assertThrows(IllegalArgumentException::class.java) { TimeCore.Date.of(2025, 2, 29) }
        assertThrows(IllegalArgumentException::class.java) { TimeCore.Date.of(2026, 13, 1) }
        assertThrows(IllegalArgumentException::class.java) { TimeCore.Date.of(2026, 4, 31) }
    }

    @Test fun atMatchesZonedDateTimeAcrossNormalGapAndOverlap() {
        val zones = listOf("UTC", "Asia/Dhaka", "America/New_York", "Europe/Berlin")
        val samples = listOf(
            Triple(2026, 3, 8) to (2 to 30),   // NY spring forward gap
            Triple(2026, 3, 29) to (2 to 30),  // Berlin spring forward gap
            Triple(2026, 10, 25) to (2 to 30), // Berlin fall back overlap
            Triple(2026, 11, 1) to (1 to 30),  // NY fall back overlap
            Triple(2026, 6, 15) to (12 to 0),
        )
        for (id in zones) {
            val z = ZoneId.of(id)
            val tz = TimeZone.getTimeZone(z)
            for ((ymd, hm) in samples) {
                val (y, mo, d) = ymd
                val (h, mi) = hm
                val expected = ZonedDateTime.of(LocalDate.of(y, mo, d), LocalTime.of(h, mi), z).toInstant().toEpochMilli()
                val actual = TimeCore.at(TimeCore.Date.of(y, mo, d), h, mi, tz)
                assertEquals("$id $y-$mo-$d $h:$mi", expected, actual)
                assertEquals(TimeCore.Date.of(y, mo, d), TimeCore.localDate(expected, tz))
            }
        }
    }

    @Test fun utcStampsRoundTripTruncateAndRejectInvalidDates() {
        val ms = Instant.parse("2026-12-16T03:04:05.987Z").toEpochMilli()
        val stamp = TimeCore.formatUtcStamp(ms)
        assertEquals("20261216T030405Z", stamp)
        assertEquals(Instant.parse("2026-12-16T03:04:05Z").toEpochMilli(), TimeCore.parseUtcStamp(stamp))
        assertEquals("19700101T000000Z", TimeCore.formatUtcStamp(0))
        assertEquals(0L, TimeCore.parseUtcStamp("19700101T000000Z"))
        for (bad in listOf("20250229T000000Z", "20261301T000000Z", "20260101T240000Z", "20260101T006000Z", "20260101T000060Z", "2026-01-01T00:00:00Z")) {
            assertNull(bad, TimeCore.parseUtcStamp(bad))
        }
        assertEquals(Instant.parse("2024-02-29T23:59:59Z").toEpochMilli(), TimeCore.parseUtcStamp("20240229T235959Z"))
    }

    @Test fun shortWeekdayMatchesJavaTime() {
        for (day in 1..7) {
            assertEquals(
                DayOfWeek.of(day).getDisplayName(TextStyle.SHORT, Locale.ENGLISH),
                TimeCore.shortWeekday(day, Locale.ENGLISH),
            )
        }
    }

    @Test fun clockTimeValidatesRange() {
        assertEquals("07:05", ClockTime(7, 5).toString())
        assertEquals(ClockTime(0, 0), ClockTime(0, 0))
        assertThrows(IllegalArgumentException::class.java) { ClockTime(24, 0) }
        assertThrows(IllegalArgumentException::class.java) { ClockTime(-1, 0) }
        assertThrows(IllegalArgumentException::class.java) { ClockTime(12, 60) }
        assertThrows(IllegalArgumentException::class.java) { ClockTime(12, -1) }
    }
}
