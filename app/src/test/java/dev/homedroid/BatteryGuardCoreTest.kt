package dev.homedroid

import dev.homedroid.BatteryGuardCore.Action
import dev.homedroid.BatteryGuardCore.Settings
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryGuardCoreTest {
    private val on = "http://192.168.1.50/relay/0?turn=on"
    private val off = "http://192.168.1.50/relay/0?turn=off"
    private val saved = Settings(30, 80, "GET", on, off)

    @Test fun cutsPowerAtTheUpperLevelOnlyWhileCharging() {
        assertNull(BatteryGuardCore.decide(79, true, 30, 80))
        assertEquals(Action.OFF, BatteryGuardCore.decide(80, true, 30, 80))
        assertEquals(Action.OFF, BatteryGuardCore.decide(100, true, 30, 80))
        // Already unplugged: the plug did its job, nothing to ask.
        assertNull(BatteryGuardCore.decide(95, false, 30, 80))
    }

    @Test fun restoresPowerAtTheLowerLevelOnlyWhileDischarging() {
        assertNull(BatteryGuardCore.decide(31, false, 30, 80))
        assertEquals(Action.ON, BatteryGuardCore.decide(30, false, 30, 80))
        assertEquals(Action.ON, BatteryGuardCore.decide(0, false, 30, 80))
        assertNull(BatteryGuardCore.decide(10, true, 30, 80))
    }

    @Test fun leavesThePlugAloneInsideTheBandAndOnNonsenseReadings() {
        assertNull(BatteryGuardCore.decide(55, true, 30, 80))
        assertNull(BatteryGuardCore.decide(55, false, 30, 80))
        assertNull(BatteryGuardCore.decide(-1, false, 30, 80))
        assertNull(BatteryGuardCore.decide(101, true, 30, 80))
    }

    @Test fun aNewActionIsSentAtOnceAndARepeatOnlyAfterTheRetryDelay() {
        val t = 1_000_000L
        assertTrue(BatteryGuardCore.due(Action.OFF, null, 0, t))
        assertTrue(BatteryGuardCore.due(Action.OFF, Action.ON, t, t + 1))
        assertFalse(BatteryGuardCore.due(Action.OFF, Action.OFF, t, t + BatteryGuardCore.RETRY_MS - 1))
        assertTrue(BatteryGuardCore.due(Action.OFF, Action.OFF, t, t + BatteryGuardCore.RETRY_MS))
        // The clock was set back: don't wait out a delay that can no longer be measured.
        assertTrue(BatteryGuardCore.due(Action.OFF, Action.OFF, t, t - 5))
    }

    @Test fun acceptsWebAddressesAndTrimsThem() {
        assertEquals(on, BatteryGuardCore.cleanUrl("  $on \n"))
        assertEquals("https://ha.example.org:8123/api/webhook/abc-123", BatteryGuardCore.cleanUrl("https://ha.example.org:8123/api/webhook/abc-123"))
        assertEquals("HTTP://plug.lan/cm?cmnd=Power%20On", BatteryGuardCore.cleanUrl("HTTP://plug.lan/cm?cmnd=Power%20On"))
        assertEquals("http://[fe80::1]/on", BatteryGuardCore.cleanUrl("http://[fe80::1]/on"))
    }

    @Test fun rejectsAnythingThatIsNotAPlainWebAddress() {
        for (bad in listOf("", "   ", "192.168.1.50/relay", "ftp://plug.lan/on", "file:///etc/passwd", "javascript:alert(1)", "http://", "http:///on",
            "http://plug.lan/a b", "http://plug.lan/on\r\nHost: evil", "http://plug.lan/cm?cmnd=Power On", "http://" + "a".repeat(2000)))
            assertNull(bad, BatteryGuardCore.cleanUrl(bad))
    }

    @Test fun aFormIsLaidOverTheSavedSettings() {
        val s = BatteryGuardCore.settings(JSONObject().put("low", 40).put("high", 75).put("method", "post"), saved).getOrThrow()
        assertEquals(40, s.low); assertEquals(75, s.high); assertEquals("POST", s.method)
        assertEquals(on, s.onUrl); assertEquals(off, s.offUrl); assertTrue(s.configured)

        val same = BatteryGuardCore.settings(JSONObject().put("enabled", true), saved).getOrThrow()
        assertEquals(30, same.low); assertEquals(80, same.high); assertEquals("GET", same.method); assertEquals(on, same.onUrl)
    }

    @Test fun anEmptyAddressClearsItAndLeavesTheGuardUnconfigured() {
        val s = BatteryGuardCore.settings(JSONObject().put("offUrl", "  "), saved).getOrThrow()
        assertEquals("", s.offUrl); assertEquals(on, s.onUrl); assertFalse(s.configured)
        assertFalse(Settings(30, 80, "GET", "", "").configured)
    }

    @Test fun rejectsLevelsOutOfRangeOrTooClose() {
        fun error(o: JSONObject) = BatteryGuardCore.settings(o, saved).exceptionOrNull()?.message.orEmpty()
        assertTrue(error(JSONObject().put("low", 4)).contains("5% and 90%"))
        assertTrue(error(JSONObject().put("low", "abc")).contains("5% and 90%"))
        assertTrue(error(JSONObject().put("high", 101)).contains("20% and 100%"))
        assertTrue(error(JSONObject().put("low", 75)).contains("at least 10%"))
        assertTrue(error(JSONObject().put("low", 80).put("high", 60)).contains("at least 10%"))
        assertTrue(BatteryGuardCore.settings(JSONObject().put("low", 70), saved).isSuccess)
        assertTrue(BatteryGuardCore.settings(JSONObject().put("low", 5).put("high", 100), saved).isSuccess)
    }

    @Test fun rejectsUnknownMethodsAndBadAddresses() {
        fun error(o: JSONObject) = BatteryGuardCore.settings(o, saved).exceptionOrNull()?.message.orEmpty()
        assertTrue(error(JSONObject().put("method", "DELETE")).contains("GET or POST"))
        assertTrue(error(JSONObject().put("onUrl", "plug.lan/on")).contains("\"on\" address"))
        assertTrue(error(JSONObject().put("offUrl", "ftp://plug.lan/off")).contains("\"off\" address"))
    }

    @Test fun describesWhatTheGuardIsDoing() {
        assertEquals("off", BatteryGuardCore.state(false, true, 50, true, 30, 80))
        assertEquals("needs_setup", BatteryGuardCore.state(true, false, 50, true, 30, 80))
        assertEquals("charging", BatteryGuardCore.state(true, true, 50, true, 30, 80))
        assertEquals("holding", BatteryGuardCore.state(true, true, 50, false, 30, 80))
        assertEquals("waiting", BatteryGuardCore.state(true, true, 80, true, 30, 80))
        assertEquals("waiting", BatteryGuardCore.state(true, true, 30, false, 30, 80))
    }

    @Test fun actionsAreNamedAsTheApiNamesThem() {
        assertEquals(Action.ON, Action.of("on")); assertEquals(Action.OFF, Action.of("off"))
        assertNull(Action.of("ON")); assertNull(Action.of("")); assertNull(Action.of("toggle"))
    }
}
