package dev.homedroid

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.TimeZone

class RootRebootCoreTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private val utcZone = ZoneId.of("UTC")
    private fun ms(y: Int, mo: Int, d: Int, h: Int, mi: Int, zone: ZoneId = utcZone) =
        ZonedDateTime.of(y, mo, d, h, mi, 0, 0, zone).toInstant().toEpochMilli()
    private fun s(time: String = "04:00", days: Set<Int> = (0..6).toSet(), up: Int = 12): RootRebootCore.Settings =
        RootRebootCore.lenient(RootRebootCore.Settings(time.take(2).toInt(), time.takeLast(2).toInt(), days, up).json())
    private fun invalid(posted: String, code: String, current: String = "{}") = try {
        RootRebootCore.parse(JSONObject(posted), JSONObject(current)); fail(posted)
    } catch (e: RootCore.Invalid) { assertEquals(code, e.code) }

    @Test fun defaultsApplyWhenNothingIsSaved() {
        val j = RootRebootCore.parse(JSONObject(), JSONObject())
        assertEquals("04:00", j.getString("time"))
        assertEquals(7, j.getJSONArray("days").length())
        assertEquals(12, j.getInt("minUptimeHours"))
    }

    @Test fun validSettingsAreKeptAndMerged() {
        val j = RootRebootCore.parse(JSONObject("{\"time\":\"23:59\",\"days\":[6,0,6],\"minUptimeHours\":24}"), JSONObject())
        assertEquals("23:59", j.getString("time"))
        assertEquals("[0,6]", j.getJSONArray("days").toString())
        assertEquals(24, j.getInt("minUptimeHours"))
        val kept = RootRebootCore.parse(JSONObject("{\"time\":\"00:00\"}"), j)
        assertEquals("00:00", kept.getString("time")); assertEquals(24, kept.getInt("minUptimeHours")); assertEquals("[0,6]", kept.getJSONArray("days").toString())
    }

    @Test fun rejectsBadTimes() {
        for (t in listOf("24:00", "4:00", "04:60", "0400", "", "ab:cd", "04:00:00")) invalid("{\"time\":\"$t\"}", "invalid_time")
        invalid("{\"time\":4}", "invalid_time")
    }

    @Test fun rejectsBadDaysAndUptime() {
        invalid("{\"days\":[]}", "invalid_days")
        invalid("{\"days\":[7]}", "invalid_days")
        invalid("{\"days\":[-1]}", "invalid_days")
        invalid("{\"days\":[1.5]}", "invalid_days")
        invalid("{\"days\":[\"1\"]}", "invalid_days")
        invalid("{\"days\":\"all\"}", "invalid_days")
        invalid("{\"minUptimeHours\":0}", "invalid_uptime")
        invalid("{\"minUptimeHours\":721}", "invalid_uptime")
        invalid("{\"minUptimeHours\":\"12\"}", "invalid_uptime")
        invalid("{\"minUptimeHours\":2.5}", "invalid_uptime")
    }

    @Test fun lenientFallsBackToDefaults() {
        val l = RootRebootCore.lenient(JSONObject("{\"time\":\"99:99\",\"days\":[],\"minUptimeHours\":-3}"))
        assertEquals(RootRebootCore.DEFAULT, l)
        assertEquals(RootRebootCore.DEFAULT, RootRebootCore.lenient(JSONObject()))
    }

    @Test fun nextRunPicksTheNextChosenDay() {
        // 2025-01-06 is a Monday.
        val mon = s("04:00", setOf(1, 3))
        assertEquals(ms(2025, 1, 6, 4, 0), RootRebootCore.nextRun(ms(2025, 1, 6, 3, 59), utc, mon))
        assertEquals(ms(2025, 1, 8, 4, 0), RootRebootCore.nextRun(ms(2025, 1, 6, 4, 0), utc, mon))
        assertEquals(ms(2025, 1, 13, 4, 0), RootRebootCore.nextRun(ms(2025, 1, 8, 5, 0), utc, mon))
        assertEquals(ms(2025, 1, 5, 23, 0), RootRebootCore.nextRun(ms(2025, 1, 4, 12, 0), utc, s("23:00", setOf(0))))
        assertNull(RootRebootCore.nextRun(0, utc, RootRebootCore.Settings(4, 0, emptySet(), 12)))
    }

    @Test fun nextRunUsesTheLocalZone() {
        val tokyo = ZoneId.of("Asia/Tokyo")
        assertEquals(ms(2025, 1, 6, 4, 0, tokyo), RootRebootCore.nextRun(ms(2025, 1, 5, 18, 0, utcZone), TimeZone.getTimeZone(tokyo), s("04:00")))
    }

    @Test fun nextRunSurvivesDaylightSavingGap() {
        val ny = ZoneId.of("America/New_York")
        // 02:30 does not exist on 2025-03-09; the clock jumps to 03:30.
        val next = RootRebootCore.nextRun(ms(2025, 3, 9, 0, 0, ny), TimeZone.getTimeZone(ny), s("02:30", setOf(0)))
        assertEquals(ms(2025, 3, 9, 3, 30, ny), next)
    }

    @Test fun dueOnlyInsideTheGraceWindowAfterTheTime() {
        val set = s("04:00"); val up = 48 * RootRebootCore.HOUR_MS
        assertFalse(RootRebootCore.due(ms(2025, 1, 6, 3, 59), up, 0, set, utc))
        assertTrue(RootRebootCore.due(ms(2025, 1, 6, 4, 0), up, 0, set, utc))
        assertTrue(RootRebootCore.due(ms(2025, 1, 6, 4, 9), up, 0, set, utc))
        assertFalse(RootRebootCore.due(ms(2025, 1, 6, 4, 10), up, 0, set, utc))
        assertFalse(RootRebootCore.due(ms(2025, 1, 6, 15, 0), up, 0, set, utc))
    }

    @Test fun dueOnlyOnChosenDays() {
        val set = s("04:00", setOf(2)) // Tuesday
        val up = 48 * RootRebootCore.HOUR_MS
        assertFalse(RootRebootCore.due(ms(2025, 1, 6, 4, 1), up, 0, set, utc))
        assertTrue(RootRebootCore.due(ms(2025, 1, 7, 4, 1), up, 0, set, utc))
    }

    @Test fun neverRebootsTwiceForOneTime() {
        val set = s("04:00"); val now = ms(2025, 1, 6, 4, 2); val up = 48 * RootRebootCore.HOUR_MS
        assertFalse(RootRebootCore.due(now, up, ms(2025, 1, 6, 4, 1), set, utc))
        assertTrue(RootRebootCore.due(now, up, ms(2025, 1, 5, 4, 1), set, utc))
    }

    @Test fun shortUptimeBlocksRebootLoops() {
        val set = s("04:00", up = 12)
        val now = ms(2025, 1, 6, 4, 3)
        assertFalse(RootRebootCore.due(now, 3 * RootRebootCore.HOUR_MS, 0, set, utc))
        assertFalse(RootRebootCore.due(now, 12 * RootRebootCore.HOUR_MS - 1, 0, set, utc))
        assertTrue(RootRebootCore.due(now, 12 * RootRebootCore.HOUR_MS, 0, set, utc))
    }

    @Test fun settingsJsonRoundTrips() {
        val a = s("07:05", setOf(5, 1), 6)
        assertEquals("07:05", a.time)
        assertEquals(a, RootRebootCore.lenient(a.json()))
    }
}
