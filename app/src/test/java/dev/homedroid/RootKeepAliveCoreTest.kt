package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RootKeepAliveCoreTest {
    private val pkg = "dev.homedroid"

    @Test fun packageNames() {
        assertTrue(RootKeepAliveCore.validPackage("dev.homedroid"))
        assertTrue(RootKeepAliveCore.validPackage("dev.homedroid.test_1"))
        assertFalse(RootKeepAliveCore.validPackage("homedroid"))
        assertFalse(RootKeepAliveCore.validPackage("dev.x; reboot"))
        assertFalse(RootKeepAliveCore.validPackage(""))
    }

    @Test fun parsesSnapshotWithEverythingSet() {
        val s = RootKeepAliveCore.parseSnapshot("KA_SYNC=persistent\nKA_PHANTOM=64\nKA_MONITOR=true\nKA_IDLE=0\nKA_APPOP=RUN_ANY_IN_BACKGROUND: ignore; time=+3d\n")
        assertEquals(RootKeepAliveCore.Snapshot("persistent", "64", "true", true, "ignore"), s)
    }

    @Test fun nullAndBlankMeanUnset() {
        val s = RootKeepAliveCore.parseSnapshot("KA_SYNC=none\nKA_PHANTOM=null\nKA_MONITOR=\nKA_IDLE=1\nKA_APPOP=\n")
        assertEquals(RootKeepAliveCore.Snapshot("none", null, null, false, null), s)
        assertEquals(RootKeepAliveCore.Snapshot(null, null, null, false, null), RootKeepAliveCore.parseSnapshot("noise\nKA_IDLE=1\n"))
    }

    @Test fun snapshotRoundTripsThroughJson() {
        val s = RootKeepAliveCore.Snapshot("none", null, "false", true, null)
        assertEquals(s, RootKeepAliveCore.Snapshot.fromJson(s.json().toString()))
        assertNull(RootKeepAliveCore.Snapshot.fromJson("not json"))
        assertNull(RootKeepAliveCore.Snapshot.fromJson(""))
        assertNotNull(RootKeepAliveCore.Snapshot.fromJson("{}"))
    }

    @Test fun applySkipsPhantomSettingsBeforeAndroid12() {
        val old = RootKeepAliveCore.applyScript(30, pkg)
        assertFalse(old.contains("device_config"))
        assertFalse(old.contains("settings put"))
        assertTrue(old.contains("dumpsys deviceidle whitelist '+dev.homedroid'"))
        val new = RootKeepAliveCore.applyScript(35, pkg)
        assertTrue(new.contains("device_config set_sync_disabled_for_tests persistent"))
        assertTrue(new.contains("device_config put activity_manager max_phantom_processes 2147483647"))
        assertTrue(new.contains("settings put global settings_enable_monitor_phantom_procs false"))
        assertTrue(new.contains("cmd appops set 'dev.homedroid' RUN_ANY_IN_BACKGROUND allow"))
        assertTrue(new.contains("am set-standby-bucket 'dev.homedroid' active"))
        assertEquals(new.lines().count { it.contains("KA_STEP") }, 6)
        assertTrue(!RootKeepAliveCore.snapshotScript(30, pkg).contains("device_config"))
    }

    @Test fun revertDeletesKeysThatWereUnsetAndRestoresOthers() {
        val unset = RootKeepAliveCore.revertScript(35, pkg, RootKeepAliveCore.Snapshot("none", null, null, true, null))
        assertTrue(unset.contains("device_config delete activity_manager max_phantom_processes"))
        assertTrue(unset.contains("settings delete global settings_enable_monitor_phantom_procs"))
        assertTrue(unset.contains("device_config set_sync_disabled_for_tests 'none'"))
        assertTrue(unset.contains("dumpsys deviceidle whitelist '-dev.homedroid'"))
        assertTrue(unset.contains("RUN_ANY_IN_BACKGROUND 'default'"))
        assertTrue(unset.indexOf("max_phantom_processes") < unset.indexOf("set_sync_disabled_for_tests"))
        val set = RootKeepAliveCore.revertScript(35, pkg, RootKeepAliveCore.Snapshot("persistent", "64", "true", false, "ignore"))
        assertTrue(set.contains("device_config put activity_manager max_phantom_processes '64'"))
        assertTrue(set.contains("settings put global settings_enable_monitor_phantom_procs 'true'"))
        assertTrue(set.contains("set_sync_disabled_for_tests 'persistent'"))
        assertFalse("kept entry must stay", set.contains("whitelist"))
        assertTrue(set.contains("RUN_ANY_IN_BACKGROUND 'ignore'"))
    }

    @Test fun failedStepsIgnoreOptionalOnes() {
        val out = "KA_STEP sync 0\nKA_STEP phantom 1\nKA_STEP bucket 255\nKA_STEP appops 2\nnoise"
        assertEquals(listOf("phantom", "appops"), RootKeepAliveCore.failedSteps(out))
        assertEquals(emptyList<String>(), RootKeepAliveCore.failedSteps("KA_STEP idle 0\n"))
    }

    @Test fun adbCommandsMatchWhatApplyRuns() {
        val cmds = RootKeepAliveCore.adbCommands(34, "dev.homedroid.test")
        assertEquals(6, cmds.size)
        assertTrue(cmds.all { it.startsWith("adb shell ") })
        assertTrue(cmds.contains("adb shell dumpsys deviceidle whitelist +dev.homedroid.test"))
        assertEquals(3, RootKeepAliveCore.adbCommands(30, pkg).size)
    }

    @Test fun aTamperedStateFileIsNotTrusted() {
        val good = """{"sync":"persistent","phantom":"32","monitor":"true","addedToWhitelist":true,"appOp":"allow"}"""
        assertNotNull(RootKeepAliveCore.Snapshot.fromJson(good))
        for (bad in listOf(
            good.replace("persistent", "x; reboot"), good.replace("\"32\"", "\"1 2\""),
            good.replace("\"true\"", "\"\$(id)\""), good.replace("allow", "a b"),
        )) assertNull(bad, RootKeepAliveCore.Snapshot.fromJson(bad))
    }
}
