package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RootRepeaterRoutingCoreTest {
    private fun fixture(name: String) = javaClass.classLoader!!.getResource("root-net/$name")!!.readText()
    private val routes get() = fixture("ip-route-show-table-all.txt")
    private val rules get() = fixture("ip-rule.txt")
    private val wlan = RootRepeaterRoutingCore.Upstream("wlan0", "wlan0", "192.168.10.1")

    @Test fun findsTheWifiTableFromARealPhone() {
        // Captured on a Galaxy S9+ running Android 15 (Wi-Fi connected, no mobile data).
        val defaults = RootRepeaterRoutingCore.defaultRoutes(routes)
        assertEquals(listOf("dummy0", "wlan0"), defaults.map { it.iface })
        assertEquals(wlan, RootRepeaterRoutingCore.upstream(routes, rules, "p2p-wlan0-0"))
        assertEquals("wlan0", RootRepeaterRoutingCore.tableFromRules(rules, "wlan0"))
        assertNull(RootRepeaterRoutingCore.tableFromRules(rules, "rmnet0"))
    }

    @Test fun prefersWifiOverMobileDataAndSkipsTheGroup() {
        val r = """
            default dev rmnet1 table 1018 proto static scope link
            default via 10.9.8.1 dev tun0 table 1020 proto static
            default via 192.168.10.1 dev wlan0 table 1017 proto static
            default via 192.168.49.9 dev p2p-wlan0-0 table 1030 proto static
        """.trimIndent()
        assertEquals(RootRepeaterRoutingCore.Upstream("wlan0", "1017", "192.168.10.1"), RootRepeaterRoutingCore.upstream(r, "", "p2p-wlan0-0"))
        val mobile = "default dev rmnet1 table 1018 proto static scope link\ndefault dev dummy0 table dummy0 proto static scope link\n"
        assertEquals(RootRepeaterRoutingCore.Upstream("rmnet1", "1018", null), RootRepeaterRoutingCore.upstream(mobile, "", "p2p0"))
    }

    @Test fun noNetworkMeansNoUpstream() {
        assertNull(RootRepeaterRoutingCore.upstream("default dev dummy0 table dummy0 proto static scope link\n", rules, "p2p0"))
        assertNull(RootRepeaterRoutingCore.upstream("", "", "p2p0"))
        assertNull(RootRepeaterRoutingCore.upstream("unreachable default dev lo proto kernel metric 4294967295 error -101\n", "", "p2p0"))
    }

    @Test fun mainTableFallsBackToTheRuleThenMain() {
        val r = "default via 192.168.1.1 dev wlan0 proto static\n"
        assertEquals("wlan0", RootRepeaterRoutingCore.upstream(r, "17000:\tfrom all iif lo oif wlan0 lookup wlan0 \n", "p2p0")!!.table)
        assertEquals("main", RootRepeaterRoutingCore.upstream(r, "", "p2p0")!!.table)
    }

    @Test fun dnsTargetOrder() {
        val dns = listOf("198.51.100.8")
        assertEquals(RootRepeaterRoutingCore.Dns("192.168.49.1", 1053), RootRepeaterRoutingCore.dnsTarget(true, "192.168.49.1", wlan, dns))
        assertEquals("192.168.10.1", RootRepeaterRoutingCore.dnsTarget(false, "192.168.49.1", wlan, dns)!!.target)
        assertEquals("198.51.100.8", RootRepeaterRoutingCore.dnsTarget(false, "192.168.49.1", wlan.copy(gateway = null), dns)!!.target)
        assertEquals("192.168.49.1:1053", RootRepeaterRoutingCore.dnsTarget(true, "192.168.49.1", wlan, emptyList())!!.target)
        assertNull(RootRepeaterRoutingCore.dnsTarget(false, "192.168.49.1", wlan.copy(gateway = null), emptyList()))
    }

    @Test fun probeOutputIsParsed() {
        val props = fixture("getprop-dns.txt").lines().filter { it.startsWith("[net.dns") }.joinToString("\n") { it.substringAfter(": [").removeSuffix("]") }
        val out = "@@rule\n${rules}@@route\n${routes}@@forward\n0\n@@dns\n$props\n\n@@check\nmissing\n@@end\n"
        val p = RootRepeaterRoutingCore.parseProbe(out)
        assertEquals(false, p.forwarding); assertFalse(p.rulesInPlace)
        assertEquals(listOf("198.51.100.8", "198.51.100.4"), p.dns)
        assertEquals(wlan, RootRepeaterRoutingCore.upstream(p.routes, p.rules, "p2p-wlan0-0"))
        assertTrue(RootRepeaterRoutingCore.parseProbe("@@forward\n1\n@@check\nok\n@@end\n").let { it.forwarding == true && it.rulesInPlace })
        assertNull(RootRepeaterRoutingCore.parseProbe("garbage").forwarding)
        assertTrue(RootRepeaterRoutingCore.probeScript().contains("@@end"))
    }

    @Test fun planValidatesNames() {
        assertEquals("192.168.49.0/24", RootRepeaterRoutingCore.subnetOf("192.168.49.1"))
        assertNull(RootRepeaterRoutingCore.subnetOf("192.168.49.1; reboot"))
        assertNotNull(RootRepeaterRoutingCore.plan("p2p-wlan0-0", "192.168.49.1", wlan, null, false))
        assertNull(RootRepeaterRoutingCore.plan("p2p0; reboot", "192.168.49.1", wlan, null, false))
        assertNull(RootRepeaterRoutingCore.plan("p2p0", "nope", wlan, null, false))
        assertNull(RootRepeaterRoutingCore.plan("p2p0", "192.168.49.1", wlan.copy(iface = "wlan0 -j ACCEPT"), null, false))
    }

    private fun plan(dns: RootRepeaterRoutingCore.Dns?, lan: Boolean = false) = RootRepeaterRoutingCore.plan("p2p-wlan0-0", "192.168.49.1", wlan, dns, lan)!!

    @Test fun applyScriptRoutesAndMasquerades() {
        val s = RootRepeaterRoutingCore.applyScript(plan(RootRepeaterRoutingCore.Dns("192.168.10.1", null)), "/data/user/0/dev.homedroid/files/flag")
        assertTrue(s.contains("echo 1 > /proc/sys/net/ipv4/ip_forward; rm -f '/data/user/0/dev.homedroid/files/flag'; ( set -C; : > '/data/user/0/dev.homedroid/files/flag' )"))
        assertTrue(s.contains("-A HD_RPT_POST -s 192.168.49.0/24 -o 'wlan0' -j MASQUERADE"))
        assertTrue(s.contains("-A HD_RPT_FWD -i 'p2p-wlan0-0' -o 'wlan0' -j ACCEPT"))
        assertTrue(s.contains("-A HD_RPT_FWD -i 'wlan0' -o 'p2p-wlan0-0' -m state --state ESTABLISHED,RELATED -j ACCEPT"))
        assertTrue(s.contains("-C FORWARD -j HD_RPT_FWD 2>/dev/null || iptables -w -I FORWARD 1 -j HD_RPT_FWD"))
        assertTrue(s.contains("ip rule add pref 12970 iif 'p2p-wlan0-0' lookup wlan0"))
        assertTrue(s.contains("ip rule add pref 12971 to 192.168.49.0/24 lookup main"))
        assertTrue(s.contains("-i 'p2p-wlan0-0' -d 192.168.49.1 -p udp --dport 53 -j DNAT --to-destination 192.168.10.1"))
        assertTrue(s.contains("-p tcp --dport 53 -j DNAT --to-destination 192.168.10.1"))
        // the home network is blocked unless allowed, but the router's DNS still works
        assertTrue(s.indexOf("-d 192.168.10.1 -p udp --dport 53 -j ACCEPT") in 0 until s.indexOf("-j DROP"))
        assertFalse(s.contains("tetherctrl"))
        // running it twice: chains are flushed and refilled, our rules are deleted before added
        assertTrue(s.contains("-F ")); assertTrue(s.contains("while ip rule del pref 12970"))
    }

    @Test fun applyScriptVariants() {
        val adguard = RootRepeaterRoutingCore.applyScript(plan(RootRepeaterRoutingCore.Dns("192.168.49.1", 1053), lan = true), "/m")
        assertTrue(adguard.contains("--to-destination 192.168.49.1:1053"))
        assertFalse(adguard.contains("-j DROP")); assertFalse(adguard.contains("--dport 1053 -j ACCEPT"))
        val none = RootRepeaterRoutingCore.applyScript(plan(null), "/m")
        assertFalse(none.contains("DNAT"))
        assertTrue(none.contains("-j DROP"))
    }

    @Test fun revertScriptUndoesEverything() {
        val s = RootRepeaterRoutingCore.revertScript("/m")
        for (c in listOf("HD_RPT_PRE", "HD_RPT_POST", "HD_RPT_FWD")) assertTrue(c, s.contains(c))
        assertTrue(s.contains("-X ")); assertTrue(s.contains("-D ")); assertTrue(s.contains("ip rule del pref 12970")); assertTrue(s.contains("ip rule del pref 12971"))
        // forwarding goes back to 0 only if our marker exists
        assertTrue(s.contains("if [ -e '/m' ]; then echo 0 > /proc/sys/net/ipv4/ip_forward; rm -f '/m'; fi"))
        assertTrue(s.trim().endsWith("exit 0"))
    }

    @Test fun statusJson() {
        assertEquals("waiting", RootRepeaterRoutingCore.statusJson("waiting", null).getString("state"))
        val j = RootRepeaterRoutingCore.statusJson("routing", plan(RootRepeaterRoutingCore.Dns("192.168.10.1", null)))
        assertEquals("wlan0", j.getString("upstream")); assertEquals("p2p-wlan0-0", j.getString("group")); assertEquals("192.168.10.1", j.getString("dns"))
    }

    @Test fun markerNeverFollowsASymlinkPlantedByTheApp() {
        val dir = java.nio.file.Files.createTempDirectory("hd-marker").toFile()
        try {
            val victim = java.io.File(dir, "victim").apply { writeText("keep me") }
            val marker = java.io.File(dir, "marker")
            java.nio.file.Files.createSymbolicLink(marker.toPath(), victim.toPath())
            val p = ProcessBuilder("/bin/sh", "-c", RootRepeaterRoutingCore.markerCreate(marker.path)).redirectErrorStream(true).start()
            p.inputStream.readBytes(); assertEquals(0, p.waitFor())
            assertEquals("keep me", victim.readText())
            assertFalse(java.nio.file.Files.isSymbolicLink(marker.toPath()))
            assertTrue(marker.isFile)
        } finally { dir.deleteRecursively() }
    }
}
