package dev.homedroid

import org.junit.Assert.*
import org.junit.Test

class TailscaleLoginCoreTest {
    private fun ok(raw: String, expected: String) = assertEquals(raw, expected, TailscaleLoginCore.normalize(raw))
    private fun bad(raw: String) = assertNull(raw, TailscaleLoginCore.normalize(raw))

    @Test fun emptyMeansTailscalesOwnServer() {
        ok("", ""); ok("   ", "")
    }

    @Test fun acceptsHttpsWithAHost() {
        ok("https://headscale.example.com", "https://headscale.example.com")
        ok("  https://headscale.example.com/  ", "https://headscale.example.com")
        ok("HTTPS://Headscale.Example.COM:8443", "https://headscale.example.com:8443")
        ok("https://hs.example.com/control/", "https://hs.example.com/control")
        ok("https://192.168.1.5:443", "https://192.168.1.5:443")
        ok("https://[2001:db8::1]:8080", "https://[2001:db8::1]:8080")
    }

    @Test fun rejectsOtherSchemesAndMissingHosts() {
        bad("http://headscale.example.com"); bad("headscale.example.com"); bad("ftp://x.example.com")
        bad("https://"); bad("https:///path"); bad("https://:443"); bad("https:headscale.example.com")
        bad("javascript:alert(1)"); bad("//headscale.example.com")
    }

    @Test fun rejectsCredentialsQueryAndFragment() {
        bad("https://user@headscale.example.com"); bad("https://user:pass@headscale.example.com")
        bad("https://@headscale.example.com")
        bad("https://headscale.example.com?x=1"); bad("https://headscale.example.com/?"); bad("https://headscale.example.com/a?k=v")
        bad("https://headscale.example.com#frag"); bad("https://headscale.example.com/#")
    }

    @Test fun rejectsBadPortsWhitespaceAndOddCharacters() {
        bad("https://headscale.example.com:0"); bad("https://headscale.example.com:99999"); bad("https://headscale.example.com:")
        bad("https://head scale.example.com"); bad("https://headscale.example.com/a b"); bad("https://headscale.example.com\n--reset")
        bad("https://headscale.example.com/\u0000"); bad("https://headscale.example.com\\evil"); bad("https://héadscale.example.com")
        bad("https://headscale.example.com --auth-key=x")
    }

    @Test fun limitsLengthTo255() {
        val prefix = "https://"
        val host = "a".repeat(MAX - prefix.length - ".com".length) + ".com"
        assertEquals(MAX, (prefix + host).length)
        ok(prefix + host, prefix + host)
        bad(prefix + "a" + host)
    }

    @Test fun logsOutOnlyWhenTheServerChangedWhileSignedIn() {
        assertFalse(TailscaleLoginCore.logoutFirst("", "", "Running"))
        assertFalse(TailscaleLoginCore.logoutFirst("https://a.example", "https://a.example", "Running"))
        for (state in listOf("Running", "Starting", "NeedsMachineAuth")) {
            assertTrue(TailscaleLoginCore.logoutFirst("", "https://hs.example", state))
            assertTrue(TailscaleLoginCore.logoutFirst("https://hs.example", "", state))
            assertTrue(TailscaleLoginCore.logoutFirst("https://a.example", "https://b.example", state))
        }
        for (state in listOf("NeedsLogin", "NoState", "Stopped", "")) assertFalse(TailscaleLoginCore.logoutFirst("", "https://hs.example", state))
    }

    private companion object { const val MAX = TailscaleLoginCore.MAX_LENGTH }
}
