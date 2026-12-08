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
}
