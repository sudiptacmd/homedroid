package dev.homedroid

import org.junit.Assert.*
import org.junit.Test

class NetBirdCoreTest {
    @Test fun hostnameFollowsDnsLabelRules() {
        assertNull(NetBirdCore.hostnameError("homedroid"))
        assertNull(NetBirdCore.hostnameError("phone-2"))
        assertNotNull(NetBirdCore.hostnameError(""))
        assertNotNull(NetBirdCore.hostnameError("-phone"))
        assertNotNull(NetBirdCore.hostnameError("My Phone"))
        assertNotNull(NetBirdCore.hostnameError("a".repeat(64)))
    }

    @Test fun managementUrlIsEmptyOrHttps() {
        assertNull(NetBirdCore.managementUrlError(""))
        assertNull(NetBirdCore.managementUrlError("https://netbird.example.com"))
        assertNull(NetBirdCore.managementUrlError("https://netbird.example.com:33073"))
        assertNotNull(NetBirdCore.managementUrlError("http://netbird.example.com"))
        assertNotNull(NetBirdCore.managementUrlError("https://"))
        assertNotNull(NetBirdCore.managementUrlError("https://user:pass@netbird.example.com"))
        assertNotNull(NetBirdCore.managementUrlError("netbird.example.com"))
        assertNotNull(NetBirdCore.managementUrlError("https://bad host"))
    }

    @Test fun commandAddsOnlyTheOptionsInUse() {
        assertEquals(
            listOf("/lib/libnetbirdd.so", "--statedir=/d", "--socket=/d/s", "--hostname=homedroid"),
            NetBirdCore.command("/lib/libnetbirdd.so", "/d", "/d/s", "homedroid", "", proxy = false),
        )
        assertEquals(
            listOf(
                "/lib/libnetbirdd.so", "--statedir=/d", "--socket=/d/s", "--hostname=phone",
                "--management-url=https://nb.example.com", "--socks5=127.0.0.1:${NetBirdCore.PROXY_PORT}",
            ),
            NetBirdCore.command("/lib/libnetbirdd.so", "/d", "/d/s", "phone", "https://nb.example.com", proxy = true),
        )
    }

    @Test fun portsAreSortedDedupedAndValid() {
        val cmd = NetBirdCore.command("/x", "/d", "/d/s", "h", "", proxy = false, ports = listOf(8800, 8022, 8800, 0, 70000, 8096))
        assertEquals("--ports=8022,8096,8800", cmd.last())
        // No ports means no flag, and netbirdd then opens nothing.
        assertEquals(false, NetBirdCore.command("/x", "/d", "/d/s", "h", "", proxy = false).any { it.startsWith("--ports") })
    }

    @Test fun statusCacheNeverWaitsAndRefreshesOnceWhenStale() {
        var now = 0L
        var fetches = 0
        val pending = mutableListOf<() -> Unit>()
        val cache = NetBirdCore.StatusCache("starting", maxAgeMs = 2000, clock = { now }, run = { pending += it }) {
            fetches++; "running $fetches"
        }
        // The first call answers at once with the initial value and queues one fetch.
        assertEquals("starting", cache.get())
        assertEquals("starting", cache.get())
        assertEquals(1, pending.size)
        pending.removeAt(0)()
        assertEquals("running 1", cache.get())
        // Fresh: no new fetch.
        now = 1500
        cache.get()
        assertEquals(0, pending.size)
        // Stale: the old value is returned while one refresh runs.
        now = 2500
        assertEquals("running 1", cache.get())
        assertEquals("running 1", cache.get())
        assertEquals(1, pending.size)
        pending.removeAt(0)()
        assertEquals("running 2", cache.get())
    }
}
