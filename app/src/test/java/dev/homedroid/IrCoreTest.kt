package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IrCoreTest {
    private val std = listOf(IrCore.DEFAULT_RANGE)

    // A learned 38 kHz code: header 0000 006D, once = 2 pairs, repeat = 0.
    private val pronto = "0000 006D 0002 0000 0010 0008 0010 0020"

    @Test fun prontoFrequencyAndPattern() {
        val s = IrCore.parsePronto(pronto).getOrThrow()
        // 0x6D = 109 ticks of 0.241246 us -> 26.297 us period -> 38.029 kHz
        assertEquals(38029, s.frequency)
        assertEquals(4, s.pattern.size)
        val period = 109 * 0.241246
        assertEquals(Math.round(16 * period).toInt(), s.pattern[0])
        assertEquals(Math.round(8 * period).toInt(), s.pattern[1])
        assertEquals(Math.round(32 * period).toInt(), s.pattern[3])
    }

    @Test fun prontoAcceptsLowercaseAndExtraWhitespace() {
        val s = IrCore.parsePronto("  0000\t006d  0001 0000\n0010   0010 ").getOrThrow()
        assertEquals(2, s.pattern.size)
    }

    @Test fun prontoRepeatOnlyCodeSendsRepeatOnce() {
        val s = IrCore.parsePronto("0000 006D 0000 0001 0010 0020").getOrThrow()
        assertEquals(2, s.pattern.size)
    }

    @Test fun prontoUsesOnceSequenceWhenBothExist() {
        val s = IrCore.parsePronto("0000 006D 0001 0001 0010 0020 0030 0040").getOrThrow()
        assertEquals(2, s.pattern.size)
        assertEquals(Math.round(16 * 109 * 0.241246).toInt(), s.pattern[0])
    }

    @Test fun prontoRejectsMalformed() {
        val bad = listOf(
            "", "   ", "0000 006D", "0000 006D 0001 0000", // too short
            "0000 006D 0001 0000 0010",                     // header says one pair, one word given
            "0000 006D 0001 0000 0010 0010 0010",           // too many words
            "0000 006G 0001 0000 0010 0010",                // not hex
            "0000 6D 0001 0000 0010 0010",                  // not four digits
            "0100 006D 0001 0000 0010 0010",                // oscillated format
            "0000 0000 0001 0000 0010 0010",                // zero frequency word
            "0000 006D 0000 0000 0010 0010",                // no pulses declared (and length mismatch)
            "0x00 0x6D 0001 0000 0010 0010",
        )
        for (code in bad) assertTrue("should fail: '$code'", IrCore.parsePronto(code).isFailure)
    }

    @Test fun prontoRejectsHugeInput() {
        assertTrue(IrCore.parsePronto("0000 ".repeat(6000)).isFailure)
    }

    @Test fun prontoTinyDurationsClampToOneMicrosecond() {
        val s = IrCore.parsePronto("0000 0001 0001 0000 0000 0000").getOrThrow()
        assertEquals(listOf(1, 1), s.pattern.toList())
    }

    @Test fun checkAcceptsSignalsInsideTheLimits() {
        assertNull(IrCore.check(38000, intArrayOf(9000, 4500, 560), std))
        assertNull(IrCore.check(30000, IntArray(1) { 1 }, std))
        assertNull(IrCore.check(60000, IntArray(IrCore.MAX_PATTERN) { 1000 }, std))
    }

    @Test fun checkFrequencyBounds() {
        assertNotNull(IrCore.check(29999, intArrayOf(100), std))
        assertNotNull(IrCore.check(60001, intArrayOf(100), std))
        assertNotNull(IrCore.check(0, intArrayOf(100), std))
        assertNotNull(IrCore.check(-38000, intArrayOf(100), std))
    }

    @Test fun checkFrequencyAgainstSeveralRanges() {
        val ranges = IrCore.ranges(intArrayOf(30000, 33000, 36000, 40000))
        assertNull(IrCore.check(31000, intArrayOf(100), ranges))
        assertNull(IrCore.check(36000, intArrayOf(100), ranges))
        assertNotNull(IrCore.check(34000, intArrayOf(100), ranges))
        assertNotNull(IrCore.check(45000, intArrayOf(100), ranges))
    }

    @Test fun rangesFallBackToDefault() {
        assertEquals(std, IrCore.ranges(null))
        assertEquals(std, IrCore.ranges(IntArray(0)))
        assertEquals(std, IrCore.ranges(intArrayOf(40000, 30000))) // inverted range is dropped
        assertEquals(std, IrCore.ranges(intArrayOf(30000)))        // a lone value is not a pair
    }

    @Test fun checkPatternLength() {
        assertNotNull(IrCore.check(38000, IntArray(0), std))
        assertNotNull(IrCore.check(38000, IntArray(IrCore.MAX_PATTERN + 1) { 10 }, std))
        assertNull(IrCore.check(38000, IntArray(IrCore.MAX_PATTERN) { 10 }, std))
    }

    @Test fun oddLengthPatternIsAllowed() {
        assertNull(IrCore.check(38000, intArrayOf(9000, 4500, 560), std))
    }

    @Test fun checkValueBounds() {
        assertNotNull(IrCore.check(38000, intArrayOf(0), std))
        assertNotNull(IrCore.check(38000, intArrayOf(100, -5), std))
        assertNotNull(IrCore.check(38000, intArrayOf(1_000_001), std))
        assertNull(IrCore.check(38000, intArrayOf(1_000_000), std))
    }

    @Test fun checkTotalDuration() {
        assertNull(IrCore.check(38000, intArrayOf(1_000_000, 1_000_000), std))
        assertNotNull(IrCore.check(38000, intArrayOf(1_000_000, 1_000_000, 1), std))
        // many large values must not overflow an Int sum
        assertNotNull(IrCore.check(38000, IntArray(1024) { 1_000_000 }, std))
    }

    private fun body(json: String) = JSONObject(json)

    @Test fun requestWithRawPattern() {
        val s = IrCore.parseRequest(body("""{"frequency":38000,"pattern":[9000,4500,560,560]}"""), std).getOrThrow()
        assertEquals(38000, s.frequency)
        assertEquals(listOf(9000, 4500, 560, 560), s.pattern.toList())
        assertEquals(14620L, s.totalMicros)
    }

    @Test fun requestWithPronto() {
        val s = IrCore.parseRequest(body("""{"pronto":"$pronto"}"""), std).getOrThrow()
        assertEquals(38029, s.frequency)
    }

    @Test fun requestProntoOutsideEmitterRangeIsRejected() {
        val narrow = listOf(30000..36000)
        assertTrue(IrCore.parseRequest(body("""{"pronto":"$pronto"}"""), narrow).isFailure)
    }

    @Test fun requestRejectsBothOrNeither() {
        assertTrue(IrCore.parseRequest(body("{}"), std).isFailure)
        assertTrue(IrCore.parseRequest(body("""{"frequency":38000}"""), std).isFailure)
        assertTrue(IrCore.parseRequest(body("""{"pattern":[1,2]}"""), std).isFailure)
        assertTrue(IrCore.parseRequest(body("""{"pronto":"$pronto","frequency":38000,"pattern":[100]}"""), std).isFailure)
    }

    @Test fun requestRejectsWrongTypes() {
        assertTrue(IrCore.parseRequest(body("""{"frequency":"38000","pattern":[100]}"""), std).isFailure)
        assertTrue(IrCore.parseRequest(body("""{"frequency":38000.5,"pattern":[100]}"""), std).isFailure)
        assertTrue(IrCore.parseRequest(body("""{"frequency":38000,"pattern":"100,200"}"""), std).isFailure)
        assertTrue(IrCore.parseRequest(body("""{"frequency":38000,"pattern":[100,"200"]}"""), std).isFailure)
        assertTrue(IrCore.parseRequest(body("""{"frequency":38000,"pattern":[100,1.5]}"""), std).isFailure)
        assertTrue(IrCore.parseRequest(body("""{"frequency":38000,"pattern":[100,null]}"""), std).isFailure)
        assertTrue(IrCore.parseRequest(body("""{"frequency":38000,"pattern":[99999999999]}"""), std).isFailure)
        assertTrue(IrCore.parseRequest(body("""{"pronto":12}"""), std).isFailure)
    }

    @Test fun requestAcceptsWholeNumberDoubles() {
        val s = IrCore.parseRequest(body("""{"frequency":38000.0,"pattern":[100.0,200]}"""), std).getOrThrow()
        assertEquals(listOf(100, 200), s.pattern.toList())
    }

    @Test fun requestRejectsTooLongPatternBeforeConvertingIt() {
        val long = JSONArray(List(IrCore.MAX_PATTERN + 1) { 10 })
        assertTrue(IrCore.parseRequest(JSONObject().put("frequency", 38000).put("pattern", long), std).isFailure)
    }

    @Test fun statusDescribesTheEmitter() {
        val j = IrCore.status(true, false, listOf(30000..33000, 36000..40000))
        assertTrue(j.getBoolean("available"))
        assertFalse(j.getBoolean("enabled"))
        assertEquals(2, j.getJSONArray("frequencies").length())
        assertEquals(36000, j.getJSONArray("frequencies").getJSONObject(1).getInt("min"))
        assertEquals(40000, j.getJSONArray("frequencies").getJSONObject(1).getInt("max"))
        assertEquals(1024, j.getJSONObject("limits").getInt("maxPattern"))
    }
}
