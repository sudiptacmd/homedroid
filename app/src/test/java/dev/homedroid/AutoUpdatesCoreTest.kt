package dev.homedroid

import org.junit.Assert.*
import org.junit.Test

class AutoUpdatesCoreTest {
    private val netstat = """
        Active Internet connections (w/o servers)
        Proto Recv-Q Send-Q Local Address           Foreign Address         State
        tcp        0      0 192.168.1.20:8096       192.168.1.23:51422      ESTABLISHED
        tcp        0      0 127.0.0.1:8800          127.0.0.1:41003         ESTABLISHED
        tcp        0      0 0.0.0.0:8096            0.0.0.0:*               LISTEN
        tcp        0      0 192.168.1.20:22         192.168.1.23:51500      TIME_WAIT
    """.trimIndent()

    @Test fun offersOnlyTheShippedIntervals() {
        assertEquals(60, AutoUpdatesCore.intervalMinutes(60))
        assertEquals(30, AutoUpdatesCore.intervalMinutes(30))
        // Anything else falls back to the default rather than running on an odd schedule.
        assertEquals(60, AutoUpdatesCore.intervalMinutes(0))
        assertEquals(60, AutoUpdatesCore.intervalMinutes(-5))
        assertEquals(60, AutoUpdatesCore.intervalMinutes(45))
        assertTrue(AutoUpdatesCore.offeredInterval(1440))
        assertFalse(AutoUpdatesCore.offeredInterval(45))
    }

    @Test fun checksWhenTheIntervalHasPassedIncludingTheFirstRun() {
        val hour = 60L * 60_000
        assertTrue(AutoUpdatesCore.due(lastRunMs = 0, nowMs = 1_000, intervalMinutes = 60))
        assertFalse(AutoUpdatesCore.due(lastRunMs = 1_000, nowMs = 1_000 + hour - 1, intervalMinutes = 60))
        assertTrue(AutoUpdatesCore.due(lastRunMs = 1_000, nowMs = 1_000 + hour, intervalMinutes = 60))
        // A clock that jumped backwards checks once instead of never again.
        assertTrue(AutoUpdatesCore.due(lastRunMs = hour, nowMs = 5, intervalMinutes = 60))
        // A disabled or broken interval never fires.
        assertFalse(AutoUpdatesCore.due(lastRunMs = 0, nowMs = hour, intervalMinutes = 0))
    }

    @Test fun idleProbeWatchesTheCatalogPort() {
        assertEquals(8081, AutoUpdatesCore.probePort(null, 8081))
        assertEquals(1053, AutoUpdatesCore.probePort(AutoUpdatesCore.IdleSpec(port = 1053), 3000))
        assertTrue(AutoUpdatesCore.IdleSpec().supported)
        assertFalse(AutoUpdatesCore.IdleSpec(kind = "log-quiet").supported)
        assertEquals(
            "if command -v netstat >/dev/null 2>&1 && [ -r /proc/net/tcp ] && [ -r /proc/net/tcp6 ]; " +
                "then netstat -tn; else echo HOMEDROID_NO_SOCKET_TOOL; fi",
            AutoUpdatesCore.idleProbeScript(),
        )
    }

    @Test fun countsClientsOnTheModulesPortButNotItsOtherSockets() {
        assertEquals(1, AutoUpdatesCore.countClients(netstat, 8096))
        // Nobody connected to Mosquitto.
        assertEquals(0, AutoUpdatesCore.countClients(netstat, 18830))
        // Somebody using a module through Caddy from this phone is still using it.
        assertEquals(1, AutoUpdatesCore.countClients(netstat, 8800))
        // Closed sockets aren't users either, and neither is a listening socket.
        assertEquals(0, AutoUpdatesCore.countClients(netstat, 22))
        assertEquals(0, AutoUpdatesCore.countClients(netstat, 8097))
    }

    @Test fun countsEveryAddressFamilyButNotTrafficThisPhoneOpened() {
        val output = """
            Proto Recv-Q Send-Q Local Address           Foreign Address         State
            tcp6       0      0 ::1:8096                ::1:41004               ESTABLISHED
            tcp6       0      0 ::ffff:192.168.1.20:8096 ::ffff:192.168.1.23:51423 ESTABLISHED
            tcp        0      0 192.168.1.20:51422      192.168.1.23:8096       ESTABLISHED
        """.trimIndent()
        // Two clients reached the module; the third line is this phone connecting out to another one.
        assertEquals(2, AutoUpdatesCore.countClients(output, 8096))
    }

    @Test fun onlyAReadableSocketTableAndNoClientsMeansIdle() {
        assertEquals(AutoUpdatesCore.Probe.BUSY, AutoUpdatesCore.parseProbe(netstat, 8096))
        assertEquals(AutoUpdatesCore.Probe.IDLE, AutoUpdatesCore.parseProbe(netstat, 18830))
        // No sockets open at all is still a readable table with no clients.
        assertEquals(
            AutoUpdatesCore.Probe.IDLE,
            AutoUpdatesCore.parseProbe("Proto Recv-Q Send-Q Local Address Foreign Address State", 8096),
        )
        // Alpine without netstat, or an unreadable socket table, is never "idle enough" to update.
        assertEquals(AutoUpdatesCore.Probe.UNKNOWN, AutoUpdatesCore.parseProbe(AutoUpdatesCore.PROBE_NO_TOOL, 8096))
        assertEquals(AutoUpdatesCore.Probe.UNKNOWN, AutoUpdatesCore.parseProbe("", 8096))
        assertEquals(AutoUpdatesCore.Probe.UNKNOWN, AutoUpdatesCore.parseProbe("netstat: not found", 8096))
    }

    @Test fun aModuleThatCameBackUpIsHealthyAndACrashLoopIsNot() {
        assertEquals(AutoUpdatesCore.Health.RUNNING, AutoUpdatesCore.health(listOf("running", "running"), 2))
        assertEquals(AutoUpdatesCore.Health.WAITING, AutoUpdatesCore.health(listOf("RUNNING", "starting"), 2))
        assertEquals(AutoUpdatesCore.Health.FAILED, AutoUpdatesCore.health(listOf("running", "backoff"), 2))
        assertEquals(AutoUpdatesCore.Health.FAILED, AutoUpdatesCore.health(listOf("stopped"), 1))
        // The supervisor dropped a service: it is gone, not slow.
        assertEquals(AutoUpdatesCore.Health.FAILED, AutoUpdatesCore.health(listOf("running"), 2))
        assertEquals(AutoUpdatesCore.Health.FAILED, AutoUpdatesCore.health(emptyList(), 1))
    }

    @Test fun backupsAreNamedRecordedAndPrunedByAge() {
        assertEquals("jellyfin-1700000000000", AutoUpdatesCore.backupName("jellyfin", 1_700_000_000_000))

        val meta = AutoUpdatesCore.meta(
            appId = "jellyfin", appName = "Jellyfin", kind = "apk",
            fromVersion = "10.10.6-r0", toVersion = "10.10.7-r0", createdAtMs = 1_700_000_000_000, bytes = 20_480,
        )
        val parsed = AutoUpdatesCore.parseMeta(meta.toString())!!
        assertEquals("jellyfin", parsed.appId)
        assertEquals("Jellyfin", parsed.name)
        assertEquals("apk", parsed.kind)
        assertEquals("10.10.6-r0", parsed.fromVersion)
        assertEquals("10.10.7-r0", parsed.toVersion)
        assertEquals(1_700_000_000_000, parsed.createdAtMs)
        assertEquals(20_480L, parsed.bytes)

        // An unknown version and a broken file are read without throwing.
        val sparse = AutoUpdatesCore.parseMeta("""{"app":"n8n"}""")!!
        assertEquals("n8n", sparse.appId)
        assertNull(sparse.fromVersion)
        assertNull(AutoUpdatesCore.parseMeta("not json"))
        assertNull(AutoUpdatesCore.parseMeta("{}"))

        val names = listOf(
            "jellyfin-300", "jellyfin-200", "jellyfin-100", "n8n-900",
            "jellyfin-old", "immich-9999999999999",
        )
        // Two snapshots are kept per module, so the newest one is never deleted, and names that
        // aren't one of ours are left alone.
        assertEquals(listOf("jellyfin-100"), AutoUpdatesCore.staleBackups(names, "jellyfin"))
        assertEquals(listOf("jellyfin-200", "jellyfin-100"), AutoUpdatesCore.staleBackups(names, "jellyfin", keep = 1))
        assertEquals(
            listOf("jellyfin-300", "jellyfin-200", "jellyfin-100"),
            AutoUpdatesCore.staleBackups(names, "jellyfin", keep = 0),
        )
        assertEquals(emptyList<String>(), AutoUpdatesCore.staleBackups(names, "immich"))
    }

    @Test fun sizesReadAsTheJobLogShowsThem() {
        assertEquals("512 B", AutoUpdatesCore.sizeLabel(512))
        assertEquals("2 KB", AutoUpdatesCore.sizeLabel(2_048))
        assertEquals("3 MB", AutoUpdatesCore.sizeLabel(3L shl 20))
        assertEquals("1.5 GB", AutoUpdatesCore.sizeLabel((3L shl 30) / 2))
    }
}
