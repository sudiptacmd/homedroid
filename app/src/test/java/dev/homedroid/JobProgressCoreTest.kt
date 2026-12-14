package dev.homedroid

import dev.homedroid.JobProgressCore.PHASE_DOWNLOAD
import dev.homedroid.JobProgressCore.PHASE_PACKAGES_DOWNLOAD
import dev.homedroid.JobProgressCore.PHASE_PACKAGES_INSTALL
import dev.homedroid.JobProgressCore.UNIT_BYTES
import dev.homedroid.JobProgressCore.UNIT_RATIO
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.Locale

class JobProgressCoreTest {
    private val en = Locale.US

    @Test fun percentIsFlooredClampedAndNullWithoutTotal() {
        assertEquals(0, JobProgressCore.percent(0, 100))
        assertEquals(40, JobProgressCore.percent(12_400_000, 31_000_000))
        assertEquals(99, JobProgressCore.percent(999, 1000))
        assertEquals(100, JobProgressCore.percent(1000, 1000))
        assertEquals(100, JobProgressCore.percent(5000, 1000))
        assertEquals(0, JobProgressCore.percent(-5, 1000))
        assertNull(JobProgressCore.percent(10, null))
        assertNull(JobProgressCore.percent(10, 0))
        assertNull(JobProgressCore.percent(10, -1))
        assertEquals(100, JobProgressCore.percent(Long.MAX_VALUE, Long.MAX_VALUE))
    }

    @Test fun formatBytesUsesOneUnitForAPairAndTheLocaleDecimalSeparator() {
        val mb = 1L shl 20
        assertEquals("12.4 MB", JobProgressCore.formatBytes((12.4 * mb).toLong(), en))
        assertEquals("0 B", JobProgressCore.formatBytes(0, en))
        assertEquals("512 B", JobProgressCore.formatBytes(512, en))
        assertEquals("2 KB", JobProgressCore.formatBytes(2048, en))
        assertEquals("1.5 GB", JobProgressCore.formatBytes(3L shl 29, en))
        assertEquals("0 B", JobProgressCore.formatBytes(-4, en))
        val (done, total) = JobProgressCore.formatPair((0.3 * mb).toLong(), 31 * mb, en)
        assertEquals("0.3 MB", done)
        assertEquals("31.0 MB", total)
        // The unit follows the total: both numbers of a pair share it.
        assertEquals("0.0 GB" to "1.5 GB", JobProgressCore.formatPair(100, 3L shl 29, en))
        assertEquals("12.4 MB" to null, JobProgressCore.formatPair((12.4 * mb).toLong(), null, en))
        assertEquals("12,4 MB", JobProgressCore.formatBytes((12.4 * mb).toLong(), Locale.forLanguageTag("pt-BR")))
        assertEquals("5 B" to null, JobProgressCore.formatPair(5, 0, en))
    }

    @Test fun parsesApk3StageLinesAsRatios() {
        val d = JobProgressCore.parseLine("1048576/4194304 download")!!
        assertEquals(PHASE_PACKAGES_DOWNLOAD, d.phase)
        assertEquals(UNIT_RATIO, d.unit)
        assertEquals(1048576L, d.done)
        assertEquals(4194304L, d.total)
        val i = JobProgressCore.parseLine("50/50 install\r")!!
        assertEquals(PHASE_PACKAGES_INSTALL, i.phase)
        assertEquals(UNIT_RATIO, i.unit)
    }

    @Test fun anApkStageWeDoNotKnowIsStillProgressNeverALogLine() {
        for (stage in listOf("fetch", "verify", "some-new-stage")) {
            val u = JobProgressCore.parseLine("5/9 $stage")
            assertNotNull(stage, u)
            assertEquals(PHASE_PACKAGES_INSTALL, u!!.phase)
        }
        assertNull(JobProgressCore.parseLine("5/9 Two Words"))
        assertNull(JobProgressCore.parseLine("5/9 UPPER"))
    }

    @Test fun parsesApk2LinesWithoutAStageAsInstall() {
        val u = JobProgressCore.parseLine("7340032/9437184")!!
        assertEquals(PHASE_PACKAGES_INSTALL, u.phase)
        assertEquals(UNIT_RATIO, u.unit)
        assertEquals(7340032L, u.done)
    }

    @Test fun parsesWgetShimBytesLinesWithUnknownTotal() {
        val known = JobProgressCore.parseLine("@@homedroid-progress bytes 1024 4096")!!
        assertEquals(PHASE_DOWNLOAD, known.phase)
        assertEquals(UNIT_BYTES, known.unit)
        assertEquals(1024L, known.done)
        assertEquals(4096L, known.total)
        val unknown = JobProgressCore.parseLine("@@homedroid-progress bytes 1024 0")!!
        assertNull(unknown.total)
        assertNotNull(JobProgressCore.parseLine("@@homedroid-progress bytes  77   0 "))
    }

    @Test fun ordinaryLogLinesAreNotProgress() {
        for (s in listOf(
            "", "hello", "(3/10) Installing musl (1.2.5-r0)", "3 / 10", "10/3 download", "0/0", "1/2 Extra",
            "12/34/56", "@@homedroid-progress bytes x y", "@@homedroid-progress other 1 2", "-1/5", "a/b", "99999999999999999999/3",
        )) assertNull("'$s'", JobProgressCore.parseLine(s))
    }

    private class Clock { var t = 0L; fun now() = t }

    @Test fun trackerPublishesFirstReadingThenThrottles() {
        val c = Clock()
        val tr = JobProgressCore.Tracker(c::now, 250)
        assertNull(tr.current)
        assertTrue(tr.report(PHASE_DOWNLOAD, "A", UNIT_BYTES, 10, 1000))
        assertEquals(10L, tr.current!!.done)
        c.t = 100
        assertFalse(tr.report(PHASE_DOWNLOAD, "A", UNIT_BYTES, 20, 1000))
        assertEquals(10L, tr.current!!.done)
        c.t = 250
        assertTrue(tr.report(PHASE_DOWNLOAD, "A", UNIT_BYTES, 30, 1000))
        assertEquals(30L, tr.current!!.done)
        // The interval is counted from the last published reading, not the last reading.
        c.t = 400
        assertFalse(tr.report(PHASE_DOWNLOAD, "A", UNIT_BYTES, 40, 1000))
        c.t = 500
        assertTrue(tr.report(PHASE_DOWNLOAD, "A", UNIT_BYTES, 50, 1000))
    }

    @Test fun trackerAlwaysPublishesPhaseChangeAndCompletion() {
        val c = Clock()
        val tr = JobProgressCore.Tracker(c::now, 250)
        tr.report(PHASE_PACKAGES_DOWNLOAD, null, UNIT_RATIO, 5, 10)
        c.t = 1
        assertTrue(tr.report(PHASE_PACKAGES_INSTALL, null, UNIT_RATIO, 1, 10))
        assertEquals(PHASE_PACKAGES_INSTALL, tr.current!!.phase)
        assertEquals(1L, tr.current!!.done)
        c.t = 2
        assertFalse(tr.report(PHASE_PACKAGES_INSTALL, null, UNIT_RATIO, 5, 10))
        assertTrue(tr.report(PHASE_PACKAGES_INSTALL, null, UNIT_RATIO, 10, 10))
        assertEquals(100, tr.current!!.percent)
        // Another subject is another stream.
        assertTrue(tr.report(PHASE_PACKAGES_INSTALL, "X", UNIT_RATIO, 1, 10))
    }

    @Test fun trackerClampsAndNeverMovesBackwardsWithinAStream() {
        val c = Clock()
        val tr = JobProgressCore.Tracker(c::now, 0)
        tr.report(PHASE_DOWNLOAD, "A", UNIT_BYTES, 500, 1000)
        tr.report(PHASE_DOWNLOAD, "A", UNIT_BYTES, 300, 1000)
        assertEquals(500L, tr.current!!.done)
        tr.report(PHASE_DOWNLOAD, "A", UNIT_BYTES, 5000, 1000)
        assertEquals(1000L, tr.current!!.done)
        tr.clear()
        assertNull(tr.current)
        tr.report(PHASE_DOWNLOAD, "A", UNIT_BYTES, -7, 1000)
        assertEquals(0L, tr.current!!.done)
        // A non-positive total means unknown.
        tr.report(PHASE_DOWNLOAD, "B", UNIT_BYTES, 42, 0)
        assertNull(tr.current!!.total)
        assertNull(tr.current!!.percent)
        assertEquals(42L, tr.current!!.done)
        tr.report(PHASE_DOWNLOAD, "B", UNIT_BYTES, 10, null)
        assertEquals(42L, tr.current!!.done)
    }

    @Test fun fractionIsNullWhenIndeterminateAndClampedOtherwise() {
        fun p(done: Long, total: Long?) = JobProgressCore.Progress(PHASE_DOWNLOAD, null, UNIT_BYTES, done, total)
        assertNull(p(5, null).fraction)
        assertNull(p(5, 0).fraction)
        assertEquals(0f, p(0, 10).fraction!!, 0f)
        assertEquals(0.25f, p(5, 20).fraction!!, 0.0001f)
        assertEquals(1f, p(50, 20).fraction!!, 0f)
    }

    @Test fun progressJsonCarriesNullsForUnknownTotalAndSubject() {
        val known = JobProgressCore.Progress(PHASE_DOWNLOAD, "AdGuard Home", UNIT_BYTES, 25, 100).toJson()
        assertEquals("download", known.getString("phase"))
        assertEquals("AdGuard Home", known.getString("subject"))
        assertEquals("bytes", known.getString("unit"))
        assertEquals(25L, known.getLong("done"))
        assertEquals(100L, known.getLong("total"))
        assertEquals(25, known.getInt("percent"))
        val unknown = JobProgressCore.Progress(PHASE_DOWNLOAD, null, UNIT_BYTES, 25, null).toJson()
        assertTrue(unknown.isNull("subject"))
        assertTrue(unknown.isNull("total"))
        assertTrue(unknown.isNull("percent"))
    }

    @Test fun countingStreamReportsRunningTotalAcrossReadSkipAndSingleByte() {
        val seen = mutableListOf<Long>()
        val s = JobProgressCore.CountingInputStream(ByteArrayInputStream(ByteArray(100) { it.toByte() })) { seen += it }
        val buf = ByteArray(30)
        assertEquals(30, s.read(buf))
        assertEquals(10L, s.skip(10))
        assertEquals(40, s.read())
        assertEquals(30, s.read(buf, 0, 30))
        assertEquals(listOf(30L, 40L, 41L, 71L), seen)
        assertEquals(29, s.read(buf))
        assertEquals(-1, s.read(buf))
        assertEquals(100L, seen.last())
    }

    @Test fun shimEnvironmentConstantsAreStable() {
        assertEquals("/usr/local/lib/homedroid/shim", JobProgressCore.SHIM_DIR)
        assertEquals("HOMEDROID_JOB", JobProgressCore.SHIM_ENV)
    }
}
