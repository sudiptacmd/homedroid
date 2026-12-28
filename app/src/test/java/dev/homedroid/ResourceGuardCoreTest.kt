package dev.homedroid

import dev.homedroid.ResourceGuardCore.Level
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResourceGuardCoreTest {
    @Test fun reportsTheUsedShareAndSurvivesBadReadings() {
        assertEquals(50.0, ResourceGuardCore.usedPct(500, 1000)!!, 0.001)
        // No usable total, or a negative free share: no reading at all.
        assertNull(ResourceGuardCore.usedPct(500, 0))
        assertNull(ResourceGuardCore.usedPct(-1, 1000))
        // More free than total (a reporting quirk) clamps to 0% used, never negative.
        assertEquals(0.0, ResourceGuardCore.usedPct(1200, 1000)!!, 0.001)
        // Fully used is exactly 100%.
        assertEquals(100.0, ResourceGuardCore.usedPct(0, 1000)!!, 0.001)
    }

    @Test fun levelsFlipExactlyAtTheThresholds() {
        assertEquals(Level.OK, ResourceGuardCore.level(101, 1000)) // 89.9% used
        assertEquals(Level.WARN, ResourceGuardCore.level(100, 1000)) // 90% used
        assertEquals(Level.WARN, ResourceGuardCore.level(51, 1000)) // 94.9% used
        assertEquals(Level.CRITICAL, ResourceGuardCore.level(50, 1000)) // 95% used
        assertEquals(Level.CRITICAL, ResourceGuardCore.level(0, 1000))
        // Unreadable storage never warns and never blocks.
        assertEquals(Level.OK, ResourceGuardCore.level(500, 0))
        assertEquals(Level.OK, ResourceGuardCore.level(-5, 1000))
    }

    @Test fun notifiesOnChangeAndRepeatsAtMostEveryHalfHour() {
        val t = 1_000_000L
        // OK never notifies, even right after a warning.
        assertFalse(ResourceGuardCore.shouldNotify(Level.OK, Level.WARN, t, t))
        // The first warning notifies at once.
        assertTrue(ResourceGuardCore.shouldNotify(Level.WARN, null, 0, t))
        // Escalation and de-escalation inside the range notify at once.
        assertTrue(ResourceGuardCore.shouldNotify(Level.CRITICAL, Level.WARN, t, t))
        assertTrue(ResourceGuardCore.shouldNotify(Level.WARN, Level.CRITICAL, t, t))
        // The same level repeats only after the delay.
        assertFalse(ResourceGuardCore.shouldNotify(Level.WARN, Level.WARN, t, t + ResourceGuardCore.REPEAT_MS - 1))
        assertTrue(ResourceGuardCore.shouldNotify(Level.WARN, Level.WARN, t, t + ResourceGuardCore.REPEAT_MS))
        // The clock was set back: notify rather than wait out a delay that can no longer be measured.
        assertTrue(ResourceGuardCore.shouldNotify(Level.WARN, Level.WARN, t, t - 5))
    }

    @Test fun blocksOnlyNewWorkAtCritical() {
        assertFalse(ResourceGuardCore.blocksNewWork(Level.OK))
        assertFalse(ResourceGuardCore.blocksNewWork(Level.WARN))
        assertTrue(ResourceGuardCore.blocksNewWork(Level.CRITICAL))
    }

    @Test fun panicStopTargetsAreMarkedInstalledAndNotAlreadyOff() {
        val installed = listOf("immich", "jellyfin", "qbittorrent")
        // Only Immich is both marked and switched on; Jellyfin is marked nowhere and switched off anyway.
        val disabled = setOf("jellyfin")
        val marked = setOf("immich", "ghost") // ghost is not installed, so it is never a target
        assertEquals(listOf("immich"), ResourceGuardCore.panicStopTargets(installed, disabled, marked))
        // Nothing marked: the panic restart cycles nothing.
        assertEquals(emptyList<String>(), ResourceGuardCore.panicStopTargets(installed, disabled, emptySet()))
        // Everything installed and marked, none off: all of them are targets.
        assertEquals(installed, ResourceGuardCore.panicStopTargets(installed, emptySet(), installed.toSet()))
        // A marked module the user already switched off is left alone (nothing to free).
        assertEquals(emptyList<String>(), ResourceGuardCore.panicStopTargets(installed, installed.toSet(), installed.toSet()))
    }

    @Test fun panicStopTargetsSkipPausedAndStoppedModules() {
        val installed = listOf("immich", "jellyfin", "qbittorrent")
        val marked = installed.toSet()
        // Immich is multi-service: postgres, valkey and the server itself.
        val services = mapOf(
            "immich" to listOf("immich-postgres", "immich-valkey", "immich-server"),
            "jellyfin" to listOf("jellyfin"),
            "qbittorrent" to listOf("qbittorrent"),
        )
        val running = setOf("immich-server", "jellyfin", "qbittorrent")
        // A job is replacing Immich's files, so it is paused: cycling it now would race the job.
        assertEquals(
            listOf("jellyfin", "qbittorrent"),
            ResourceGuardCore.panicStopTargets(installed, emptySet(), marked, paused = setOf("immich"),
                runningServices = running, servicesOf = { services[it].orEmpty() }),
        )
        // jellyfin has no daemon up, so it holds no memory to free and is skipped too.
        val up = setOf("immich-server", "qbittorrent")
        assertEquals(
            listOf("immich", "qbittorrent"),
            ResourceGuardCore.panicStopTargets(installed, emptySet(), marked, runningServices = up,
                servicesOf = { services[it].orEmpty() }),
        )
        // One of the module's services running is enough to make it a target (immich-server here).
        assertEquals(
            listOf("immich"),
            ResourceGuardCore.panicStopTargets(listOf("immich"), emptySet(), marked, runningServices = up,
                servicesOf = { services[it].orEmpty() }),
        )
        // Without the running filter the old three-argument behaviour is unchanged.
        assertEquals(installed, ResourceGuardCore.panicStopTargets(installed, emptySet(), marked))
    }

    @Test fun checksRamMoreOftenThanStorage() {
        // A 10 GB phone at 90-95% used can OOM within 15-30 s, so any RAM pressure is re-checked fast.
        assertEquals(15L, ResourceGuardCore.nextCheckSeconds(Level.WARN, Level.OK))
        assertEquals(15L, ResourceGuardCore.nextCheckSeconds(Level.CRITICAL, Level.OK))
        assertEquals(15L, ResourceGuardCore.nextCheckSeconds(Level.CRITICAL, Level.CRITICAL))
        // Storage filling up does not kill the phone mid-tick the same way, so it keeps the slow cadence.
        assertEquals(60L, ResourceGuardCore.nextCheckSeconds(Level.OK, Level.OK))
        assertEquals(60L, ResourceGuardCore.nextCheckSeconds(Level.OK, Level.WARN))
        assertEquals(60L, ResourceGuardCore.nextCheckSeconds(Level.OK, Level.CRITICAL))
    }

    @Test fun panicRestartFiresOncePerCriticalEpisodeAndStaysDisarmedWhileCritical() {
        val armed = ResourceGuardCore.PanicState()
        // The first critical reading with targets fires and disarms.
        val first = ResourceGuardCore.decidePanicRestart(Level.CRITICAL, armed, true, 1_000L)
        assertTrue(first.trigger)
        assertEquals(ResourceGuardCore.PanicState(armed = false, lastAt = 1_000L), first.next)
        // Still critical on the next tick: no second restart before the cooldown.
        val stillCritical = ResourceGuardCore.decidePanicRestart(
            Level.CRITICAL, first.next, true, 1_000L + ResourceGuardCore.PANIC_COOLDOWN_MS - 1,
        )
        assertFalse(stillCritical.trigger)
        assertEquals(first.next, stillCritical.next)
    }

    @Test fun panicRestartDoesNotRearmOnWarnButRearmsOnOk() {
        val disarmed = ResourceGuardCore.PanicState(armed = false, lastAt = 1_000L)
        // Dipping to WARN must NOT re-arm, or 94.5% <-> 95.1% would restart the modules forever.
        val warn = ResourceGuardCore.decidePanicRestart(Level.WARN, disarmed, true, 2_000L)
        assertFalse(warn.trigger)
        assertEquals(disarmed, warn.next)
        // Back to critical right after the dip: the cooldown alone decides, and it has not passed.
        assertFalse(ResourceGuardCore.decidePanicRestart(Level.CRITICAL, warn.next, true, 2_500L).trigger)
        // Dropping to OK re-arms for a new episode.
        val ok = ResourceGuardCore.decidePanicRestart(Level.OK, disarmed, true, 2_000L)
        assertFalse(ok.trigger)
        assertEquals(ResourceGuardCore.PanicState(armed = true, lastAt = 1_000L), ok.next)
        // Re-armed after OK: the cooldown still applies, so a rapid re-fill cannot restart twice quickly.
        assertFalse(ResourceGuardCore.decidePanicRestart(Level.CRITICAL, ok.next, true, 2_000L).trigger)
        // Once the cooldown elapses it fires again.
        val later = ResourceGuardCore.decidePanicRestart(
            Level.CRITICAL, ok.next, true, 1_000L + ResourceGuardCore.PANIC_COOLDOWN_MS,
        )
        assertTrue(later.trigger)
        assertEquals(1_000L + ResourceGuardCore.PANIC_COOLDOWN_MS, later.next.lastAt)
    }

    @Test fun panicRestartAllowsAFiringAfterTheClockIsSetBack() {
        val disarmed = ResourceGuardCore.PanicState(armed = false, lastAt = 500_000L)
        // Reboot-independent clock jumped back: waiting out a cooldown that can no longer be measured is worse.
        val back = ResourceGuardCore.decidePanicRestart(Level.CRITICAL, ResourceGuardCore.PanicState(armed = true, lastAt = 500_000L), true, 1_000L)
        assertTrue(back.trigger)
        assertEquals(1_000L, back.next.lastAt)
        // A disarmed state with a future lastAt does not fire either, because it is not armed.
        assertFalse(ResourceGuardCore.decidePanicRestart(Level.CRITICAL, disarmed, true, 1_000L).trigger)
    }

    @Test fun criticalWithNothingToRestartStaysArmedForWhenTargetsAppear() {
        val armed = ResourceGuardCore.PanicState()
        // Critical but nothing marked/running: nothing fires, and the state is left untouched (still armed).
        val nothing = ResourceGuardCore.decidePanicRestart(Level.CRITICAL, armed, hasTargets = false, now = 1_000L)
        assertFalse(nothing.trigger)
        assertEquals(armed, nothing.next)
        // Marking a module while RAM is still critical therefore fires on the very next tick.
        val then = ResourceGuardCore.decidePanicRestart(Level.CRITICAL, nothing.next, hasTargets = true, now = 1_015L)
        assertTrue(then.trigger)
        assertEquals(ResourceGuardCore.PanicState(armed = false, lastAt = 1_015L), then.next)
    }

    @Test fun refusalMessageNamesTheThresholdAndTheCriticalResources() {
        // Jobs, batches and the dashboard endpoint share this one message, so it must name the line
        // it enforces and whichever of memory/storage is critically full.
        val memoryOnly = ResourceGuardCore.blockedMessage(true, false)
        assertTrue(memoryOnly.contains("${ResourceGuardCore.CRITICAL_PCT}%"))
        assertTrue(memoryOnly.startsWith("Memory is"))
        assertFalse(memoryOnly.contains("storage"))
        val storageOnly = ResourceGuardCore.blockedMessage(false, true)
        assertTrue(storageOnly.startsWith("Storage is"))
        assertFalse(storageOnly.contains("Memory"))
        val both = ResourceGuardCore.blockedMessage(true, true)
        assertTrue(both.startsWith("Memory and storage are"))
    }
}
