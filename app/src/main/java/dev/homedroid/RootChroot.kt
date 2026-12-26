package dev.homedroid

import android.content.Context
import android.os.Process
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Experimental: run supervised module daemons in a real chroot of the Alpine rootfs, as root, instead of
 * through proot. proot's ptrace makes file and network I/O slow; a chroot has none of that cost.
 *
 * SECURITY TRADE-OFF: chrooted modules run as real root (uid 0, with the root manager's SELinux context),
 * not as the fake root proot gives them. A compromised or buggy module can read and change anything on the
 * phone. That is why this is opt-in, off by default and labelled experimental; proot stays the default and
 * the fallback. Only supervised module daemons switch: the user's shell and terminal, installs and `apk`
 * runs, deployments, network tools and pulled OCI images stay on proot, and so does any daemon that needs
 * System V IPC (the kernel has none; proot emulates it).
 *
 * How it hangs together:
 * - [Alpine.daemonCommand] asks [wants] (cached flags only, no root calls) and, if so, builds the launcher
 *   command with [RootChrootCore.launchCommand]. When root becomes unavailable the daemons simply start under proot.
 * - [apply] probes (`unshare`, `chroot`, `mount --bind`, the rootfs and its hard-link symlinks) and caches the result;
 *   only a change in whether chroot is used triggers a reconcile (apply runs again after every reconcile).
 * - Stopping: the Supervisor can only signal its own `su` client, never the root processes behind it, so for chroot
 *   daemons [stopHook] asks the launcher to signal every process in the daemon's private mount namespace
 *   (it recorded the namespace in a pid file). The launcher also watches the su client and ends the daemon
 *   within seconds if the app dies, and kills an older daemon of the same name before starting.
 * - A daemon whose launch fails three times in a row falls back to proot ([RootChrootCore.Fallback]).
 * - Files a root daemon creates belong to root, and proot (the app's uid) can't write them: [handbackHook] returns
 *   them with chown/chcon after a daemon left the chroot and before it starts under proot; [revert] does it once more.
 * - Each root step is noted in [RootAudit] before and after it runs, so the log survives a phone that resets.
 */
object RootChroot : RootFeature {
    override val id = "chroot"

    @Volatile private var ready = false
    @Volatile private var probe: RootChrootCore.Probe? = null
    @Volatile private var shell: RootShell? = null
    @Volatile private var launcherWritten = false
    /** [revert] is running: root is still there for [handbackHook] even if the master switch stopped waiting for it. */
    @Volatile private var reverting = false
    private val fallback = RootChrootCore.Fallback()

    // ---- the cheap side: used while building specs, never calls root --------------------------

    private fun dir(ctx: Context) = File(ctx.filesDir, RootChrootCore.DIR)
    private fun owed(ctx: Context) = File(dir(ctx), RootChrootCore.OWED_FILE)

    /** Whether new module daemons are built for the chroot. */
    fun active(ctx: Context): Boolean {
        val cfg = Config(ctx)
        if (!cfg.rootEnabled || !cfg.rootFeatureEnabled(id)) return false
        val denied = Root.get(ctx).state() == RootCore.State.DENIED
        return RootChrootCore.active(true, true, denied, ready, File(dir(ctx), RootChrootCore.READY_FILE).exists())
    }

    /** Whether daemon [name] should run in the chroot now. */
    fun wants(ctx: Context, name: String, alpineRootfs: Boolean, sysvipc: Boolean): Boolean =
        RootChrootCore.eligible(alpineRootfs, sysvipc, name) && !fallback.isFallback(name) && active(ctx)

    /** The argv for [name]; null if the launcher can't be put in place (then the daemon runs under proot). */
    fun launchCommand(
        ctx: Context, paths: Paths, alpine: Alpine, name: String, argv: List<String>, env: Map<String, String>,
        binds: List<Pair<String, String>>, workdir: String, baseEnv: Map<String, String>,
    ): List<String>? {
        val launcher = ensureLauncher(ctx) ?: return null
        val chrootBinds = alpine.chrootBinds(binds)
        prepareMountPoints(alpine.root, chrootBinds, aliasesFor(alpine.root))
        owed(ctx).let { if (!it.exists()) writeDurably(it, "1\n".toByteArray()) }
        val su = RootCore.SU_PATHS.firstOrNull { File(it).exists() } ?: RootCore.SU_PATHS.first()
        return RootChrootCore.launchCommand(
            su, RootChrootCore.rootLauncherPath(ctx.packageName), name, alpine.root.path, workdir, aliasesFor(alpine.root), chrootBinds,
            baseEnv.plus(env).map { (k, v) -> "$k=$v" } + argv,
        )
    }

    private fun aliasesFor(rootfs: File): List<String> =
        RootChrootCore.aliases(rootfs.path, runCatching { rootfs.canonicalPath }.getOrDefault(rootfs.path))

    /**
     * Creates the mount points as the app, not as root: folders root made would be owned by root, and proot and the
     * app's own deletes couldn't remove them. Mount points that can't be made are skipped by the launcher.
     */
    private fun prepareMountPoints(rootfs: File, binds: List<RootChrootCore.Bind>, aliases: List<String>) {
        fun inRoot(guest: String) = File(rootfs, guest.trimStart('/'))
        for (a in aliases) runCatching { inRoot(a).mkdirs() }
        for (b in binds) runCatching {
            val target = inRoot(b.guest)
            if (target.exists()) return@runCatching
            val host = File(b.host)
            if (host.isDirectory) target.mkdirs()
            else if (host.exists()) { target.parentFile?.mkdirs(); target.createNewFile() }
        }
    }

    /** Writes the launcher once per app process (the asset is the only source; edits on the phone are overwritten). */
    /** SHA-256 of the launcher in the APK: what root checks the copy against before installing it. */
    private fun launcherSha(ctx: Context): String {
        val bytes = ctx.assets.open("chroot-launcher.sh").use { it.readBytes() }
        return java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }

    @Synchronized private fun ensureLauncher(ctx: Context): File? {
        val f = File(dir(ctx), RootChrootCore.LAUNCHER_FILE)
        if (launcherWritten && f.isFile) return f
        return try {
            dir(ctx).mkdirs()
            File(dir(ctx), RootChrootCore.PROBE_DIR).mkdirs()
            val text = ctx.assets.open("chroot-launcher.sh").use { it.readBytes() }
            if (!f.isFile || !f.readBytes().contentEquals(text)) f.writeBytes(text)
            f.setReadable(true, false)
            launcherWritten = true
            f
        } catch (_: Exception) {
            null
        }
    }

    // ---- hooks for the Supervisor ---------------------------------------------------------------

    /** Signals a chroot daemon's whole namespace as root. False for everything else (proot daemons are left to the Supervisor). */
    fun stopHook(ctx: Context): (Spec, Boolean) -> Boolean = hook@{ spec, force ->
        if (!RootChrootCore.isChroot(spec.command)) return@hook false
        val sh = shell ?: return@hook false
        // Never open `su` on our own: after the master switch is turned off nothing may call it.
        if (!Root.get(ctx).ready) return@hook false
        val launcher = RootChrootCore.rootLauncherPath(ctx.packageName)
        sh.run(RootChrootCore.stopCommand(launcher, if (force) "KILL" else "TERM", listOf(spec.name)), 10_000).ok
    }

    /** A chroot daemon exited after [ranMs]: counts failed launches and falls back to proot after repeated ones. */
    fun exitHook(ctx: Context): (Spec, Int, Long) -> Unit = hook@{ spec, code, ranMs ->
        if (!RootChrootCore.isChroot(spec.command)) return@hook
        if (!fallback.record(spec.name, code, ranMs)) return@hook
        val reason = RootChrootCore.reasonCode(code)
        Jobs.line("Chroot: ${spec.name} falls back to proot ($reason, exit $code)")
        ServerService.reconcile(ctx)
    }

    /** Between a daemon's last moment in the chroot and its first under proot: ends what is left of it, then returns its files. */
    fun handbackHook(ctx: Context): (List<Spec>, List<Spec>) -> Unit = hook@{ stopped, starting ->
        val names = RootChrootCore.handback(stopped, starting)
        if (names.isEmpty()) return@hook
        val sh = shell ?: return@hook
        // As in [stopHook]: never open `su` after the master switch is off. [revert] waits for this to finish.
        if (!Root.get(ctx).ready && !reverting) return@hook
        audit(ctx, "files back to the app: ${names.joinToString()}")
        sh.run(RootChrootCore.stopAllCommand(RootChrootCore.rootLauncherPath(ctx.packageName), names), 20_000)
        val fix = sh.run(RootChrootCore.chownCommand(Process.myUid(), chownDirs(Paths(ctx))), HANDBACK_MS)
        audit(ctx, "files back to the app: ${if (fix.ok) "done" else "failed (${fix.code})"}")
        if (!fix.ok) Jobs.line("Chroot: some files may still belong to root (${fix.code})")
    }

    private fun audit(ctx: Context, what: String) = RootAudit.log(ctx).add("chroot: $what")

    // ---- RootFeature --------------------------------------------------------------------------

    override fun apply(ctx: Context, shell: RootShell, settings: JSONObject): RootCore.Outcome {
        val app = ctx.applicationContext
        this.shell = shell
        val was = active(app)
        val paths = Paths(app)
        val alpine = Alpine(app, paths)
        if (!alpine.installed) {
            markNotReady(app)
            if (was) ServerService.reconcile(app)
            return RootCore.Outcome.unsupported("Alpine isn't installed yet: install a module first")
        }
        val appCopy = ensureLauncher(app) ?: return RootCore.Outcome.failed("Could not write the launcher")
        val launcher = RootChrootCore.rootLauncherPath(app.packageName)
        // Only while turning it on: apply runs again after every reconcile.
        if (!was) audit(app, "turning on: installing the launcher")
        val installed = shell.run(RootChrootCore.installCommand(appCopy.path, launcher, launcherSha(app)), 15_000)
        if (installed.code == RootCore.NO_SHELL_CODE) return RootCore.Outcome.NO_ROOT
        if (!installed.ok) return RootCore.Outcome.failed(installed.output.ifEmpty { "Could not install the launcher" })
        runCatching { aliasesFor(alpine.root).forEach { File(alpine.root, it.trimStart('/')).mkdirs() } }
        if (!was) audit(app, "turning on: checking the phone")
        val result = shell.run(
            RootChrootCore.probeCommand(
                launcher, alpine.root.path, File(dir(app), RootChrootCore.PROBE_DIR).path, aliasesFor(alpine.root),
            ),
            30_000,
        )
        if (result.code == RootCore.NO_SHELL_CODE) return RootCore.Outcome.NO_ROOT
        val p = RootChrootCore.parseProbe(result.output)
        probe = p
        if (!p.ok) {
            markNotReady(app)
            if (was) ServerService.reconcile(app)
            return RootCore.Outcome.unsupported("the chroot check failed at: ${p.failed}")
        }
        ready = true
        runCatching { File(dir(app), RootChrootCore.READY_FILE).writeText("1\n") }
        // Daemons of an earlier app process that no longer exist: end them (gently, then for good).
        val keep = chrootDaemonNames()
        shell.run(RootChrootCore.sweepCommand(launcher, "TERM", keep), 10_000)
        Thread({
            Thread.sleep(5_000)
            runCatching { shell.run(RootChrootCore.sweepCommand(launcher, "KILL", chrootDaemonNames()), 10_000) }
        }, "chroot-sweep").apply { isDaemon = true; start() }
        // apply runs again after every reconcile: only a real change may cause one.
        if (!was) {
            fallback.clear()
            audit(app, "turning on: check passed, restarting modules in the chroot")
            ServerService.reconcile(app)
        }
        return RootCore.Outcome.OK
    }

    /** The chroot is off but its files were never all handed back: the phone restarted or root went away meanwhile. */
    override fun settle(ctx: Context, shell: RootShell) {
        val app = ctx.applicationContext
        if (!owed(app).exists() || chrootDaemonNames().isNotEmpty()) return
        audit(app, "finishing an interrupted switch back to proot")
        shell.run(RootChrootCore.stopAllCommand(RootChrootCore.rootLauncherPath(app.packageName), emptyList()), 20_000)
        val fix = returnFiles(app, shell)
        audit(app, "finishing an interrupted switch back to proot: ${if (fix.ok) "done" else "failed (${fix.code})"}")
    }

    /** Makes every file the app's again; for good only when nothing runs in the chroot any more. */
    private fun returnFiles(app: Context, shell: RootShell): RootShell.Result {
        val fix = shell.run(RootChrootCore.chownCommand(Process.myUid(), chownDirs(Paths(app))), HANDBACK_MS)
        if (fix.ok && chrootDaemonNames().isEmpty()) owed(app).delete()
        return fix
    }

    override fun revert(ctx: Context, shell: RootShell, settings: JSONObject): RootCore.Outcome {
        reverting = true
        try { return switchBack(ctx, shell) } finally { reverting = false }
    }

    private fun switchBack(ctx: Context, shell: RootShell): RootCore.Outcome {
        val app = ctx.applicationContext
        this.shell = shell
        val launcher = RootChrootCore.rootLauncherPath(app.packageName)
        audit(app, "turning off: restarting modules under proot")
        markNotReady(app)
        fallback.clear()
        // Back to proot. The Root master switch closes the shell right after this returns and the
        // Supervisor can't stop root daemons without it, so everything is stopped here.
        ServerService.reconcile(app)
        // Long enough for [handbackHook]: the daemons stay listed until it has returned their files.
        val deadline = System.currentTimeMillis() + 30_000 + HANDBACK_MS
        while (chrootDaemonNames().isNotEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(250)
        shell.run(RootChrootCore.stopAllCommand(launcher, emptyList()), 20_000)
        val fix = returnFiles(app, shell)
        audit(app, "turning off: ${if (fix.ok) "done" else "failed (${fix.code})"}")
        return if (fix.ok) RootCore.Outcome.OK else RootCore.Outcome.of(fix.code, fix.output)
    }

    override fun status(ctx: Context, settings: JSONObject): JSONObject {
        val p = probe
        return JSONObject()
            .put("active", active(ctx))
            .put("ready", ready)
            .put("alpine", File(ctx.filesDir, "alpine/etc/alpine-release").exists())
            .put("probe", if (p == null) JSONObject.NULL else JSONObject().put("ok", p.ok).put("failed", p.failed ?: JSONObject.NULL).put("links", p.links))
            .put("modules", JSONArray(chrootDaemonNames()))
            .put("fallback", JSONArray().also { list ->
                for ((name, r) in fallback.reasons()) list.put(JSONObject().put("name", name).put("code", r.code).put("exit", r.exit))
            })
    }

    /** POST /api/root/chroot/retry: forget the fallbacks and try the chroot again. */
    override fun action(ctx: Context, shell: RootShell, settings: JSONObject, action: String, body: JSONObject): RootCore.Outcome? {
        if (action != "retry") return null
        fallback.clear()
        ServerService.reconcile(ctx.applicationContext)
        return RootCore.Outcome.OK
    }

    // ---- helpers --------------------------------------------------------------------------------

    private fun markNotReady(ctx: Context) {
        ready = false
        runCatching { File(dir(ctx), RootChrootCore.READY_FILE).delete() }
    }

    /** Names of the supervised daemons that run in the chroot right now. */
    private fun chrootDaemonNames(): List<String> =
        ServerService.supervisor?.daemons.orEmpty().filter { RootChrootCore.isChroot(it.spec.command) }.map { it.spec.name }

    /** Where chroot daemons write as root: the rootfs and the modules' data folders. */
    private fun chownDirs(paths: Paths) = listOf(File(paths.root, "alpine").path, File(paths.root, "appdata").path)

    private const val HANDBACK_MS = 120_000L
}
