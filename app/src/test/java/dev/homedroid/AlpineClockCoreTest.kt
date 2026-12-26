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
        // Implausible epoch reported by `busybox date +%s` on the Galaxy A13.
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

    private val accelerated = emptyMap<String, String>()
    private val plain = mapOf("PROOT_NO_SECCOMP" to "1")
    private val syscallOnly = plain + ("PROOT_NO_VDSO" to "1")
    private val modes = listOf(accelerated, plain, syscallOnly)

    @Test
    fun armRetriesOnlyUntilTheGuestClockWorks() {
        for ((index, working) in modes.withIndex()) {
            val tried = mutableListOf<Map<String, String>>()
            val selected = AlpineClockCore.selectFlags(armv7 = true) { flags ->
                tried.add(flags)
                val epoch = if (flags == working) now / 1000 else 9_248_423_356_800L
                AlpineClockCore.probePassed(0, "$epoch\n", now)
            }
            assertEquals(modes.take(index + 1), tried)
            assertEquals(working, selected)
        }
    }

    @Test
    fun failedRetriesKeepPlainPtraceAndOtherAbisNeverRetry() {
        for (armv7 in listOf(true, false)) {
            val tried = mutableListOf<Map<String, String>>()
            val selected = AlpineClockCore.selectFlags(armv7) { flags ->
                tried.add(flags)
                false
            }
            assertEquals(plain, selected)
            assertEquals(if (armv7) modes else listOf(accelerated), tried)
        }
    }
}
