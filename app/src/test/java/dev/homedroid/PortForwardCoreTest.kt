package dev.homedroid

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress

class PortForwardCoreTest {
    private fun rule(vararg kv: Pair<String, Any>) = JSONObject(mapOf<String, Any>(
        "name" to "NAS", "listenPort" to 12345, "host" to "192.168.2.2", "port" to 224, "protocol" to "tcp",
    ) + kv)

    private fun parse(vararg kv: Pair<String, Any>, reserved: Set<Int> = emptySet()) = PortForwardCore.parseRule(rule(*kv), "id1", reserved)

    @Test fun acceptsTheIssueExample() {
        val r = parse().getOrThrow()
        assertEquals(12345, r.listenPort); assertEquals("192.168.2.2", r.host); assertEquals(224, r.port)
        assertEquals("all", r.bind); assertTrue(r.enabled); assertTrue(r.tcp); assertFalse(r.udp)
    }

    @Test fun listenPortRange() {
        assertTrue(parse("listenPort" to 1023).isFailure)
        assertTrue(parse("listenPort" to 80).isFailure)
        assertTrue(parse("listenPort" to 65536).isFailure)
        assertTrue(parse("listenPort" to 1024).isSuccess)
        assertTrue(parse("listenPort" to 65535).isSuccess)
        assertTrue(parse("listenPort" to "abc").isFailure)
        assertEquals(2000, parse("listenPort" to " 2000 ").getOrThrow().listenPort)
    }

    @Test fun homedroidAndModulePortsAreReserved() {
        for (p in listOf(8800, 8801, 8080, 8022, 8090, 8282, 1053)) assertTrue("$p", parse("listenPort" to p).isFailure)
        assertTrue(parse("listenPort" to 8096, reserved = setOf(8096)).isFailure)
        assertTrue(parse("listenPort" to 8097, reserved = setOf(8096)).isSuccess)
    }

    @Test fun destinationPortRange() {
        assertTrue(parse("port" to 0).isFailure)
        assertTrue(parse("port" to 65536).isFailure)
        assertTrue(parse("port" to 1).isSuccess)
    }

    @Test fun privateDestinationsAllowed() {
        for (h in listOf("10.1.2.3", "172.16.0.1", "172.31.255.255", "192.168.2.2", "169.254.1.1", "100.64.0.1", "100.127.255.254", "fd12::1", "fc00::5", "fe80::1", "::ffff:192.168.1.5")) {
            assertTrue(h, PortForwardCore.cleanHost(h).isSuccess)
        }
        assertEquals("192.168.1.5", PortForwardCore.cleanHost("::ffff:192.168.1.5").getOrThrow())
        assertEquals("fd12::1", PortForwardCore.cleanHost("[fd12::1]").getOrThrow())
    }

    @Test fun publicAndLoopbackDestinationsRefused() {
        for (h in listOf("8.8.8.8", "1.1.1.1", "172.32.0.1", "172.15.0.1", "100.128.0.1", "100.63.255.255", "192.169.0.1", "0.0.0.0", "255.255.255.255",
            "224.0.0.1", "2001:db8::1", "::", "::1", "127.0.0.1", "127.255.255.254", "::ffff:127.0.0.1", "::ffff:8.8.8.8", "localhost", "LOCALHOST.", "foo.localhost")) {
            assertTrue(h, PortForwardCore.cleanHost(h).isFailure)
        }
    }

    @Test fun malformedHostsRefused() {
        for (h in listOf("", "  ", "1.2.3", "999.1.1.1", "192.168.1.1.1", "a b", "-bad.example", "bad-.example", "a..b", "fe80::1%wlan0", "http://nas", "nas/x", "nas:80")) {
            assertTrue("'$h'", PortForwardCore.cleanHost(h).isFailure)
        }
    }

    @Test fun hostnamesAreNormalized() {
        assertEquals("nas.local", PortForwardCore.cleanHost(" NAS.Local. ").getOrThrow())
        assertEquals("my-nas", PortForwardCore.cleanHost("my-nas").getOrThrow())
    }

    @Test fun hostnameResolutionIsFilteredAtConnectTime() {
        fun ip(s: String) = InetAddress.getByName(s)
        val own = listOf(FirewallCore.parseIp("192.168.1.50")!!)
        assertTrue(PortForwardCore.usableDestinations(listOf(ip("127.0.0.1")), own).isEmpty())
        assertTrue(PortForwardCore.usableDestinations(listOf(ip("8.8.8.8")), own).isEmpty())
        assertTrue(PortForwardCore.usableDestinations(listOf(ip("192.168.1.50")), own).isEmpty())
        assertTrue(PortForwardCore.usableDestinations(listOf(ip("::1")), own).isEmpty())
        assertEquals(listOf(ip("192.168.1.9")), PortForwardCore.usableDestinations(listOf(ip("127.0.0.1"), ip("192.168.1.9"), ip("8.8.8.8")), own))
    }

    @Test fun protocolAndBind() {
        for (p in listOf("tcp", "udp", "both")) assertTrue(parse("protocol" to p).isSuccess)
        assertTrue(parse("protocol" to "sctp").isFailure)
        for (b in listOf("all", "localhost", "tailscale")) assertTrue(parse("bind" to b).isSuccess)
        assertTrue(parse("bind" to "wlan0").isFailure)
        val both = parse("protocol" to "both").getOrThrow()
        assertTrue(both.tcp && both.udp)
    }

    @Test fun nameIsCleanedAndDefaulted() {
        assertEquals("192.168.2.2:224", parse("name" to "  ").getOrThrow().name)
        assertEquals(PortForwardCore.MAX_NAME, parse("name" to "x".repeat(100)).getOrThrow().name.length)
        assertEquals("ab", parse("name" to "a\u0000b").getOrThrow().name)
    }

    @Test fun duplicateListenPortsPerProtocol() {
        var ids = 0
        fun add(cur: List<PortForwardCore.Rule>, o: JSONObject) = PortForwardCore.upsert(cur, o, emptySet()) { "n${ids++}" }
        val a = add(emptyList(), rule()).getOrThrow()
        assertTrue(add(a, rule("host" to "192.168.2.3")).isFailure)
        assertTrue(add(a, rule("protocol" to "both")).isFailure)
        val b = add(a, rule("protocol" to "udp")).getOrThrow()
        assertEquals(2, b.size)
        assertTrue(add(b, rule("protocol" to "both")).isFailure)
        assertTrue(add(b, rule("listenPort" to 12346, "protocol" to "both")).isSuccess)
    }

    @Test fun editingARuleReplacesIt() {
        var n = 0
        val a = PortForwardCore.upsert(emptyList(), rule(), emptySet()) { "id${n++}" }.getOrThrow()
        val edited = PortForwardCore.upsert(a, rule("id" to a[0].id, "port" to 99, "enabled" to false), emptySet()) { "x" }.getOrThrow()
        assertEquals(1, edited.size); assertEquals(99, edited[0].port); assertFalse(edited[0].enabled); assertEquals(a[0].id, edited[0].id)
        assertTrue(PortForwardCore.upsert(a, rule("id" to "nope"), emptySet()) { "x" }.isFailure)
    }

    @Test fun atMost32Rules() {
        var rules = emptyList<PortForwardCore.Rule>()
        for (i in 0 until PortForwardCore.MAX_RULES) rules = PortForwardCore.upsert(rules, rule("listenPort" to 20000 + i), emptySet()) { "id$i" }.getOrThrow()
        assertEquals(32, rules.size)
        assertTrue(PortForwardCore.upsert(rules, rule("listenPort" to 30000), emptySet()) { "more" }.isFailure)
        assertTrue(PortForwardCore.upsert(rules, rule("id" to "id0", "listenPort" to 20000, "port" to 5), emptySet()) { "x" }.isSuccess)
    }

    @Test fun tailscaleAddressPicksCgnatIpv4() {
        fun b(s: String) = FirewallCore.parseIp(s)!!
        assertArrayEquals(b("100.101.102.103"), PortForwardCore.tailscaleAddress(listOf("wlan0" to b("192.168.1.2"), "tailscale0" to b("fd7a::1"), "tailscale0" to b("100.101.102.103"))))
        assertArrayEquals(b("100.90.0.4"), PortForwardCore.tailscaleAddress(listOf("tun0" to b("100.90.0.4"))))
        assertNull(PortForwardCore.tailscaleAddress(listOf("wlan0" to b("192.168.1.2"), "tailscale0" to b("100.128.0.1"))))
        // Carrier-grade NAT on the mobile-data interface is not Tailscale.
        assertNull(PortForwardCore.tailscaleAddress(listOf("rmnet_data0" to b("100.72.1.9"), "ccmni1" to b("100.80.0.2"))))
    }

    @Test fun fileRoundTripAndTolerantLoad() {
        val a = parse().getOrThrow()
        val b = parse("listenPort" to 12346, "protocol" to "udp", "bind" to "localhost", "enabled" to false).getOrThrow().copy(id = "id2")
        assertEquals(listOf(a, b), PortForwardCore.load(PortForwardCore.toFile(listOf(a, b))))
        assertTrue(PortForwardCore.load("").isEmpty())
        assertTrue(PortForwardCore.load("[1,2]").isEmpty())
        assertTrue(PortForwardCore.load("{\"rules\": [1, {\"id\": \"x\"}, {\"id\": \"y\", \"listenPort\": 12345, \"host\": \"8.8.8.8\", \"port\": 1}]}").isEmpty())
        val dup = PortForwardCore.toFile(listOf(a, a.copy(id = "other")))
        assertEquals(1, PortForwardCore.load(dup).size)
    }

    @Test fun diffRestartsOnlyChangedRules() {
        val a = parse().getOrThrow()
        val b = parse("listenPort" to 12346).getOrThrow().copy(id = "id2")
        val running = mapOf(a.id to a, b.id to b)
        assertEquals(emptyList<String>() to emptyList<PortForwardCore.Rule>(), PortForwardCore.diff(running, listOf(a.copy(name = "renamed"), b)))
        val changed = b.copy(port = 1)
        assertEquals(listOf(b.id) to listOf(changed), PortForwardCore.diff(running, listOf(a, changed)))
        assertEquals(listOf(a.id) to emptyList<PortForwardCore.Rule>(), PortForwardCore.diff(running, listOf(a.copy(enabled = false), b)))
        assertEquals(listOf(b.id) to emptyList<PortForwardCore.Rule>(), PortForwardCore.diff(running, listOf(a)))
        val c = a.copy(id = "id3", listenPort = 12400)
        assertEquals(emptyList<String>() to listOf(c), PortForwardCore.diff(running, listOf(a, b, c)))
        assertEquals(emptyList<String>() to listOf(a), PortForwardCore.diff(emptyMap(), listOf(a)))
    }

    @Test fun firewallJudgesClientsByWebAndEverythingRules() {
        fun rules(json: String) = FirewallCore.rules(JSONObject(json)).getOrThrow()
        val outside = FirewallCore.parseIp("203.0.113.9")
        val lan = FirewallCore.parseIp("192.168.4.4")
        val web = rules("""{"rules":[{"action":"allow","cidr":"192.168.0.0/16","scope":"web"}]}""")
        assertFalse(FirewallCore.allows(web, PortForwardCore.FIREWALL_SCOPE, outside))
        assertTrue(FirewallCore.allows(web, PortForwardCore.FIREWALL_SCOPE, lan))
        val all = rules("""{"rules":[{"action":"deny","cidr":"192.168.4.0/24","scope":"all"}]}""")
        assertFalse(FirewallCore.allows(all, PortForwardCore.FIREWALL_SCOPE, lan))
        // Dashboard-only rules say nothing about forwarded ports.
        val dash = rules("""{"rules":[{"action":"allow","cidr":"10.0.0.0/8","scope":"dashboard"}]}""")
        assertTrue(FirewallCore.allows(dash, PortForwardCore.FIREWALL_SCOPE, outside))
    }
}
