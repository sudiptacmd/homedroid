package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

class ServerScheduleCoreTest {
    private val utc = ZoneId.of("UTC")
    private val ny = ZoneId.of("America/New_York")
    private val known = setOf("jellyfin", "qbittorrent", "adguard", "homeassistant")

    private fun instant(date: String, time: String, zone: ZoneId = utc): Instant =
        ZonedDateTime.of(LocalDate.parse(date), LocalTime.parse(time), zone).toInstant()

    @Test
    fun `disabled schedule is never quiet and has no next transition`() {
        val cfg = ServerScheduleCore.DEFAULT
        assertFalse(cfg.enabled)
        assertFalse(cfg.isQuiet(instant("2026-01-05", "02:00"), utc))
        assertNull(cfg.nextTransition(instant("2026-01-05", "02:00"), utc))
    }

    @Test
    fun `same-day window evaluates boundaries accurately`() {
        val cfg = ServerScheduleCore.Config(
            enabled = true,
            mode = ServerScheduleCore.Mode.SERVER,
            stopTime = LocalTime.of(2, 0),
            startTime = LocalTime.of(8, 0),
            days = setOf(DayOfWeek.MONDAY),
        )
        // Monday 01:59 -> not quiet, next is STOP at 02:00
        val before = instant("2026-01-05", "01:59")
        assertFalse(cfg.isQuiet(before, utc))
        assertEquals(
            ServerScheduleCore.Transition(ServerScheduleCore.Action.STOP, instant("2026-01-05", "02:00")),
            cfg.nextTransition(before, utc),
        )
        // Exact stop boundary is quiet; next is START at 08:00
        val atStop = instant("2026-01-05", "02:00")
        assertTrue(cfg.isQuiet(atStop, utc))
        assertEquals(
            ServerScheduleCore.Transition(ServerScheduleCore.Action.START, instant("2026-01-05", "08:00")),
            cfg.nextTransition(atStop, utc),
        )
        // Exact start boundary is no longer quiet; next is next Monday STOP
        val atStart = instant("2026-01-05", "08:00")
        assertFalse(cfg.isQuiet(atStart, utc))
        assertEquals(
            ServerScheduleCore.Transition(ServerScheduleCore.Action.STOP, instant("2026-01-12", "02:00")),
            cfg.nextTransition(atStart, utc),
        )
    }

    @Test
    fun `overnight window started on Monday stays quiet until Tuesday morning`() {
        val cfg = ServerScheduleCore.Config(
            enabled = true,
            mode = ServerScheduleCore.Mode.SERVER,
            stopTime = LocalTime.of(23, 0),
            startTime = LocalTime.of(7, 0),
            days = setOf(DayOfWeek.MONDAY),
        )
        // Monday 22:59 -> awake, next STOP Monday 23:00
        assertFalse(cfg.isQuiet(instant("2026-01-05", "22:59"), utc))
        assertEquals(
            ServerScheduleCore.Transition(ServerScheduleCore.Action.STOP, instant("2026-01-05", "23:00")),
            cfg.nextTransition(instant("2026-01-05", "22:59"), utc),
        )
        // Monday 23:30 -> quiet, next START Tuesday 07:00
        assertTrue(cfg.isQuiet(instant("2026-01-05", "23:30"), utc))
        assertEquals(
            ServerScheduleCore.Transition(ServerScheduleCore.Action.START, instant("2026-01-06", "07:00")),
            cfg.nextTransition(instant("2026-01-05", "23:30"), utc),
        )
        // Tuesday 06:59 -> still quiet (belongs to Monday!), next START Tuesday 07:00
        assertTrue(cfg.isQuiet(instant("2026-01-06", "06:59"), utc))
        assertEquals(
            ServerScheduleCore.Transition(ServerScheduleCore.Action.START, instant("2026-01-06", "07:00")),
            cfg.nextTransition(instant("2026-01-06", "06:59"), utc),
        )
        // Tuesday 07:00 -> awake, next STOP next Monday 23:00
        assertFalse(cfg.isQuiet(instant("2026-01-06", "07:00"), utc))
        assertEquals(
            ServerScheduleCore.Transition(ServerScheduleCore.Action.STOP, instant("2026-01-12", "23:00")),
            cfg.nextTransition(instant("2026-01-06", "07:00"), utc),
        )
        // Tuesday 23:30 -> NOT quiet because Tuesday is not selected
        assertFalse(cfg.isQuiet(instant("2026-01-06", "23:30"), utc))
    }

    @Test
    fun `Sunday overnight window crosses into Monday week boundary`() {
        val cfg = ServerScheduleCore.Config(
            enabled = true,
            stopTime = LocalTime.of(22, 30),
            startTime = LocalTime.of(6, 15),
            days = setOf(DayOfWeek.SUNDAY),
        )
        // 2026-01-04 is Sunday, 2026-01-05 is Monday
        assertTrue(cfg.isQuiet(instant("2026-01-05", "03:00"), utc))
        assertEquals(
            ServerScheduleCore.Transition(ServerScheduleCore.Action.START, instant("2026-01-05", "06:15")),
            cfg.nextTransition(instant("2026-01-05", "03:00"), utc),
        )
        assertFalse(cfg.isQuiet(instant("2026-01-05", "06:15"), utc))
    }

    @Test
    fun `DST spring-forward moves missing stop time to first valid time after gap`() {
        // America/New_York springs forward on 2026-03-08: 02:00 EST -> 03:00 EDT (07:00Z).
        val cfg = ServerScheduleCore.Config(
            enabled = true,
            stopTime = LocalTime.of(2, 30),
            startTime = LocalTime.of(4, 0),
            days = setOf(DayOfWeek.SUNDAY),
        )
        val before = Instant.parse("2026-03-08T06:59:00Z") // 01:59 EST
        assertFalse(cfg.isQuiet(before, ny))
        val next = cfg.nextTransition(before, ny)
        assertEquals(ServerScheduleCore.Action.STOP, next?.action)
        assertEquals(Instant.parse("2026-03-08T07:00:00Z"), next?.at) // 03:00 EDT
        assertTrue(cfg.isQuiet(Instant.parse("2026-03-08T07:00:00Z"), ny))
        assertEquals(
            ServerScheduleCore.Transition(ServerScheduleCore.Action.START, Instant.parse("2026-03-08T08:00:00Z")), // 04:00 EDT
            cfg.nextTransition(Instant.parse("2026-03-08T07:00:00Z"), ny),
        )
        assertFalse(cfg.isQuiet(Instant.parse("2026-03-08T08:00:00Z"), ny))
    }

    @Test
    fun `DST spring-forward gap collapsing both times skips zero-length window cleanly`() {
        val cfg = ServerScheduleCore.Config(
            enabled = true,
            stopTime = LocalTime.of(2, 15),
            startTime = LocalTime.of(2, 45),
            days = setOf(DayOfWeek.SUNDAY),
        )
        val before = Instant.parse("2026-03-08T06:59:00Z")
        assertFalse(cfg.isQuiet(before, ny))
        val next = cfg.nextTransition(before, ny)
        assertNotNull(next)
        // Next valid Sunday is 2026-03-15 02:15 EDT (06:15Z)
        assertEquals(Instant.parse("2026-03-15T06:15:00Z"), next?.at)
    }

    @Test
    fun `DST fall-back overnight window spans full real elapsed time and overlap picks earlier offset`() {
        // America/New_York falls back on 2026-11-01: 02:00 EDT -> 01:00 EST (06:00Z).
        val overnight = ServerScheduleCore.Config(
            enabled = true,
            stopTime = LocalTime.of(23, 0),
            startTime = LocalTime.of(7, 0),
            days = setOf(DayOfWeek.SATURDAY),
        )
        val start = Instant.parse("2026-11-01T03:00:00Z") // Sat Oct 31 23:00 EDT
        val end = Instant.parse("2026-11-01T12:00:00Z")   // Sun Nov 1 07:00 EST
        assertEquals(ServerScheduleCore.Transition(ServerScheduleCore.Action.STOP, start), overnight.nextTransition(start.minusSeconds(60), ny))
        assertTrue(overnight.isQuiet(Instant.parse("2026-11-01T05:30:00Z"), ny)) // 01:30 EDT
        assertTrue(overnight.isQuiet(Instant.parse("2026-11-01T06:30:00Z"), ny)) // 01:30 EST
        assertEquals(ServerScheduleCore.Transition(ServerScheduleCore.Action.START, end), overnight.nextTransition(Instant.parse("2026-11-01T06:30:00Z"), ny))
        assertFalse(overnight.isQuiet(end, ny))

        // Stop time inside the repeated 01:00..02:00 hour picks the earlier occurrence (EDT = 05:30Z).
        val overlap = ServerScheduleCore.Config(
            enabled = true,
            stopTime = LocalTime.of(1, 30),
            startTime = LocalTime.of(3, 0),
            days = setOf(DayOfWeek.SUNDAY),
        )
        val earlier = Instant.parse("2026-11-01T05:30:00Z") // 01:30 EDT
        val later = Instant.parse("2026-11-01T06:30:00Z")   // 01:30 EST
        assertEquals(ServerScheduleCore.Transition(ServerScheduleCore.Action.STOP, earlier), overlap.nextTransition(earlier.minusSeconds(60), ny))
        assertTrue(overlap.isQuiet(later, ny))
        assertEquals(
            ServerScheduleCore.Transition(ServerScheduleCore.Action.START, Instant.parse("2026-11-01T08:00:00Z")), // 03:00 EST
            overlap.nextTransition(later, ny),
        )
    }

    @Test
    fun `parse validates modes, times, days, module lists and unknown IDs`() {
        val (ok, okErr) = ServerScheduleCore.parse(
            JSONObject()
                .put("enabled", true)
                .put("mode", "modules")
                .put("modules", JSONArray(listOf("jellyfin", "adguard", "jellyfin")))
                .put("stopTime", "22:00")
                .put("startTime", "06:30")
                .put("days", JSONArray(listOf(1, 2, 5, 1))),
            knownModuleIds = known,
        )
        assertNull(okErr)
        assertTrue(ok.enabled)
        assertEquals(ServerScheduleCore.Mode.MODULES, ok.mode)
        assertEquals(listOf("jellyfin", "adguard"), ok.modules)
        assertEquals(LocalTime.of(22, 0), ok.stopTime)
        assertEquals(LocalTime.of(6, 30), ok.startTime)
        assertEquals(setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.FRIDAY), ok.days)

        // JSON round-trip preserves everything identically.
        val (roundTrip, rtErr) = ServerScheduleCore.parse(ok.toJson(), knownModuleIds = known)
        assertNull(rtErr)
        assertEquals(ok, roundTrip)

        // Reject equal stop/start times
        assertNotNull(ServerScheduleCore.parse(JSONObject().put("stopTime", "07:00").put("startTime", "07:00")).second)
        // Reject empty days
        assertNotNull(ServerScheduleCore.parse(JSONObject().put("days", JSONArray())).second)
        assertNotNull(ServerScheduleCore.validate(ServerScheduleCore.Config(enabled = true, days = emptySet())))
        // Reject empty modules when mode == MODULES (even when disabled)
        assertNotNull(ServerScheduleCore.parse(JSONObject().put("mode", "modules").put("modules", JSONArray()), knownModuleIds = known).second)
        assertNotNull(ServerScheduleCore.parse(JSONObject().put("enabled", false).put("mode", "modules"), knownModuleIds = known).second)
        // Reject unknown module ID
        assertNotNull(ServerScheduleCore.parse(JSONObject().put("mode", "modules").put("modules", JSONArray(listOf("nope"))), knownModuleIds = known).second)
        // Reject malformed types and out-of-range values
        assertNotNull(ServerScheduleCore.parse(JSONObject().put("enabled", "yes")).second)
        assertNotNull(ServerScheduleCore.parse(JSONObject().put("mode", "reboot")).second)
        assertNotNull(ServerScheduleCore.parse(JSONObject().put("stopTime", "24:00")).second)
        assertNotNull(ServerScheduleCore.parse(JSONObject().put("startTime", "7:00")).second)
        assertNotNull(ServerScheduleCore.parse(JSONObject().put("days", JSONArray(listOf(0)))).second)
        assertNotNull(ServerScheduleCore.parse(JSONObject().put("days", JSONArray(listOf(8)))).second)
        assertNotNull(ServerScheduleCore.parse(JSONObject().put("days", JSONArray(listOf(1.5)))).second)
        assertNotNull(ServerScheduleCore.parse(JSONObject().put("days", "mon")).second)
        assertNotNull(ServerScheduleCore.parse(JSONObject().put("modules", JSONArray(listOf(123)))).second)
        assertNotNull(ServerScheduleCore.parse(JSONObject().put("modules", JSONArray(listOf("bad\nname")))).second)
    }

    @Test
    fun `lenient never throws on corrupt or partial stored JSON`() {
        assertEquals(ServerScheduleCore.DEFAULT, ServerScheduleCore.lenient(null))
        assertEquals(ServerScheduleCore.DEFAULT, ServerScheduleCore.lenient(""))
        assertEquals(ServerScheduleCore.DEFAULT, ServerScheduleCore.lenient("{broken"))
        val sameTimes = ServerScheduleCore.lenient("""{"enabled":true,"stopTime":"04:00","startTime":"04:00"}""")
        assertEquals(ServerScheduleCore.DEFAULT_STOP, sameTimes.stopTime)
        assertEquals(ServerScheduleCore.DEFAULT_START, sameTimes.startTime)
        val emptyModules = ServerScheduleCore.lenient("""{"enabled":true,"mode":"modules","modules":[]}""")
        assertFalse(emptyModules.enabled)
        assertEquals(ServerScheduleCore.Mode.MODULES, emptyModules.mode)
        // Preserves saved module IDs even if later uninstalled.
        val kept = ServerScheduleCore.lenient("""{"enabled":true,"mode":"modules","modules":["jellyfin","removed-app"],"days":[1,9,"bad"]}""")
        assertTrue(kept.enabled)
        assertEquals(listOf("jellyfin", "removed-app"), kept.modules)
        assertEquals(setOf(DayOfWeek.MONDAY), kept.days)
    }

    @Test
    fun `modulesToPause excludes uninstalled and manually disabled modules`() {
        val cfg = ServerScheduleCore.Config(
            enabled = true,
            mode = ServerScheduleCore.Mode.MODULES,
            modules = listOf("jellyfin", "qbittorrent", "adguard", "uninstalled"),
        )
        val paused = ServerScheduleCore.modulesToPause(
            cfg,
            installedIds = setOf("jellyfin", "qbittorrent", "adguard"),
            manuallyDisabledIds = setOf("qbittorrent"),
        )
        assertEquals(setOf("jellyfin", "adguard"), paused)
        assertEquals(
            emptySet<String>(),
            ServerScheduleCore.modulesToPause(cfg.copy(mode = ServerScheduleCore.Mode.SERVER), known, emptySet()),
        )
        assertEquals(
            emptySet<String>(),
            ServerScheduleCore.modulesToPause(cfg.copy(enabled = false), known, emptySet()),
        )
    }

    @Test
    fun `effectiveAlarmNow absorbs small early RTC jitter but ignores stale alarms`() {
        val target = Instant.parse("2026-01-05T23:00:00Z")
        assertEquals(target, ServerScheduleCore.effectiveAlarmNow(target.minusSeconds(12), target.toEpochMilli()))
        val wayEarly = target.minusSeconds(120)
        assertEquals(wayEarly, ServerScheduleCore.effectiveAlarmNow(wayEarly, target.toEpochMilli()))
        val late = target.plusSeconds(30)
        assertEquals(late, ServerScheduleCore.effectiveAlarmNow(late, target.toEpochMilli()))
    }

    @Test
    fun `shouldHoldServerAtBoot only holds enabled SERVER schedule inside quiet hours`() {
        val server = ServerScheduleCore.Config(
            enabled = true,
            mode = ServerScheduleCore.Mode.SERVER,
            stopTime = LocalTime.of(23, 0),
            startTime = LocalTime.of(7, 0),
            days = ServerScheduleCore.ALL_DAYS,
        )
        assertTrue(ServerScheduleCore.shouldHoldServerAtBoot(server, instant("2026-01-06", "02:00"), utc))
        assertFalse(ServerScheduleCore.shouldHoldServerAtBoot(server, instant("2026-01-06", "10:00"), utc))
        assertFalse(ServerScheduleCore.shouldHoldServerAtBoot(server.copy(enabled = false), instant("2026-01-06", "02:00"), utc))
        assertFalse(ServerScheduleCore.shouldHoldServerAtBoot(server.copy(mode = ServerScheduleCore.Mode.MODULES, modules = listOf("jellyfin")), instant("2026-01-06", "02:00"), utc))
    }
}
