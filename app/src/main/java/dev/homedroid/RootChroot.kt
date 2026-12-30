package dev.homedroid

import android.content.Context
import android.os.Process
import android.system.Os
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption

/**
 * Experimental: run supervised module daemons in a real chroot of the Alpine rootfs, as root, instead of
 * through proot. proot's ptrace makes file and network I/O slow; a chroot has none of that cost.
 *
 * SECURITY TRADE-OFF: chrooted modules run as real root (uid 0, with the root manager's SELinux context),
 * not as the fake root proot gives them. A compromised or buggy module can read and change anything on the
 * phone. That is why this is opt-in, off by default and labelled experimental; proot stays the default and
 * the fallback. Only supervised module daemons switch: the user's shell and terminal, installs and `apk`
 * runs, deployments and network tools stay on proot, pulled OCI images too unless the user opts them in, and so
 * does any module with a daemon that needs System V IPC (the kernel has none; proot emulates it).
 *
 * How it hangs together:
 * - [Services] asks [wants] once per module (cached flags only, no root calls) and, if so, [Alpine.daemonCommand] builds the launcher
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
 *   While a process of the old daemon is still alive, [startHook] keeps the module from starting.
 * - Each root step is noted in [RootAudit] before and after it runs, so the log survives a phone that resets.
 */
object RootChroot : RootFeature {
    override val id = "chroot"

    @Volatile private var ready = false
    @Volatile private var probe: RootChrootCore.Probe? = null
    /** [apply] finished once in this app process, with whatever result (see [startHook]). */
    @Volatile private var checked = false
    @Volatile private var launcherWritten = false
    /** The policy the modules were last built with, as far as [apply] knows: a change makes [apply] reconcile the modules. */
    @Volatile private var lastPolicy: RootChrootCore.Policy? = null
    /** [revert] is running: root is still there for [handbackHook] even if the master switch stopped waiting for it. */
    @Volatile private var reverting = false
    private val fallback = RootChrootCore.Fallback()
    /**
     * Daemons with a live root process, or whose files are being returned: [startHook] holds every start of their
     * module, which would share files with it. Changed only through [hold] and [release].
     */
    @Volatile private var held: Set<String> = emptySet()
    private val heldLock = Any()
    /** One handback at a time. Taken before [heldLock], never the other way round. */
    private val handbackLock = Any()

    private fun hold(names: Collection<String>) = synchronized(heldLock) { held = held + names }
    private fun release(names: Collection<String>) = synchronized(heldLock) { held = held - names.toSet() }

    // ---- the cheap side: used while building specs, never calls root --------------------------

    private fun dir(ctx: Context) = File(ctx.filesDir, RootChrootCore.DIR)
    /** Which daemons wrote files as root that were not given back yet (see [RootChrootCore.parseOwed]). It outlives the app process. */
    private fun owed(ctx: Context) = File(dir(ctx), RootChrootCore.OWED_FILE)

    private val owedLock = Any()
    /** The files of every module are being returned: nothing may enter the chroot meanwhile. Written under [owedLock]. */
    private var returning = false

    private fun moduleNames(ctx: Context) = Apps(ctx, Paths(ctx)).installed().flatMap { it.serviceNames }

    private fun owedNames(ctx: Context): Set<String> {
        val text = runCatching { owed(ctx).readText() }.getOrNull() ?: return emptySet()
        return RootChrootCore.parseOwed(text) ?: moduleNames(ctx).toSet()
    }

    /** Notes that [name] is about to write files as root. False when it can't be noted or files are being returned: then it must not start. */
    private fun enter(ctx: Context, name: String): Boolean = synchronized(owedLock) {
        if (returning) return false
        val names = owedNames(ctx)
        name in names || writeDurably(owed(ctx), RootChrootCore.formatOwed(names + name).toByteArray())
    }

    /** The files of [names] are the app's again. The file itself stays until [returnFiles] has covered everything. */
    private fun settled(ctx: Context, names: Collection<String>) = synchronized(owedLock) {
        if (owed(ctx).exists()) writeDurably(owed(ctx), RootChrootCore.formatOwed(owedNames(ctx) - names.toSet()).toByteArray())
    }

    /** The last probe passed with the launcher this version ships: root's copy is not one of an older app version. */
    private fun readyHint(ctx: Context) =
        runCatching { File(dir(ctx), RootChrootCore.READY_FILE).readText().trim() == launcherSha(ctx) }.getOrDefault(false)

    /** Whether new module daemons are built for the chroot. */
    fun active(ctx: Context): Boolean {
        val cfg = Config(ctx)
        if (!cfg.rootEnabled || !cfg.rootFeatureEnabled(id)) return false
        val denied = Root.get(ctx).state() == RootCore.State.DENIED
        return RootChrootCore.active(true, true, denied, ready, !ready && readyHint(ctx))
    }

    /** One daemon of a module, as [Services] is about to build it. */
    class Daemon(val name: String, val rootfs: File, val binds: List<Pair<String, String>>, val sysvipc: Boolean)

    /**
     * Whether a module whose [daemons] are all given should run in the chroot now (see [RootChrootCore.eligible]). Cached
     * flags and local files only. Decided once per module, so its daemons never end up in different runtimes; one that
     * fell back to proot takes the others with it.
     */
    fun wants(ctx: Context, appId: String, alpineRoot: File, daemons: List<Daemon>): Boolean {
        if (!active(ctx)) return false
        val policy = RootChrootCore.policy(Root.get(ctx).settingsOf(id))
        if (lastPolicy == null) lastPolicy = policy
        if (appId !in policy.selected || daemons.any { fallback.isFallback(it.name) }) return false
        val candidates = daemons.map { d ->
            val isAlpine = d.rootfs == alpineRoot
            RootChrootCore.Candidate(
                d.name, isAlpine, d.sysvipc,
                hasShellAndEnv = isAlpine || (RootfsCore.hasShell(d.rootfs) && RootfsCore.resolvedEnvBinary(d.rootfs) != null),
                // Android toybox treats file binds as loop devices.
                fileBind = d.binds.any { (host, _) -> host.startsWith("/") && File(host).isFile },
                aliasShadowed = !isAlpine && RootChrootCore.isAliasShadowed(aliasesFor(d.rootfs), d.binds),
            )
        }
        return policy.allows(appId, candidates)
    }

    /** The argv for [name] in [rootfs]; null if the launcher can't be put in place (then the daemon runs under proot). */
    fun launchCommand(
        ctx: Context, paths: Paths, alpine: Alpine, name: String, rootfs: File, argv: List<String>, env: Map<String, String>,
        binds: List<Pair<String, String>>, workdir: String, baseEnv: Map<String, String>,
    ): List<String>? {
        val launcher = ensureLauncher(ctx) ?: return null
        val visible = alpine.chrootBinds(rootfs, binds)
        val hosts = binds.map { File(it.first) }.filter { it.isDirectory }.map { f -> runCatching { f.canonicalPath }.getOrDefault(f.path) }
        // Alpine's /tmp stays as it is: modules under proot share it.
        val tmp = if (rootfs == alpine.root) null else RootChrootCore.tmpBind(rootfs.path, visible)
        tmp?.let { ownTmp(File(it.host)) }
        val chrootBinds = listOfNotNull(tmp) + visible + RootChrootCore.hostAliases(visible, hosts, aliasesFor(rootfs).first())
        prepareMountPoints(rootfs, chrootBinds, aliasesFor(rootfs))
        trustGitRepos(rootfs)
        val su = RootCore.SU_PATHS.firstOrNull { File(it).exists() } ?: RootCore.SU_PATHS.first()
        return RootChrootCore.launchCommand(
            su, RootChrootCore.rootLauncherPath(ctx.packageName), name, rootfs.path, workdir, aliasesFor(rootfs), chrootBinds,
            baseEnv.plus(env).map { (k, v) -> "$k=$v" } + argv,
            shmDir = alpine.shmDir(rootfs).path,
            mediaDev = rootfs == alpine.root,
            envBin = RootfsCore.resolvedEnvBinary(rootfs) ?: "/usr/bin/env",
        )
    }

    /** See [RootChrootCore.gitConfigTrustingRepos]. Best effort: only Git needs it, and a file root owns stays as it is. */
    private fun trustGitRepos(rootfs: File) {
        runCatching {
            val f = RootfsCore.resolve(rootfs, "/etc/gitconfig")
            val text = RootChrootCore.gitConfigTrustingRepos(if (f.exists()) f.readText() else "") ?: return
            // Git stops with an error when it can't read this file, whatever user the module runs as.
            if (writeDurably(f, text.toByteArray())) f.setReadable(true, false)
        }
    }

    /** Any user of the module may write in [dir], as in every /tmp. */
    private fun ownTmp(dir: File) {
        runCatching { if (dir.mkdir()) Os.chmod(dir.path, "1777".toInt(8)) }
    }

    private fun aliasesFor(rootfs: File): List<String> =
        RootChrootCore.aliases(rootfs.path, runCatching { rootfs.canonicalPath }.getOrDefault(rootfs.path))

    /**
     * Creates the mount points as the app, not as root: folders root made would be owned by root, and proot and the
     * app's own deletes couldn't remove them. Mount points that can't be made are skipped by the launcher.
     */
    private fun prepareMountPoints(rootfs: File, binds: List<RootChrootCore.Bind>, aliases: List<String>) {
        fun inRoot(guest: String) = File(rootfs, guest.trimStart('/'))
        // The launcher mounts a fresh tmpfs over it; the folder must exist and be the app's.
        runCatching { File(rootfs, "dev").mkdirs() }
        for (a in aliases) runCatching { inRoot(a).mkdirs() }
        for (b in binds) runCatching {
            val target = inRoot(b.guest)
            if (target.exists()) return@runCatching
            val host = File(b.host)
            if (host.isDirectory) target.mkdirs()
            else if (host.exists()) { target.parentFile?.mkdirs(); target.createNewFile() }
        }
    }

    /** SHA-256 of the launcher in the APK: what root checks the copy against before installing it. */
    private fun launcherSha(ctx: Context): String = sha ?: run {
        val bytes = ctx.assets.open("chroot-launcher.sh").use { it.readBytes() }
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }.also { sha = it }
    }
    @Volatile private var sha: String? = null

    /** Writes the launcher once per app process (the asset is the only source; edits on the phone are overwritten). */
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

    /**
     * The open root session, or null. Never opens `su` on its own: after the master switch is turned off nothing may
     * call it. While [revert] runs it is still there, even if the switch stopped waiting for it.
     */
    private fun session(ctx: Context): RootShell? = Root.get(ctx).let { if (it.ready || reverting) it.session else null }

    // ---- hooks for the Supervisor ---------------------------------------------------------------

    /** Signals a chroot daemon's whole namespace as root. False for everything else (proot daemons are left to the Supervisor). */
    fun stopHook(ctx: Context): (Spec, Boolean) -> Boolean = hook@{ spec, force ->
        if (!RootChrootCore.isChroot(spec.command)) return@hook false
        val sh = session(ctx) ?: return@hook false
        val launcher = RootChrootCore.rootLauncherPath(ctx.packageName)
        val r = sh.run(RootChrootCore.stopCommand(launcher, if (force) "KILL" else "TERM", listOf(spec.name)), 10_000)
        // Remembered here: root may be gone by the time the files are handed back.
        if (r.code == RootChrootCore.STILL_RUNNING) hold(listOf(spec.name))
        r.ok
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
        val sh = session(ctx) ?: return@hook
        handBack(ctx, sh, names, starting)
    }

    /**
     * Whether a daemon may start now: not while an old root process of its module is alive or its files are still being
     * returned. Each attempt (the Supervisor retries with its usual backoff) stops what is left again. Without root a
     * hold stays: that process was seen alive and nothing can tell that it ended.
     */
    fun startHook(ctx: Context): (Spec) -> Boolean = { spec ->
        if (RootChrootCore.isChroot(spec.command)) released(ctx, spec) && enter(ctx, spec.name)
        else !awaitsFiles(ctx, spec.name) && returned(ctx, spec.name) && released(ctx, spec)
    }

    /**
     * Gives back what [name]'s module still has from the chroot (see [RootChrootCore.owedBefore]) before it starts under
     * proot. Without root nothing can be returned, and it starts as it is.
     */
    private fun returned(ctx: Context, name: String): Boolean {
        fun mine() = RootChrootCore.owedBefore(name, owedNames(ctx), Apps(ctx, Paths(ctx)).installed().map { it.serviceNames })
        if (!owed(ctx).exists() || mine().isEmpty()) return true
        val sh = session(ctx) ?: return true
        // On its own thread, for the same reason as in [released].
        val back = Thread({
            runCatching {
                synchronized(handbackLock) {
                    val names = mine()
                    if (names.isNotEmpty()) handBack(ctx, sh, names, emptyList())
                }
            }
        }, "chroot-return").apply { isDaemon = true; start() }
        back.join()
        return true
    }

    private fun released(ctx: Context, spec: Spec): Boolean {
        if (held.isEmpty()) return true
        val apps = Apps(ctx, Paths(ctx)).installed().map { it.serviceNames }
        fun mine() = RootChrootCore.withSiblings(listOf(spec.name), apps).filter { it in held }
        if (mine().isEmpty()) return true
        val sh = session(ctx) ?: return false
        // On its own thread: stopping the daemon interrupts this one, and an interrupted command would leave the shell busy.
        val retry = Thread({
            runCatching {
                synchronized(handbackLock) {
                    val names = mine()
                    if (names.isEmpty()) return@synchronized
                    if (!RootChrootCore.isChroot(spec.command)) handBack(ctx, sh, names, emptyList())
                    // Starting in the chroot again: the files stay root's, and its siblings may be using them.
                    else if (stopAll(ctx, sh, names).ok) release(names)
                }
            }
        }, "chroot-handback").apply { isDaemon = true; start() }
        retry.join()
        return mine().isEmpty()
    }

    /**
     * [name] last ran in the chroot and now starts under proot, where it can't read its files: they were not given back,
     * because the app was updated or killed in between. It waits for [apply] to do that, or for root to be refused.
     */
    private fun awaitsFiles(ctx: Context, name: String): Boolean {
        if (checked || !owed(ctx).exists()) return false
        val cfg = Config(ctx)
        return cfg.rootEnabled && cfg.rootFeatureEnabled(id) && Root.get(ctx).state() != RootCore.State.DENIED &&
            name in owedNames(ctx)
    }

    /** Stops the chroot daemons [names] and checks that they ended; the ones seen alive are held. */
    private fun stopAll(ctx: Context, sh: RootShell, names: Collection<String>): RootShell.Result {
        val r = sh.run(RootChrootCore.stopAllCommand(RootChrootCore.rootLauncherPath(ctx.packageName), names), STOP_MS)
        if (r.code == RootChrootCore.STILL_RUNNING) hold(RootChrootCore.survivors(names, false, r.output))
        return r
    }

    /**
     * Ends what is left of the chroot daemons [names] and gives their files back. All of them are held until that is over
     * (also when an error cuts it short); modules with a process still alive stay held. A failed `chown` doesn't keep a
     * module down: nothing else writes its files any more, and it is reported.
     */
    private fun handBack(ctx: Context, sh: RootShell, names: Collection<String>, starting: List<Spec>): Unit = synchronized(handbackLock) {
        val before = held
        hold(names)
        audit(ctx, "files back to the app: ${names.joinToString()}")
        val paths = Paths(ctx)
        val apps = Apps(ctx, paths)
        val ended = stopAll(ctx, sh, names)
        // Root went away: nothing can be checked or returned now. The launcher's own watcher ends what is left, and
        // [settle] returns the files later. Only what was seen alive stays held: anything else would be off for good.
        if (ended.code == RootCore.NO_SHELL_CODE) {
            release(names.filterNot { it in before })
            return@synchronized
        }
        val alive = RootChrootCore.survivors(names, ended.ok, ended.output)
        val waiting = RootChrootCore.withSiblings(alive, apps.installed().map { it.serviceNames })
        if (alive.isNotEmpty()) {
            audit(ctx, "files back to the app: ${ended.output.ifEmpty { "stop failed (${ended.code})" }}")
            Jobs.line("Chroot: ${alive.joinToString()} did not end; its module waits before starting again")
        }
        val done = names.filterNot { it in waiting }
        if (done.isEmpty()) return@synchronized
        val uid = Process.myUid()
        // Nothing is left in the chroot: the whole device can be handed back in one go.
        val all = if ((held - done.toSet()).isEmpty()) whileNothingEnters {
            if (!RootChrootCore.isGlobalHandback(done, chrootDaemonNames(), starting)) null
            else sh.run(RootChrootCore.chownCommand(uid, chownDirs(paths), imagesDir(paths)), HANDBACK_MS)
        } else null
        val fix = all ?: run {
            // Other modules keep running in the chroot: only the folders of those that just left it are touched. A
            // module's own daemons always leave together ([wants]).
            val leaving = apps.installed().filter { app -> app.serviceNames.any { it in done } }
            val imageNames = leaving.flatMap { app -> app.images.keys.map { "${app.id}-$it" } }
            val extraDirs = appExtraRecoveryDirs(ctx, leaving, includeAlpine = false, includeLibrary = true)
            val includeAlpine = leaving.any { app -> app.alpineServiceNames.any { it in done } } && !alpineDaemonRuns(ctx, done, starting)
            sh.run(
                RootChrootCore.chownCommand(
                    uid,
                    RootChrootCore.maintenanceDirs(paths.root.path, leaving.map { it.id }, imageNames, includeAlpine, extraDirs),
                    imagesDir(paths),
                ),
                HANDBACK_MS,
            )
        }
        if (fix.ok) settled(ctx, done)
        release(done)
        audit(ctx, "files back to the app: ${if (fix.ok) "done" else "failed (${fix.code})"}")
        if (!fix.ok) Jobs.line("Chroot: some files may still belong to root (${fix.code})")
    }

    /**
     * Whether an Alpine daemon (of any module, also one that has images too) still runs in (or is about to start in) the
     * chroot while the daemons named [leavingNames] are handed back. Only then does a targeted handback avoid the Alpine
     * rootfs: another daemon may be writing inside it.
     */
    private fun alpineDaemonRuns(ctx: Context, leavingNames: Collection<String>, starting: List<Spec>): Boolean {
        val remaining = (chrootDaemonNames() + held).filterNot { it in leavingNames }.toSet() +
            starting.filter { RootChrootCore.isChroot(it.command) }.map { it.name }
        return Apps(ctx, Paths(ctx)).installed()
            .any { app -> app.alpineServiceNames.any { it in remaining } }
    }

    /**
     * Folders a targeted recovery must also cover for [targetApps], so reading, archiving or deleting them never hits a
     * root-owned `0600` file: the Alpine-side `app.data` paths and program folders (unless the whole Alpine rootfs is recovered anyway) and,
     * when [includeLibrary], the app's library only if it lives inside this app's own storage. An external library
     * (`/storage/emulated/0`, a USB disk, also one mounted under `files/disks`) is never chowned as root by a module operation.
     */
    fun appExtraRecoveryDirs(
        ctx: Context,
        targetApps: Collection<AppDef>,
        includeAlpine: Boolean,
        includeLibrary: Boolean,
    ): List<String> {
        val paths = Paths(ctx)
        val alpine = Alpine(ctx, paths)
        val cfg = Config(ctx)
        val apps = Apps(ctx, paths)
        val rootCanon = runCatching { paths.root.canonicalPath }.getOrDefault(paths.root.absolutePath)
        val disksCanon = File(paths.root, RootDisksCore.DIR_NAME).let { d -> runCatching { d.canonicalPath }.getOrDefault(d.absolutePath) }
        val dirs = LinkedHashSet<String>()
        for (app in targetApps) {
            if (!includeAlpine) {
                for (guest in app.data + app.programDirs) {
                    runCatching { RootfsCore.resolve(alpine.root, guest, followLast = false).path }.getOrNull()?.let { dirs += it }
                }
            }
            if (includeLibrary) {
                val lib = apps.libraryDir(app, cfg, alpine) ?: continue
                val libCanon = runCatching { lib.canonicalPath }.getOrDefault(lib.absolutePath)
                if (RootChrootCore.isInternalPath(rootCanon, libCanon, disksCanon)) dirs += libCanon
            }
        }
        return dirs.toList()
    }

    private fun audit(ctx: Context, what: String) = RootAudit.log(ctx).add("chroot: $what")

    // ---- RootFeature --------------------------------------------------------------------------

    override fun settings(posted: JSONObject, current: JSONObject) = RootChrootCore.settings(posted, current)

    override fun apply(ctx: Context, shell: RootShell, settings: JSONObject): RootCore.Outcome =
        try { turnOn(ctx, shell, settings) } finally { checked = true }

    private fun turnOn(ctx: Context, shell: RootShell, settings: JSONObject): RootCore.Outcome {
        val app = ctx.applicationContext
        // Editing the selection or the OCI opt-in changes which daemons are eligible: reconcile once, like the switch does.
        val policy = RootChrootCore.policy(settings)
        val before = lastPolicy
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
            // Modules of an earlier version ran in the chroot: under proot they need their files back.
            else if (owed(app).exists() && chrootDaemonNames().isEmpty()) returnFiles(app, shell)
            return RootCore.Outcome.unsupported("the chroot check failed at: ${p.failed}")
        }
        // Only the first time in this app process, or when it wasn't in use: later moves go through [handbackHook].
        if (!checked || !was) returnStranded(app, shell)
        ready = true
        // Only now: after a failed attempt the next one still has to reconcile.
        lastPolicy = policy
        runCatching { File(dir(app), RootChrootCore.READY_FILE).writeText(launcherSha(app) + "\n") }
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
        } else if ((before != null && before != policy) || strays(app, policy)) {
            if (before != null) {
                val changed = policy.changedFrom(before)
                fallback.forget(Apps(app, paths).catalog.filter { it.id in changed }.flatMap { it.serviceNames })
            }
            audit(app, "module selection or image setting changed: reconciling modules")
            ServerService.reconcile(app)
        }
        return RootCore.Outcome.OK
    }

    /** A module that isn't selected (any more) is in the chroot: another reconcile ran between two quick changes. */
    private fun strays(ctx: Context, policy: RootChrootCore.Policy): Boolean {
        val running = chrootDaemonNames()
        if (running.isEmpty()) return false
        val chosen = Apps(ctx, Paths(ctx)).installed().filter { it.id in policy.selected }.flatMap { it.serviceNames }
        return running.any { it !in chosen }
    }

    /**
     * Gives back the files of daemons that ran in the chroot in an earlier app process and don't any more: an update
     * starts with an empty selection, and the app can be killed between saving a selection and moving the module. They
     * wait for this in [awaitsFiles].
     */
    private fun returnStranded(app: Context, shell: RootShell) {
        val stranded = owedNames(app) - chrootDaemonNames().toSet()
        if (stranded.isEmpty()) return
        audit(app, "files of an earlier run back to the app: ${stranded.joinToString()}")
        val all = returnFiles(app, shell, onlyIfUnused = true)
        if (all == null) handBack(app, shell, stranded, emptyList())
        else if (!all.ok) Jobs.line("Chroot: some files may still belong to root (${all.code})")
    }

    /** The chroot is off but its files were never all handed back: the phone restarted or root went away meanwhile. */
    override fun settle(ctx: Context, shell: RootShell) {
        val app = ctx.applicationContext
        if (!owed(app).exists() || chrootDaemonNames().isNotEmpty()) return
        audit(app, "finishing an interrupted switch back to proot")
        // Root's copy may be from an older version of the app.
        ensureLauncher(app)?.let { shell.run(RootChrootCore.installCommand(it.path, RootChrootCore.rootLauncherPath(app.packageName), launcherSha(app)), 15_000) }
        val fix = returnFiles(app, shell)
        audit(app, "finishing an interrupted switch back to proot: ${if (fix.ok) "done" else "failed (${fix.code})"}")
    }

    /** Ends what is left in the chroot and makes every file the app's again; for good only when nothing runs in the chroot any more. */
    private fun returnFiles(app: Context, shell: RootShell): RootShell.Result = returnFiles(app, shell, onlyIfUnused = false)!!

    /** With [onlyIfUnused], null and nothing done when a daemon is in the chroot or about to enter it. */
    private fun returnFiles(app: Context, shell: RootShell, onlyIfUnused: Boolean): RootShell.Result? = synchronized(handbackLock) {
        whileNothingEnters {
            if (onlyIfUnused && chrootDaemonNames().isNotEmpty()) return null
            val ended = stopAll(app, shell, emptyList())
            if (!ended.ok) return ended
            val waiting = held
            val fix = shell.run(RootChrootCore.chownCommand(Process.myUid(), chownDirs(Paths(app)), imagesDir(Paths(app))), HANDBACK_MS)
            release(waiting)
            if (fix.ok && chrootDaemonNames().isEmpty()) owed(app).delete()
            fix
        }
    }

    /**
     * Runs [block], which returns the files of every module, while [enter] refuses all starts in the chroot. A daemon
     * that got past [enter] before is already in [chrootDaemonNames], so [block] has to look there itself. Needs [handbackLock].
     */
    private inline fun <T> whileNothingEnters(block: () -> T): T {
        synchronized(owedLock) { returning = true }
        try { return block() } finally { synchronized(owedLock) { returning = false } }
    }

    override fun revert(ctx: Context, shell: RootShell, settings: JSONObject): RootCore.Outcome {
        reverting = true
        try { return switchBack(ctx, shell) } finally { reverting = false }
    }

    private fun switchBack(ctx: Context, shell: RootShell): RootCore.Outcome {
        val app = ctx.applicationContext
        audit(app, "turning off: restarting modules under proot")
        markNotReady(app)
        fallback.clear()
        // Back to proot. The Root master switch closes the shell right after this returns and the
        // Supervisor can't stop root daemons without it, so everything is stopped here.
        ServerService.reconcile(app)
        // Long enough for [handbackHook]: the daemons stay listed until it has returned their files.
        val deadline = System.currentTimeMillis() + 30_000 + HANDBACK_MS
        while (chrootDaemonNames().isNotEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(250)
        val fix = returnFiles(app, shell)
        audit(app, "turning off: ${if (fix.ok) "done" else "failed (${fix.code})"}")
        return if (fix.ok) RootCore.Outcome.OK else RootCore.Outcome.of(fix.code, fix.output)
    }

    override fun status(ctx: Context, settings: JSONObject): JSONObject {
        val p = probe
        val choices = JSONArray()
        val apps = Apps(ctx, Paths(ctx))
        for (app in apps.installed()) {
            // Left out: what can never run in the chroot (see [RootChrootCore.eligible]).
            if (app.custom || app.services.any { svc ->
                    svc.sysvipc || (svc.image != null && RootChrootCore.isAliasShadowed(aliasesFor(apps.imageDir(app, svc.image)), svc.binds))
                }) continue
            choices.put(JSONObject().put("id", app.id).put("name", app.name).put("image", app.images.isNotEmpty()))
        }
        return JSONObject()
            .put("choices", choices)
            .put("active", active(ctx))
            .put("ready", ready)
            .put("oci", RootChrootCore.ociEnabled(settings))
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

    private fun imagesDir(paths: Paths) = File(paths.root, "images").path

    /** Where chroot daemons write as root: the rootfs, the modules' data and image folders, and the shm folders. */
    private fun chownDirs(paths: Paths) =
        listOf("alpine", "appdata", "images", ShmCore.DIR_NAME).map { File(paths.root, it).path }

    /** Whether root may hold files that belong to Homedroid: the chroot is in use, or an earlier handback was cut short. */
    fun needsRecovery(ctx: Context): Boolean = active(ctx) || owed(ctx).exists()

    /**
     * Hands chroot files back before an operation that reads, archives or deletes them as the app (install, update,
     * uninstall, backup). Called while the module's daemons are already stopped. Throws when root is unavailable or the
     * handback failed: going on would leave root-owned `0600` files that proot and the app can't read or delete.
     *
     * [serviceNames] only names the daemons to stop; the folders come from the app ids and [imageNames]
     * (`"<app>-<image key>"`, as [Apps.imageDir] names them).
     */
    fun recoverForMaintenance(
        ctx: Context,
        appIds: Collection<String>,
        serviceNames: Collection<String>,
        includeAlpine: Boolean = false,
        extraDirs: Collection<String> = emptyList(),
        imageNames: Collection<String> = imageNamesFor(ctx, appIds),
    ) {
        if (!needsRecovery(ctx)) return
        val app = ctx.applicationContext
        val sh = session(ctx)
            ?: throw IOException("Root access is needed to hand chroot files back to Homedroid before this operation")
        audit(app, "maintenance: handing files back (${serviceNames.joinToString()})")
        requireStopped(app, serviceNames)
        // The whole Alpine rootfs is recovered while other modules may still run in it as root: their data stays theirs.
        val exclude = if (includeAlpine) liveAlpineData(app, serviceNames) else emptyList()
        val fix = sh.run(
            RootChrootCore.chownCommand(
                Process.myUid(),
                RootChrootCore.maintenanceDirs(Paths(app).root.path, appIds, imageNames, includeAlpine, extraDirs),
                imagesDir(Paths(app)),
                exclude,
            ),
            HANDBACK_MS,
        )
        val why = fix.output.lineSequence().lastOrNull { it.isNotBlank() }?.take(200)?.let { ": $it" }.orEmpty()
        audit(app, "maintenance: ${if (fix.ok) "done" else "failed (${fix.code})$why"}")
        if (!fix.ok) throw IOException("Could not recover chroot file ownership (exit ${fix.code})$why")
    }

    /** [recoverForMaintenance] for the catalog apps [appIds] with their Alpine-side data and, if asked, internal library. */
    fun recoverApps(ctx: Context, appIds: Collection<String>, serviceNames: Collection<String>, includeAlpine: Boolean, includeLibrary: Boolean) {
        if (!needsRecovery(ctx)) return
        val byId = Apps(ctx, Paths(ctx)).catalog.associateBy { it.id }
        val extraDirs = appExtraRecoveryDirs(ctx, appIds.mapNotNull { byId[it] }, includeAlpine, includeLibrary)
        recoverForMaintenance(ctx, appIds, serviceNames, includeAlpine, extraDirs)
    }

    /**
     * Throws unless every process of the chroot daemons [names] has ended, stopping what is left first. The Supervisor
     * only sees its own `su` client exit; a root process stuck in disk I/O can outlive it and still hold a disk or files.
     */
    fun requireStopped(ctx: Context, names: Collection<String>) {
        if (names.isEmpty() || !needsRecovery(ctx)) return
        val sh = session(ctx)
            ?: throw IOException("Root access is needed to check that ${names.joinToString()} stopped")
        val r = stopAll(ctx, sh, names)
        if (!r.ok) throw IOException(r.output.ifEmpty { "could not check that ${names.joinToString()} stopped (exit ${r.code})" })
    }

    /** Alpine-side data folders of the modules that run in the chroot now, other than the daemons in [except]. */
    private fun liveAlpineData(ctx: Context, except: Collection<String>): List<String> {
        val live = chrootDaemonNames().filterNot { it in except }.toSet()
        if (live.isEmpty()) return emptyList()
        val paths = Paths(ctx)
        val running = Apps(ctx, paths).installed().filter { app -> app.serviceNames.any { it in live } }
        return appExtraRecoveryDirs(ctx, running, includeAlpine = false, includeLibrary = false)
    }

    /**
     * Bytes under [roots], for a module that may be running. Its files can be unreadable to the app while it runs in
     * the chroot, and must not change owner then: root measures them instead (disk usage, so an estimate).
     */
    fun sizeOf(ctx: Context, roots: List<AppArchive.Root>): Long = try {
        AppArchive.size(roots)
    } catch (e: IOException) {
        val sh = session(ctx)?.takeIf { needsRecovery(ctx) } ?: throw e
        fun kb(dir: File): Long {
            if (Files.notExists(dir.toPath(), LinkOption.NOFOLLOW_LINKS)) return 0
            return RootChrootCore.parseDu(sh.run(RootChrootCore.duCommand(dir.path), DU_MS).output) ?: throw e
        }
        roots.sumOf { r ->
            val skip = r.skip?.canonicalFile?.takeIf { RootDisksCore.isUnder(it.path, r.dir.canonicalPath) && it != r.dir.canonicalFile }
            (kb(r.dir) - (skip?.let(::kb) ?: 0)).coerceAtLeast(0) * 1024
        }
    }

    /** Image folder names (`"<app>-<image key>"`) of the installed [appIds]: what [Apps.imageDir] created. */
    fun imageNamesFor(ctx: Context, appIds: Collection<String>): List<String> {
        val ids = appIds.toSet()
        return Apps(ctx, Paths(ctx)).catalog
            .filter { it.id in ids }
            .flatMap { app -> app.images.keys.map { "${app.id}-$it" } }
    }

    /** The chroot daemons affected by a disk change, with the app ids that own them (held in [PausedApps]). */
    data class DiskDaemons(val appIds: List<String>, val serviceNames: List<String>)

    /**
     * Chroot daemons a change at [mountPoint] affects. Their private mount namespace holds the USB disk, so they must
     * stop before it is unmounted or remounted.
     */
    fun chrootDaemonsForDisk(ctx: Context, mountPoint: String): DiskDaemons {
        val cfg = Config(ctx)
        val apps = Apps(ctx, Paths(ctx)).installed()
        val storageDirs = HashMap<String, String?>()
        val owners = LinkedHashMap<String, String>()
        for (app in apps) for (svc in app.serviceNames) { storageDirs[svc] = cfg.storageDir(app); owners[svc] = app.id }
        val disksDir = File(ctx.filesDir, RootDisksCore.DIR_NAME).path
        val names = RootChrootCore.affectedByDisk(
            ServerService.supervisor?.daemons.orEmpty().map { it.spec },
            mountPoint,
            storageDirs,
            disksDir,
        )
        val appIds = LinkedHashSet<String>()
        for (name in names) owners[name]?.let { appIds += it }
        return DiskDaemons(appIds.toList(), names)
    }

    /** Returning files is one chown and one chcon per file root wrote: minutes with some hundred thousand of them. */
    private const val HANDBACK_MS = 600_000L
    private const val DU_MS = 120_000L
    /** For [RootChrootCore.stopAllCommand]: its grace period plus the launcher's own wait after KILL, for several daemons. */
    private const val STOP_MS = 45_000L
}
