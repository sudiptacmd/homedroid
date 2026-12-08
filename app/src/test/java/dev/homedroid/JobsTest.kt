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
}
