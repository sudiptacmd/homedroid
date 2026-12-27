package dev.homedroid

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class UpdaterCoreTest {
    @get:Rule val tmp = TemporaryFolder()

    // sha256("hello")
    private val hello = "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824"

    @Test fun parsesSha256sumOutput() {
        val sums = UpdaterCore.parseSums("$hello  homedroid-1.3.0-arm64-v8a.apk\n${hello.uppercase()} *homedroid-1.3.0-universal.apk\nnot a line\n\n")
        assertEquals(hello, sums["homedroid-1.3.0-arm64-v8a.apk"])
        assertEquals(hello, sums["homedroid-1.3.0-universal.apk"])
        assertEquals(2, sums.size)
        // A name with a path is never trusted as a plain file name.
        assertTrue(UpdaterCore.parseSums("$hello  ../evil.apk").isEmpty())
    }

    @Test fun verifiesTheDownloadAgainstTheListedHash() {
        val apk = tmp.newFile("update.apk").apply { writeText("hello") }
        UpdaterCore.verify(apk, "a.apk", mapOf("a.apk" to hello))
        UpdaterCore.verify(apk, "a.apk", null) // release without SHA256SUMS: the signer check alone applies
        assertThrows(IOException::class.java) { UpdaterCore.verify(apk, "a.apk", mapOf("a.apk" to "0".repeat(64))) }
        assertThrows(IOException::class.java) { UpdaterCore.verify(apk, "a.apk", mapOf("b.apk" to hello)) }
    }

    @Test fun refusesDownloadsOverTheCap() {
        UpdaterCore.checkSize(-1, 0)
        UpdaterCore.checkSize(UpdaterCore.MAX_APK_BYTES, UpdaterCore.MAX_APK_BYTES)
        assertThrows(IOException::class.java) { UpdaterCore.checkSize(UpdaterCore.MAX_APK_BYTES + 1, 0) }
        assertThrows(IOException::class.java) { UpdaterCore.checkSize(-1, UpdaterCore.MAX_APK_BYTES + 1) }
    }

    @Test fun silentInstallIsRequestedOnlyWhenTheSettingIsOnAndAndroidHasIt() {
        assertFalse(UpdaterCore.requestSilent(34, false))
        assertFalse(UpdaterCore.requestSilent(30, true))
        assertFalse(UpdaterCore.silentSupported(30))
        assertTrue(UpdaterCore.requestSilent(31, true))
        assertTrue(UpdaterCore.silentSupported(36))
    }

    @Test fun anUnattendedInstallRequiresTheChecksumsFile() {
        val apk = tmp.newFile("a.apk").apply { writeText("hello") }
        UpdaterCore.verify(apk, "a.apk", mapOf("a.apk" to hello), requireSums = true)
        assertThrows(IOException::class.java) { UpdaterCore.verify(apk, "a.apk", null, requireSums = true) }
        assertThrows(IOException::class.java) { UpdaterCore.verify(apk, "a.apk", mapOf("a.apk" to "0".repeat(64)), requireSums = true) }
    }

    @Test fun dailyCheckNeedsBothSettingsAndRunsOncePerDay() {
        val day = UpdaterCore.CHECK_EVERY_MS
        assertFalse(UpdaterCore.autoCheckDue(34, silentSetting = true, autoSetting = false, nowMs = 5 * day, lastMs = 0))
        assertFalse(UpdaterCore.autoCheckDue(34, silentSetting = false, autoSetting = true, nowMs = 5 * day, lastMs = 0))
        assertFalse(UpdaterCore.autoCheckDue(30, silentSetting = true, autoSetting = true, nowMs = 5 * day, lastMs = 0))
        assertTrue(UpdaterCore.autoCheckDue(34, true, true, nowMs = 5 * day, lastMs = 0))
        assertFalse(UpdaterCore.autoCheckDue(34, true, true, nowMs = 5 * day, lastMs = 5 * day - day / 2))
        assertTrue(UpdaterCore.autoCheckDue(34, true, true, nowMs = 5 * day, lastMs = 4 * day))
        assertTrue("a clock set back doesn't stall it", UpdaterCore.autoCheckDue(34, true, true, nowMs = day, lastMs = 9 * day))
    }

    @Test fun anUnattendedInstallRefusesWhatItCannotVerifyOrWouldDowngrade() {
        val sums = "https://example.test/SHA256SUMS"
        val apk = "https://example.test/a.apk"
        assertNull(UpdaterCore.autoInstallRefusal("1.4.0", "1.3.0", sums, apk))
        assertNotNull(UpdaterCore.autoInstallRefusal("1.4.0", "1.3.0", null, apk))
        assertNotNull(UpdaterCore.autoInstallRefusal("1.4.0", "1.3.0", "", apk))
        assertNotNull(UpdaterCore.autoInstallRefusal("1.4.0", "1.3.0", sums, null))
        assertNotNull("same version", UpdaterCore.autoInstallRefusal("1.3.0", "1.3.0", sums, apk))
        assertNotNull("older release", UpdaterCore.autoInstallRefusal("1.2.9", "1.3.0", sums, apk))
        assertNull("a final beats its beta", UpdaterCore.autoInstallRefusal("1.4.0", "1.4.0-beta", sums, apk))
    }

    @Test fun installIsRefusedWhileAJobRunsEvenWithAnIdleUpdater() {
        val why = UpdaterCore.installRefusal(updaterBusy = false, jobRunning = true)
        assertEquals("Another job is running; wait for it to finish", why)
    }

    @Test fun installIsAllowedOnlyWhenNothingElseIsRunning() {
        assertNull(UpdaterCore.installRefusal(updaterBusy = false, jobRunning = false))
        assertEquals("An update is already in progress", UpdaterCore.installRefusal(updaterBusy = true, jobRunning = false))
        assertEquals("An update is already in progress", UpdaterCore.installRefusal(updaterBusy = true, jobRunning = true))
    }

    @Test fun downgradeAndSignerChecks() {
        assertTrue(UpdaterCore.isDowngrade(93, 94))
        assertFalse(UpdaterCore.isDowngrade(94, 94))
        assertFalse(UpdaterCore.isDowngrade(95, 94))
        assertTrue(UpdaterCore.sameSigners(setOf("ab"), setOf("ab")))
        assertFalse(UpdaterCore.sameSigners(setOf("ab"), setOf("cd")))
        assertFalse(UpdaterCore.sameSigners(setOf("ab"), setOf("ab", "cd")))
        assertFalse("no signer at all is not a match", UpdaterCore.sameSigners(emptySet(), emptySet()))
    }

    @Test fun confirmReasonSaysWhenAndroidAskedDespiteTheSetting() {
        assertEquals("silent-declined", UpdaterCore.confirmReason(true))
        assertEquals("manual", UpdaterCore.confirmReason(false))
    }
}
