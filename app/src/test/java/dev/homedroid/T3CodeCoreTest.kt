package dev.homedroid

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class T3CodeCoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @After
    fun resetT3CodeCache() {
        T3Code.clearCache()
    }

    @Test
    fun `normalizeEmail accepts valid addresses and rejects flags or injection`() {
        assertEquals("dev@example.com", T3CodeCore.normalizeEmail("  dev@example.com  "))
        assertEquals("a+tag@sub.example.co", T3CodeCore.normalizeEmail("a+tag@sub.example.co"))

        assertNull(T3CodeCore.normalizeEmail(null))
        assertNull(T3CodeCore.normalizeEmail(""))
        assertNull(T3CodeCore.normalizeEmail("   "))
        assertNull(T3CodeCore.normalizeEmail("not-an-email"))
        assertNull(T3CodeCore.normalizeEmail("a@nodot"))
        assertNull(T3CodeCore.normalizeEmail("--help@example.com"))
        assertNull(T3CodeCore.normalizeEmail("a@b.com;id"))
        assertNull(T3CodeCore.normalizeEmail("a@b.com\nfoo"))
        assertNull(T3CodeCore.normalizeEmail("a b@example.com"))
        assertNull(T3CodeCore.normalizeEmail("a@b@c.com"))
    }

    @Test
    fun `parseConnectStatus parses linked, unlinked, and malformed payloads`() {
        val unlinked = T3CodeCore.parseConnectStatus(
            """{"desired":false,"authenticated":false,"linked":false,"revoked":false,"relayUrl":null,"relayClient":{"status":"missing","version":"2026.12.2"}}""",
        )!!
        assertFalse(unlinked.desired)
        assertFalse(unlinked.linked)
        assertFalse(unlinked.revoked)
        assertNull(unlinked.relayUrl)
        assertEquals("missing", unlinked.relayClientStatus)

        val linked = T3CodeCore.parseConnectStatus(
            """{"desired":true,"authenticated":true,"linked":true,"revoked":false,"relayUrl":"https://relay.t3.codes","publishAgentActivity":true,"linkMode":"publish_only","relayClient":{"status":"missing","version":"2026.12.2"}}""",
        )!!
        assertTrue(linked.desired)
        assertTrue(linked.linked)
        assertEquals("https://relay.t3.codes", linked.relayUrl)
        assertEquals("missing", linked.relayClientStatus)
        assertEquals("publish_only", linked.linkMode)
        assertTrue(linked.publishAgentActivity)

        assertNull(T3CodeCore.parseConnectStatus("not json"))
        assertNull(T3CodeCore.parseConnectStatus("{}"))
    }

    @Test
    fun `parseConnectRequest parses pending, already_linked, and malformed outputs`() {
        val pending = T3CodeCore.parseConnectRequest(
            """{"requestId":"req-1","status":"pending","code":"ABCD-1234","for":"d***@example.com","expiresAt":"2026-12-27T18:00:00.000Z","lastError":null}""",
        )!!
        assertEquals("req-1", pending.requestId)
        assertEquals("pending", pending.status)
        assertEquals("ABCD-1234", pending.code)
        assertEquals("d***@example.com", pending.maskedAddress)
        assertEquals("2026-12-27T18:00:00.000Z", pending.expiresAt)
        assertNull(pending.lastError)

        val already = T3CodeCore.parseConnectRequest(
            """{"status":"already_linked","message":"This machine is already linked to T3 Connect."}""",
        )!!
        assertEquals("already_linked", already.status)
        assertNull(already.code)

        assertNull(T3CodeCore.parseConnectRequest("ERROR\nNo T3 Connect request on this machine."))
        assertNull(T3CodeCore.parseConnectRequest("{}"))
    }

    @Test
    fun `parsePairing extracts credential, expiry, and builds Tailscale fallback URL`() {
        val raw = """{"id":"pair-1","credential":"6Y4TA4LRDCX2","label":"Homedroid","expiresAt":"2026-12-26T17:32:30.459Z"}"""
        val p = T3CodeCore.parsePairing(raw, tailscaleDns = "phone.tail1234.ts.net.")!!
        assertEquals("pair-1", p.id)
        assertEquals("6Y4TA4LRDCX2", p.token)
        assertTrue(p.expiresAt > 1_700_000_000_000L)
        assertEquals("https://phone.tail1234.ts.net:3773/pair#token=6Y4TA4LRDCX2", p.url)

        val noTs = T3CodeCore.parsePairing(raw, tailscaleDns = null)!!
        assertNull(noTs.url)

        assertNull(T3CodeCore.parsePairing("""{"credential":"","expiresAt":"2026-12-26T17:32:30.459Z"}"""))
        assertNull(T3CodeCore.parsePairing("""{"credential":"ABC","expiresAt":"not-a-date"}"""))
        assertNull(T3CodeCore.parsePairing("not json"))
    }

    @Test
    fun `command builders pass arguments directly without shell interpolation`() {
        assertEquals(
            listOf("/opt/t3code/t3", "connect", "status", "--base-dir", "/root/.t3", "--json"),
            T3CodeCore.connectStatusCommand(),
        )
        assertEquals(
            listOf("/opt/t3code/t3", "connect", "request", "status", "--base-dir", "/root/.t3", "--json"),
            T3CodeCore.connectRequestStatusCommand(),
        )
        assertEquals(
            listOf("/opt/t3code/t3", "connect", "--for", "dev@example.com", "--base-dir", "/root/.t3", "--json"),
            T3CodeCore.connectForCommand("  dev@example.com "),
        )
        assertEquals(
            listOf("/opt/t3code/t3", "connect", "request", "cancel", "--base-dir", "/root/.t3"),
            T3CodeCore.connectCancelCommand(),
        )
        assertEquals(
            listOf("/opt/t3code/t3", "connect", "unlink", "--base-dir", "/root/.t3"),
            T3CodeCore.connectUnlinkCommand(),
        )
        assertEquals(
            listOf("/opt/t3code/t3", "auth", "pairing", "create", "--base-dir", "/root/.t3", "--label", "Homedroid", "--json"),
            T3CodeCore.createPairingCommand(),
        )
        assertEquals(
            listOf("/opt/t3code/t3", "connect", "link", "--publish-only", "--headless", "--base-dir", "/root/.t3"),
            T3CodeCore.connectPublishOnlyLinkCommand(),
        )
        assertEquals(
            listOf("/opt/t3code/t3", "connect", "publish", "--base-dir", "/root/.t3"),
            T3CodeCore.publishToggleCommand(true),
        )
        assertEquals(
            listOf("/opt/t3code/t3", "connect", "publish", "--disable", "--base-dir", "/root/.t3"),
            T3CodeCore.publishToggleCommand(false),
        )
    }

    @Test
    fun `tailscaleUrl and parseDeviceAuthPrompt extract HTTPS URLs and device codes safely`() {
        assertEquals("https://phone.tail1234.ts.net:3773", T3CodeCore.tailscaleUrl("phone.tail1234.ts.net."))
        assertNull(T3CodeCore.tailscaleUrl("   "))
        assertNull(T3CodeCore.tailscaleUrl(null))

        val prompt = T3CodeCore.parseDeviceAuthPrompt(
            """
            Sign in to T3 Connect. Open on any device:
              https://t3.codes/connect/device?code=ABCD-1234
            Code: ABCD-1234
            Waiting for approval. Expires in 10 min. Ctrl+C cancels.
            """.trimIndent(),
        )!!
        assertEquals("https://t3.codes/connect/device?code=ABCD-1234", prompt.url)
        assertEquals("ABCD-1234", prompt.code)

        assertNull(T3CodeCore.parseDeviceAuthPrompt("Open http://insecure.example/login\nCode: ABCD-1234"))
        assertNull(T3CodeCore.parseDeviceAuthPrompt("Open https://. now"))
        assertNull(T3CodeCore.parseDeviceAuthPrompt("Open javascript:alert(1)"))
        assertNull(T3CodeCore.parseDeviceAuthPrompt("No url here"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `connectForCommand rejects invalid email`() {
        T3CodeCore.connectForCommand("--evil@example.com")
    }

    @Test
    fun `Status toJson omits expired pairing token and includes active T3 Connect state`() {
        val now = 1_798_306_000_000L
        val pending = T3CodeCore.Status(
            linked = false,
            desired = false,
            requestStatus = "pending",
            requestCode = "WXYZ-9876",
            requestFor = "d***@example.com",
            requestExpiresAt = "2026-12-27T18:00:00.000Z",
            pairToken = "TOKEN123",
            pairUrl = "https://phone.ts.net:3773/pair#token=TOKEN123",
            pairExpiresAt = now + 90_000L,
        ).toJson(now)
        assertEquals(false, pending.getBoolean("linked"))
        assertEquals("pending", pending.getString("requestStatus"))
        assertEquals("WXYZ-9876", pending.getString("requestCode"))
        assertEquals("d***@example.com", pending.getString("requestFor"))
        assertEquals("TOKEN123", pending.getString("pairToken"))
        assertEquals(90L, pending.getLong("pairRemainingSec"))
        assertEquals("https://phone.ts.net:3773/pair#token=TOKEN123", pending.getString("pairUrl"))

        val expired = T3CodeCore.Status(
            linked = true,
            desired = true,
            relayUrl = "https://relay.t3.codes",
            pairToken = "EXPIRED",
            pairExpiresAt = now - 1000L,
        ).toJson(now)
        assertEquals(true, expired.getBoolean("linked"))
        assertEquals("https://relay.t3.codes", expired.getString("relayUrl"))
        assertFalse(expired.has("pairToken"))
        assertFalse(expired.has("pairRemainingSec"))
    }

    @Test
    fun `ViewerAccessCore redacts t3code connect and pairing fields from modules response`() {
        val payload = """{"apps":[{"id":"t3code","t3code":{"linked":false,"requestCode":"ABCD-1234","pairUrl":"https://phone.ts.net:3773/pair#token=SECRET"}}]}"""
        val redacted = String(ViewerAccessCore.redact("/api/modules", payload.toByteArray(Charsets.UTF_8))!!, Charsets.UTF_8)
        assertFalse(redacted.contains("ABCD-1234"))
        assertFalse(redacted.contains("SECRET"))
        assertFalse(org.json.JSONObject(redacted).getJSONArray("apps").getJSONObject(0).has("t3code"))
    }

    @Test
    fun `ViewerAccessCore redacts t3code from overview and denies t3code POST routes`() {
        val overview = """{"status":{"role":"admin"},"modules":{"apps":[{"id":"t3code","t3code":{"linked":false,"requestCode":"ABCD-1234","publishAuthUrl":"https://t3.codes/device?code=ZZZ","publishAuthCode":"ZZZ","pairToken":"TOK999","pairUrl":"https://phone.ts.net:3773/pair#token=TOK999"}}]},"deploys":[]}"""
        val redacted = String(ViewerAccessCore.redact("/api/overview", overview.toByteArray(Charsets.UTF_8))!!, Charsets.UTF_8)
        assertFalse(redacted.contains("ABCD-1234"))
        assertFalse(redacted.contains("TOK999"))
        assertFalse(redacted.contains("ZZZ"))
        assertFalse(org.json.JSONObject(redacted).getJSONObject("modules").getJSONArray("apps").getJSONObject(0).has("t3code"))
        assertFalse(ViewerAccessCore.allowed("POST", "/api/modules/t3code/connect", emptyMap()))
        for (route in listOf("pair", "push", "tailscale", "agent-tools")) assertFalse(route, ViewerAccessCore.allowed("POST", "/api/modules/t3code/$route", emptyMap()))
    }

    /** Controllable fake Process for testing T3Code.startPublishOnlyProcess concurrency and timeouts. */
    private class FakeProcess(
        private val exitCodeValue: Int = 0,
    ) : Process() {
        val destroyed = AtomicBoolean(false)
        private val outPipe = PipedOutputStream()
        private val inPipe = PipedInputStream(outPipe)
        private val done = CountDownLatch(1)
        @Volatile private var code = exitCodeValue

        fun emit(line: String) {
            outPipe.write((line + "\n").toByteArray(Charsets.UTF_8))
            outPipe.flush()
        }

        fun complete(rc: Int = exitCodeValue) {
            code = rc
            runCatching { outPipe.close() }
            done.countDown()
        }

        override fun getOutputStream(): OutputStream = ByteArrayOutputStream()
        // Like a real Process: destroying it makes a blocked read throw instead of returning EOF.
        private val stdout = object : FilterInputStream(inPipe) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val n = super.read(b, off, len)
                if (n < 0 && destroyed.get()) throw IOException("Stream closed")
                return n
            }
        }
        override fun getInputStream(): InputStream = stdout
        override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun waitFor(): Int { done.await(); return code }
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = done.await(timeout, unit)
        override fun exitValue(): Int = if (done.count == 0L) code else throw IllegalThreadStateException()
        override fun destroy() { destroyForcibly() }
        override fun destroyForcibly(): Process {
            destroyed.set(true)
            complete(137)
            return this
        }
    }

    @Test
    fun `startPublishOnlyProcess destroys timed-out prompt process and leaves no active process`() {
        val fake = FakeProcess()
        val st = T3Code.startPublishOnlyProcess(
            startProcess = { fake },
            tailscaleDns = "phone.ts.net",
            promptWaitMs = 80,
            flowTimeoutMs = 5_000,
        )
        assertTrue("stalled prompt process must be destroyed on timeout", fake.destroyed.get())
        assertFalse(T3Code.hasActivePublishProcessForTest())
        assertNull(st.publishAuthUrl)
        assertTrue(st.error?.contains("Timed out") == true)
    }

    @Test
    fun `startPublishOnlyProcess watchdog kills hanging stdout process`() {
        val fake = FakeProcess()
        val st = T3Code.startPublishOnlyProcess(
            startProcess = {
                fake.emit("Sign in to T3 Connect. Open on any device:")
                fake.emit("  https://t3.codes/connect/device?code=ABCD-1234")
                fake.emit("Code: ABCD-1234")
                fake
            },
            tailscaleDns = "phone.ts.net",
            promptWaitMs = 1_000,
            flowTimeoutMs = 120,
        )
        assertEquals("https://t3.codes/connect/device?code=ABCD-1234", st.publishAuthUrl)
        assertEquals("ABCD-1234", st.publishAuthCode)
        val deadline = System.currentTimeMillis() + 2_000
        while (System.currentTimeMillis() < deadline && (!fake.destroyed.get() || T3Code.hasActivePublishProcessForTest())) {
            Thread.sleep(20)
        }
        assertTrue("watchdog must forcibly destroy hanging process", fake.destroyed.get())
        assertFalse(T3Code.hasActivePublishProcessForTest())
        assertNull(T3Code.currentStatusForTest().publishAuthUrl)
    }

    @Test
    fun `cancelPublishOnly and clearCache are not clobbered by startPublishOnlyProcess returning`() {
        val fake = FakeProcess()
        val started = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val t = Thread {
            started.await(2, TimeUnit.SECONDS)
            Thread.sleep(30)
            T3Code.cancelPublishOnly("phone.ts.net")
            cancelled.countDown()
        }.apply { isDaemon = true; start() }

        val st = T3Code.startPublishOnlyProcess(
            startProcess = { started.countDown(); fake },
            tailscaleDns = "phone.ts.net",
            promptWaitMs = 500,
            flowTimeoutMs = 5_000,
        )
        t.join(2_000)
        assertTrue(cancelled.await(2, TimeUnit.SECONDS))
        assertTrue(fake.destroyed.get())
        assertNull(st.publishAuthUrl)
        assertNull(st.error)
        assertNull(T3Code.currentStatusForTest().publishAuthUrl)
    }

    @Test
    fun `second startPublishOnlyProcess atomically kills superseded process and completion triggers onLinked`() {
        val first = FakeProcess()
        val second = FakeProcess()
        val linkedLatch = CountDownLatch(1)

        T3Code.startPublishOnlyProcess(
            startProcess = {
                first.emit("  https://t3.codes/connect/device?code=FIRST-1111")
                first.emit("Code: FIRST-1111")
                first
            },
            tailscaleDns = "phone.ts.net",
            promptWaitMs = 1_000,
            flowTimeoutMs = 5_000,
        )
        val st2 = T3Code.startPublishOnlyProcess(
            startProcess = {
                second.emit("  https://t3.codes/connect/device?code=SECND-2222")
                second.emit("Code: SECND-2222")
                second
            },
            tailscaleDns = "phone.ts.net",
            promptWaitMs = 1_000,
            flowTimeoutMs = 5_000,
            onLinked = { linkedLatch.countDown() },
        )
        assertTrue("superseded process must be destroyed", first.destroyed.get())
        assertEquals("SECND-2222", st2.publishAuthCode)

        second.complete(0)
        assertTrue("onLinked must fire on clean exit 0", linkedLatch.await(2, TimeUnit.SECONDS))
        val finalStatus = T3Code.currentStatusForTest("phone.ts.net")
        assertTrue(finalStatus.linked)
        assertEquals("publish_only", finalStatus.linkMode)
        assertTrue(finalStatus.publishAgentActivity)
        assertNull(finalStatus.publishAuthUrl)
    }

    private fun startWithPrompt(proc: FakeProcess, code: String): T3CodeCore.Status =
        T3Code.startPublishOnlyProcess(
            startProcess = {
                proc.emit("  https://t3.codes/connect/device?code=$code")
                proc.emit("Code: $code")
                proc
            },
            tailscaleDns = "phone.ts.net",
            promptWaitMs = 1_000,
            flowTimeoutMs = 5_000,
        )

    private fun assertNoSignIn(status: T3CodeCore.Status) {
        assertFalse(status.linked)
        assertNull(status.publishAuthUrl)
        assertNull(status.publishAuthCode)
    }

    @Test
    fun `superseded process followed by prompt timeout clears the old sign-in link`() {
        val first = FakeProcess()
        val second = FakeProcess()
        assertEquals("FIRST-1111", startWithPrompt(first, "FIRST-1111").publishAuthCode)
        val st = T3Code.startPublishOnlyProcess(
            startProcess = { second },
            tailscaleDns = "phone.ts.net",
            promptWaitMs = 80,
            flowTimeoutMs = 5_000,
        )
        assertTrue(first.destroyed.get())
        assertTrue(second.destroyed.get())
        assertFalse(T3Code.hasActivePublishProcessForTest())
        assertNoSignIn(st)
        assertTrue(st.error?.contains("Timed out") == true)
        assertNoSignIn(T3Code.currentStatusForTest("phone.ts.net"))
    }

    @Test
    fun `cancelPublishOnly and clearCache after the prompt clear the sign-in link`() {
        val cancelled = FakeProcess()
        startWithPrompt(cancelled, "CANC-1111")
        assertNoSignIn(T3Code.cancelPublishOnly("phone.ts.net"))
        assertTrue(cancelled.destroyed.get())

        val cleared = FakeProcess()
        startWithPrompt(cleared, "CLRR-2222")
        T3Code.clearCache()
        assertTrue(cleared.destroyed.get())
        assertFalse(T3Code.hasActivePublishProcessForTest())
        assertNoSignIn(T3Code.currentStatusForTest("phone.ts.net"))
    }

    @Test
    fun `the saved Tailscale route is the only state of the Tailscale switch`() {
        val others = """{"jellyfin":{"mode":"tailnet","port":8096},"n8n":{"mode":"funnel","port":5678,"listen":8443}}"""
        assertFalse(T3CodeCore.tailnetOn(others))
        val on = T3CodeCore.withTailnetRoute(others, true)
        assertTrue(T3CodeCore.tailnetOn(on))
        assertEquals(TailscaleServeCore.Route("t3code", "tailnet", 3773, 3773), TailscaleServeCore.parseRoutes(on).single { it.app == "t3code" })
        assertEquals("other apps keep their routes", TailscaleServeCore.parseRoutes(others), TailscaleServeCore.parseRoutes(T3CodeCore.withTailnetRoute(on, false)))
        assertEquals("turning it on twice changes nothing", on, T3CodeCore.withTailnetRoute(on, true))
        assertFalse(T3CodeCore.tailnetOn(""))
    }

    @Test
    fun `the switches follow what is linked or being linked`() {
        val none = T3CodeCore.Status()
        assertFalse(none.pushOn()); assertFalse(none.connectOn())
        val push = T3CodeCore.Status(linked = true, linkMode = "publish_only", publishAgentActivity = true)
        assertTrue(push.pushOn()); assertFalse("notifications alone are not T3 Connect", push.connectOn())
        assertFalse(push.copy(publishAgentActivity = false).pushOn())
        assertTrue(T3CodeCore.Status(publishAuthUrl = "https://accounts.t3.codes/device").pushOn())
        val full = T3CodeCore.Status(linked = true, linkMode = "managed", publishAgentActivity = true)
        assertTrue(full.connectOn()); assertFalse(full.pushOn())
        assertTrue(T3CodeCore.Status(requestStatus = "pending", requestCode = "A").connectOn())
        val json = push.toJson()
        assertTrue(json.getBoolean("pushOn")); assertFalse(json.getBoolean("connectOn")); assertFalse(json.getBoolean("tailscaleOn"))
    }

    @Test
    fun `serve commands publish and withdraw only their own port`() {
        val route = TailscaleServeCore.Route("t3code", "tailnet", 3773, 3773)
        assertEquals(listOf("serve", "--bg", "--yes", "--https", "3773", "3773"), TailscaleServeCore.routeCommand(route))
        assertEquals(listOf("serve", "--https=3773", "off"), TailscaleServeCore.offCommand(route))
        assertEquals(listOf("funnel", "--https=8443", "off"), TailscaleServeCore.offCommand(route.copy(mode = "funnel", listen = 8443)))
    }

    @Test
    fun `serverEnv wires Tailscale proxy and NODE_USE_ENV_PROXY only when enabled`() {
        val base = linkedMapOf("HOME" to "/root", "T3CODE_PORT" to "3773")
        val off = T3CodeCore.serverEnv(base, tailscaleProxyEnabled = false)
        assertEquals(base, off)
        assertNull(off["HTTPS_PROXY"])
        assertNull(off["NODE_USE_ENV_PROXY"])

        val on = T3CodeCore.serverEnv(base, tailscaleProxyEnabled = true, proxyPort = 1055)
        assertEquals("/root", on["HOME"])
        assertEquals("3773", on["T3CODE_PORT"])
        assertEquals("http://127.0.0.1:1055", on["HTTP_PROXY"])
        assertEquals("http://127.0.0.1:1055", on["HTTPS_PROXY"])
        assertEquals("127.0.0.1,localhost,::1", on["NO_PROXY"])
        assertEquals("1", on["NODE_USE_ENV_PROXY"])
        // Must not mutate caller's map.
        assertNull(base["HTTPS_PROXY"])
    }

    @Test
    fun `withTailscaleProxyWait adds tailscaled proxy port wait only when active and deduplicates`() {
        val existingWait = StartOrderCore.Wait("gentle-engram", 7437)
        val base = mapOf(T3CodeCore.SERVICE_NAME to listOf(existingWait))

        assertEquals(base, T3CodeCore.withTailscaleProxyWait(base, t3codeRunning = false, tailscaleProxyEnabled = true))
        assertEquals(base, T3CodeCore.withTailscaleProxyWait(base, t3codeRunning = true, tailscaleProxyEnabled = false))

        val added = T3CodeCore.withTailscaleProxyWait(base, t3codeRunning = true, tailscaleProxyEnabled = true, proxyPort = 1055)
        assertEquals(
            listOf(existingWait, StartOrderCore.Wait("tailscaled", 1055)),
            added[T3CodeCore.SERVICE_NAME],
        )
        // Idempotent when already present.
        assertEquals(added, T3CodeCore.withTailscaleProxyWait(added, t3codeRunning = true, tailscaleProxyEnabled = true, proxyPort = 1055))
    }

    @Test
    fun `resolveAgentToolsState and Status toJson cover disabled, installing, ready, and error states`() {
        assertEquals(null to null, T3CodeCore.resolveAgentToolsState(false, false, true, "old"))
        assertEquals("installing" to null, T3CodeCore.resolveAgentToolsState(true, true, false, "old"))
        assertEquals("ready" to null, T3CodeCore.resolveAgentToolsState(true, false, true, "old"))
        assertEquals("error" to "no network", T3CodeCore.resolveAgentToolsState(true, false, false, "  no network  "))
        assertEquals("installing" to null, T3CodeCore.resolveAgentToolsState(true, false, false, null))

        val installing = T3CodeCore.Status(agentToolsOn = true, agentToolsState = "installing").toJson()
        assertTrue(installing.getBoolean("agentToolsOn"))
        assertEquals("installing", installing.getString("agentToolsState"))
        assertFalse(installing.has("agentToolsError"))

        val failed = T3CodeCore.Status(agentToolsOn = true, agentToolsState = "error", agentToolsError = "E: no network").toJson()
        assertTrue(failed.getBoolean("agentToolsOn"))
        assertEquals("error", failed.getString("agentToolsState"))
        assertEquals("E: no network", failed.getString("agentToolsError"))
    }

    @Test
    fun `agentToolsScript installs tools, links fd, wires managed guides, handles offline errors, and never overwrites user files`() {
        assertFalse("guide must not break TOML literal string", T3CodeCore.AGENT_GUIDE.contains("'''"))
        val root = tmp.newFolder("rootfs")
        val mockBin = tmp.newFolder("mockbin")
        val script = T3CodeCore.agentToolsScript()
        assertTrue("script must start at column 0 with shebang", script.startsWith("#!/bin/sh\n"))
        val scriptFile = File(root, "opt/t3code/${T3CodeCore.AGENT_TOOLS_SCRIPT_NAME}").apply {
            parentFile!!.mkdirs()
            writeText(script)
            setExecutable(true)
        }
        val syntax = ProcessBuilder("/bin/sh", "-n", scriptFile.path).start()
        assertEquals(0, syntax.waitFor())

        val missingFile = File(tmp.root, "missing").apply { writeText("ripgrep not-installed\n") }
        val callsFile = File(tmp.root, "calls")
        val offlineFile = File(tmp.root, "offline")
        val fdfind = File(root, "usr/bin/fdfind").apply {
            parentFile!!.mkdirs()
            writeText("#!/bin/sh\nexit 0\n")
            setExecutable(true)
        }
        fun writeMock(name: String, body: String) = File(mockBin, name).apply {
            writeText("#!/bin/sh\n$body\n")
            setExecutable(true)
        }
        writeMock(
            "dpkg-query",
            """
            shift 3
            for p; do
              s=${'$'}(sed -n "s/^${'$'}p //p" '${missingFile.path}')
              echo "${'$'}p ${'$'}{s:-installed}"
            done
            """.trimIndent(),
        )
        writeMock("dpkg", "echo \"dpkg ${'$'}*\" >> '${callsFile.path}'\nexit 1")
        writeMock(
            "apt-get",
            """
            echo "apt-get ${'$'}*" >> '${callsFile.path}'
            if [ -e '${offlineFile.path}' ]; then echo 'E: no network' >&2; exit 100; fi
            case "${'$'}*" in *install*) : > '${missingFile.path}';; esac
            """.trimIndent(),
        )

        fun runTools(arg: String): Int {
            val pb = ProcessBuilder("/bin/sh", scriptFile.path, arg)
            pb.environment()["HOMEDROID_AGENT_TOOLS_ROOT"] = root.path
            pb.environment()["PATH"] = "${mockBin.path}:/usr/bin:/bin"
            pb.redirectErrorStream(true)
            val proc = pb.start()
            proc.inputStream.readBytes()
            return proc.waitFor()
        }

        val flag = File(root, "opt/t3code/${T3CodeCore.AGENT_TOOLS_FLAG_NAME}")
        val runtimeDir = File(root, "opt/t3code")
        val agyProfileCfg = File(root, "root/.t3/userdata/providers/antigravity/prof1/config").apply { mkdirs() }
        val agyGlobalPlugin = File(root, "root/.gemini/config/plugins/${T3CodeCore.AGENT_TOOLS_PLUGIN_NAME}")
        val agyProfilePlugin = File(agyProfileCfg, "plugins/${T3CodeCore.AGENT_TOOLS_PLUGIN_NAME}")
        val userGemini = File(root, "root/.gemini/GEMINI.md").apply { parentFile!!.mkdirs(); writeText("# user gemini\n") }
        flag.writeText("1\n")

        // Offline failure records error and does not write ready stamp, but guide is written.
        offlineFile.writeText("")
        assertEquals(1, runTools("enable"))
        assertFalse(T3CodeCore.readAgentToolsReady(root))
        assertEquals("E: no network", T3CodeCore.readAgentToolsError(runtimeDir))
        assertTrue(File(root, T3CodeCore.AGENT_TOOLS_GUIDE_REL).isFile)
        assertTrue(Files.isSymbolicLink(File(root, "etc/claude-code/CLAUDE.md").toPath()))
        assertTrue(File(agyGlobalPlugin, "plugin.json").isFile)
        assertTrue(Files.isSymbolicLink(File(agyGlobalPlugin, "rules/AGENTS.md").toPath()))
        assertTrue(File(agyProfilePlugin, "plugin.json").isFile)
        assertTrue(Files.isSymbolicLink(File(agyProfilePlugin, "rules/AGENTS.md").toPath()))
        assertEquals("# user gemini\n", userGemini.readText())
        val codexToml = File(root, "etc/codex/managed_config.toml")
        assertTrue(codexToml.isFile)
        assertTrue(codexToml.readText().startsWith(T3CodeCore.AGENT_TOOLS_MARKER))
        assertTrue(codexToml.readText().contains("developer_instructions = '''"))

        // Retry online succeeds, links fd, clears error, writes stamp.
        offlineFile.delete()
        assertEquals(0, runTools("enable"))
        assertTrue(T3CodeCore.readAgentToolsReady(root))
        assertNull(T3CodeCore.readAgentToolsError(runtimeDir))
        assertEquals(fdfind.path, Files.readSymbolicLink(File(root, "usr/local/bin/fd").toPath()).toString())
        val callsAfterInstall = callsFile.readLines().size
        assertEquals(0, runTools("enable"))
        assertEquals("second enable is a no-op", callsAfterInstall, callsFile.readLines().size)

        // Disable while flag is still present (stale disable racing newer enable) keeps guide intact.
        assertEquals(0, runTools("disable"))
        assertTrue(T3CodeCore.readAgentToolsReady(root))
        assertTrue(File(root, T3CodeCore.AGENT_TOOLS_GUIDE_REL).isFile)

        // Disable removes only Homedroid-managed files once flag is removed.
        flag.delete()
        assertEquals(0, runTools("disable"))
        assertFalse(T3CodeCore.readAgentToolsReady(root))
        assertFalse(File(root, T3CodeCore.AGENT_TOOLS_GUIDE_REL).exists())
        assertFalse(Files.exists(File(root, "etc/claude-code/CLAUDE.md").toPath()))
        assertFalse(codexToml.exists())
        assertFalse(agyGlobalPlugin.exists())
        assertFalse(agyProfilePlugin.exists())
        assertEquals("# user gemini\n", userGemini.readText())

        // User-owned files and dangling symlinks in /etc/claude-code and /etc/codex are preserved.
        val userClaude = File(root, "etc/claude-code/CLAUDE.md").apply { writeText("# custom user file\n") }
        codexToml.writeText("# user managed config\nfoo = 1\n")
        flag.writeText("1\n")
        assertEquals(0, runTools("enable"))
        assertEquals("# custom user file\n", userClaude.readText())
        assertEquals("# user managed config\nfoo = 1\n", codexToml.readText())
        flag.delete()
        assertEquals(0, runTools("disable"))
        assertEquals("# custom user file\n", userClaude.readText())
        assertEquals("# user managed config\nfoo = 1\n", codexToml.readText())

        codexToml.delete()
        Files.createSymbolicLink(codexToml.toPath(), File(root, "nonexistent-user-target.toml").toPath())
        flag.writeText("1\n")
        assertEquals(0, runTools("enable"))
        assertTrue(Files.isSymbolicLink(codexToml.toPath()))
        flag.delete()
        assertEquals(0, runTools("disable"))
        assertTrue(Files.isSymbolicLink(codexToml.toPath()))
    }
}
