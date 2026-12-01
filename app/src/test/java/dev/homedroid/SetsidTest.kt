package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SetsidTest {
    @Test fun parsesStat() {
        assertEquals(
            Setsid.Stat(ppid = 100, pgrp = 200, session = 200),
            Setsid.parseStat("200 (caddy) S 100 200 200 0 -1 4194560 1 0 0 0"),
        )
    }

    @Test fun parsesStatWithSpacesAndParensInName() {
        assertEquals(
            Setsid.Stat(ppid = 1, pgrp = 7, session = 9),
            Setsid.parseStat("42 (a (weird) name) R 1 7 9 0"),
        )
    }

    @Test fun rejectsMalformedStat() {
        assertNull(Setsid.parseStat(""))
        assertNull(Setsid.parseStat("42 caddy S 1 2 3"))
        assertNull(Setsid.parseStat("42 (caddy) S 1"))
        assertNull(Setsid.parseStat("42 (caddy) S x 2 3"))
    }

    private fun resolve(stats: Map<Int, Setsid.Stat>, pid: Int) =
        Setsid.resolveGroup(pid, { stats[it] }, { stats.keys.toList() })

    @Test fun groupIsPidWhenSetsidExecedInPlace() {
        assertEquals(500, resolve(mapOf(500 to Setsid.Stat(1, 500, 500)), 500))
    }

    @Test fun groupIsForkedChildWhenSetsidForked() {
        // Buggy toybox: setsid did setpgid(0,0) (own group, app's session), then forked a child
        // that leads its own session.
        val stats = mapOf(
            500 to Setsid.Stat(ppid = 1, pgrp = 500, session = 10),
            501 to Setsid.Stat(ppid = 500, pgrp = 501, session = 501),
            502 to Setsid.Stat(ppid = 500, pgrp = 500, session = 10),
        )
        assertEquals(501, resolve(stats, 500))
    }

    @Test fun unresolvedWhileChildHasNotStartedItsSession() {
        val stats = mapOf(
            500 to Setsid.Stat(ppid = 1, pgrp = 500, session = 10),
            501 to Setsid.Stat(ppid = 500, pgrp = 500, session = 10),
        )
        assertNull(resolve(stats, 500))
    }

    @Test fun unresolvedWhenProcessIsGone() {
        assertNull(resolve(emptyMap(), 500))
    }

    @Test fun groupOfFallsBackToPidForMissingProcess() {
        assertEquals(Int.MAX_VALUE, Setsid.groupOf(Int.MAX_VALUE, timeoutMs = 0))
    }
}
