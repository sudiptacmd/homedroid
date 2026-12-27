package dev.homedroid

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Non-blocking cached bridge to the T3 Code CLI running inside its Debian OCI rootfs.
 *
 * Polled endpoints (`GET /api/modules`) MUST call [cachedStatus], which never runs `proot`
 * synchronously and refreshes on a background daemon thread when stale.
 */
object T3Code {
    private const val CACHE_TTL_MS = 15_000L
    private const val STATUS_TIMEOUT_SEC = 15L
    private const val ACTION_TIMEOUT_SEC = 25L
    private const val TOOLS_TIMEOUT_SEC = 300L
    private const val PUBLISH_PROMPT_WAIT_MS = 12_000L
    private const val PUBLISH_FLOW_TIMEOUT_MS = 600_000L

    private data class CacheEntry(
        val status: T3CodeCore.Status = T3CodeCore.Status(),
        val updatedAtMs: Long = 0L,
        val generation: Long = 0L,
    )

    private val cache = AtomicReference(CacheEntry())
    private val refreshing = AtomicBoolean(false)
    private val publishProc = AtomicReference<Process?>(null)
    private val publishLock = Any()
    private val agentToolsLock = Any()
    private var agentToolsRunning = false
    private var agentToolsGen = 0L
    private var agentToolsLastError: String? = null

    /** Returns cached T3 Connect + pairing state immediately; triggers background refresh if stale. */
    fun cachedStatus(
        alpine: Alpine,
        apps: Apps,
        app: AppDef,
        tailscaleDns: String?,
    ): T3CodeCore.Status {
        val now = System.currentTimeMillis()
        val entry = cache.get()
        if (now - entry.updatedAtMs >= CACHE_TTL_MS &&
            runtimeInstalled(apps, app) &&
            refreshing.compareAndSet(false, true)
        ) {
            Thread({
                try {
                    refresh(alpine, apps, app, tailscaleDns)
                } finally {
                    refreshing.set(false)
                }
            }, "homedroid-t3code-status").apply {
                isDaemon = true
                start()
            }
        }
        return sanitize(entry.status, tailscaleDns, now)
    }

    /** Current state, asking the CLI: for screens that need it right away. Blocks for a few seconds; never call it from a polled endpoint. */
    fun status(alpine: Alpine, apps: Apps, app: AppDef, tailscaleDns: String?): T3CodeCore.Status {
        if (runtimeInstalled(apps, app)) refresh(alpine, apps, app, tailscaleDns)
        return sanitize(cache.get().status, tailscaleDns, System.currentTimeMillis())
    }

    /** Turns T3 Code's own tailnet address on or off; saved only once Tailscale accepted it. Returns an error message, or null. */
    @Synchronized
    fun setTailscale(paths: Paths, cfg: Config, on: Boolean): String? {
        if (on && !cfg.tailscaleEnabled) return "Turn on Tailscale first"
        if (cfg.tailscaleEnabled) {
            val tailscale = Tailscale(paths, cfg)
            TailscaleServeCore.parseRoutes(cfg.tailscaleAppRoutes)
                .filter { it.app == T3CodeCore.APP_ID && (!on || it != T3CodeCore.ROUTE) }
                .forEach { old -> tailscale.publish(old, false)?.let { return it } }
            if (on) tailscale.publish(T3CodeCore.ROUTE, true)?.let { return it }
        }
        cfg.editTailscaleAppRoutes { T3CodeCore.withTailnetRoute(it, on) }
        // Userspace tailscaled exposes MagicDNS/tailnet dialing to proot apps via its local proxy,
        // which T3 Code needs to link and reach peer environments (*.ts.net).
        if (on && !cfg.tailscaleProxy) cfg.tailscaleProxy = true
        return null
    }

    /** Mobile notifications without a tunnel. Turning them on may leave a browser sign-in to finish. */
    fun setPush(
        alpine: Alpine, apps: Apps, app: AppDef, on: Boolean, tailscaleDns: String?, onLinked: () -> Unit,
    ): T3CodeCore.Status {
        val now = status(alpine, apps, app, tailscaleDns)
        return when {
            on && now.error != null -> now
            on && now.connectOn() -> now.copy(error = "T3 Connect already sends notifications")
            on && now.linked -> setPublish(alpine, apps, app, true, tailscaleDns)
            on -> startPublishOnly(alpine, apps, app, tailscaleDns, onLinked)
            publishProc.get() != null -> cancelPublishOnly(tailscaleDns)
            now.linked && now.isPublishOnly() -> setPublish(alpine, apps, app, false, tailscaleDns)
            else -> now
        }
    }

    /** Full T3 Connect for the account [email]; off withdraws the request or the link. */
    fun setConnect(alpine: Alpine, apps: Apps, app: AppDef, email: String?, tailscaleDns: String?): T3CodeCore.Status {
        val now = status(alpine, apps, app, tailscaleDns)
        if (email == null) {
            return when {
                now.hasPendingRequest() -> cancelConnectRequest(alpine, apps, app, tailscaleDns)
                now.linked && !now.isPublishOnly() -> unlinkConnect(alpine, apps, app, tailscaleDns)
                else -> now
            }
        }
        if (now.connectOn() || now.error != null) return now
        // Finishing an older notifications sign-in later would link the phone a second time.
        if (publishProc.get() != null) cancelPublishOnly(tailscaleDns)
        // A notifications-only link has no tunnel, and the CLI refuses a second link on top of it.
        if (now.linked) unlinkConnect(alpine, apps, app, tailscaleDns).let { if (it.error != null) return it }
        return connectFor(alpine, apps, app, email, tailscaleDns)
    }

    /** Keeps `/opt/t3code/agent-tools.sh` and its enabled flag in sync with [enabled] on disk. */
    fun syncAgentToolsFiles(apps: Apps, app: AppDef, enabled: Boolean) = synchronized(agentToolsLock) {
        syncAgentToolsFilesLocked(apps, app, enabled)
    }

    private fun syncAgentToolsFilesLocked(apps: Apps, app: AppDef, enabled: Boolean) {
        val runtimeDir = File(apps.dataDir(app), "runtime").apply { mkdirs() }
        val scriptFile = File(runtimeDir, T3CodeCore.AGENT_TOOLS_SCRIPT_NAME)
        val want = T3CodeCore.agentToolsScript()
        if (!scriptFile.isFile || runCatching { scriptFile.readText() }.getOrNull() != want) {
            val tmp = File(runtimeDir, ".${T3CodeCore.AGENT_TOOLS_SCRIPT_NAME}.tmp")
            tmp.writeText(want)
            tmp.setExecutable(true, false)
            if (!tmp.renameTo(scriptFile)) {
                scriptFile.writeText(want)
                scriptFile.setExecutable(true, false)
                tmp.delete()
            }
        }
        val flag = File(runtimeDir, T3CodeCore.AGENT_TOOLS_FLAG_NAME)
        if (enabled) {
            if (!flag.exists()) runCatching { flag.writeText("1\n") }
        } else {
            flag.delete()
            File(runtimeDir, T3CodeCore.AGENT_TOOLS_ERROR_NAME).delete()
        }
    }

    /** Non-blocking snapshot of Agent tools state for polled endpoints and settings sheets. */
    fun agentToolsSnapshot(apps: Apps, app: AppDef, enabled: Boolean): Triple<Boolean, String?, String?> {
        if (!enabled) return Triple(false, null, null)
        val imageKey = app.services.firstOrNull()?.image ?: "server"
        val ready = T3CodeCore.readAgentToolsReady(apps.imageDir(app, imageKey))
        val runtimeDir = File(apps.dataDir(app), "runtime")
        val diskErr = T3CodeCore.readAgentToolsError(runtimeDir)
        val (running, memErr) = synchronized(agentToolsLock) { agentToolsRunning to agentToolsLastError }
        val (state, error) = T3CodeCore.resolveAgentToolsState(
            enabled = true,
            installing = running,
            readyOnDisk = ready,
            lastError = memErr ?: diskErr,
        )
        return Triple(true, state, error)
    }

    /**
     * Enables or disables optional Debian agent tools + phone guide without restarting `t3code-server`.
     * Enabling runs `agent-tools.sh enable` asynchronously so slow networks never block HTTP or UI.
     */
    fun setAgentTools(
        alpine: Alpine,
        apps: Apps,
        app: AppDef,
        cfg: Config,
        on: Boolean,
        tailscaleDns: String?,
        onFinished: () -> Unit = {},
    ): T3CodeCore.Status {
        val gen: Long
        synchronized(agentToolsLock) {
            cfg.t3CodeAgentToolsEnabled = on
            syncAgentToolsFilesLocked(apps, app, on)
            gen = ++agentToolsGen
            agentToolsLastError = null
            agentToolsRunning = on
        }
        if (!on) {
            exec(alpine, apps, app, T3CodeCore.agentToolsCommand(false), STATUS_TIMEOUT_SEC)
            return cachedStatus(alpine, apps, app, tailscaleDns).copy(
                agentToolsOn = false,
                agentToolsState = null,
                agentToolsError = null,
                error = null,
            )
        }
        Thread({
            var notify = false
            try {
                val res = exec(alpine, apps, app, T3CodeCore.agentToolsCommand(true), TOOLS_TIMEOUT_SEC)
                synchronized(agentToolsLock) {
                    if (agentToolsGen == gen) {
                        agentToolsLastError = if (res.exitCode != 0) {
                            val runtimeDir = File(apps.dataDir(app), "runtime")
                            T3CodeCore.readAgentToolsError(runtimeDir)
                                ?: res.errorMessage("Could not install agent tools")
                        } else null
                        agentToolsRunning = false
                        notify = true
                    }
                }
            } finally {
                synchronized(agentToolsLock) {
                    if (agentToolsGen == gen) {
                        agentToolsRunning = false
                        notify = true
                    }
                }
                if (notify) runCatching(onFinished)
            }
        }, "homedroid-t3code-tools").apply {
            isDaemon = true
            start()
        }
        val (toolsOn, state, toolsErr) = agentToolsSnapshot(apps, app, true)
        return cachedStatus(alpine, apps, app, tailscaleDns).copy(
            agentToolsOn = toolsOn,
            agentToolsState = state,
            agentToolsError = toolsErr,
            error = null,
        )
    }

    /** Clears cached status and cancels any in-flight publish-only sign-in process. */
    fun clearCache() {
        synchronized(publishLock) {
            publishProc.getAndSet(null)?.destroyForcibly()
            cache.updateAndGet { prev -> CacheEntry(generation = prev.generation + 1L) }
        }
        synchronized(agentToolsLock) {
            agentToolsGen++
            agentToolsRunning = false
            agentToolsLastError = null
        }
    }

    /** Files a headless T3 Connect host enrollment request (`t3 connect --for <email> --json`). */
    fun connectFor(
        alpine: Alpine,
        apps: Apps,
        app: AppDef,
        email: String,
        tailscaleDns: String?,
    ): T3CodeCore.Status {
        val argv = T3CodeCore.connectForCommand(email)
        val prev = cache.get()
        if (!runtimeInstalled(apps, app)) {
            return prev.status.copy(error = "T3 Code is still downloading its runtime; try again in a moment")
        }
        val res = exec(alpine, apps, app, argv, ACTION_TIMEOUT_SEC)
        val parsed = res.stdout?.let { T3CodeCore.parseConnectRequest(it) }
        if (res.exitCode != 0 || parsed == null) {
            val msg = res.errorMessage("Could not start T3 Connect request")
            return prev.status.copy(error = msg)
        }
        return commitIfUnchanged(prev.generation, tailscaleDns) { cur ->
            if (parsed.status == "already_linked") {
                cur.copy(
                    linked = true,
                    desired = true,
                    revoked = false,
                    requestStatus = null,
                    requestCode = null,
                    requestFor = null,
                    requestExpiresAt = null,
                    error = null,
                )
            } else {
                cur.copy(
                    requestStatus = parsed.status,
                    requestCode = parsed.code,
                    requestFor = parsed.maskedAddress,
                    requestExpiresAt = parsed.expiresAt,
                    error = parsed.lastError,
                )
            }
        }
    }

    /** Cancels a pending T3 Connect enrollment request (`t3 connect request cancel`). */
    fun cancelConnectRequest(
        alpine: Alpine,
        apps: Apps,
        app: AppDef,
        tailscaleDns: String?,
    ): T3CodeCore.Status {
        val prev = cache.get()
        if (!runtimeInstalled(apps, app)) {
            return prev.status.copy(error = "T3 Code is still downloading its runtime; try again in a moment")
        }
        val res = exec(alpine, apps, app, T3CodeCore.connectCancelCommand(), ACTION_TIMEOUT_SEC)
        if (res.exitCode != 0) {
            return prev.status.copy(error = res.errorMessage("Could not cancel T3 Connect request"))
        }
        return commitIfUnchanged(prev.generation, tailscaleDns) { cur ->
            cur.copy(
                requestStatus = null,
                requestCode = null,
                requestFor = null,
                requestExpiresAt = null,
                error = null,
            )
        }
    }

    /** Unlinks this host from T3 Connect (`t3 connect unlink`). */
    fun unlinkConnect(
        alpine: Alpine,
        apps: Apps,
        app: AppDef,
        tailscaleDns: String?,
    ): T3CodeCore.Status {
        val prev = cache.get()
        if (!runtimeInstalled(apps, app)) {
            return prev.status.copy(error = "T3 Code is still downloading its runtime; try again in a moment")
        }
        val res = exec(alpine, apps, app, T3CodeCore.connectUnlinkCommand(), ACTION_TIMEOUT_SEC)
        if (res.exitCode != 0) {
            return prev.status.copy(error = res.errorMessage("Could not unlink T3 Connect"))
        }
        synchronized(publishLock) {
            publishProc.getAndSet(null)?.destroyForcibly()
            return commitIfUnchanged(prev.generation, tailscaleDns) { cur ->
                cur.copy(
                    linked = false,
                    desired = false,
                    revoked = false,
                    relayUrl = null,
                    linkMode = null,
                    publishAgentActivity = false,
                    publishAuthUrl = null,
                    publishAuthCode = null,
                    requestStatus = null,
                    requestCode = null,
                    requestFor = null,
                    requestExpiresAt = null,
                    error = null,
                )
            }
        }
    }

    /**
     * Starts headless `t3 connect link --publish-only --headless` (mobile push notifications
     * without starting a `cloudflared` tunnel). Waits briefly for the browser sign-in URL/code
     * so the dashboard card can render it immediately, then watches completion in the background
     * and invokes [onLinked] once authorized so `t3code-server` reconciles.
     */
    fun startPublishOnly(
        alpine: Alpine,
        apps: Apps,
        app: AppDef,
        tailscaleDns: String?,
        onLinked: () -> Unit,
    ): T3CodeCore.Status {
        if (!runtimeInstalled(apps, app)) {
            return cache.get().status.copy(error = "T3 Code is still downloading its runtime; try again in a moment")
        }
        val cmd = buildCommand(alpine, apps, app, T3CodeCore.connectPublishOnlyLinkCommand())
            ?: return cache.get().status.copy(error = "T3 Code rootfs not installed")
        return startPublishOnlyProcess(
            startProcess = {
                ProcessBuilder(cmd).apply {
                    environment().putAll(processEnv(alpine, apps, app))
                    redirectErrorStream(true)
                }.start()
            },
            tailscaleDns = tailscaleDns,
            promptWaitMs = PUBLISH_PROMPT_WAIT_MS,
            flowTimeoutMs = PUBLISH_FLOW_TIMEOUT_MS,
            onLinked = onLinked,
        )
    }

    internal fun startPublishOnlyProcess(
        startProcess: () -> Process,
        tailscaleDns: String?,
        promptWaitMs: Long = PUBLISH_PROMPT_WAIT_MS,
        flowTimeoutMs: Long = PUBLISH_FLOW_TIMEOUT_MS,
        onLinked: () -> Unit = {},
    ): T3CodeCore.Status {
        val proc = try {
            startProcess()
        } catch (e: Exception) {
            return sanitize(
                cache.get().status.copy(error = e.message ?: "Could not start publish-only sign-in"),
                tailscaleDns,
                System.currentTimeMillis(),
            )
        }
        val startGen: Long
        synchronized(publishLock) {
            publishProc.getAndSet(proc)?.destroyForcibly()
            // A superseded sign-in link is dead: drop it now, its own reader no longer cleans up.
            startGen = cache.updateAndGet { cur ->
                CacheEntry(
                    status = cur.status.copy(publishAuthUrl = null, publishAuthCode = null, error = null),
                    updatedAtMs = cur.updatedAtMs,
                    generation = cur.generation + 1L,
                )
            }.generation
        }

        val promptLatch = CountDownLatch(1)
        val finishedLatch = CountDownLatch(1)
        val promptRef = AtomicReference<T3CodeCore.DeviceAuthPrompt?>(null)
        val doneRef = AtomicReference<Int?>(null)
        val timedOut = AtomicBoolean(false)
        val output = StringBuilder()

        // Watchdog guarantees hanging stdout cannot leak the process or reader thread.
        Thread({
            try {
                if (!finishedLatch.await(flowTimeoutMs, TimeUnit.MILLISECONDS)) {
                    timedOut.set(true)
                    proc.destroyForcibly()
                }
            } catch (_: InterruptedException) {
                // Exit cleanly.
            }
        }, "homedroid-t3code-publish-watchdog").apply {
            isDaemon = true
            start()
        }

        Thread({
            try {
                // Destroying the process makes a blocked read throw; the completion below must still run,
                // or the expired sign-in link would stay in the cache.
                try { proc.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        synchronized(output) {
                            if (output.length < 16 * 1024) output.append(line).append('\n')
                            val parsed = T3CodeCore.parseDeviceAuthPrompt(output.toString())
                            if (parsed != null && (promptRef.get() == null || parsed.code != null)) {
                                promptRef.set(parsed)
                                if (parsed.code != null) promptLatch.countDown()
                            }
                        }
                    }
                } } catch (_: java.io.IOException) {
                    // Stream closed: fall through to the exit code.
                }
                val rc = if (timedOut.get()) {
                    -1
                } else if (proc.waitFor(5, TimeUnit.SECONDS)) {
                    proc.exitValue()
                } else {
                    proc.destroyForcibly()
                    -1
                }
                doneRef.set(rc)
                promptLatch.countDown()
                var invokeOnLinked = false
                synchronized(publishLock) {
                    if (publishProc.compareAndSet(proc, null)) {
                        val now = System.currentTimeMillis()
                        if (rc == 0) {
                            cache.updateAndGet { cur ->
                                CacheEntry(
                                    status = cur.status.copy(
                                        desired = true,
                                        linked = true,
                                        revoked = false,
                                        linkMode = "publish_only",
                                        publishAgentActivity = true,
                                        publishAuthUrl = null,
                                        publishAuthCode = null,
                                        error = null,
                                    ),
                                    updatedAtMs = now,
                                    generation = cur.generation + 1L,
                                )
                            }
                            invokeOnLinked = true
                        } else {
                            val errMsg = if (timedOut.get()) {
                                "Publish-only sign-in timed out"
                            } else {
                                firstErrorLine(output) ?: "Publish-only sign-in did not complete"
                            }
                            cache.updateAndGet { cur ->
                                CacheEntry(
                                    status = cur.status.copy(
                                        publishAuthUrl = null,
                                        publishAuthCode = null,
                                        error = errMsg,
                                    ),
                                    updatedAtMs = now,
                                    generation = cur.generation + 1L,
                                )
                            }
                        }
                    }
                }
                if (invokeOnLinked) runCatching(onLinked)
            } catch (_: Exception) {
                promptLatch.countDown()
                synchronized(publishLock) { publishProc.compareAndSet(proc, null) }
            } finally {
                finishedLatch.countDown()
            }
        }, "homedroid-t3code-publish-only").apply {
            isDaemon = true
            start()
        }

        promptLatch.await(promptWaitMs, TimeUnit.MILLISECONDS)
        val now = System.currentTimeMillis()
        synchronized(publishLock) {
            val active = publishProc.get() === proc
            val rc = doneRef.get()
            val prompt = promptRef.get()
            if (!active) {
                // Already completed, cancelled, cleared, or superseded: never clobber current cache.
                return sanitize(cache.get().status, tailscaleDns, now)
            }
            if (prompt != null) {
                val updated = cache.updateAndGet { cur ->
                    if (cur.generation != startGen) cur
                    else CacheEntry(
                        status = cur.status.copy(
                            publishAuthUrl = prompt.url,
                            publishAuthCode = prompt.code,
                            error = null,
                        ),
                        updatedAtMs = now,
                        generation = cur.generation + 1L,
                    )
                }
                return sanitize(updated.status, tailscaleDns, now)
            }
            if (rc == null) {
                // Prompt wait timed out with no URL: kill the stalled process so nothing leaks.
                if (publishProc.compareAndSet(proc, null)) {
                    proc.destroyForcibly()
                    finishedLatch.countDown()
                }
                val errMsg = firstErrorLine(output) ?: "Timed out waiting for T3 Connect sign-in link"
                return sanitize(cache.get().status.copy(error = errMsg), tailscaleDns, now)
            }
            // Process exited right before clearing publishProc; return sanitized state without clobbering.
            val errMsg = firstErrorLine(output) ?: "Could not start publish-only sign-in"
            return sanitize(
                if (rc == 0) cache.get().status else cache.get().status.copy(error = errMsg),
                tailscaleDns,
                now,
            )
        }
    }

    /** Cancels an active publish-only device sign-in flow. */
    fun cancelPublishOnly(tailscaleDns: String?): T3CodeCore.Status {
        val now = System.currentTimeMillis()
        val updated = synchronized(publishLock) {
            publishProc.getAndSet(null)?.destroyForcibly()
            cache.updateAndGet { cur ->
                CacheEntry(
                    status = cur.status.copy(publishAuthUrl = null, publishAuthCode = null, error = null),
                    updatedAtMs = now,
                    generation = cur.generation + 1L,
                )
            }
        }
        return sanitize(updated.status, tailscaleDns, now)
    }

    /** Toggles mobile push notifications (`t3 connect publish [--disable]`). */
    fun setPublish(
        alpine: Alpine,
        apps: Apps,
        app: AppDef,
        enabled: Boolean,
        tailscaleDns: String?,
    ): T3CodeCore.Status {
        val prev = cache.get()
        if (!runtimeInstalled(apps, app)) {
            return prev.status.copy(error = "T3 Code is still downloading its runtime; try again in a moment")
        }
        val res = exec(alpine, apps, app, T3CodeCore.publishToggleCommand(enabled), ACTION_TIMEOUT_SEC)
        if (res.exitCode != 0) {
            return prev.status.copy(error = res.errorMessage("Could not update mobile notifications"))
        }
        return commitIfUnchanged(prev.generation, tailscaleDns) { cur ->
            cur.copy(publishAgentActivity = enabled, error = null)
        }
    }

    /** Mints a one-time direct pairing token (`t3 auth pairing create --json`). */
    fun createPairing(
        alpine: Alpine,
        apps: Apps,
        app: AppDef,
        tailscaleDns: String?,
    ): T3CodeCore.Status {
        val prev = cache.get()
        if (!runtimeInstalled(apps, app)) {
            return prev.status.copy(error = "T3 Code is still downloading its runtime; try again in a moment")
        }
        val res = exec(alpine, apps, app, T3CodeCore.createPairingCommand(), STATUS_TIMEOUT_SEC)
        val pairing = res.stdout?.let { T3CodeCore.parsePairing(it, tailscaleDns) }
        if (res.exitCode != 0 || pairing == null) {
            return prev.status.copy(error = res.errorMessage("Could not create pairing token"))
        }
        return commitIfUnchanged(prev.generation, tailscaleDns) { cur ->
            cur.copy(
                pairToken = pairing.token,
                pairUrl = pairing.url,
                pairExpiresAt = pairing.expiresAt,
                error = null,
            )
        }
    }

    internal fun currentStatusForTest(tailscaleDns: String? = null): T3CodeCore.Status =
        synchronized(publishLock) { sanitize(cache.get().status, tailscaleDns, System.currentTimeMillis()) }

    internal fun hasActivePublishProcessForTest(): Boolean = synchronized(publishLock) { publishProc.get() != null }

    private fun commitIfUnchanged(
        expectedGen: Long,
        tailscaleDns: String?,
        transform: (T3CodeCore.Status) -> T3CodeCore.Status,
    ): T3CodeCore.Status {
        val now = System.currentTimeMillis()
        val updated = cache.updateAndGet { cur ->
            if (cur.generation != expectedGen) cur
            else CacheEntry(
                status = transform(cur.status),
                updatedAtMs = now,
                generation = cur.generation + 1L,
            )
        }
        return sanitize(updated.status, tailscaleDns, now)
    }

    private fun firstErrorLine(output: StringBuilder): String? = synchronized(output) {
        output.toString().lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !it.equals("ERROR", ignoreCase = true) }
            ?.take(200)
    }

    private fun refresh(alpine: Alpine, apps: Apps, app: AppDef, tailscaleDns: String?) {
        val startEntry = cache.get()
        val statusRes = exec(alpine, apps, app, T3CodeCore.connectStatusCommand(), STATUS_TIMEOUT_SEC)
        val connect = statusRes.stdout?.let { T3CodeCore.parseConnectStatus(it) }
        val req = if (connect != null && !connect.linked) {
            exec(alpine, apps, app, T3CodeCore.connectRequestStatusCommand(), STATUS_TIMEOUT_SEC)
                .takeIf { it.exitCode == 0 }
                ?.stdout
                ?.let { T3CodeCore.parseConnectRequest(it) }
                ?.takeIf { it.status == "pending" || it.status == "approved" }
        } else {
            null
        }
        val prev = startEntry.status
        val now = System.currentTimeMillis()
        val keepPair = prev.hasActivePairing(now)
        val hasPublish = publishProc.get() != null
        val next = if (connect != null) {
            T3CodeCore.Status(
                linked = connect.linked,
                desired = connect.desired,
                revoked = connect.revoked,
                relayUrl = connect.relayUrl,
                relayClientStatus = connect.relayClientStatus,
                linkMode = connect.linkMode,
                publishAgentActivity = connect.publishAgentActivity,
                publishAuthUrl = if (hasPublish) prev.publishAuthUrl else null,
                publishAuthCode = if (hasPublish) prev.publishAuthCode else null,
                requestStatus = req?.status,
                requestCode = req?.code,
                requestFor = req?.maskedAddress,
                requestExpiresAt = req?.expiresAt,
                pairToken = if (keepPair) prev.pairToken else null,
                pairUrl = if (keepPair) prev.pairUrl else null,
                pairExpiresAt = if (keepPair) prev.pairExpiresAt else null,
                error = req?.lastError,
            )
        } else {
            prev.copy(
                pairToken = if (keepPair) prev.pairToken else null,
                pairUrl = if (keepPair) prev.pairUrl else null,
                pairExpiresAt = if (keepPair) prev.pairExpiresAt else null,
                error = statusRes.errorMessage("Could not query T3 Code status"),
            )
        }
        cache.compareAndSet(
            startEntry,
            CacheEntry(
                status = next,
                updatedAtMs = System.currentTimeMillis(),
                generation = startEntry.generation,
            ),
        )
    }

    private fun runtimeInstalled(apps: Apps, app: AppDef): Boolean =
        File(apps.dataDir(app), "runtime/t3").canExecute()

    private fun sanitize(status: T3CodeCore.Status, tailscaleDns: String?, nowMs: Long): T3CodeCore.Status {
        val tsUrl = T3CodeCore.tailscaleUrl(tailscaleDns)
        if (!status.hasActivePairing(nowMs)) {
            return status.copy(tailscaleUrl = tsUrl, pairToken = null, pairUrl = null, pairExpiresAt = null)
        }
        val url = status.pairUrl?.takeIf { it.isNotBlank() }
            ?: T3CodeCore.fallbackPairingUrl(status.pairToken.orEmpty(), tailscaleDns)
        return status.copy(tailscaleUrl = tsUrl, pairUrl = url)
    }

    private data class ExecResult(val exitCode: Int, val stdout: String?, val stderr: String?) {
        fun errorMessage(fallback: String): String {
            val detail = (stderr ?: stdout).orEmpty()
                .lineSequence()
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() && !it.equals("ERROR", ignoreCase = true) }
            return detail?.take(200) ?: fallback
        }
    }

    private fun buildCommand(
        alpine: Alpine,
        apps: Apps,
        app: AppDef,
        argv: List<String>,
    ): List<String>? {
        val svc = app.services.firstOrNull() ?: return null
        val imageKey = svc.image ?: return null
        val rootfs = apps.imageDir(app, imageKey)
        if (!rootfs.isDirectory) return null
        val image = ImageConfig.read(rootfs)
        val dataDir = apps.dataDir(app)
        val binds = svc.binds.mapNotNull { (host, guest) ->
            val path = when {
                host.startsWith("@data/") -> File(dataDir, host.removePrefix("@data/")).also { it.mkdirs() }.path
                host == "@storage" -> File(dataDir, "storage").also { it.mkdirs() }.path
                else -> null
            }
            path?.let { it to guest }
        } + listOfNotNull(Apps.linkStore(dataDir, svc)?.let { it.path to it.path })
        return alpine.command(
            argv = argv,
            env = svc.env,
            binds = binds,
            rootfs = rootfs,
            workdir = image?.workdir ?: "/root",
            baseEnv = image?.env ?: Alpine.BASE_ENV,
        )
    }

    /** The same proot environment as the running server: both work on the same files. */
    private fun processEnv(alpine: Alpine, apps: Apps, app: AppDef): Map<String, String> =
        alpine.processEnv() + Apps.linkStoreEnv(app.services.firstOrNull()?.let { Apps.linkStore(apps.dataDir(app), it) })

    private fun exec(
        alpine: Alpine,
        apps: Apps,
        app: AppDef,
        argv: List<String>,
        timeoutSec: Long,
    ): ExecResult {
        val cmd = buildCommand(alpine, apps, app, argv)
            ?: return ExecResult(-1, null, "T3 Code rootfs not installed")
        return try {
            val pb = ProcessBuilder(cmd)
            pb.environment().putAll(processEnv(alpine, apps, app))
            val proc = pb.start()
            val outBuf = StringBuilder()
            val errBuf = StringBuilder()
            val tOut = Thread { proc.inputStream.bufferedReader(Charsets.UTF_8).use { outBuf.append(it.readText()) } }.apply {
                isDaemon = true; start()
            }
            val tErr = Thread { proc.errorStream.bufferedReader(Charsets.UTF_8).use { errBuf.append(it.readText()) } }.apply {
                isDaemon = true; start()
            }
            val finished = proc.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                return ExecResult(-1, null, "Timed out waiting for T3 Code CLI")
            }
            tOut.join(1000)
            tErr.join(1000)
            ExecResult(proc.exitValue(), outBuf.toString(), errBuf.toString())
        } catch (e: Exception) {
            ExecResult(-1, null, e.message ?: "Could not execute T3 Code CLI")
        }
    }
}
