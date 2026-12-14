package dev.homedroid

import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class JobsTest {
    @After fun resetJobState() {
        if (Jobs.running) Jobs.finish(null)
    }

    @Test fun lifecycleTracksBeginStepLineAndFinish() {
        Jobs.begin("Updating 2 apps")
        assertTrue(Jobs.running)
        assertEquals("Updating 2 apps", Jobs.title)
        assertNull(Jobs.error)

        Jobs.step("Updating (1/2): Jellyfin")
        assertTrue(Jobs.running)
        assertEquals("Updating (1/2): Jellyfin", Jobs.title)
        Jobs.line("upgraded jellyfin")

        Jobs.finish(null)
        assertFalse(Jobs.running)
        assertNull(Jobs.error)
        assertEquals("Updating 2 apps", Jobs.title)
        val tail = Jobs.log.tail(4)
        assertEquals(
            listOf("── Updating 2 apps", "── Updating (1/2): Jellyfin", "upgraded jellyfin", "── done"),
            tail,
        )

        Jobs.begin("Updating (2/2): Home Assistant")
        Jobs.finish("Updated 1 of 2 apps; failed: Home Assistant (timeout)")
        assertFalse(Jobs.running)
        assertEquals("Updated 1 of 2 apps; failed: Home Assistant (timeout)", Jobs.error)
        assertEquals("── failed: Updated 1 of 2 apps; failed: Home Assistant (timeout)", Jobs.log.tail(1).single())
    }

    @Test fun progressIsReportedOnlyWhileRunningAndClearedOnStepAndFinish() {
        Jobs.reportBytes(5, 10)
        assertNull("no job, no progress", Jobs.progress)

        Jobs.begin("Installing AdGuard Home", "AdGuard Home")
        assertNull(Jobs.progress)
        Jobs.reportBytes(1_000, 4_000)
        val p = Jobs.progress!!
        assertEquals(JobProgressCore.PHASE_DOWNLOAD, p.phase)
        assertEquals("AdGuard Home", p.subject)
        assertEquals(1_000L, p.done)
        assertEquals(4_000L, p.total)

        Jobs.report(JobProgressCore.Update(JobProgressCore.PHASE_PACKAGES_INSTALL, JobProgressCore.UNIT_RATIO, 3, 10))
        assertEquals(JobProgressCore.PHASE_PACKAGES_INSTALL, Jobs.progress!!.phase)
        assertEquals(JobProgressCore.UNIT_RATIO, Jobs.progress!!.unit)

        Jobs.step("Updating (2/2): Caddy", "Caddy")
        assertNull(Jobs.progress)
        assertEquals("Caddy", Jobs.subject)
        Jobs.reportBytes(1, null, subject = "Alpine Linux")
        assertEquals("Alpine Linux", Jobs.progress!!.subject)
        assertNull(Jobs.progress!!.total)

        Jobs.clearProgress()
        assertNull(Jobs.progress)
        Jobs.reportBytes(2, 3)
        Jobs.finish(null)
        assertNull(Jobs.progress)
        Jobs.reportBytes(3, 3)
        assertNull("finished jobs take no more progress", Jobs.progress)
    }

    @Test fun stepKeepsTheSubjectUnlessGivenAnother() {
        Jobs.begin("Switching Minecraft to Paper 1.21", "Minecraft")
        Jobs.step("Resolving Paper")
        assertEquals("Minecraft", Jobs.subject)
        Jobs.finish(null)
        Jobs.begin("Moving deployment x")
        assertNull(Jobs.subject)
    }
}
