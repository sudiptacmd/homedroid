package dev.homedroid

import org.junit.Assert.*
import org.junit.Test

class TunnelHealthCoreTest {
    @Test fun normalizeProtocolHandlesValidAndInvalidValues() {
        assertEquals("auto", TunnelHealthCore.normalizeProtocol(null))
        assertEquals("auto", TunnelHealthCore.normalizeProtocol(""))
        assertEquals("auto", TunnelHealthCore.normalizeProtocol("   "))
        assertEquals("auto", TunnelHealthCore.normalizeProtocol("AUTO"))
        assertEquals("quic", TunnelHealthCore.normalizeProtocol(" quic "))
        assertEquals("http2", TunnelHealthCore.normalizeProtocol("HTTP2"))
        assertEquals("auto", TunnelHealthCore.normalizeProtocol("tcp"))
        assertEquals("auto", TunnelHealthCore.normalizeProtocol("http3"))
    }

    @Test fun parseProtocolIsStrictForApiInputs() {
        assertEquals("auto", TunnelHealthCore.parseProtocol("auto"))
        assertEquals("quic", TunnelHealthCore.parseProtocol("QUIC"))
        assertEquals("http2", TunnelHealthCore.parseProtocol(" http2 "))
        assertNull(TunnelHealthCore.parseProtocol(null))
        assertNull(TunnelHealthCore.parseProtocol(123))
        assertNull(TunnelHealthCore.parseProtocol(true))
        assertNull(TunnelHealthCore.parseProtocol(""))
        assertNull(TunnelHealthCore.parseProtocol("udp"))
    }

    @Test fun protocolEnvOnlySetsEnvVarForExplicitProtocols() {
        assertEquals(emptyMap<String, String>(), TunnelHealthCore.protocolEnv("auto"))
        assertEquals(emptyMap<String, String>(), TunnelHealthCore.protocolEnv("invalid"))
        assertEquals(
            mapOf("TUNNEL_TRANSPORT_PROTOCOL" to "quic"),
            TunnelHealthCore.protocolEnv("quic"),
        )
        assertEquals(
            mapOf("TUNNEL_TRANSPORT_PROTOCOL" to "http2"),
            TunnelHealthCore.protocolEnv("HTTP2"),
        )
    }

    @Test fun emptyAndStartupLogsClassifyAsConnecting() {
        assertEquals(
            TunnelHealthCore.EdgeHealth(TunnelHealthCore.State.CONNECTING),
            TunnelHealthCore.inspect(emptyList()),
        )
        assertEquals(
            TunnelHealthCore.EdgeHealth(TunnelHealthCore.State.CONNECTING),
            TunnelHealthCore.inspect(
                listOf(
                    "INF Starting tunnel tunnelID=abc123",
                    "INF Initial protocol quic",
                ),
            ),
        )
    }

    @Test fun registeredConnectionClassifiesConnectedAndCapturesProtocol() {
        val textLog = TunnelHealthCore.inspect(
            listOf(
                "2026-12-26T10:00:00Z INF Registered tunnel connection connIndex=0 connection=aaa event=0 ip=198.41.192.7 location=sin01 protocol=quic",
            ),
        )
        assertEquals(TunnelHealthCore.State.CONNECTED, textLog.state)
        assertNull(textLog.issue)
        assertEquals("quic", textLog.protocol)

        val jsonLog = TunnelHealthCore.inspect(
            listOf(
                """{"level":"info","message":"Registered tunnel connection","connIndex":0,"protocol":"http2"}""",
            ),
        )
        assertEquals(TunnelHealthCore.State.CONNECTED, jsonLog.state)
        assertNull(jsonLog.issue)
        assertEquals("http2", jsonLog.protocol)
    }

    @Test fun detectsQuicTimeoutZeroReplicasAndDnsErrors() {
        val quic = TunnelHealthCore.inspect(
            listOf(
                "INF Registered tunnel connection connIndex=0 protocol=quic",
                """ERR Failed to dial a quic connection error="failed to dial to edge with quic: timeout: no recent network activity"""",
            ),
        )
        assertEquals(TunnelHealthCore.State.DEGRADED, quic.state)
        assertEquals(TunnelHealthCore.Issue.QUIC_TIMEOUT, quic.issue)
        assertEquals("quic", quic.protocol)

        val replicas = TunnelHealthCore.inspect(
            listOf(
                "INF Registered tunnel connection connIndex=0 protocol=http2",
                "WRN Tunnel has 0 active replicas",
            ),
        )
        assertEquals(TunnelHealthCore.State.DEGRADED, replicas.state)
        assertEquals(TunnelHealthCore.Issue.NO_REPLICAS, replicas.issue)

        val dnsRefused = TunnelHealthCore.inspect(
            listOf(
                "ERR Failed to refresh DNS error=\"lookup region1.v2.argotunnel.com on [::1]:53: read udp [::1]:42001->[::1]:53: read: connection refused\"",
            ),
        )
        assertEquals(TunnelHealthCore.State.DEGRADED, dnsRefused.state)
        assertEquals(TunnelHealthCore.Issue.DNS_ERROR, dnsRefused.issue)

        val dnsHost = TunnelHealthCore.inspect(
            listOf(
                "ERR dial tcp: lookup region1.v2.argotunnel.com: no such host",
            ),
        )
        assertEquals(TunnelHealthCore.State.DEGRADED, dnsHost.state)
        assertEquals(TunnelHealthCore.Issue.DNS_ERROR, dnsHost.issue)
    }

    @Test fun originConnectionRefusedDoesNotMarkEdgeDegraded() {
        val health = TunnelHealthCore.inspect(
            listOf(
                "INF Registered tunnel connection connIndex=0 protocol=http2",
                """ERR error="Unable to reach the origin service. The service may be down or it may not be responding to traffic from cloudflared: dial tcp 127.0.0.1:8080: connect: connection refused" originService=http://localhost:8080""",
            ),
        )
        assertEquals(TunnelHealthCore.State.CONNECTED, health.state)
        assertNull(health.issue)
        assertEquals("http2", health.protocol)
    }

    @Test fun recoveryAfterEarlierTimeoutClearsIssue() {
        val health = TunnelHealthCore.inspect(
            listOf(
                """WRN Failed to dial a quic connection error="timeout: no recent network activity"""",
                "ERR lookup region1.v2.argotunnel.com: no such host",
                "INF Registered tunnel connection connIndex=0 connection=bbb protocol=http2",
            ),
        )
        assertEquals(TunnelHealthCore.State.CONNECTED, health.state)
        assertNull(health.issue)
        assertEquals("http2", health.protocol)
    }

    @Test fun restartAndStartBoundariesResetStaleState() {
        val afterRestart = TunnelHealthCore.inspect(
            listOf(
                "INF Registered tunnel connection connIndex=0 protocol=quic",
                "! restart requested",
            ),
        )
        assertEquals(TunnelHealthCore.EdgeHealth(TunnelHealthCore.State.CONNECTING), afterRestart)

        val afterNewStart = TunnelHealthCore.inspect(
            listOf(
                """ERR timeout: no recent network activity""",
                "2026-12-26T10:01:00Z INF Starting tunnel tunnelID=abc123",
            ),
        )
        assertEquals(TunnelHealthCore.EdgeHealth(TunnelHealthCore.State.CONNECTING), afterNewStart)

        val jsonStart = TunnelHealthCore.inspect(
            listOf(
                "ERR lookup region1.v2.argotunnel.com: no such host",
                """{"level":"info","message":"Starting tunnel","tunnelID":"abc123"}""",
            ),
        )
        assertEquals(TunnelHealthCore.EdgeHealth(TunnelHealthCore.State.CONNECTING), jsonStart)
    }

    @Test fun malformedLinesAreIgnoredSafely() {
        val health = TunnelHealthCore.inspect(
            listOf(
                "",
                "   ",
                "{not valid json",
                "\u0000\u0007binary\u001b[31m",
                "\"protocol\":\"",
                "INF Registered tunnel connection connIndex=0 protocol=unknown",
            ),
        )
        assertEquals(TunnelHealthCore.State.CONNECTED, health.state)
        assertNull(health.issue)
        assertNull(health.protocol)
    }

    @Test fun statusCombinesConfigDaemonAndEdgeHealth() {
        val connected = TunnelHealthCore.EdgeHealth(TunnelHealthCore.State.CONNECTED, protocol = "http2")
        val degraded = TunnelHealthCore.EdgeHealth(TunnelHealthCore.State.DEGRADED, TunnelHealthCore.Issue.QUIC_TIMEOUT, "quic")
        val connecting = TunnelHealthCore.EdgeHealth(TunnelHealthCore.State.CONNECTING)

        assertEquals(TunnelHealthCore.Status.OFF, TunnelHealthCore.status(false, false, "running", connected))
        assertEquals(TunnelHealthCore.Status.OFF, TunnelHealthCore.status(true, true, "running", connected))
        assertEquals(TunnelHealthCore.Status.STOPPED, TunnelHealthCore.status(true, false, null, connected))
        assertEquals(TunnelHealthCore.Status.STOPPED, TunnelHealthCore.status(true, false, "stopped", connected))
        assertEquals(TunnelHealthCore.Status.STARTING, TunnelHealthCore.status(true, false, "starting", connecting))
        assertEquals(TunnelHealthCore.Status.DEGRADED, TunnelHealthCore.status(true, false, "backoff", connecting))
        assertEquals(TunnelHealthCore.Status.CONNECTING, TunnelHealthCore.status(true, false, "running", connecting))
        assertEquals(TunnelHealthCore.Status.CONNECTED, TunnelHealthCore.status(true, false, "running", connected))
        assertEquals(TunnelHealthCore.Status.DEGRADED, TunnelHealthCore.status(true, false, "running", degraded))

        val json = degraded.toJson()
        assertEquals("degraded", json.getString("state"))
        assertEquals("quic_timeout", json.getString("issue"))
        assertEquals("quic", json.getString("protocol"))
    }

    @Test fun trackerRetainsConnectedAndProtocolAcrossLogRotation() {
        val fullLog = listOf("INF Registered tunnel connection connIndex=0 protocol=quic") +
            (1..250).map { "INF Handled request seq=$it" }
        val tracker = TunnelHealthCore.Tracker()
        fullLog.forEach { tracker.onLine(it) }

        val expected = TunnelHealthCore.EdgeHealth(
            state = TunnelHealthCore.State.CONNECTED,
            issue = null,
            protocol = "quic",
        )
        assertEquals(expected, tracker.snapshot())
        assertEquals(expected, TunnelHealthCore.inspect(fullLog))
        // Parsing only the 200-line ring tail loses the earlier registration.
        assertEquals(
            TunnelHealthCore.EdgeHealth(TunnelHealthCore.State.CONNECTING),
            TunnelHealthCore.inspect(fullLog.takeLast(TunnelHealthCore.LOG_TAIL_LINES)),
        )
    }

    @Test fun trackerResetsOnRealRestartAndLifecycleMarkers() {
        val tracker = TunnelHealthCore.Tracker()
        val connecting = TunnelHealthCore.EdgeHealth(TunnelHealthCore.State.CONNECTING)

        tracker.onLine("INF Registered tunnel connection connIndex=0 protocol=quic")
        assertEquals(TunnelHealthCore.State.CONNECTED, tracker.snapshot().state)
        tracker.reset()
        assertEquals(connecting, tracker.snapshot())

        tracker.onLine("INF Registered tunnel connection connIndex=0 protocol=http2")
        tracker.onLine("! restart requested")
        assertEquals(connecting, tracker.snapshot())

        tracker.onLine("INF Registered tunnel connection connIndex=0 protocol=quic")
        tracker.onLine("! exited with 1, restarting in 1s")
        assertEquals(connecting, tracker.snapshot())

        tracker.onLine("INF Registered tunnel connection connIndex=0 protocol=http2")
        tracker.onLine("INF Starting tunnel tunnelID=abc123")
        assertEquals(connecting, tracker.snapshot())
    }

    @Test fun trackerPreservesProtocolOnDegradedAfterLogRotationAndClearsOnReconnect() {
        val tracker = TunnelHealthCore.Tracker()
        tracker.onLine("INF Registered tunnel connection connIndex=0 protocol=quic")
        repeat(TunnelHealthCore.LOG_TAIL_LINES) { tracker.onLine("INF unrelated $it") }

        tracker.onLine("""ERR Failed to dial a quic connection error="timeout: no recent network activity"""")
        assertEquals(
            TunnelHealthCore.EdgeHealth(
                state = TunnelHealthCore.State.DEGRADED,
                issue = TunnelHealthCore.Issue.QUIC_TIMEOUT,
                protocol = "quic",
            ),
            tracker.snapshot(),
        )

        repeat(TunnelHealthCore.LOG_TAIL_LINES) { tracker.onLine("INF unrelated after timeout $it") }
        assertEquals(TunnelHealthCore.State.DEGRADED, tracker.snapshot().state)
        assertEquals(TunnelHealthCore.Issue.QUIC_TIMEOUT, tracker.snapshot().issue)
        assertEquals("quic", tracker.snapshot().protocol)

        tracker.onLine("INF Registered tunnel connection connIndex=1")
        assertEquals(
            TunnelHealthCore.EdgeHealth(
                state = TunnelHealthCore.State.CONNECTED,
                issue = null,
                protocol = "quic",
            ),
            tracker.snapshot(),
        )
    }

    @Test fun advanceAndInspectAcceptInitialState() {
        val initial = TunnelHealthCore.EdgeHealth(TunnelHealthCore.State.CONNECTED, protocol = "quic")
        assertEquals(initial, TunnelHealthCore.advance(initial, ""))
        assertEquals(initial, TunnelHealthCore.advance(initial, "   "))
        assertEquals(initial, TunnelHealthCore.advance(initial, "INF unrelated heartbeat"))

        val degraded = TunnelHealthCore.advance(initial, "WRN Tunnel has 0 active replicas")
        assertEquals(
            TunnelHealthCore.EdgeHealth(
                state = TunnelHealthCore.State.DEGRADED,
                issue = TunnelHealthCore.Issue.NO_REPLICAS,
                protocol = "quic",
            ),
            degraded,
        )

        assertEquals(
            TunnelHealthCore.EdgeHealth(TunnelHealthCore.State.CONNECTED, protocol = "quic"),
            TunnelHealthCore.inspect(listOf("INF Registered tunnel connection connIndex=2"), initial = degraded),
        )
    }
}
