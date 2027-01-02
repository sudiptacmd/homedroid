package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RootAuditCoreTest {
    @Rule @JvmField val tmp = TemporaryFolder()

    @Test fun keepsOneTimestampedLinePerStep() {
        val file = File(tmp.root, "logs/root-audit.log")
        val log = RootAuditCore(file, now = { 0L })
        assertEquals(emptyList<String>(), log.lines())
        log.add("chroot: turning on")
        log.add("two\nlines  and\tspaces")
        assertEquals(listOf("1970-01-01T00:00:00Z chroot: turning on", "1970-01-01T00:00:00Z two lines and spaces"), log.lines())
    }

    @Test fun dropsTheOldestWholeLinesWhenFull() {
        val file = File(tmp.root, "a.log")
        val log = RootAuditCore(file, maxBytes = 400, now = { 0L })
        for (i in 1..50) log.add("step $i")
        assertTrue(file.length() <= 400)
        assertEquals("1970-01-01T00:00:00Z step 50", log.lines().last())
        assertTrue(log.lines().all { it.startsWith("1970-01-01T00:00:00Z step ") })
    }

    @Test fun anUnwritableLogDoesNotStopTheStep() {
        val log = RootAuditCore(tmp.newFolder("a-folder"))
        log.add("chroot: turning on")
        assertEquals(emptyList<String>(), log.lines())
    }
}
