package dev.homedroid

import org.junit.Assert.*
import org.junit.Test

class AlpineBranchCoreTest {
    private val repos324 = "https://dl-cdn.alpinelinux.org/alpine/v3.24/main\nhttps://dl-cdn.alpinelinux.org/alpine/v3.24/community\n"

    @Test fun readsBranchFromMinirootfsRepositories() {
        assertEquals("3.24", AlpineBranchCore.branchOf(repos324))
        assertEquals("3.9", AlpineBranchCore.branchOf("# c\n\nhttp://mirror/alpine/v3.9/main"))
    }

    @Test fun unknownLayoutsHaveNoBranch() {
        assertNull(AlpineBranchCore.branchOf(""))
        assertNull(AlpineBranchCore.branchOf("https://dl-cdn.alpinelinux.org/alpine/edge/main\n"))
        assertNull(AlpineBranchCore.branchOf("https://dl-cdn.alpinelinux.org/alpine/latest-stable/main\n"))
        assertNull(AlpineBranchCore.branchOf("# https://dl-cdn.alpinelinux.org/alpine/v3.20/main\n"))
        assertNull(AlpineBranchCore.branchOf("https://example.org/alpine/v3.2x/main"))
    }

    @Test fun olderBranchesNeedMigration() {
        assertTrue(AlpineBranchCore.needsMigration(repos324))
        assertTrue(AlpineBranchCore.needsMigration(repos324.replace("3.24", "3.9"), "3.25"))
        assertTrue(AlpineBranchCore.needsMigration(repos324.replace("3.24", "3.19"), "3.25"))
    }

    @Test fun currentNewerAndUnknownBranchesAreLeftAlone() {
        assertFalse(AlpineBranchCore.needsMigration(repos324.replace("3.24", AlpineBranchCore.TARGET)))
        assertFalse(AlpineBranchCore.needsMigration(repos324.replace("3.24", "3.26")))
        assertFalse(AlpineBranchCore.needsMigration(repos324.replace("3.24", "4.0")))
        assertFalse(AlpineBranchCore.needsMigration("https://dl-cdn.alpinelinux.org/alpine/edge/main"))
        assertFalse(AlpineBranchCore.needsMigration(""))
    }

    @Test fun compareIsNumericNotLexical() {
        assertEquals(-1, AlpineBranchCore.compare("3.9", "3.25"))
        assertEquals(0, AlpineBranchCore.compare("3.25", "3.25"))
        assertEquals(1, AlpineBranchCore.compare("4.0", "3.25"))
        assertNull(AlpineBranchCore.compare("edge", "3.25"))
        assertNull(AlpineBranchCore.compare("3", "3.25"))
    }

    @Test fun rewriteMovesActiveLinesAndKeepsComments() {
        val src = "# https://dl-cdn.alpinelinux.org/alpine/v3.24/main\nhttp://dl-cdn.alpinelinux.org/alpine/v3.24/main\nhttps://dl-cdn.alpinelinux.org/alpine/v3.24/community\n"
        val out = AlpineBranchCore.rewriteRepositories(src, "3.25")
        assertEquals(
            "# https://dl-cdn.alpinelinux.org/alpine/v3.24/main\nhttp://dl-cdn.alpinelinux.org/alpine/v3.25/main\nhttps://dl-cdn.alpinelinux.org/alpine/v3.25/community\n",
            out,
        )
        assertEquals("3.25", AlpineBranchCore.branchOf(out))
        assertFalse(AlpineBranchCore.needsMigration(out))
    }

    @Test fun rewriteLeavesEdgeAndCustomMirrorsUntouched() {
        val src = "https://dl-cdn.alpinelinux.org/alpine/edge/testing\nhttps://my.mirror/pkgs/main\n@x https://dl-cdn.alpinelinux.org/alpine/v3.24/main\n"
        val out = AlpineBranchCore.rewriteRepositories(src, "3.25")
        assertEquals("https://dl-cdn.alpinelinux.org/alpine/edge/testing\nhttps://my.mirror/pkgs/main\n@x https://dl-cdn.alpinelinux.org/alpine/v3.25/main\n", out)
    }

    @Test fun rewriteIsIdempotent() {
        val once = AlpineBranchCore.rewriteRepositories(repos324)
        assertEquals(once, AlpineBranchCore.rewriteRepositories(once))
    }

    @Test fun checkScriptQuotesRepositoriesAndSkipsComments() {
        val script = AlpineBranchCore.migrationCheckScript("# old\nhttps://dl-cdn.alpinelinux.org/alpine/v3.25/main\n\n@t 'x'\n")
        assertTrue(script.startsWith("printf '%s\\n' 'https://dl-cdn.alpinelinux.org/alpine/v3.25/main' '@t '\\''x'\\''' > /tmp/homedroid-next-repositories && "))
        assertTrue(script.contains("apk --repositories-file /tmp/homedroid-next-repositories update"))
        assertTrue(script.endsWith("version -l '<'"))
        assertFalse(script.contains("# old"))
    }

    @Test fun understandsBothMirrorLayouts() {
        // Alpine 3.25's minirootfs dropped the /alpine/ path segment.
        val v325 = "https://cdn.alpinelinux.org/v3.25/main\nhttps://cdn.alpinelinux.org/v3.25/community\n"
        assertEquals("3.25", AlpineBranchCore.branchOf(v325))
        assertFalse(AlpineBranchCore.needsMigration(v325))
        val old = "https://cdn.alpinelinux.org/v3.23/main\nhttps://mirror.example/alpine/v3.23/community\nhttps://mirror.example/other/v3.23/main\n"
        assertTrue(AlpineBranchCore.needsMigration(old))
        assertEquals(
            "https://cdn.alpinelinux.org/v3.25/main\nhttps://mirror.example/alpine/v3.25/community\nhttps://mirror.example/other/v3.23/main\n",
            AlpineBranchCore.rewriteRepositories(old),
        )
    }

    @Test fun stepDecidesMigrateResumeOrNothing() {
        val old = repos324
        val now = AlpineBranchCore.rewriteRepositories(old)
        assertEquals(AlpineBranchCore.Step.MIGRATE, AlpineBranchCore.step(old, false))
        assertEquals(AlpineBranchCore.Step.MIGRATE, AlpineBranchCore.step(old, true))
        assertEquals(AlpineBranchCore.Step.NONE, AlpineBranchCore.step(now, false))
        // repositories already moved, but the upgrade did not finish
        assertEquals(AlpineBranchCore.Step.RESUME, AlpineBranchCore.step(now, true))
        // custom or unknown layouts and newer branches never resume or migrate
        assertEquals(AlpineBranchCore.Step.NONE, AlpineBranchCore.step("https://my.mirror/main\n", true))
        assertEquals(AlpineBranchCore.Step.NONE, AlpineBranchCore.step(old.replace("3.24", "3.26"), true))
    }

    @Test fun minirootfsPinsCoverEveryShippedAbi() {
        assertEquals(setOf("aarch64", "armv7", "x86_64"), AlpineBranchCore.MINIROOTFS_SHA256.keys)
        for (sha in AlpineBranchCore.MINIROOTFS_SHA256.values) assertTrue(sha, Regex("[0-9a-f]{64}").matches(sha))
        assertEquals(3, AlpineBranchCore.MINIROOTFS_SHA256.values.toSet().size)
        assertTrue(AlpineBranchCore.TARGET_VERSION.startsWith(AlpineBranchCore.TARGET + "."))
    }

    @Test fun confirmationOnlyWhenPendingAndApkUpgradeRuns() {
        assertTrue(AlpineBranchCore.confirmationRequired(true, listOf("apk"), false))
        assertTrue(AlpineBranchCore.confirmationRequired(true, listOf("stamp", "apk"), false))
        assertFalse(AlpineBranchCore.confirmationRequired(true, listOf("apk"), true))
        assertFalse(AlpineBranchCore.confirmationRequired(false, listOf("apk"), false))
        assertFalse(AlpineBranchCore.confirmationRequired(true, listOf("oci", "pypi", "stamp", "manual"), false))
        assertFalse(AlpineBranchCore.confirmationRequired(true, emptyList(), false))
    }

    @Test fun bigJumpsNameOnlyInstalledModules() {
        assertEquals(emptyList<String>(), AlpineBranchCore.bigJumps(listOf("mosquitto", "syncthing")))
        assertEquals(listOf("adguard"), AlpineBranchCore.bigJumps(listOf("adguard")))
        assertEquals(listOf("jellyfin", "ffmpeg"), AlpineBranchCore.bigJumps(listOf("jellyfin")))
        assertEquals(listOf("ffmpeg"), AlpineBranchCore.bigJumps(listOf("homeassistant")))
        assertEquals(listOf("jellyfin", "adguard", "ffmpeg"), AlpineBranchCore.bigJumps(listOf("adguard", "jellyfin", "homeassistant")))
    }

    @Test fun labelNamesBranch() {
        assertEquals("Alpine 3.24", AlpineBranchCore.label("3.24"))
        assertEquals("Alpine", AlpineBranchCore.label(null))
    }
}
