package dev.homedroid

import dev.homedroid.StartOrderCore.Problem
import dev.homedroid.StartOrderCore.Wait
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StartOrderCoreTest {
    private val known = setOf("a", "b", "c", "d")

    @Test fun parseDropsBlanksAndRepeatsAndEncodeRoundTrips() {
        assertEquals(listOf("a", "b"), StartOrderCore.parse(" a, ,b,a,"))
        assertEquals(emptyList<String>(), StartOrderCore.parse(null))
        assertEquals(emptyList<String>(), StartOrderCore.parse(""))
        assertEquals("a,b", StartOrderCore.encode(listOf("a", "b", "a")))
        assertEquals(listOf("a", "b"), StartOrderCore.parse(StartOrderCore.encode(listOf("a", "b"))))
    }

    @Test fun findCycleReportsThePathOrNull() {
        assertNull(StartOrderCore.findCycle(emptyMap()))
        assertNull(StartOrderCore.findCycle(mapOf("a" to listOf("b"), "b" to listOf("c"), "d" to listOf("b", "c"))))
        assertEquals(listOf("a", "b", "c", "a"), StartOrderCore.findCycle(mapOf("a" to listOf("b"), "b" to listOf("c"), "c" to listOf("a"))))
        assertNotNull(StartOrderCore.findCycle(mapOf("a" to listOf("a"))))
    }

    @Test fun checkAcceptsAValidChoice() {
        val r = StartOrderCore.check("a", listOf("b", " c ", "b"), known, emptyMap(), emptyMap())
        assertNull(r.problem)
        assertEquals(listOf("b", "c"), r.list)
        assertNull(StartOrderCore.check("a", emptyList(), known, emptyMap(), emptyMap()).problem)
    }

    @Test fun checkRefusesSelfUnknownAndCycles() {
        assertEquals(Problem.SELF, StartOrderCore.check("a", listOf("a"), known, emptyMap(), emptyMap()).problem)
        val unknown = StartOrderCore.check("a", listOf("b", "zzz"), known, emptyMap(), emptyMap())
        assertEquals(Problem.UNKNOWN, unknown.problem)
        assertEquals("zzz", unknown.culprit)
        // b already starts after a (catalog); a after b would close the loop.
        val direct = StartOrderCore.check("a", listOf("b"), known, mapOf("b" to listOf("a")), emptyMap())
        assertEquals(Problem.CYCLE, direct.problem)
        // Through a third module and a user edge.
        val long = StartOrderCore.check("a", listOf("b"), known, mapOf("c" to listOf("a")), mapOf("b" to listOf("c")))
        assertEquals(Problem.CYCLE, long.problem)
        // The user's own earlier list for the same module is replaced, not added to.
        val replaced = StartOrderCore.check("a", listOf("c"), known, mapOf("b" to listOf("a")), mapOf("a" to listOf("b")))
        assertNull(replaced.problem)
    }

    @Test fun effectiveMergesCatalogAndUserAndDropsUnknownAndLoopClosingEdges() {
        val edges = StartOrderCore.effective(
            catalog = mapOf("a" to listOf("b", "gone")),
            user = mapOf("a" to listOf("b", "c"), "b" to listOf("a"), "c" to listOf("c")),
            known = known,
        )
        assertEquals(listOf("b", "c"), edges["a"])
        assertEquals(emptyList<String>(), edges["b"]) // b after a would close a loop with the catalog edge
        assertEquals(emptyList<String>(), edges["c"]) // self edge
        assertNull(StartOrderCore.findCycle(edges))
    }

    @Test fun waitsCoverOnlyActiveDependenciesAndSkipOverInactiveOnes() {
        val ports = mapOf("a" to 1000, "b" to 2000, "c" to 3000)
        val edges = mapOf("a" to listOf("b"), "b" to listOf("c"), "c" to emptyList())
        val all = StartOrderCore.waits(edges, mapOf("a" to listOf("a"), "b" to listOf("b-x", "b-y"), "c" to listOf("c")), ports)
        assertEquals(listOf(Wait("b", 2000)), all["a"])
        assertEquals(listOf(Wait("c", 3000)), all["b-x"])
        assertEquals(listOf(Wait("c", 3000)), all["b-y"])
        assertNull(all["c"])
        // b is off or not installed: a waits for c instead.
        val noB = StartOrderCore.waits(edges, mapOf("a" to listOf("a"), "c" to listOf("c")), ports)
        assertEquals(listOf(Wait("c", 3000)), noB["a"])
        // Nothing active to wait for.
        assertTrue(StartOrderCore.waits(edges, mapOf("a" to listOf("a")), ports).isEmpty())
        // A module without a usable port is not waited for.
        assertTrue(StartOrderCore.waits(mapOf("a" to listOf("b")), mapOf("a" to listOf("a"), "b" to listOf("b")), mapOf("b" to 0)).isEmpty())
    }

    @Test fun waitsSurviveACycleInTheInputWithoutLooping() {
        val out = StartOrderCore.waits(mapOf("a" to listOf("b"), "b" to listOf("a")), mapOf("a" to listOf("a")), mapOf("a" to 1, "b" to 2))
        assertTrue(out.isEmpty())
    }

    private class Clock { var now = 0L }

    @Test fun awaitReturnsAtOnceWhenEverythingIsOpen() {
        val clock = Clock()
        val out = StartOrderCore.await(listOf(Wait("b", 2)), 60_000, 500, { true }, { clock.now }, { clock.now += it }, { false })
        assertEquals(0L, out.waitedMs)
        assertTrue(out.timedOut.isEmpty())
        assertFalse(out.cancelled)
    }

    @Test fun awaitPollsUntilThePortOpens() {
        val clock = Clock()
        val out = StartOrderCore.await(listOf(Wait("b", 2)), 60_000, 500, { clock.now >= 1_500 }, { clock.now }, { clock.now += it }, { false })
        assertEquals(1_500L, out.waitedMs)
        assertTrue(out.timedOut.isEmpty())
    }

    @Test fun awaitTimesOutAndNamesWhatNeverOpened() {
        val clock = Clock()
        val out = StartOrderCore.await(listOf(Wait("b", 2), Wait("c", 3)), 2_000, 750, { it == 3 }, { clock.now }, { clock.now += it }, { false })
        assertEquals(listOf(Wait("b", 2)), out.timedOut)
        assertEquals(2_000L, out.waitedMs)
        assertFalse(out.cancelled)
    }

    @Test fun awaitStopsWhenCancelled() {
        val clock = Clock()
        var polls = 0
        val out = StartOrderCore.await(listOf(Wait("b", 2)), 60_000, 500, { false }, { clock.now }, { clock.now += it }, { ++polls > 2 })
        assertTrue(out.cancelled)
        assertEquals(listOf(Wait("b", 2)), out.timedOut)
        assertTrue(out.waitedMs < 60_000)
    }
}
