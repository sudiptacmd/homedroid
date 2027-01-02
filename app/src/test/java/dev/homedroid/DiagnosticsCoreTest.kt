package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsCoreTest {
    private fun redact(s: String) = DiagnosticsCore.redact(s)

    private fun assertMasked(line: String, secret: String) {
        val out = redact(line)
        assertFalse("secret leaked in: $out", out.contains(secret))
        assertTrue("no mask in: $out", out.contains("***"))
    }

    @Test
    fun masksKeyValueForms() {
        assertEquals("password=***", redact("password=hunter2"))
        assertEquals("db password: ***", redact("db password: hunter2"))
        assertEquals("""{"password":"***"}""", redact("""{"password":"hunter2"}"""))
        assertEquals("""{"apiKey": "***", "name": "x"}""", redact("""{"apiKey": "abc 123", "name": "x"}"""))
        assertEquals("ADMIN_TOKEN='***'", redact("ADMIN_TOKEN='\$argon2id\$v=19\$m=19456'"))
        assertEquals("rpc-secret=***", redact("rpc-secret=0123456789abcdef"))
        assertEquals("api_key = ***", redact("api_key = sk_live_value"))
        assertEquals("accessToken: ***, user=bob", redact("accessToken: tok123, user=bob"))
        assertEquals("""{"token": ***}""", redact("""{"token": 12345}"""))
    }

    @Test
    fun masksHeadersAndBearer() {
        val token = "hdt_" + "Ab3-_".repeat(9)
        assertEquals("used ***", redact("used $token"))
        assertEquals("Authorization: ***", redact("Authorization: Bearer abc.def.ghi"))
        assertEquals("authorization=***", redact("authorization=Basic dXNlcjpwYXNz"))
        assertEquals("Cookie: ***", redact("Cookie: homedroid_session=abc; other=def"))
        assertEquals("Set-Cookie: ***", redact("Set-Cookie: a=b; Path=/; HttpOnly"))
        assertEquals("sent Bearer ***", redact("sent Bearer abcdef123456"))
        assertEquals("""{"Authorization":"***"}""", redact("""{"Authorization":"Bearer abcdef123456"}"""))
    }

    @Test
    fun masksOurLauncherLines() {
        assertEquals("RPC secret: ***", redact("RPC secret: abc123"))
        assertEquals("Mail admin login: admin / ***", redact("Mail admin login: admin / s3cr3t"))
        assertEquals("Mail admin login: admin / ***", redact("Mail admin login: admin / s3 cr3t with spaces"))
        assertEquals("AdGuard Home login: admin / ***", redact("AdGuard Home login: admin / Xk29fjs02kd"))
        assertEquals("Syncthing login: admin / ***", redact("Syncthing login: admin / a1b2c3"))
        assertEquals(
            "The WebUI administrator password is not set. A temporary password is provided for this session: ***",
            redact("The WebUI administrator password is not set. A temporary password is provided for this session: Ab3dEf"),
        )
        assertEquals("Prowlarr: ***", redact("Prowlarr: 0123456789abcdef0123456789abcdef"))
        assertEquals("Seerr: ***", redact("Seerr: MTcwMDAwMDAwMDAwMA0123456789=="))
        assertEquals("Setup failed:   secret: \"***\"", redact("Setup failed:   secret: \"zZ9yY8xX\""))
        assertEquals("stalwart-cli --user admin --password *** get Bootstrap", redact("stalwart-cli --user admin --password \"\$TMPPW\" get Bootstrap").replace("\"***\"", "***"))
    }

    @Test
    fun masksTokenShapes() {
        assertMasked("tailscale up --authkey=tskey-auth-kAbC123CNTRL-0123456789abcdefABCDEF", "kAbC123")
        assertEquals("login with ***", redact("login with tskey-auth-kAbC123CNTRL-0123456789abcdef"))
        val tunnel = "eyJhIjoiMDEyMzQ1Njc4OWFiY2RlZiIsInQiOiJhYmNkZWYtMDEyMy00NTY3IiwicyI6Im1hY2hpbmUifQ=="
        assertEquals("cloudflared tunnel run --token ***", redact("cloudflared tunnel run --token $tunnel"))
        assertEquals("connector ***", redact("connector $tunnel"))
        assertMasked("clone ghp_abcdefghijklmnopqrstuvwxyz0123456789", "abcdefghijklmnopqrstuvwxyz")
        assertMasked("using sk-ant-api03-abcdefghijklmnopqrstuvwxyz", "abcdefghijklmnopqrstuvwxyz")
    }

    @Test
    fun masksUrlCredentialsAndQueryParams() {
        assertEquals("git clone https://bob:***@github.com/x/y.git", redact("git clone https://bob:p%40ss@github.com/x/y.git"))
        assertEquals("GET /feed?token=***&page=2", redact("GET /feed?token=abc123&page=2"))
        assertEquals("GET /x?a=1&key=*** 200", redact("GET /x?a=1&key=abc 200"))
        assertEquals("GET /x?api_key=***", redact("GET /x?api_key=abc"))
        assertEquals("GET /x?access_token=***&b=2", redact("GET /x?access_token=abc&b=2"))
    }

    @Test
    fun masksPrivateKeyBlocks() {
        val out = DiagnosticsCore.redactAll(listOf("before", "-----BEGIN OPENSSH PRIVATE KEY-----", "b3BlbnNzaC1rZXk", "AAAA", "-----END OPENSSH PRIVATE KEY-----", "after"))
        assertEquals(listOf("before", "[private key removed]", "***", "***", "***", "after"), out)
    }

    @Test
    fun leavesNormalLinesAlone() {
        val lines = listOf(
            "key frame",
            "monkey",
            "monkey: banana",
            "keyframe=12",
            "key frame interval: 30",
            "Starting services",
            "caddy: listening on :8080",
            "author: someone",
            "GET /api/status 200 3ms",
            "restarting in 30 s",
            "https://example.com/path?page=2&sort=asc",
            "passes: 3",
            "Library scan finished in 00:00:04",
            "Basic setup complete",
            "",
        )
        for (line in lines) assertEquals(line, redact(line))
    }

    @Test
    fun masksPublicAndTailnetAddressesButKeepsLocalOnes() {
        assertEquals("peer [ip]:41641 via [ip]", redact("peer 203.0.113.7:41641 via 100.101.102.103"))
        assertEquals("from [ip] and [[ip]]:443", redact("from 2001:db8:85a3::8a2e:370:7334 and [fd7a:115c:a1e0::1]:443"))
        assertEquals("link [ip]", redact("link fe80::1c2b:3cff:fe4d:5e6f"))
        for (line in listOf(
            "listening on 127.0.0.1:8800", "lan 192.168.1.20 and 10.0.2.15", "docker 172.17.0.2", "ssdp 239.255.255.250",
            "bind 0.0.0.0:80", "bind [::]:8080 and [::1]:5432", "at 07:05:49", "2026-12-10 07:05:49+00:00",
            "busybox-1.37.0-r31", "MariaDB 11.4.8-MariaDB", "version 999.1.2.3", "ratio 1:2:3",
        )) assertEquals(line, redact(line))
    }

    @Test
    fun masksPersonalAndDeviceIdentifiers() {
        assertEquals("logged in as [email]", redact("logged in as alice.smith+home@gmail.com"))
        assertEquals("tunnel [id] registered", redact("tunnel 6ff42ae2-765d-4adf-8112-31c55c1551ef registered"))
        assertEquals("wlan0 [mac] up", redact("wlan0 a4:5e:60:c2:11:9f up"))
        assertEquals("peer nodekey:[id] disco discokey:[id]", redact("peer nodekey:7f3a9c disco discokey:[ab12cd]"))
        assertEquals("node [id] is [tailnet host]", redact("node nAbC12dEf3CNTRL is phone.tail1234.ts.net"))
    }

    @Test
    fun formatSaysWhatIsRemoved() {
        assertTrue(DiagnosticsCore.format(report()).contains("public IP addresses, emails and device IDs are removed"))
    }

    @Test
    fun redactIsIdempotent() {
        val once = redact("password=hunter2 Authorization: Bearer abcdef123456 https://u:p@h/")
        assertEquals(once, redact(once))
    }

    private fun report(
        services: List<DiagnosticsCore.Service> = emptyList(),
        job: DiagnosticsCore.Job? = null,
        solver: List<String> = emptyList(),
        root: List<String> = emptyList(),
    ) = DiagnosticsCore.Report(
        generatedAt = "2026-12-10T12:00:00Z", appVersion = "1.10.0", versionCode = 11000, androidRelease = "14", sdk = 34,
        deviceModel = "Google Pixel 6", abi = "arm64-v8a", serverRunning = true, uptimeS = 93784,
        ramFreeMb = 1200, ramTotalMb = 5800, storageFreeMb = 20000, storageTotalMb = 100000,
        batteryPercent = 80, charging = true, batteryTempC = 31.25,
        services = services, job = job,
        modules = listOf(DiagnosticsCore.Module("jellyfin", "running", "current"), DiagnosticsCore.Module("aria2", "backoff", null)),
        solverLog = solver,
        rootLog = root,
    )

    @Test
    fun saysWhenLogsAreKeptInMemoryOnly() {
        val text = DiagnosticsCore.format(report().copy(memoryOnlyLogs = true))
        assertTrue(text.contains("Uptime: 1d 2h 3m\nLogs: memory only\n"))
    }

    @Test
    fun formatsEverySection() {
        val text = DiagnosticsCore.format(
            report(
                services = listOf(DiagnosticsCore.Service("caddy", "running", 0, listOf("started"))),
                job = DiagnosticsCore.Job("Installing Jellyfin", false, "apk failed", listOf("── Installing Jellyfin", "── failed: apk failed")),
                solver = listOf("04:12:01 Listening"),
            ),
        )
        val expected = """
            Homedroid diagnostics
            Generated: 2026-12-10T12:00:00Z
            Passwords, keys, tokens, public IP addresses, emails and device IDs are removed from the logs. Read the report before you share it.

            == App ==
            Version: 1.10.0 (11000)

            == Device ==
            Model: Google Pixel 6
            Android: 14 (SDK 34)
            ABI: arm64-v8a
            RAM: 1200 MB free of 5800 MB
            Storage: 20000 MB free of 100000 MB
            Battery: 80%, charging, 31.3 C

            == Server ==
            Running: yes
            Uptime: 1d 2h 3m
            Logs: saved to storage

            == Modules ==
            jellyfin: running, update: current
            aria2: backoff

            == Job ==
            Title: Installing Jellyfin
            Running: no
            Error: apk failed
            Log:
              ── Installing Jellyfin
              ── failed: apk failed

            == Services ==
            -- caddy: running, 0 restarts --
              started

            == Cloudflare solver log ==
              04:12:01 Listening
        """.trimIndent() + "\n"
        assertEquals(expected, text)
    }

    @Test
    fun formatHandlesEmptyData() {
        val text = DiagnosticsCore.format(report().copy(modules = emptyList()))
        assertTrue(text.contains("(none installed)"))
        assertTrue(text.contains("== Job ==\n(none)"))
        assertTrue(text.contains("(none running)"))
        assertTrue(text.contains("== Cloudflare solver log ==\n  (no output)"))
    }

    @Test
    fun formatRedactsEveryLogLineAndField() {
        val text = DiagnosticsCore.format(
            report(
                services = listOf(DiagnosticsCore.Service("aria2", "running", 1, listOf("RPC secret: abc123", "Mail admin login: admin / s3cr3t", "ok"))),
                job = DiagnosticsCore.Job("Installing", false, "failed: token=zzz999", listOf("fetch https://u:pw@host/x")),
                solver = listOf("password=solverpw"),
            ),
        )
        for (secret in listOf("abc123", "s3cr3t", "zzz999", "pw@", "solverpw")) assertFalse("leaked $secret", text.contains(secret))
        assertTrue(text.contains("RPC secret: ***"))
        assertTrue(text.contains("  ok"))
    }

    @Test
    fun capsServiceLinesAndMarksTruncation() {
        val lines = (1..100).map { "line $it" }
        val text = DiagnosticsCore.format(report(services = listOf(DiagnosticsCore.Service("big", "running", 0, lines))))
        assertTrue(text.contains("[truncated: 40 earlier lines omitted]"))
        assertFalse(text.contains("line 40\n"))
        assertTrue(text.contains("  line 41\n"))
        assertTrue(text.contains("  line 100\n"))
        val exact = DiagnosticsCore.format(report(services = listOf(DiagnosticsCore.Service("big", "running", 0, lines.take(60)))))
        assertFalse(exact.contains("[truncated"))
    }

    @Test
    fun capsTotalSizeAndLongLines() {
        val services = (1..200).map { DiagnosticsCore.Service("svc$it", "running", 0, List(60) { n -> "x".repeat(900) + n }) }
        val text = DiagnosticsCore.format(report(services = services))
        assertTrue(text.toByteArray().size <= DiagnosticsCore.MAX_BYTES)
        assertTrue(text.trimEnd().endsWith("[truncated: the report is limited to 256 KB]"))
        assertTrue(text.startsWith("Homedroid diagnostics"))

        val small = DiagnosticsCore.format(report(services = services.take(3)), maxBytes = 2048)
        assertTrue(small.toByteArray().size <= 2048)
        assertTrue(small.contains("[truncated: the report is limited to 2 KB]"))

        val long = DiagnosticsCore.format(report(solver = listOf("y".repeat(5000))))
        assertTrue(long.contains("[line truncated]"))
        assertFalse(long.contains("y".repeat(1001)))
    }

    @Test
    fun stripsAnsiAndControlCharacters() {
        val text = DiagnosticsCore.format(report(solver = listOf("\u001B[31mred\u001B[0m\u0000 text\r")))
        assertTrue(text.contains("  red text\n"))
    }

    @Test
    fun durationAndFileName() {
        assertEquals("0m", DiagnosticsCore.duration(-5))
        assertEquals("5m", DiagnosticsCore.duration(300))
        assertEquals("1h 1m", DiagnosticsCore.duration(3660))
        assertEquals("1d 2h 3m", DiagnosticsCore.duration(93784))
        assertEquals("homedroid-diagnostics-20261210-134501.txt", DiagnosticsCore.fileName("20261210-134501"))
        assertEquals("homedroid-diagnostics-ab.txt", DiagnosticsCore.fileName("a/../b\"\n"))
    }

    @Test
    fun redactAllMasksLoginsPrintedByLaunchersBeforeMcpTrimsTheTail() {
        val log = listOf(
            "-----BEGIN OPENSSH PRIVATE KEY-----", "b3BlbnNzaC1rZXk", "-----END OPENSSH PRIVATE KEY-----",
            "AdGuard Home login: admin / Xk29fjs02kd",
            "Web UI login: admin / Ab3dEf9",
            "RPC secret: 0123456789abcdef",
            "Mail admin login: admin / s3cr3t",
            "listening on :3000",
        )
        // Same shape as the get_service_logs tool: redact the whole log, then keep the last n lines.
        val out = DiagnosticsCore.redactAll(log).takeLast(6).joinToString("\n")
        for (leak in listOf("Xk29fjs02kd", "Ab3dEf9", "0123456789abcdef", "s3cr3t", "b3BlbnNzaC1rZXk")) assertFalse("leaked $leak in: $out", out.contains(leak))
        assertTrue(out.contains("AdGuard Home login: admin / ***"))
        assertTrue(out.contains("listening on :3000"))
        assertEquals(listOf("***", "***", "AdGuard Home login: admin / ***"), DiagnosticsCore.redactAll(log).subList(1, 4))
    }
}
