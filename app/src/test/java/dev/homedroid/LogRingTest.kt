package dev.homedroid

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LogRingTest {
    @get:Rule val tmp = TemporaryFolder()

    @After fun reset() {
        LogStore.setMemoryOnly(false)
        Jobs.log.stopPersisting()
    }

    @Test fun keepsOnlyTheNewestLines() {
        val r = LogRing(3)
        (1..5).forEach { r.add("l$it") }
        assertEquals(listOf("l3", "l4", "l5"), r.tail(10))
        assertEquals(listOf("l5"), r.tail(1))
    }

    @Test fun aPersistedLogComesBackAfterARestart() {
        val f = File(tmp.root, "logs/jobs.log")
        LogRing(400).apply { persistTo(f); add("── Updating Jellyfin"); add("fetch https://dl-cdn…"); add("── done"); flush() }
        // A new process (an app update) starts with what was there.
        val again = LogRing(400).apply { persistTo(f) }
        assertEquals(listOf("── Updating Jellyfin", "fetch https://dl-cdn…", "── done"), again.tail(10))
        again.add("── Installing n8n")
        again.flush()
        assertEquals("── Installing n8n", LogRing.lastLines(f, 1).single())
    }

    @Test fun linesWaitForAFlushInsteadOfOneWritePerLine() {
        val f = File(tmp.root, "jobs.log")
        val r = LogRing(10).apply { persistTo(f) }
        r.add("one")
        r.add("two")
        assertFalse("nothing is written per line", f.exists())
        assertEquals(listOf("one", "two"), r.tail(10))
        r.flush()
        assertEquals("one\ntwo\n", f.readText())
    }

    @Test fun aFinishedJobIsOnDiskStraightAway() {
        val f = File(tmp.root, "jobs.log")
        Jobs.log.persistTo(f)
        Jobs.begin("Installing Jellyfin")
        Jobs.line("fetch")
        Jobs.finish(null)
        assertEquals(listOf("── Installing Jellyfin", "fetch", "── done"), LogRing.lastLines(f, 3))
    }

    @Test fun seedingKeepsLinesLoggedBeforeIt() {
        val f = tmp.newFile("svc.log").apply { writeText("old 1\nold 2\n") }
        val r = LogRing(3).apply { add("new 1"); add("new 2") }
        r.seed(f)
        assertEquals(listOf("old 2", "new 1", "new 2"), r.tail(10))
    }

    @Test fun aLargeFileIsCutBackToItsTail() {
        val f = File(tmp.root, "jobs.log")
        val r = LogRing(5).apply { persistTo(f, max = 200) }
        // One flush per line: the worst case for the size check.
        (1..100).forEach { r.add("line number $it"); r.flush() }
        assertTrue(f.length() < 400)
        assertEquals("line number 100", LogRing.lastLines(f, 1).single())
        assertEquals((96..100).map { "line number $it" }, LogRing(5).apply { seed(f) }.tail(5))
    }

    @Test fun memoryOnlyNeitherReadsNorWritesTheFile() {
        val f = tmp.newFile("jobs.log").apply { writeText("from an earlier run\n") }
        LogStore.setMemoryOnly(true)
        val r = LogRing(10).apply { persistTo(f) }
        assertEquals("no seeding: memory-only logs start empty", emptyList<String>(), r.tail(10))
        r.add("only in memory")
        r.flush()
        assertEquals(listOf("only in memory"), r.tail(10))
        assertEquals("from an earlier run\n", f.readText())
        // Turned off again, later lines are written (the memory-only ones are not).
        LogStore.setMemoryOnly(false)
        r.add("saved")
        r.flush()
        assertEquals("from an earlier run\nsaved\n", f.readText())
    }

    @Test fun switchingToMemoryOnlyWritesWhatWasWaitingFirst() {
        val f = File(tmp.root, "jobs.log")
        val r = LogRing(10).apply { persistTo(f) }
        r.add("before")
        LogStore.setMemoryOnly(true)
        r.add("after")
        r.flush()
        assertEquals("before\n", f.readText())
    }

    @Test fun readsOnlyTheEndOfAHugeFileAndSkipsTheCutLine() {
        val f = tmp.newFile("big.log")
        f.writeText((1..20_000).joinToString("\n", postfix = "\n") { "row $it" })
        assertEquals(listOf("row 19999", "row 20000"), LogRing.lastLines(f, 2))
        assertTrue(LogRing.lastLines(f, 100_000).first().startsWith("row "))
    }

    @Test fun aMissingOrUnreadableFileIsJustEmpty() {
        assertEquals(emptyList<String>(), LogRing.lastLines(File(tmp.root, "none.log"), 5))
        val r = LogRing(5).apply { persistTo(File(tmp.root, "dir-as-file").apply { mkdirs() }) }
        r.add("still logged")
        r.flush()
        assertEquals(listOf("still logged"), r.tail(5))
    }
}
