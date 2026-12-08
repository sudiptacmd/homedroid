package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LogRingTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun keepsOnlyTheNewestLines() {
        val r = LogRing(3)
        (1..5).forEach { r.add("l$it") }
        assertEquals(listOf("l3", "l4", "l5"), r.tail(10))
        assertEquals(listOf("l5"), r.tail(1))
    }

    @Test fun aPersistedLogComesBackAfterARestart() {
        val f = File(tmp.root, "logs/jobs.log")
        LogRing(400).apply { persistTo(f); add("── Updating Jellyfin"); add("fetch https://dl-cdn…"); add("── done") }
        // A new process (an app update) starts with what was there.
        val again = LogRing(400).apply { persistTo(f) }
        assertEquals(listOf("── Updating Jellyfin", "fetch https://dl-cdn…", "── done"), again.tail(10))
        again.add("── Installing n8n")
        assertEquals("── Installing n8n", LogRing.lastLines(f, 1).single())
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
        (1..100).forEach { r.add("line number $it") }
        assertTrue(f.length() < 400)
        assertEquals("line number 100", LogRing.lastLines(f, 1).single())
        assertEquals((96..100).map { "line number $it" }, LogRing(5).apply { seed(f) }.tail(5))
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
        assertEquals(listOf("still logged"), r.tail(5))
    }
}
