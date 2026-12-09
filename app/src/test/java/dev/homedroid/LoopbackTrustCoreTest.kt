package dev.homedroid

import org.junit.Assert.*
import org.junit.Test

class LoopbackTrustCoreTest {
    private val secret = "a".repeat(64)

    @Test fun panelNeedsLoopbackAndTheSecret() {
        for (a in listOf("127.0.0.1", "::1", "0:0:0:0:0:0:0:1", "::ffff:127.0.0.1"))
            assertTrue(a, LoopbackTrustCore.isPanel(a, secret, secret))
        assertFalse(LoopbackTrustCore.isPanel("127.0.0.1", null, secret))
        assertFalse(LoopbackTrustCore.isPanel("127.0.0.1", "", secret))
        assertFalse(LoopbackTrustCore.isPanel("127.0.0.1", "b".repeat(64), secret))
        assertFalse(LoopbackTrustCore.isPanel("127.0.0.1", secret + "x", secret))
        assertFalse(LoopbackTrustCore.isPanel("192.168.1.9", secret, secret))
        assertFalse(LoopbackTrustCore.isPanel("100.64.0.2", secret, secret))
    }

    @Test fun secretIsRandomHex() {
        assertTrue(Regex("[0-9a-f]{64}").matches(LoopbackTrustCore.panelSecret))
        val c = LoopbackTrustCore.panelCookie()
        assertTrue(c.startsWith("homedroid_panel=${LoopbackTrustCore.panelSecret};"))
        assertTrue("HttpOnly" in c && "SameSite=Strict" in c)
    }

    @Test fun requestIgnoresCfConnectingIpAndRecognisesThePanelCookie() {
        fun req(remote: String, vararg h: Pair<String, String>) =
            Request("GET", "/", emptyMap(), mapOf(*h), java.io.ByteArrayInputStream(ByteArray(0)), 0, remote)
        assertEquals("127.0.0.1", req("127.0.0.1", "cf-connecting-ip" to "203.0.113.9").client)
        assertEquals("127.0.0.1", req("127.0.0.1", "cf-connecting-ip" to "203.0.113.10").client)
        assertEquals("192.168.1.4", req("192.168.1.4", "cf-connecting-ip" to "203.0.113.9").client)
        val cookie = "x=1; ${LoopbackTrustCore.PANEL_COOKIE}=${LoopbackTrustCore.panelSecret}"
        val panel = req("127.0.0.1", "cookie" to cookie)
        assertTrue(panel.panel)
        assertEquals("panel", panel.client)
        assertFalse(req("127.0.0.1", "cookie" to "${LoopbackTrustCore.PANEL_COOKIE}=nope").panel)
        assertFalse(req("10.0.0.2", "cookie" to cookie).panel)
    }
}
