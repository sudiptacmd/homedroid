package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LogStoreCoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private var now = 0L
    private var persist = true

    private fun sink(
        f: File = File(tmp.root, "logs/svc.log"),
        maxBytes: Long = 1 shl 20,
        rollover: BufferedLogFile.Rollover = BufferedLogFile.Rollover.Rename,
        flushChars: Int = 1024,
        maxPending: Int = 4096,
    ) = BufferedLogFile(f, maxBytes, rollover, persist = { persist }, clockMs = { now }, intervalMs = 5_000,
        flushChars = flushChars, maxPendingChars = maxPending)

    @Test fun flushPolicy() {
        assertFalse("nothing waiting", LogStoreCore.shouldFlush(0, 60_000))
        assertFalse("a quiet second", LogStoreCore.shouldFlush(10, 1_000))
        assertTrue("the interval passed", LogStoreCore.shouldFlush(10, LogStoreCore.FLUSH_INTERVAL_MS))
        assertTrue("a burst", LogStoreCore.shouldFlush(LogStoreCore.FLUSH_CHARS, 0))
        assertTrue(LogStoreCore.FLUSH_INTERVAL_MS in 1_000L..30_000L)
    }

    @Test fun settingAcceptsOnlyBooleans() {
        assertEquals(true, LogStoreCore.parseSetting(true))
        assertEquals(false, LogStoreCore.parseSetting(false))
        for (bad in listOf<Any?>("true", 1, null, org.json.JSONObject.NULL)) assertNull(LogStoreCore.parseSetting(bad))
    }

    @Test fun sshdRecordsSessionsOnlyWhenLogsAreSaved() {
        assertEquals(listOf("-session-log", "/d/logs/ssh-sessions.jsonl"), LogStoreCore.sshdSessionLogArgs("/d/logs/ssh-sessions.jsonl", false))
        assertEquals(emptyList<String>(), LogStoreCore.sshdSessionLogArgs("/d/logs/ssh-sessions.jsonl", true))
    }

    @Test fun linesAreBatchedUntilTheIntervalPasses() {
        val f = File(tmp.root, "logs/svc.log")
        val s = sink(f)
        s.append("one")
        now = 4_999
        s.append("two")
        assertFalse(f.exists())
        s.flushIfDue()
        assertFalse("not due yet", f.exists())
        now = 5_000
        s.flushIfDue()
        assertEquals("one\ntwo\n", f.readText())
        now = 6_000
        s.append("three")
        assertEquals("one\ntwo\n", f.readText())
        now = 10_000
        s.append("four")
        assertEquals("a line after the interval writes the batch", "one\ntwo\nthree\nfour\n", f.readText())
    }

    @Test fun aBurstIsWrittenWithoutWaiting() {
        val f = File(tmp.root, "svc.log")
        val s = sink(f, flushChars = 20)
        s.append("0123456789")
        assertFalse(f.exists())
        s.append("0123456789")
        assertEquals("0123456789\n0123456789\n", f.readText())
    }

    @Test fun closeWritesTheTail() {
        val f = File(tmp.root, "svc.log")
        val s = sink(f)
        s.append("last words")
        assertFalse(f.exists())
        s.close()
        assertTrue(s.closed)
        assertEquals("last words\n", f.readText())
    }

    @Test fun closeWritesTheTailOnAnInterruptedThread() {
        val f = File(tmp.root, "svc.log")
        val s = sink(f)
        s.append("stopping")
        Thread.currentThread().interrupt()
        try {
            s.close()
        } finally {
            Thread.interrupted()
        }
        assertEquals("stopping\n", f.readText())
    }

    @Test fun embeddedNewlinesStayOneLine() {
        val f = File(tmp.root, "svc.log")
        sink(f).apply { append("a\nb"); flush() }
        assertEquals("a b\n", f.readText())
    }

    @Test fun memoryOnlyNeverOpensTheFile() {
        persist = false
        val f = File(tmp.root, "logs/svc.log")
        val s = sink(f, flushChars = 1)
        repeat(100) { s.append("line $it") }
        now = 60_000
        s.flushIfDue()
        s.close()
        assertFalse(f.exists())
        assertFalse(f.parentFile!!.exists())
        assertEquals(0, s.pendingChars())
    }

    @Test fun linesWaitingWhenPersistenceStopsAreDropped() {
        val f = File(tmp.root, "svc.log")
        val s = sink(f)
        s.append("waiting")
        persist = false
        s.flush()
        persist = true
        s.append("later")
        s.flush()
        assertEquals("later\n", f.readText())
    }

    @Test fun renameRolloverKeepsOnePreviousFile() {
        val f = File(tmp.root, "svc.log")
        val s = sink(f, maxBytes = 30)
        s.append("aaaaaaaaaa"); s.flush()
        s.append("bbbbbbbbbb"); s.flush()
        s.append("cccccccccc"); s.flush()
        assertEquals("aaaaaaaaaa\nbbbbbbbbbb\n", File(f.path + ".1").readText())
        assertEquals("cccccccccc\n", f.readText())
    }

    @Test fun keepTailRolloverRewritesTheNewestLines() {
        val f = File(tmp.root, "jobs.log")
        val s = sink(f, maxBytes = 40, rollover = BufferedLogFile.Rollover.KeepTail(3))
        for (i in 1..10) { s.append("line $i"); s.flush() }
        assertFalse(File(f.path + ".1").exists())
        assertTrue(f.length() <= 40 + "line 10\n".length * 3)
        assertEquals(listOf("line 8", "line 9", "line 10"), LogRing.lastLines(f, 3))
    }

    @Test fun unwritableStorageKeepsOnlyTheNewestPendingLines() {
        val dir = File(tmp.root, "dir-as-file").apply { mkdirs() }
        val s = sink(dir, flushChars = 1, maxPending = 50)
        repeat(100) { s.append("line number $it") }
        assertTrue(s.pendingChars() <= 50)
        // What is kept starts at a whole line.
        s.append("x")
        assertTrue(s.pendingChars() <= 50)
    }

    @Test fun capCutsAtALineStart() {
        val b = StringBuilder("first line\nsecond line\nthird\n")
        LogStoreCore.cap(b, 15)
        assertEquals("third\n", b.toString())
        val whole = StringBuilder("short\n")
        LogStoreCore.cap(whole, 15)
        assertEquals("short\n", whole.toString())
    }

    @Test fun auditLinesMergeByTime() {
        val disk = listOf("""{"time":1,"tool":"a"}""", """{"time":5,"tool":"c"}""")
        val memory = listOf("""{"time":3,"tool":"b"}""", """{"time":9,"tool":"d"}""")
        assertEquals(listOf("""{"time":3,"tool":"b"}""", """{"time":5,"tool":"c"}""", """{"time":9,"tool":"d"}"""),
            LogStoreCore.mergeByTime(disk, memory, 3))
        assertEquals(disk, LogStoreCore.mergeByTime(disk, emptyList(), 100))
        assertEquals(emptyList<String>(), LogStoreCore.mergeByTime(disk, memory, 0))
    }
}
