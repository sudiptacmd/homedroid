package dev.homedroid

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RootPortsCoreTest {
    private val all = RootPortsCore.Targets(web = 8080, https = 8443, dns = 1053)

    @Test fun defaultsHaveHttpAndHttpsWhenTheListenerExists() {
        val d = RootPortsCore.defaults()
        assertTrue(d.http); assertFalse(d.dns)
        // The dashboard runs its HTTPS listener on HttpsGateway.PORT, so 443 is mapped by default.
        assertEquals(HttpsGateway.PORT, RootPortsCore.HTTPS_LISTEN_PORT); assertTrue(d.https)
        assertEquals(d, RootPortsCore.parse(JSONObject()))
    }

    @Test fun parseIgnoresOddValues() {
        val s = RootPortsCore.parse(JSONObject("""{"http":"yes","dns":true,"https":null}"""))
        assertEquals(RootPortsCore.Settings(http = true, https = true, dns = true), s)
    }

    @Test fun upgradeTurnsSavedHttpsOffOnOnce() {
        assertEquals(RootPortsCore.Settings(true, true, false), RootPortsCore.parse(RootPortsCore.enableHttpsOnUpgrade(JSONObject("""{"http":true,"https":false,"dns":false}"""))!!))
        assertEquals(null, RootPortsCore.enableHttpsOnUpgrade(JSONObject("""{"http":true,"https":true,"dns":true}""")))
        assertEquals(null, RootPortsCore.enableHttpsOnUpgrade(JSONObject()))
        val live = all.copy(https = RootPortsCore.HTTPS_LISTEN_PORT)
        assertTrue(RootPortsCore.mapsHttps(RootPortsCore.plan(RootPortsCore.Settings(true, true, false), live).mappings))
        assertFalse(RootPortsCore.mapsHttps(RootPortsCore.plan(RootPortsCore.Settings(true, false, false), live).mappings))
    }

    @Test fun validateMergesAndRejects() {
        val next = RootPortsCore.validate(JSONObject("""{"dns":true}"""), JSONObject("""{"http":false}"""))
        assertEquals(false, next.getBoolean("http")); assertEquals(true, next.getBoolean("dns")); assertEquals(true, next.getBoolean("https"))
        for (bad in listOf("""{"dns":"true"}""", """{"port":80}""", """{"http":1}""")) {
            try { RootPortsCore.validate(JSONObject(bad), JSONObject()); fail(bad) } catch (e: RootCore.Invalid) { assertEquals("invalid", e.code) }
        }
    }

    @Test fun planMapsOnlyWhatIsEnabledAndListening() {
        val p = RootPortsCore.plan(RootPortsCore.Settings(true, true, true), all)
        assertEquals(listOf(
            RootPortsCore.Mapping("tcp", 80, 8080), RootPortsCore.Mapping("tcp", 443, 8443),
            RootPortsCore.Mapping("udp", 53, 1053), RootPortsCore.Mapping("tcp", 53, 1053)), p.mappings)
        assertTrue(p.skipped.isEmpty())
        assertTrue(RootPortsCore.plan(RootPortsCore.Settings(false, false, false), all).mappings.isEmpty())
    }

    @Test fun planSkipsMissingTargets() {
        val p = RootPortsCore.plan(RootPortsCore.Settings(true, true, true), RootPortsCore.Targets(web = null, https = null, dns = null))
        assertTrue(p.mappings.isEmpty())
        assertEquals(listOf("http" to "web_off", "https" to "no_https", "dns" to "dns_off"), p.skipped.map { it.key to it.reason })
        assertTrue(RootPortsCore.skippedText(p.skipped).contains("AdGuard"))
        val dnsOnly = RootPortsCore.plan(RootPortsCore.Settings(true, false, true), RootPortsCore.Targets(8080, null, null))
        assertEquals(listOf(RootPortsCore.Mapping("tcp", 80, 8080)), dnsOnly.mappings)
        assertEquals(listOf("dns"), dnsOnly.skipped.map { it.key })
    }

    @Test fun applyScriptBuildsOwnChainsOnly() {
        val maps = RootPortsCore.plan(RootPortsCore.Settings(true, false, true), all).mappings
        val s = RootPortsCore.applyScript(maps)
        for (bin in listOf("iptables", "ip6tables")) assertTrue(s.contains("t=\"$bin -w -t nat\""))
        assertTrue(s.contains("-N HD_PORTS")); assertTrue(s.contains("-F HD_PORTS"))
        // One jump from PREROUTING, only when it is missing.
        assertTrue(s.contains("\$t -C PREROUTING -j HD_PORTS 2>/dev/null || \$t -I PREROUTING 1 -j HD_PORTS"))
        assertTrue(s.contains("-s ${RootPortsCore.SOURCES_V4} \$L -p tcp --dport 80 -j REDIRECT --to-ports 8080"))
        // Only traffic addressed to the phone is redirected, never traffic it forwards for someone else.
        assertEquals(Regex("-j REDIRECT").findAll(s).count(), Regex("\\\$L -p").findAll(s).count())
        assertTrue(s.contains("-m addrtype --dst-type LOCAL -j RETURN"))
        assertTrue(s.contains("-p udp --dport 53 -j REDIRECT --to-ports 1053"))
        assertTrue(s.contains("-p tcp --dport 53 -j REDIRECT --to-ports 1053"))
        assertFalse(s.contains("--dport 443"))
        // iptables takes one -i per rule: exclusions are RETURNs at the top of the chain, before any REDIRECT.
        assertFalse(s.contains("! -i"))
        for (i in listOf("lo", "tailscale0", "p2p+", "rndis+", "ap+")) assertTrue(i, s.contains("-A HD_PORTS -i $i -j RETURN"))
        assertTrue(s.indexOf("-i p2p+ -j RETURN") < s.indexOf("-j REDIRECT"))
        assertTrue(s.contains("-s ${RootPortsCore.SOURCES_V4}")); assertTrue(s.contains("-s ${RootPortsCore.SOURCES_V6}"))
        // Never touches Android's chains, and doesn't depend on the phone's addresses (they change; addrtype is often missing).
        assertFalse(s.contains("tetherctrl")); assertFalse(s.contains("oem_"))
        assertFalse(s.contains(" -d "))
        assertEquals(2 * maps.size, Regex("-j REDIRECT").findAll(s).count())
        // IPv6 failing must not fail the script, IPv4 failing must.
        assertTrue(s.contains("[ \"\$r\" = 0 ] || exit 1")); assertTrue(s.contains("ip6tables: IPv6 NAT is not available"))
    }

    @Test fun revertAndCheckScripts() {
        val r = RootPortsCore.revertScript()
        for (bin in listOf("iptables", "ip6tables")) assertTrue(r.contains("t='$bin -w -t nat'"))
        assertTrue(r.contains("-D PREROUTING -j HD_PORTS")); assertTrue(r.contains("-X HD_PORTS")); assertTrue(r.trim().endsWith("exit 0"))
        val c = RootPortsCore.checkScript(3)
        assertTrue(c.contains("= ${1 + RootPortsCore.EXCLUDED_INTERFACES.size + 3 * 4} ]")); assertTrue(c.contains("-C PREROUTING -j HD_PORTS"))
    }

    @Test fun statusListsMappings() {
        val plan = RootPortsCore.plan(RootPortsCore.Settings(true, false, true), RootPortsCore.Targets(8080, null, null))
        val j = RootPortsCore.statusJson(plan)
        assertEquals(true, j.getBoolean("applied"))
        assertEquals(80, j.getJSONArray("mappings").getJSONObject(0).getInt("from"))
        assertEquals("dns", j.getJSONArray("skipped").getJSONObject(0).getString("key"))
        assertFalse(RootPortsCore.statusJson(null).getBoolean("applied"))
        assertNotNull(RootPortsCore.statusJson(null).getJSONArray("mappings"))
    }
}
