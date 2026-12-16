package dev.homedroid

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RootCpuCoreTest {
    private val scan = "HD_CPU policy0|schedutil performance powersave |schedutil\nHD_CPU policy4|schedutil |schedutil\nnoise\nHD_CPU ../x|a|a\n"

    @Test fun governorNames() {
        assertTrue(RootCpuCore.validGovernor("schedutil"))
        assertTrue(RootCpuCore.validGovernor("sched_2"))
        assertFalse(RootCpuCore.validGovernor("Perf"))
        assertFalse(RootCpuCore.validGovernor("a-b"))
        assertFalse(RootCpuCore.validGovernor(""))
        assertFalse(RootCpuCore.validGovernor("x".repeat(33)))
        assertFalse(RootCpuCore.validGovernor("a; reboot"))
    }

    @Test fun settingsAreValidated() {
        assertEquals("performance", RootCpuCore.parseSettings(JSONObject("{\"governor\":\" performance \"}"), JSONObject()).getString("governor"))
        assertEquals("", RootCpuCore.parseSettings(JSONObject(), JSONObject()).getString("governor"))
        assertEquals("powersave", RootCpuCore.parseSettings(JSONObject(), JSONObject("{\"governor\":\"powersave\"}")).getString("governor"))
        assertEquals("", RootCpuCore.parseSettings(JSONObject("{\"governor\":\"\"}"), JSONObject("{\"governor\":\"x\"}")).getString("governor"))
        try { RootCpuCore.parseSettings(JSONObject("{\"governor\":\"a b\"}"), JSONObject()); fail() } catch (e: RootCore.Invalid) { assertEquals("invalid_governor", e.code) }
    }

    @Test fun parsesScanAndRejectsOddPolicyNames() {
        val p = RootCpuCore.parseScan(scan)
        assertEquals(listOf("policy0", "policy4"), p.map { it.name })
        assertEquals(listOf("schedutil", "performance", "powersave"), p[0].available)
        assertEquals("schedutil", p[1].current)
        assertEquals(listOf("schedutil", "performance", "powersave"), RootCpuCore.governors(p))
        assertEquals(listOf("policy0"), RootCpuCore.offering(p, "performance").map { it.name })
        assertTrue(RootCpuCore.offering(p, "interactive").isEmpty())
        assertTrue(RootCpuCore.parseScan("").isEmpty())
        assertEquals(emptyList<String>(), RootCpuCore.parseScan("HD_CPU policy0||").single().available)
    }

    @Test fun statusJsonListsEverything() {
        val j = RootCpuCore.statusJson(RootCpuCore.parseScan(scan), 5000, "performance")
        assertEquals(3, j.getJSONArray("governors").length())
        assertEquals(2, j.getJSONArray("policies").length())
        assertEquals(5, j.getLong("scanned"))
        assertEquals("performance", j.getString("applied"))
    }

    @Test fun writeScriptChecksWhatWasWritten() {
        val s = RootCpuCore.writeScript(listOf("policy0", "policy4"), "performance")
        assertTrue(s.contains("echo 'performance' > '/sys/devices/system/cpu/cpufreq/policy0/scaling_governor'"))
        assertTrue(s.contains("HD_SET policy4 \$?"))
        assertEquals(listOf("policy4"), RootCpuCore.failedPolicies("HD_SET policy0 0\nHD_SET policy4 1\n"))
    }

    @Test fun originalGovernorsAreNeverOverwritten() {
        val p = RootCpuCore.parseScan(scan)
        val first = RootCpuCore.mergePrevious(emptyMap(), p.take(1))
        assertEquals(mapOf("policy0" to "schedutil"), first)
        val changed = listOf(RootCpuCore.Policy("policy0", listOf("performance"), "performance"), p[1])
        assertEquals(mapOf("policy0" to "schedutil", "policy4" to "schedutil"), RootCpuCore.mergePrevious(first, changed))
        assertEquals(first, RootCpuCore.parsePrevious(RootCpuCore.previousJson(first)))
        assertTrue(RootCpuCore.parsePrevious("garbage").isEmpty())
        assertTrue(RootCpuCore.parsePrevious("{\"../x\":\"a\",\"policy0\":\"BAD VALUE\"}").isEmpty())
    }
}
