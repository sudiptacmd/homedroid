package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlpineClockCoreTest {
    private val now = 1_797_276_438_000L

    @Test
    fun parsesTheLastIntegerLine() {
        assertEquals(1_797_276_438L, AlpineClockCore.parseEpoch("1797276438\n"))
        assertEquals(1_797_276_438L, AlpineClockCore.parseEpoch("warning: something\n  1797276438  \n\n"))
    }

    @Test
    fun rejectsOutputThatIsNotAnEpoch() {
        assertNull(AlpineClockCore.parseEpoch(""))
        assertNull(AlpineClockCore.parseEpoch("Sun Jan  0 00:00:00  1900\n"))
        assertNull(AlpineClockCore.parseEpoch("-62135596800\n"))
        assertNull(AlpineClockCore.parseEpoch("1797276438\nsh: date: not found\n"))
        assertNull(AlpineClockCore.parseEpoch("99999999999999999999\n"))
    }

    @Test
    fun acceptsAClockThatAgreesWithTheHost() {
        assertTrue(AlpineClockCore.isSane(now / 1000, now))
        assertTrue(AlpineClockCore.isSane(now / 1000 + 3600, now))
        assertTrue(AlpineClockCore.isSane(now / 1000 - AlpineClockCore.MAX_SKEW_SECONDS, now))
    }

    @Test
    fun rejectsTheBrokenClocks32BitPhonesReported() {
        // `busybox date +%s` on the Galaxy A13 before the fix: an uninitialised timespec.
        assertFalse(AlpineClockCore.isSane(9_248_423_356_800L, now))
        assertFalse(AlpineClockCore.isSane(0L, now))
        assertFalse(AlpineClockCore.isSane(null, now))
        assertFalse(AlpineClockCore.isSane(now / 1000 + AlpineClockCore.MAX_SKEW_SECONDS + 1, now))
    }

    @Test
    fun probeNeedsACleanExitAndASaneClock() {
        val good = "${now / 1000}\n"
        assertTrue(AlpineClockCore.probePassed(0, good, now))
        assertFalse(AlpineClockCore.probePassed(1, good, now))
        assertFalse(AlpineClockCore.probePassed(0, "9248423356800\n", now))
        assertFalse(AlpineClockCore.probePassed(0, "", now))
    }
}
