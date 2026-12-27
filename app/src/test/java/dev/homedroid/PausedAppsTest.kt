package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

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

    @Test fun overlappingJobsKeepTheAppHeldUntilTheLastOneEnds() {
        val inside = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val export = thread { PausedApps.during(listOf("gitea")) { inside.countDown(); finish.await(10, TimeUnit.SECONDS) } }
        assertTrue(inside.await(10, TimeUnit.SECONDS))
        PausedApps.during(listOf("gitea")) {
            // The first holder ends while this one is still copying.
            finish.countDown()
            export.join(10_000)
            assertFalse(export.isAlive)
            assertTrue(PausedApps.contains("gitea"))
        }
        assertFalse(PausedApps.contains("gitea"))
    }

    @Test fun anIdListedTwiceIsReleased() {
        PausedApps.during(listOf("n8n", "n8n")) { assertTrue(PausedApps.contains("n8n")) }
        assertTrue(PausedApps.snapshot().isEmpty())
    }
}
