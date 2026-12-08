package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PausedAppsTest {
    @Test fun holdsAppsOnlyWhileTheJobRuns() {
        val seen = PausedApps.during(listOf("jellyfin", "immich")) { PausedApps.snapshot() }
        assertEquals(setOf("jellyfin", "immich"), seen)
        assertTrue(PausedApps.snapshot().isEmpty())
    }

    @Test fun releasesAppsWhenTheJobFails() {
        try {
            PausedApps.during(listOf("n8n")) { throw IllegalStateException("pull failed") }
        } catch (_: IllegalStateException) {
        }
        assertFalse(PausedApps.contains("n8n"))
    }

    @Test fun anInnerJobDoesNotReleaseAnOuterOne() {
        PausedApps.during(listOf("adguard")) {
            PausedApps.during(listOf("adguard", "syncthing")) { }
            assertTrue(PausedApps.contains("adguard"))
            assertFalse(PausedApps.contains("syncthing"))
        }
        assertFalse(PausedApps.contains("adguard"))
    }
}
