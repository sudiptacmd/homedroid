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

    @Test fun rejectedFormsCarryACodeTheDashboardCanTranslate() {
        fun code(o: JSONObject) = (BatteryGuardCore.settings(o, saved).exceptionOrNull() as? BatteryGuardCore.Invalid)?.code
        assertEquals("low_range", code(JSONObject().put("low", 4)))
        assertEquals("high_range", code(JSONObject().put("high", 101)))
        assertEquals("gap", code(JSONObject().put("low", 75)))
        assertEquals("method", code(JSONObject().put("method", "DELETE")))
        assertEquals("on_url", code(JSONObject().put("onUrl", "plug.lan/on")))
        assertEquals("off_url", code(JSONObject().put("offUrl", "ftp://plug.lan/off")))
    }

    @Test fun aNullAddressKeepsTheSavedOne() {
        val s = BatteryGuardCore.settings(JSONObject().put("onUrl", JSONObject.NULL).put("low", 35), saved).getOrThrow()
        assertEquals(on, s.onUrl); assertEquals(off, s.offUrl); assertEquals(35, s.low)
    }

    @Test fun aSavedAddressLeavesThePhoneAsItsHostOnly() {
        assertEquals("", BatteryGuardCore.mask(""))
        assertEquals("http://192.168.1.50/…", BatteryGuardCore.mask(on))
        assertEquals("https://ha.example.org:8123/…", BatteryGuardCore.mask("https://ha.example.org:8123/api/webhook/abc-123"))
        assertEquals("http://plug.lan/…", BatteryGuardCore.mask("HTTP://admin:hunter2@plug.lan/cm?user=admin&password=hunter2&cmnd=Power%20On"))
        assertEquals("http://plug.lan/…", BatteryGuardCore.mask("http://admin:hunter2@plug.lan"))
        assertEquals("http://plug.lan", BatteryGuardCore.mask("http://plug.lan/"))
        assertEquals("http://[fe80::1]:8080", BatteryGuardCore.mask("http://[fe80::1]:8080"))
        assertEquals("…", BatteryGuardCore.mask("not a url"))
        for (secret in listOf("https://ha.example.org/api/webhook/abc-123", "http://u:hunter2@plug.lan/x?token=abc-123#abc-123"))
            for (part in listOf("abc-123", "hunter2", "webhook")) assertFalse(BatteryGuardCore.mask(secret).contains(part))
    }

    @Test fun onlyA2xxAnswerCountsAsSwitched() {
        for (status in listOf(200, 204, 299)) { val o = BatteryGuardCore.outcome(status); assertTrue(o.ok); assertEquals("answered", o.code); assertEquals(status, o.status) }
        for (status in listOf(301, 302, 307, 399)) { val o = BatteryGuardCore.outcome(status); assertFalse(o.ok); assertEquals("redirect", o.code) }
        for (status in listOf(100, 400, 401, 404, 500, 503)) { val o = BatteryGuardCore.outcome(status); assertFalse(o.ok); assertEquals("refused", o.code) }
    }

    @Test fun aFailedRequestIsNamedByKindAndNeverQuotesTheAddress() {
        val secret = "https://ha.example.org/api/webhook/abc-123"
        val timeout = BatteryGuardCore.failure(java.net.SocketTimeoutException("timeout talking to $secret"))
        val tls = BatteryGuardCore.failure(javax.net.ssl.SSLHandshakeException("bad certificate for $secret"))
        val gone = BatteryGuardCore.failure(java.io.FileNotFoundException(secret))
        assertEquals(listOf("timeout", "tls", "unreachable"), listOf(timeout.code, tls.code, gone.code))
        for (o in listOf(timeout, tls, gone)) { assertFalse(o.ok); assertEquals(0, o.status); assertFalse(o.text.contains("abc-123")); assertFalse(o.text.contains("ha.example.org")) }
        assertEquals("unreachable", BatteryGuardCore.failure(java.net.UnknownHostException("ha.example.org")).code)
    }

    /**
     * The case that must not strand the phone: the plug is off, the battery falls to the lower
     * level and the plug can't be reached. Walks the clock a minute at a time the way
     * BatteryGuard.tick does and checks "on" keeps being asked until the plug answers.
     */
    @Test fun aPlugOutOfReachWhileOffIsAskedAgainUntilItAnswers() {
        val minute = 60_000L
        var now = 1_000_000L
        var level = 34
        var charging = false
        var lastAction: Action? = Action.OFF
        var lastAt = now - 3_600_000L
        val asked = mutableListOf<Long>()
        val backAt = now + 45 * minute
        repeat(70) {
            now += minute
            if (!charging && it % 6 == 0 && level > 0) level--
            val action = BatteryGuardCore.decide(level, charging, 30, 80)
            if (action != null && BatteryGuardCore.due(action, lastAction, lastAt, now)) {
                assertEquals(Action.ON, action)
                asked += now
                lastAction = action; lastAt = now
                if (now >= backAt) charging = true
            }
        }
        assertTrue("the plug was switched on once it could be reached", charging)
        assertTrue("it was asked while out of reach", asked.count { it < backAt } >= 5)
        assertTrue("never more often than the retry delay", asked.zipWithNext().all { (a, b) -> b - a >= BatteryGuardCore.RETRY_MS })
        assertTrue("and not much later than the plug came back", asked.last() - backAt <= BatteryGuardCore.RETRY_MS)
        assertEquals("nothing more is sent once it charges again", asked.last(), asked.filter { it >= backAt }.single())
    }

    @Test fun switchesThePlugBackOnWhenTheGuardLetsGo() {
        val cleared = Settings(30, 80, "GET", "", "")
        val moved = Settings(30, 80, "GET", "http://192.168.1.51/relay/0?turn=on", off)
        // Turned off, cleared, or pointed at another plug: the old plug must not stay off.
        assertEquals(on, BatteryGuardCore.releaseUrl(true, false, saved, saved))
        assertEquals(on, BatteryGuardCore.releaseUrl(true, true, saved, cleared))
        assertEquals(on, BatteryGuardCore.releaseUrl(true, true, saved, moved))
        // Still in charge of the same plug, never in charge, or no "on" address to call.
        assertNull(BatteryGuardCore.releaseUrl(true, true, saved, saved))
        assertNull(BatteryGuardCore.releaseUrl(true, true, saved, Settings(20, 90, "POST", on, off)))
        assertNull(BatteryGuardCore.releaseUrl(false, false, saved, saved))
        assertNull(BatteryGuardCore.releaseUrl(true, false, cleared, cleared))
    }
}
