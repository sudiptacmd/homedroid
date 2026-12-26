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

    // --- root control ----------------------------------------------------------------------

    private val root = Settings(30, 80, "GET", "", "", "root")
    private val usingPlug = Settings(30, 80, "GET", on, off, "plug")

    @Test fun theKnownControlsStopAndResumeWithTheirOwnValues() {
        fun c(path: String) = BatteryGuardCore.CHARGE_CONTROLS.single { it.path == path }
        val slate = c("/sys/class/power_supply/battery/batt_slate_mode")
        assertEquals("1", slate.stop); assertEquals("0", slate.resume)
        val suspend = c("/sys/class/power_supply/battery/input_suspend")
        assertEquals("1", suspend.value(Action.OFF)); assertEquals("0", suspend.value(Action.ON))
        val enabled = c("/sys/class/power_supply/battery/charging_enabled")
        assertEquals("0", enabled.stop); assertEquals("1", enabled.resume)
        val battEnabled = c("/sys/class/power_supply/battery/battery_charging_enabled")
        assertEquals("0", battEnabled.stop); assertEquals("1", battEnabled.resume)
        val chargerDisable = c("/sys/class/power_supply/charger/charge_disable")
        assertEquals("1", chargerDisable.stop); assertEquals("0", chargerDisable.resume)
        val mtk = c("/proc/mtk_battery_cmd/current_cmd")
        assertEquals("0 1", mtk.stop); assertEquals("0 0", mtk.resume)
        // Every entry stops and resumes with different values, from an absolute path, and no path is listed twice.
        for (control in BatteryGuardCore.CHARGE_CONTROLS) {
            assertTrue(control.path, control.path.startsWith("/sys/") || control.path.startsWith("/proc/"))
            assertTrue(control.path, control.stop != control.resume)
        }
        assertEquals(BatteryGuardCore.CHARGE_CONTROLS.size, BatteryGuardCore.CHARGE_CONTROLS.map { it.path }.toSet().size)
    }

    @Test fun theFirstControlThatExistsIsUsedInTableOrder() {
        val order = BatteryGuardCore.CHARGE_CONTROLS.map { it.path }
        assertEquals(order[0], BatteryGuardCore.pickControl(order.reversed().joinToString("\n"))?.path)
        assertEquals("/sys/class/power_supply/battery/input_suspend",
            BatteryGuardCore.pickControl("/proc/mtk_battery_cmd/current_cmd\n  /sys/class/power_supply/battery/input_suspend \r\n")?.path)
        assertEquals("/proc/mtk_battery_cmd/current_cmd", BatteryGuardCore.pickControl("/proc/mtk_battery_cmd/current_cmd")?.path)
        assertNull(BatteryGuardCore.pickControl(""))
        // Text that merely mentions a path, or an error from the shell, is not a detection.
        assertNull(BatteryGuardCore.pickControl("ls: /sys/class/power_supply/battery/batt_slate_mode: No such file"))
        assertNull(BatteryGuardCore.pickControl("/sys/class/power_supply/battery/other"))
    }

    @Test fun theScriptsAreQuotedForTheRootShell() {
        val slate = BatteryGuardCore.CHARGE_CONTROLS[0]
        assertEquals("printf '%s' '1' > '/sys/class/power_supply/battery/batt_slate_mode'", BatteryGuardCore.writeScript(slate, Action.OFF))
        assertEquals("printf '%s' '0' > '/sys/class/power_supply/battery/batt_slate_mode'", BatteryGuardCore.writeScript(slate, Action.ON))
        val mtk = BatteryGuardCore.CHARGE_CONTROLS.last()
        assertEquals("printf '%s' '0 1' > '/proc/mtk_battery_cmd/current_cmd'", BatteryGuardCore.writeScript(mtk, Action.OFF))
        val odd = BatteryGuardCore.ChargeControl("/sys/it's", "a'b", "c")
        assertEquals("printf '%s' 'a'\\''b' > '/sys/it'\\''s'", BatteryGuardCore.writeScript(odd, Action.OFF))
        val detect = BatteryGuardCore.detectScript().lines()
        assertEquals(BatteryGuardCore.CHARGE_CONTROLS.size, detect.size)
        assertEquals("if [ -e '/sys/class/power_supply/battery/batt_slate_mode' ]; then echo '/sys/class/power_supply/battery/batt_slate_mode'; fi", detect[0])
        assertEquals("cat '/sys/class/power_supply/battery/batt_slate_mode'", BatteryGuardCore.readScript(slate))
        assertEquals("cat '/sys/it'\\''s'", BatteryGuardCore.readScript(odd))
    }

    @Test fun externalResumeIsDetectedWithoutOverridingUnknownOrExternalPauses() {
        val coral = BatteryGuardCore.CHARGE_CONTROLS.single { it.path == "/sys/class/power_supply/charger/charge_disable" }
        assertEquals(true, BatteryGuardCore.parseControl(coral, "0\n"))
        assertEquals(false, BatteryGuardCore.parseControl(coral, " 1 \r\n"))
        assertNull(BatteryGuardCore.parseControl(coral, ""))
        assertNull(BatteryGuardCore.parseControl(coral, "cat: Permission denied"))

        val mtk = BatteryGuardCore.CHARGE_CONTROLS.last()
        assertEquals(false, BatteryGuardCore.parseControl(mtk, "0 1\n"))
        assertEquals(true, BatteryGuardCore.parseControl(mtk, "0 0\n"))
        assertNull(BatteryGuardCore.parseControl(mtk, "0 0 0"))

        // Stopped in memory, but the kernel reset the node to charging (e.g. USB replug on coral).
        assertTrue(BatteryGuardCore.stopWasUndone(55, false, true, 45))
        assertTrue(BatteryGuardCore.stopWasUndone(50, false, true, 45))
        assertTrue(BatteryGuardCore.stopWasUndone(100, false, true, 45))
        // At the lower level charging is resumed, even if the node never reads back the stop.
        assertFalse(BatteryGuardCore.stopWasUndone(45, false, true, 45))
        assertEquals(Action.ON, BatteryGuardCore.decideRoot(45, false, 45, 55))
        // Still stopped, unreadable, unknown, externally paused or no battery level: nothing to do.
        assertFalse(BatteryGuardCore.stopWasUndone(50, false, false, 45))
        assertFalse(BatteryGuardCore.stopWasUndone(50, false, null, 45))
        assertFalse(BatteryGuardCore.stopWasUndone(50, null, true, 45))
        assertFalse(BatteryGuardCore.stopWasUndone(50, true, false, 45))
        assertFalse(BatteryGuardCore.stopWasUndone(-1, false, true, 45))
    }

    @Test fun rootControlStopsAtTheUpperLevelAndResumesAtTheLowerOne() {
        assertNull(BatteryGuardCore.decideRoot(79, true, 30, 80))
        assertEquals(Action.OFF, BatteryGuardCore.decideRoot(80, true, 30, 80))
        assertEquals(Action.OFF, BatteryGuardCore.decideRoot(100, true, 30, 80))
        // Stopped: it stays stopped through the whole band (hysteresis) and resumes at the lower level.
        for (level in 31..99) assertNull("$level", BatteryGuardCore.decideRoot(level, false, 30, 80))
        assertEquals(Action.ON, BatteryGuardCore.decideRoot(30, false, 30, 80))
        assertEquals(Action.ON, BatteryGuardCore.decideRoot(0, false, 30, 80))
        assertNull(BatteryGuardCore.decideRoot(10, true, 30, 80))
        assertNull(BatteryGuardCore.decideRoot(55, true, 30, 80))
        assertNull(BatteryGuardCore.decideRoot(-1, null, 30, 80)); assertNull(BatteryGuardCore.decideRoot(101, null, 30, 80))
    }

    @Test fun anUnknownStateIsSetToChargingFirstSoALeftOverStopCannotStrandThePhone() {
        assertEquals(Action.ON, BatteryGuardCore.decideRoot(55, null, 30, 80))
        assertEquals(Action.ON, BatteryGuardCore.decideRoot(20, null, 30, 80))
        assertEquals(Action.OFF, BatteryGuardCore.decideRoot(85, null, 30, 80))
        assertNull(BatteryGuardCore.decideRoot(55, true, 30, 80))
    }

    /** A day on the charger: the level rises while charging is allowed and falls while it is stopped; a failed write is decided again next tick. */
    @Test fun aSimulatedDayCyclesInsideTheBandAndRetriesFailedWrites() {
        var level = 50; var allowed: Boolean? = null; var writes = 0; var failNext = 0
        val seen = mutableListOf<Int>()
        repeat(2000) {
            val action = BatteryGuardCore.decideRoot(level, allowed, 30, 80)
            if (action != null) {
                if (failNext > 0) failNext-- else { allowed = action == Action.ON; writes++ }
            }
            if (it == 300) failNext = 3
            level = (level + if (allowed == false) -1 else 1).coerceIn(0, 100)
            seen += level
        }
        assertTrue("never far above the upper level", seen.max() <= 84)
        assertTrue("never far below the lower level", seen.min() >= 27)
        assertTrue("it cycled", writes > 10)
    }

    @Test fun theStateWithRootControl() {
        fun state(enabled: Boolean = true, ready: Boolean = true, file: String? = "x", level: Int = 55, allowed: Boolean? = true) =
            BatteryGuardCore.rootState(enabled, ready, file, level, allowed, 30, 80)
        assertEquals("off", state(enabled = false, ready = false))
        assertEquals("needs_root", state(ready = false))
        assertEquals("no_control_file", state(file = ""))
        assertEquals("charging", state()); assertEquals("charging", state(file = null))
        assertEquals("holding", state(allowed = false))
        assertEquals("waiting", state(level = 80)); assertEquals("waiting", state(level = 30, allowed = false))
        assertEquals("waiting", state(allowed = null))
    }

    @Test fun theControlIsValidatedAndKept() {
        fun code(o: JSONObject, current: Settings = usingPlug, ready: Boolean = true, file: String? = null) =
            (BatteryGuardCore.settings(o, current, ready, file).exceptionOrNull() as? BatteryGuardCore.Invalid)?.code
        assertEquals("plug", usingPlug.control)
        assertEquals("plug", BatteryGuardCore.settings(JSONObject(), saved).getOrThrow().control)
        assertEquals("root", BatteryGuardCore.settings(JSONObject().put("control", "root"), usingPlug, true, "/sys/x").getOrThrow().control)
        assertEquals("root", BatteryGuardCore.settings(JSONObject().put("low", 35), root).getOrThrow().control)
        assertEquals("plug", BatteryGuardCore.settings(JSONObject().put("control", "plug"), root, false, "").getOrThrow().control)
        assertEquals("control", code(JSONObject().put("control", "magic")))
        assertEquals("control", code(JSONObject().put("control", "ROOT")))
        assertEquals("no_root", code(JSONObject().put("control", "root"), ready = false))
        assertEquals("no_control_file", code(JSONObject().put("control", "root"), file = ""))
        // Not looked up yet: allowed, the guard looks when it runs. Already on root: a root that went away doesn't block other edits.
        assertNull(code(JSONObject().put("control", "root"), file = null))
        assertNull(code(JSONObject().put("control", "root").put("low", 40), root, ready = false, file = ""))
        // Root control needs no addresses.
        assertTrue(root.configured); assertFalse(Settings(30, 80, "GET", "", "", "plug").configured); assertTrue(usingPlug.configured)
    }

    @Test fun chargingIsResumedWheneverTheGuardLetsGoOfRoot() {
        assertTrue(BatteryGuardCore.releaseRoot(true, root, false, root))
        assertTrue(BatteryGuardCore.releaseRoot(true, root, true, usingPlug))
        assertFalse(BatteryGuardCore.releaseRoot(true, root, true, root))
        assertFalse(BatteryGuardCore.releaseRoot(true, root, true, Settings(20, 90, "GET", "", "", "root")))
        assertFalse(BatteryGuardCore.releaseRoot(false, root, false, root))
        assertFalse(BatteryGuardCore.releaseRoot(true, usingPlug, false, usingPlug))
        assertFalse(BatteryGuardCore.releaseRoot(true, usingPlug, true, root))
    }

    @Test fun thePlugIsSwitchedBackOnWhenControlMovesToRootAndNotWhileOnRoot() {
        assertEquals(on, BatteryGuardCore.releaseUrl(true, true, usingPlug, root))
        assertNull(BatteryGuardCore.releaseUrl(true, false, Settings(30, 80, "GET", on, off, "root"), root))
        assertNull(BatteryGuardCore.releaseUrl(true, true, root, usingPlug))
    }

    @Test fun aWriteIsNamedByKindAndAFailureNeverClaimsSuccess() {
        assertTrue(BatteryGuardCore.writeOutcome(0).ok); assertEquals("written", BatteryGuardCore.writeOutcome(0).code)
        assertEquals("root_timeout", BatteryGuardCore.writeOutcome(RootCore.TIMEOUT_CODE).code)
        assertEquals("root_off", BatteryGuardCore.writeOutcome(RootCore.NO_SHELL_CODE).code)
        for (code in listOf(1, 2, 126, 127, 255)) { val o = BatteryGuardCore.writeOutcome(code); assertFalse(o.ok); assertEquals("write_failed", o.code); assertTrue(o.text.isNotEmpty()) }
    }

    @Test fun warnsWhenChargingDoesNotResume() {
        val t = 1_700_000_000_000L
        val after = BatteryGuardCore.WARN_AFTER_MS
        assertNull("not wanted yet", BatteryGuardCore.warning(35, false, null, t))
        assertNull("wanted, but just now", BatteryGuardCore.warning(35, false, t, t + after - 1))
        assertEquals(BatteryGuardCore.Warning.NOT_CHARGING, BatteryGuardCore.warning(35, false, t, t + after))
        assertNull("charging again: all is well", BatteryGuardCore.warning(35, true, t, t + after))
        assertEquals("flat soon, whatever the guard asked", BatteryGuardCore.Warning.CRITICAL, BatteryGuardCore.warning(10, false, null, t))
        assertNull(BatteryGuardCore.warning(10, true, null, t))
        assertNull("a nonsense reading", BatteryGuardCore.warning(-1, false, t, t + after))
    }

    @Test fun aLowLevelSetUnderTheCriticalOneIsNotAFault() {
        val t = 1_700_000_000_000L
        assertNull("off on purpose until 5%", BatteryGuardCore.warning(8, false, null, t, 5))
        assertNull("just asked to charge", BatteryGuardCore.warning(5, false, t, t, 5))
        assertEquals(BatteryGuardCore.Warning.CRITICAL, BatteryGuardCore.warning(2, false, t, t, 5))
        assertEquals(BatteryGuardCore.Warning.CRITICAL, BatteryGuardCore.warning(10, false, null, t, 40))
    }

    @Test fun repeatsAWarningHourlyButAChangeAtOnce() {
        val t = 1_700_000_000_000L
        val nc = BatteryGuardCore.Warning.NOT_CHARGING
        assertTrue("first time", BatteryGuardCore.shouldNotify(nc, null, 0, t))
        assertFalse("same, too soon", BatteryGuardCore.shouldNotify(nc, nc, t, t + BatteryGuardCore.REPEAT_MS - 1))
        assertTrue("same, an hour later", BatteryGuardCore.shouldNotify(nc, nc, t, t + BatteryGuardCore.REPEAT_MS))
        assertTrue("now critical", BatteryGuardCore.shouldNotify(BatteryGuardCore.Warning.CRITICAL, nc, t, t + 1))
    }
}
