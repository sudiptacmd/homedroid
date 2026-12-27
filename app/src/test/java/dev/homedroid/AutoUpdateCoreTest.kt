package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class AutoUpdateCoreTest {
    private val utc = ZoneId.of("UTC")
    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int = 0, zone: ZoneId = utc) = ZonedDateTime.of(y, mo, d, h, mi, 0, 0, zone)
    private fun schedule(start: String = "03:00", hours: Int = 2, days: Set<Int> = AutoUpdateCore.ALL_DAYS, enabled: Boolean = true) =
        AutoUpdateCore.Schedule(enabled, AutoUpdateCore.parseTime(start)!!, hours, days)

    @Test fun parsesAndFormatsTimes() {
        assertEquals(3 * 60, AutoUpdateCore.parseTime("03:00"))
        assertEquals(3 * 60 + 5, AutoUpdateCore.parseTime(" 3:05 "))
        assertEquals(23 * 60 + 59, AutoUpdateCore.parseTime("23:59"))
        for (bad in listOf(null, "", "24:00", "12:60", "12", "ab:cd", "12:5", "-1:00")) assertNull(bad, AutoUpdateCore.parseTime(bad))
        assertEquals("03:05", AutoUpdateCore.formatTime(185))
    }

    @Test fun daysRoundTripAndFallBackToEveryDay() {
        assertEquals(setOf(1, 3, 5), AutoUpdateCore.parseDays("5, 3,1,9,x"))
        assertEquals(AutoUpdateCore.ALL_DAYS, AutoUpdateCore.parseDays(""))
        assertEquals(AutoUpdateCore.ALL_DAYS, AutoUpdateCore.parseDays(null))
        assertEquals("1,3,5", AutoUpdateCore.formatDays(setOf(5, 1, 3)))
        assertEquals(setOf(2, 4), AutoUpdateCore.daysFromJson(JSONArray("[4,2,4]")))
        assertNull(AutoUpdateCore.daysFromJson(JSONArray("[]")))
        assertNull(AutoUpdateCore.daysFromJson(JSONArray("[0]")))
        assertNull(AutoUpdateCore.daysFromJson(JSONArray("[8]")))
        assertNull(AutoUpdateCore.daysFromJson(JSONArray("[\"1\"]")))
        assertNull(AutoUpdateCore.daysFromJson("1,2"))
    }

    @Test fun applyValidatesEachField() {
        val base = schedule(enabled = false)
        val (on, err) = AutoUpdateCore.apply(base, JSONObject("""{"enabled":true,"start":"22:30","hours":6,"days":[6,7]}"""))
        assertNull(err)
        assertTrue(on.enabled); assertEquals(22 * 60 + 30, on.startMinute); assertEquals(6, on.hours); assertEquals(setOf(6, 7), on.days)
        assertEquals(base.hours, AutoUpdateCore.apply(base, JSONObject("""{"enabled":true}""")).first.hours)
        for (bad in listOf("""{"enabled":"yes"}""", """{"start":"25:00"}""", """{"hours":0}""", """{"hours":7}""", """{"hours":"2"}""", """{"hours":2.5}""", """{"days":[]}""", """{"days":[9]}""")) {
            val (kept, e) = AutoUpdateCore.apply(base, JSONObject(bad))
            assertNotNull(bad, e)
            assertSame(base, kept)
        }
    }

    @Test fun dueOnlyInsideTheWindow() {
        val s = schedule("03:00", 2)
        assertNull(AutoUpdateCore.dueDay(at(2026, 6, 10, 2, 59), s, null))
        assertEquals(LocalDate.of(2026, 6, 10), AutoUpdateCore.dueDay(at(2026, 6, 10, 3, 0), s, null))
        assertEquals(LocalDate.of(2026, 6, 10), AutoUpdateCore.dueDay(at(2026, 6, 10, 4, 59), s, null))
        assertNull("the end is exclusive", AutoUpdateCore.dueDay(at(2026, 6, 10, 5, 0), s, null))
    }

    @Test fun disabledOrDaylessNeverRuns() {
        assertNull(AutoUpdateCore.dueDay(at(2026, 6, 10, 3, 30), schedule(enabled = false), null))
        assertNull(AutoUpdateCore.dueDay(at(2026, 6, 10, 3, 30), schedule(days = emptySet()), null))
    }

    @Test fun runsOncePerDay() {
        val s = schedule()
        assertNull(AutoUpdateCore.dueDay(at(2026, 6, 10, 4, 0), s, "2026-06-10"))
        assertEquals(LocalDate.of(2026, 6, 10), AutoUpdateCore.dueDay(at(2026, 6, 10, 4, 0), s, "2026-06-09"))
        assertEquals(LocalDate.of(2026, 6, 10), AutoUpdateCore.dueDay(at(2026, 6, 10, 4, 0), s, "garbage"))
    }

    @Test fun aFailedCheckIsRetriedWithinTheWindowOnly() {
        val s = schedule()
        val date = LocalDate.of(2026, 3, 2)
        assertEquals(at(2026, 3, 2, 3, 15), AutoUpdateCore.retryAt(at(2026, 3, 2, 3, 0), date, s, 1))
        assertNull(AutoUpdateCore.retryAt(at(2026, 3, 2, 3, 0), date, s, AutoUpdateCore.MAX_CHECK_ATTEMPTS))
        assertNull(AutoUpdateCore.retryAt(at(2026, 3, 2, 4, 40), date, s, 1))
        assertNotNull(AutoUpdateCore.retryAt(at(2026, 3, 2, 4, 39), date, s, 1))
    }

    @Test fun onlyOnTheChosenDays() {
        val wed = at(2026, 6, 10, 4, 0) // 2026-06-10 is a Wednesday
        assertEquals(3, wed.dayOfWeek.value)
        assertNotNull(AutoUpdateCore.dueDay(wed, schedule(days = setOf(3)), null))
        assertNull(AutoUpdateCore.dueDay(wed, schedule(days = setOf(1, 2, 4, 5, 6, 7)), null))
    }

    @Test fun aWindowPastMidnightBelongsToTheDayItStarted() {
        val s = schedule("23:00", 3, days = setOf(5)) // Fridays 23:00 to 02:00
        val fri = LocalDate.of(2026, 6, 12)
        assertEquals(fri, AutoUpdateCore.dueDay(at(2026, 6, 12, 23, 30), s, null))
        assertEquals(fri, AutoUpdateCore.dueDay(at(2026, 6, 13, 1, 59), s, null)) // Saturday morning
        assertNull(AutoUpdateCore.dueDay(at(2026, 6, 13, 2, 0), s, null))
        assertNull("Saturday's own window isn't chosen", AutoUpdateCore.dueDay(at(2026, 6, 13, 23, 30), s, null))
        assertNull("already ran on Friday", AutoUpdateCore.dueDay(at(2026, 6, 13, 1, 0), s, fri.toString()))
    }

    @Test fun springForwardMovesAStartInTheGapAndKeepsTheLength() {
        val ny = ZoneId.of("America/New_York") // 2026-03-08: 02:00 jumps to 03:00
        val s = schedule("02:30", 2)
        assertNull(AutoUpdateCore.dueDay(at(2026, 3, 8, 1, 59, ny), s, null))
        val day = LocalDate.of(2026, 3, 8)
        assertEquals(day, AutoUpdateCore.dueDay(at(2026, 3, 8, 3, 30, ny), s, null))
        assertNull("02:30 doesn't exist; the window starts at 03:30", AutoUpdateCore.dueDay(at(2026, 3, 8, 3, 29, ny), s, null))
        assertEquals(day, AutoUpdateCore.dueDay(at(2026, 3, 8, 5, 29, ny), s, null))
        assertNull(AutoUpdateCore.dueDay(at(2026, 3, 8, 5, 30, ny), s, null))
    }

    @Test fun fallBackNeitherSkipsNorRepeatsTheDay() {
        val ny = ZoneId.of("America/New_York") // 2026-11-01: 02:00 goes back to 01:00
        val s = schedule("00:30", 3)
        val day = LocalDate.of(2026, 11, 1)
        val firstOneAm = ZonedDateTime.of(2026, 11, 1, 1, 15, 0, 0, ny).withEarlierOffsetAtOverlap()
        val secondOneAm = firstOneAm.withLaterOffsetAtOverlap()
        assertNotEquals(firstOneAm.offset, secondOneAm.offset)
        assertEquals(day, AutoUpdateCore.dueDay(firstOneAm, s, null))
        assertEquals(day, AutoUpdateCore.dueDay(secondOneAm, s, null))
        assertNull("already ran in the first 01:15", AutoUpdateCore.dueDay(secondOneAm, s, day.toString()))
        // Three real hours from 00:30 EDT end at 02:30 EST (the 01:00 hour happens twice), so 02:20 is inside and 02:30 is not.
        assertEquals(day, AutoUpdateCore.dueDay(at(2026, 11, 1, 2, 20, ny), s, null))
        assertNull(AutoUpdateCore.dueDay(at(2026, 11, 1, 2, 30, ny), s, null))
    }

    @Test fun skipsApkModulesWhileTheAlpineMigrationNeedsConfirming() {
        val eligible = listOf("a" to "apk", "b" to "oci", "c" to "stamp")
        assertEquals(listOf("a", "b", "c"), AutoUpdateCore.idsToUpdate(eligible, false))
        assertEquals(listOf("b", "c"), AutoUpdateCore.idsToUpdate(eligible, true))
        assertTrue(AutoUpdateCore.idsToUpdate(emptyList(), true).isEmpty())
    }

    @Test fun userContainersAreNeverUpdatedUnattended() {
        assertEquals(listOf("a"), AutoUpdateCore.idsToUpdate(listOf("a" to "apk", "custom-x" to "oci-remote"), false))
    }
}
