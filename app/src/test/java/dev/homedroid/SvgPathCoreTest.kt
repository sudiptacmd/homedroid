package dev.homedroid

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SvgPathCoreTest {
    @Test fun absoluteCommands() {
        val s = SvgPathCore.parse("M10 20L30 40Q50 60 70 80C1 2 3 4 5 6Z")
        assertEquals(listOf('M', 'L', 'Q', 'C', 'Z'), s.map { it.op })
        assertArrayEquals(floatArrayOf(70f, 80f), s[2].v.copyOfRange(2, 4), 0f)
    }

    @Test fun relativeCommandsBecomeAbsolute() {
        val s = SvgPathCore.parse("M88 176v7M110 176v7")
        assertEquals(listOf('M', 'L', 'M', 'L'), s.map { it.op })
        assertArrayEquals(floatArrayOf(88f, 183f), s[1].v, 0f)
        assertArrayEquals(floatArrayOf(110f, 183f), s[3].v, 0f)
        val q = SvgPathCore.parse("M166 170q12 6 24 0")
        assertArrayEquals(floatArrayOf(178f, 176f, 190f, 170f), q[1].v, 0f)
    }

    @Test fun horizontalVerticalAndImplicitLineTo() {
        val s = SvgPathCore.parse("M0 0H10V5 20 30")
        // "V5 20 30" repeats V: three vertical moves after the H.
        assertEquals(listOf('M', 'L', 'L', 'L', 'L'), s.map { it.op })
        assertArrayEquals(floatArrayOf(10f, 5f), s[2].v, 0f)
        assertArrayEquals(floatArrayOf(10f, 30f), s[4].v, 0f)
        val m = SvgPathCore.parse("M0 0 10 10")
        assertEquals(listOf('M', 'L'), m.map { it.op })
    }

    @Test fun decimalsNegativesAndCommas() {
        val s = SvgPathCore.parse("M.5,-1.5L2e1 -3")
        assertArrayEquals(floatArrayOf(0.5f, -1.5f), s[0].v, 0f)
        assertArrayEquals(floatArrayOf(20f, -3f), s[1].v, 0f)
    }

    @Test fun relativeAfterCloseStartsAtSubpathStart() {
        val s = SvgPathCore.parse("M10 10L20 10Zl5 5")
        assertArrayEquals(floatArrayOf(15f, 15f), s.last().v, 0f)
    }

    @Test fun rejectsWhatItDoesNotSupport() {
        assertThrows(IllegalArgumentException::class.java) { SvgPathCore.parse("M0 0A5 5 0 0 1 10 10") }
        assertThrows(IllegalArgumentException::class.java) { SvgPathCore.parse("M0 0L5") }
        assertThrows(IllegalArgumentException::class.java) { SvgPathCore.parse("10 10") }
    }
}
