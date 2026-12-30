package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject

/**
 * Decisions and text for the experimental "chroot" root feature, free of Android so they can be tested.
 *
 * With root, supervised module daemons can run in a real `chroot` of the same Alpine rootfs instead
 * of through proot (whose ptrace makes I/O slow). The daemons then run as real root: that is the
 * trade-off, which is why the switch is opt-in and labelled experimental. proot stays the default
 * and the fallback, and everything that is not a supervised module daemon (the user's shell and
 * terminal, installs and `apk` runs, deployments, network tools, images) stays on proot.
 *
 * The launcher is `assets/chroot-launcher.sh`; this file builds the command that runs it.
 */
object RootChrootCore {
    /** Folder under the app's files dir for the launcher and the pid files. Created by the app, so it stays app-owned. */
    const val DIR = "run/chroot"
    const val LAUNCHER_FILE = "launcher.sh"
    const val PROBE_DIR = "probe"
    /**
     * Written when the last probe passed, holding the SHA-256 of the launcher it installed; lets the next start use chroot
     * at once instead of starting under proot first. After an app update with another launcher it no longer counts.
     */
    const val READY_FILE = "ready"
    /** Exists from the first chroot launch until every file is the app's again, so a handback cut short is finished later. */
    const val OWED_FILE = "files-owed"

    /**
     * Root runs the launcher from here, not from the app's files: anything running as the app (proot modules,
     * deployments, the SSH user) can write the app's files, and must never be able to change what root executes.
     * /data/adb is root-only on Magisk, KernelSU and APatch. The pid files live beside the launcher.
     */
    const val ROOT_HOME = "/data/adb/homedroid"

    fun validPackage(pkg: String) = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+").matches(pkg)

    /** The launcher root runs: root-owned, outside anything the app can write. */
    fun rootLauncherPath(pkg: String): String {
        require(validPackage(pkg)) { "bad package name" }
        return "$ROOT_HOME/$pkg/$DIR/$LAUNCHER_FILE"
    }

    /**
     * Copies the app's launcher to [rootPath] as root, but only if its SHA-256 is [sha256] (the APK's own asset):
     * a copy the app's files hold may have been changed by a module. Root-owned and private when done.
     */
    fun installCommand(appCopy: String, rootPath: String, sha256: String): String {
        require(Regex("[0-9a-f]{64}").matches(sha256)) { "bad hash" }
        val dst = RootCore.quote(rootPath)
        val tmp = RootCore.quote("$rootPath.new")
        val home = RootCore.quote(rootPath.substringBeforeLast("/$DIR/"))
        return "d=\$(dirname $dst)\n" +
            "mkdir -p \"\$d\" && chown -R 0:0 $home && chmod -R go-rwx $home || exit 1\n" +
            "[ -f $dst ] && [ \"\$(sha256sum $dst | cut -d' ' -f1)\" = $sha256 ] && exit 0\n" +
            "rm -f $tmp; cp ${RootCore.quote(appCopy)} $tmp &&\n" +
            "[ \"\$(sha256sum $tmp | cut -d' ' -f1)\" = $sha256 ] && chmod 700 $tmp && mv -f $tmp $dst ||\n" +
            "{ rm -f $tmp; echo 'The launcher copy did not match the app'; exit 1; }\n"
    }

    /** A command line that runs the launcher always contains this. */
    const val LAUNCHER_MARK = "/$DIR/$LAUNCHER_FILE"

    /** Launcher exit codes: the setup failed / the working directory is missing. Not exit codes of a module. */
    const val SETUP_FAILED = 111
    const val WORKDIR_FAILED = 112
    /** The launcher's `--stop KILL` and `--gone`: a process of the daemon is still alive. */
    const val STILL_RUNNING = 113
    private const val STILL_RUNNING_PREFIX = "still running:"

    /** An exit sooner than this after the start is a failed launch rather than a module that ran and stopped. */
    const val FAST_EXIT_MS = 8_000L
    /** This many failed launches in a row make a daemon fall back to proot. */
    const val FALLBACK_AFTER = 3

    /** Setting id (and the field in `apps.json`-independent settings JSON) that lets pulled OCI images use the chroot. */
    const val SETTING_OCI = "oci"

    /** Whether the user opted pulled OCI images (not just the Alpine rootfs) into the chroot. Off by default. */
    fun ociEnabled(settings: JSONObject): Boolean = settings.optBoolean(SETTING_OCI, false)

    /**
     * Which modules the user chose for the chroot, and whether images may join. A missing or malformed selection is an
     * empty one, so settings saved by a version without it never give a module root.
     */
    data class Policy(val selected: Set<String>, val oci: Boolean) {
        fun allows(appId: String, daemons: List<Candidate>) =
            appId in selected && eligible(daemons, oci)

        /** The modules a change from [before] may move: those added or removed, and every chosen one when `oci` changed. */
        fun changedFrom(before: Policy): Set<String> =
            if (oci != before.oci) selected + before.selected else (selected - before.selected) + (before.selected - selected)
    }

    private fun selection(value: Any?): Set<String>? {
        if (value !is JSONArray) return null
        val ids = mutableSetOf<String>()
        for (i in 0 until value.length()) {
            val id = value.opt(i) as? String ?: return null
            if (!Regex("[a-z0-9][a-z0-9_-]{0,79}").matches(id) || id.startsWith("custom-")) return null
            ids.add(id)
        }
        return ids
    }

    fun policy(settings: JSONObject) = Policy(selection(settings.opt("selected")).orEmpty(), ociEnabled(settings))

    /**
     * The daemons listed in [OWED_FILE]: they ran in the chroot and their files were not given back yet. Null when the
     * file is from a version that only noted that there were some.
     */
    fun parseOwed(text: String): Set<String>? =
        if (text.trim() == "1") null else text.lines().map { it.trim() }.filter { validName(it) }.toSet()

    fun formatOwed(names: Collection<String>): String = names.toSortedSet().joinToString("") { "$it\n" }

    /**
     * Validates a settings POST and returns the settings to save: [current] with the posted keys applied. A `selected`
     * that isn't a list of catalog module ids or an `oci` that isn't a boolean is rejected; unknown keys are left to the
     * API layer.
     */
    fun settings(posted: JSONObject, current: JSONObject): JSONObject {
        val next = JSONObject(current.toString())
        if (posted.has("selected")) {
            val ids = selection(posted.opt("selected"))
                ?: throw RootCore.Invalid("invalid", "Expected an array of catalog module IDs")
            next.put("selected", JSONArray(ids.sorted()))
        }
        if (posted.has(SETTING_OCI)) {
            val value = posted.opt(SETTING_OCI)
            if (value !is Boolean) throw RootCore.Invalid("invalid", "\"oci\" must be true or false")
            next.put(SETTING_OCI, value)
        }
        return next
    }

    /** Two paths compared as folders: a trailing `/` is dropped unless the path is the root itself. */
    private fun normalized(path: String) = if (path.length > 1) path.trimEnd('/') else path

    /**
     * Whether a module bind covers the rootfs's own alias path (or binds over `/`). Images such as Immich,
     * Node-RED or Fireshare bind a folder at `/data`, which would hide `/data/data/<pkg>/files/alpine` where
     * proot's hard-link symlinks point: inside such an image the chroot would find no rootfs at all.
     */
    fun isAliasShadowed(aliases: List<String>, binds: List<Pair<String, String>>): Boolean {
        val guests = binds.map { normalized(it.second) }
        return aliases.any { raw ->
            val alias = normalized(raw)
            guests.any { g -> g == "/" || alias == g || alias.startsWith("$g/") }
        }
    }

    private val NAME = Regex("[A-Za-z0-9._-]{1,80}")

    fun validName(name: String) = NAME.matches(name)

    /** What decides whether one daemon can run in the chroot. */
    data class Candidate(
        val name: String,
        val alpineRootfs: Boolean,
        val sysvipc: Boolean = false,
        val hasShellAndEnv: Boolean = true,
        val aliasShadowed: Boolean = false,
        val fileBind: Boolean = false,
    )

    /**
     * Whether a daemon may run in the chroot. The Alpine rootfs may (no System V IPC, which the kernel lacks and proot
     * emulates, and no single file bound: toybox's mount takes a file for a disk image). A pulled OCI image only when the user opted in, it has a real `/bin/sh` and `env`, and no
     * module bind shadows the rootfs's own path. User containers (`custom-`) never do.
     */
    fun eligible(d: Candidate, ociEnabled: Boolean = false): Boolean {
        if (d.fileBind || d.sysvipc || !validName(d.name) || d.name.startsWith("custom-")) return false
        return d.alpineRootfs || (ociEnabled && d.hasShellAndEnv && !d.aliasShadowed)
    }

    /**
     * Whether a module, given all its daemons, runs in the chroot. They share a rootfs or data folders, so they are
     * all in it or all under proot: one that can't enter (Immich's PostgreSQL, Fireshare's API) keeps the rest out.
     */
    fun eligible(module: List<Candidate>, ociEnabled: Boolean): Boolean =
        module.isNotEmpty() && module.all { eligible(it, ociEnabled) }

    /** Whether [command] runs the chroot launcher. */
    fun isChroot(command: List<String>) = command.any { it.contains(LAUNCHER_MARK) }

    /** One folder to make visible in the chroot. [required]: the launch fails without it; otherwise it is skipped. */
    data class Bind(val host: String, val guest: String, val required: Boolean)

    /**
     * The folders a chroot daemon sees, the ones proot gets from [Alpine.command]: the system folders,
     * Android's own userland (so bionic programs run), the library dir at its real path (the linker picks
     * its namespace from it), the storage volumes, the USB disks folder and the module's own binds.
     * Duplicates (same guest path) are dropped; the first wins, so the module's binds can't shadow /proc.
     * The module's binds are added shallowest first, so a nested one (`/root/.t3`) is mounted after its parent
     * (`/root`) and is not hidden by it.
     */
    fun binds(
        systemDirs: List<String>,
        androidDirs: List<String>,
        linkerConfig: String?,
        libDir: String,
        volumeRoots: List<String>,
        specBinds: List<Pair<String, String>>,
        disksDir: String? = null,
    ): List<Bind> {
        val all = buildList {
            for (d in systemDirs) add(Bind(d, d, true))
            for (d in androidDirs) add(Bind(d, d, false))
            if (linkerConfig != null) add(Bind(linkerConfig, linkerConfig, false))
            if (libDir.isNotEmpty()) add(Bind(libDir, libDir, false))
            for (v in volumeRoots) add(Bind(v, v, false))
            if (disksDir != null) add(Bind(disksDir, disksDir, false))
            // Stable sort: equal depth keeps the caller's order, and a parent always precedes its children.
            for ((host, guest) in specBinds.sortedBy { it.second.count { c -> c == '/' } }) add(Bind(host, guest, true))
        }
        return all.distinctBy { it.guest }
    }

    /**
     * The rootfs's own path as the hard-link emulation recorded it. proot's --link2symlink leaves symlinks that hold the
     * absolute host path of the rootfs, so the chroot needs the rootfs mounted at that path inside itself. The canonical
     * path (/data/data/...) is what proot wrote; [given] (/data/user/0/...) is added in case it differs.
     */
    fun aliases(given: String, canonical: String): List<String> = listOf(canonical, given).distinct()

    /**
     * The module's folders once more, each at its own path on the phone. proot's hard-link symlinks hold absolute host
     * paths also in the folders a module binds (`/root/.t3/key` points to `/data/data/<pkg>/files/appdata/...`), so
     * without these a file that proot could read is missing in the chroot. [hosts] are canonical, as proot recorded them.
     * Left out: what a required one of [binds] shows at its own path, and folders inside the rootfs or around it ([rootfs],
     * canonical), which its own alias covers or which would hide that alias. Optional: the launcher reports a missing one.
     */
    fun hostAliases(binds: List<Bind>, hosts: List<String>, rootfs: String): List<Bind> {
        fun within(path: String, dir: String) = path == dir || path.startsWith("$dir/")
        val visible = binds.filter { it.required && it.host == it.guest }.map { normalized(it.guest) }
        return hosts.map(::normalized).distinct()
            .filter { h -> h.startsWith("/") && h != "/" && !within(h, rootfs) && !within(rootfs, h) && visible.none { within(h, it) } }
            .sortedBy { it.count { c -> c == '/' } }
            .map { Bind(it, it, false) }
    }

    /**
     * An image module's own /tmp in the chroot, a folder of its rootfs ([rootfs], a host path), or null when one of its
     * [binds] is already there. What proot left in the rootfs's /tmp belongs to the app's user, and programs that check
     * who owns their folder in it (Claude Code, tmux) refuse to start as real root. Mounted before the module's binds,
     * which may lie below /tmp. Being in the rootfs, it is given back to the app and deleted with it.
     */
    fun tmpBind(rootfs: String, binds: List<Bind>): Bind? =
        if (binds.any { normalized(it.guest) == "/tmp" }) null else Bind("$rootfs/$TMP_DIR", "/tmp", false)
    const val TMP_DIR = ".homedroid-chroot-tmp"

    /**
     * The daemons whose files have to be given back before [name] starts under proot: those of its module (one of
     * [modules], each one's daemon names) in [owed]. A module that was turned off while it ran in the chroot had no
     * successor then, so nothing was returned.
     */
    fun owedBefore(name: String, owed: Set<String>, modules: Collection<Collection<String>>): Set<String> =
        if (name in owed) withSiblings(listOf(name), modules).intersect(owed) else emptySet()

    /**
     * The rootfs's system Git configuration ([current], empty if there is none) with every repository trusted, or null
     * when it already says something about that. Git refuses a repository that belongs to another user; in the chroot
     * that is every one made under proot, where the app's user only looked like root.
     */
    fun gitConfigTrustingRepos(current: String): String? {
        if (Regex("(?im)^\\s*\\[\\s*safe\\s*]").containsMatchIn(current)) return null
        val before = if (current.isEmpty() || current.endsWith("\n")) current else "$current\n"
        return "$before[safe]\n\tdirectory = *\n"
    }

    /**
     * argv for a supervised daemon: an app-side `sh` that `exec`s the user's `su`. Its pid is the su client's, and the
     * launcher is handed it so it can notice the app is gone ([WRAP] puts `$$` between [prefix] and [suffix]; it is a run-time
     * value, so the Spec stays the same on every build and only changes when a path or an argument does).
     */
    fun launchCommand(
        su: String,
        launcher: String,
        name: String,
        rootfs: String,
        workdir: String,
        aliases: List<String>,
        binds: List<Bind>,
        envAndArgv: List<String>,
        shmDir: String = "",
        mediaDev: Boolean = false,
        envBin: String = "/usr/bin/env",
    ): List<String> {
        val q = RootCore::quote
        // --enter enters the app's mount namespace first (so a USB disk mounted there is visible) and always
        // creates a fresh private one; WRAP puts $$ (the su client's pid) right after NAME, as its WATCH pid.
        val prefix = "exec /system/bin/sh ${q(launcher)} --enter ${q(name)}"
        val suffix = buildList {
            add(q(rootfs)); add(q(workdir))
            if (shmDir.isNotEmpty()) { add("-d"); add(q(shmDir)) }
            add("-e"); add(q(envBin))
            if (mediaDev) add("-M")
            for (a in aliases) { add("-a"); add(q(a)) }
            for (b in binds) { add(if (b.required) "-b" else "-o"); add(q(b.host)); add(q(b.guest)) }
            add("--")
            for (e in envAndArgv) add(q(e))
        }.joinToString(" ")
        return listOf("/system/bin/sh", "-c", WRAP, su, prefix, suffix)
    }

    /** `$0` is su, `$1` the launcher command up to the watch pid, `$2` the rest. `$$` becomes the su client's pid after `exec`. */
    const val WRAP = "exec \"\$0\" -c \"\$1 \$\$ \$2\""

    fun launcherPath(filesDir: String) = "$filesDir/$DIR/$LAUNCHER_FILE"

    /** Shell command that signals the daemons named [names] ([signal] is TERM or KILL). */
    fun stopCommand(launcher: String, signal: String, names: Collection<String>): String =
        "/system/bin/sh ${RootCore.quote(launcher)} --stop $signal ${names.filter(::validName).joinToString(" ") { RootCore.quote(it) }}"

    /** Shell command that signals every recorded daemon whose name is not in [keep]. */
    fun sweepCommand(launcher: String, signal: String, keep: Collection<String>): String =
        "/system/bin/sh ${RootCore.quote(launcher)} --sweep $signal ${keep.filter(::validName).joinToString(" ") { RootCore.quote(it) }}"

    /** Shell command that exits 0 only when no process of the daemons in [names] (empty: of any recorded one) is alive. */
    fun goneCommand(launcher: String, names: Collection<String>): String =
        "/system/bin/sh ${RootCore.quote(launcher)} --gone ${names.filter(::validName).joinToString(" ") { RootCore.quote(it) }}".trimEnd()

    /**
     * TERM, a grace period, then KILL, for the daemons in [names] (empty: every recorded daemon). Does nothing when
     * they are already gone (or no launcher was ever installed), and exits non-zero ([STILL_RUNNING]) when one survived.
     */
    fun stopAllCommand(launcher: String, names: Collection<String>, graceSeconds: Int = 3): String {
        val gone = goneCommand(launcher, names)
        val (term, kill) = if (names.isEmpty()) sweepCommand(launcher, "TERM", emptyList()) to sweepCommand(launcher, "KILL", emptyList())
        else stopCommand(launcher, "TERM", names) to stopCommand(launcher, "KILL", names)
        return "if [ -f ${RootCore.quote(launcher)} ]; then\n$gone > /dev/null || { $term\nsleep $graceSeconds\n$kill\n$gone; }\nfi"
    }

    /**
     * Which of [names] still have a live process after [stopAllCommand] ended with [ok] and [output]: those `--gone`
     * named, or all of them when it didn't say (a timeout). Unknown never counts as ended. Empty [names] asked about
     * every recorded daemon: then it is just the ones named.
     */
    fun survivors(names: Collection<String>, ok: Boolean, output: String): Set<String> {
        if (ok) return emptySet()
        val line = output.lineSequence().lastOrNull { it.startsWith(STILL_RUNNING_PREFIX) }
        val named = line?.removePrefix(STILL_RUNNING_PREFIX)?.trim()?.split(' ')?.toSet().orEmpty()
        return if (names.isEmpty()) named else names.filter { it in named }.ifEmpty { names }.toSet()
    }

    /** [names] plus every other daemon of the [modules] (each one's daemon names) they belong to: these share files. */
    fun withSiblings(names: Collection<String>, modules: Collection<Collection<String>>): Set<String> =
        names.toSet() + modules.filter { m -> m.any { it in names } }.flatten()

    /**
     * The daemons in [stopped] that ran in the chroot and are about to start outside it: the files they wrote as
     * root have to be the app's again first, or proot can't open them.
     */
    fun handback(stopped: List<Spec>, starting: List<Spec>): List<String> {
        val outside = starting.filterNot { isChroot(it.command) }.map { it.name }.toSet()
        return stopped.filter { isChroot(it.command) && it.name in outside }.map { it.name }
    }

    fun probeCommand(launcher: String, rootfs: String, probeDir: String, aliases: List<String>): String =
        "/system/bin/sh ${RootCore.quote(launcher)} --probe ${RootCore.quote(rootfs)} ${RootCore.quote(probeDir)} " +
            aliases.joinToString(" ") { RootCore.quote(it) }

    /**
     * Gives files a root daemon created back to the app. Only entries whose owner or group is not [uid] are touched,
     * and `-xdev` keeps `find` inside the one filesystem, so nothing mounted into the folders (storage volumes) is
     * followed. A failed `chown` is never masked by a successful `chcon` (or by another folder): the script exits
     * non-zero. Folders that do not exist are skipped instead of failing the whole run.
     * Needed because proot, running as the app, can't write files owned by root, and nor can the app delete them.
     * Folders in [exclude] are left alone: data of a daemon still running in the chroot, which may have given its files
     * to a user of its own (mosquitto, MariaDB) and would lose access to them.
     * The chroot's own /tmp ([TMP_DIR]) of the images in [dirs] is emptied instead: what root made there would be
     * refused as someone else's at the next start in the chroot. Only below [imagesDir], the folder of all images.
     */
    fun chownCommand(uid: Int, dirs: Collection<String>, imagesDir: String, exclude: Collection<String> = emptyList()): String {
        if (dirs.isEmpty()) return "true"
        val tmps = dirs.mapNotNull { d ->
            if (d == imagesDir) "${RootCore.quote(d)}/*/$TMP_DIR"
            else if (d.substringBeforeLast('/') == imagesDir) RootCore.quote("$d/$TMP_DIR") else null
        }
        val clean = if (tmps.isEmpty()) "" else "for t in ${tmps.joinToString(" ")}; do\n" +
            "  [ -d \"\$t\" ] && [ ! -L \"\$t\" ] || continue\n" +
            "  " + inBatches("find \"\$t\" -xdev -mindepth 1 -maxdepth 1", "rm -rf \"\$@\" || exit 1") + "\n" +
            "done\n"
        val roots = dirs.joinToString(" ") { RootCore.quote(it) }
        val prune = if (exclude.isEmpty()) "" else
            exclude.joinToString(" -o ", "\\( ", " \\) -prune -o ") { "-path ${RootCore.quote(globEscape(it))}" }
        // The context of the first folder that exists is what the app's own files have (including its categories).
        return "ctx=\$(for d in $roots; do [ -e \"\$d\" ] && { ls -Zd \"\$d\" | cut -d' ' -f1; break; }; done)\n" +
            "fail=0\n" + clean +
            "for d in $roots; do\n" +
            "  [ ! -e \"\$d\" ] && continue\n" +
            "  " + inBatches(
                "find \"\$d\" -xdev $prune\\( ! -user $uid -o ! -group $uid \\)",
                "rc=0; chown -h $uid:$uid \"\$@\" || rc=1; " +
                    "[ -n \"\$c\" ] && [ \"\$c\" != \"?\" ] && { chcon -h \"\$c\" \"\$@\" || rc=1; }; exit \$rc",
            ) + "\n" +
            "done\n" +
            "exit \$fail"
    }

    /**
     * Shell that runs [script] with the paths [find] prints as its arguments (and `$ctx` as `$c`), and sets `fail=1` if
     * either fails. Not `find -exec … {} +`: toybox 0.8.3 (Android 11) lets that grow past what the kernel accepts, and
     * with many thousands of files nothing runs ("exec sh: Argument list too long"). A pipe's status is only its last
     * command's, so both sides report a failure on descriptor 3. [script] has to exit with 1 when it fails: toybox's
     * xargs takes 128 and above, a killed command, for success.
     */
    private fun inBatches(find: String, script: String): String =
        "[ -z \"\$({ { $find -print0 || echo find >&3; } | " +
            "xargs -0 -r -n $BATCH sh -c 'c=\"\$1\"; shift; $script' _ \"\$ctx\" >&2 || echo xargs >&3; } 3>&1)\" ] || fail=1"
    private const val BATCH = 500

    /** [path] for `find -path`, which reads `*`, `?`, `[` and `\` as a pattern. */
    private fun globEscape(path: String) = path.replace(Regex("""[\\*?\[]""")) { "\\${it.value}" }

    /**
     * Whether [candidateCanon] lives inside [rootCanon] on the phone's own storage. Used to keep a targeted recovery
     * inside the app's files: a library on an external volume (`/storage/emulated/0`) must never be chowned as root
     * by a module operation, and nor must one on a USB disk, which Homedroid mounts below its files at [disksCanon].
     * (`find -xdev` doesn't help there: the walk would start on the disk.) All paths must already be canonical.
     */
    fun isInternalPath(rootCanon: String, candidateCanon: String, disksCanon: String): Boolean =
        RootDisksCore.isUnder(candidateCanon, rootCanon.trimEnd('/')) &&
            !RootDisksCore.isUnder(candidateCanon, disksCanon.trimEnd('/'))

    /**
     * Whether giving files back to the app as root covers the whole device: nothing still runs in the chroot and
     * nothing is about to. Only then may the global `chownDirs` run: a global `chown` under a live sibling chroot
     * daemon would take files it is still writing, and the operation would race the daemon's own writes.
     */
    fun isGlobalHandback(
        leavingNames: Collection<String>,
        liveChrootNames: Collection<String>,
        starting: List<Spec>,
    ): Boolean = liveChrootNames.none { it !in leavingNames } && starting.none { isChroot(it.command) }

    /**
     * The folders a root daemon may have written that an install, update, uninstall or backup is about to read,
     * archive or delete: each app's data, each image's unpacked and shm folder, and (for an Alpine-wide operation)
     * Alpine's own shm folder and rootfs. Deduplicated, in a stable order.
     *
     * [imageNames] are image ids (`"<app>-<image key>"`, as [Apps.imageDir] and [Alpine.shmDir] name them), NOT
     * daemon/service names: an app's daemons and its images are unrelated, and a service name would name a folder
     * that does not exist.
     */
    fun maintenanceDirs(
        root: String,
        appIds: Collection<String>,
        imageNames: Collection<String>,
        includeAlpine: Boolean = false,
        extraDirs: Collection<String> = emptyList(),
    ): List<String> {
        val dirs = LinkedHashSet<String>()
        for (id in appIds) dirs += "$root/appdata/$id"
        for (image in imageNames) { dirs += "$root/images/$image"; dirs += "$root/shm/$image" }
        for (dir in extraDirs) if (dir.isNotEmpty()) dirs += dir
        if (includeAlpine) { dirs += "$root/shm/alpine"; dirs += "$root/alpine" }
        return dirs.toList()
    }

    /**
     * Names of the chroot daemons a change at [mountPoint] affects: one whose storage lives on it, or any of them
     * when their command binds the USB disks folder that this disk is mounted into ([disksDir]).
     */
    fun affectedByDisk(
        daemons: List<Spec>,
        mountPoint: String,
        storageDirsByService: Map<String, String?>,
        disksDir: String?,
    ): List<String> = daemons.filter { spec ->
        isChroot(spec.command) && (
            RootDisksCore.isUnder(storageDirsByService[spec.name], mountPoint) ||
                (disksDir != null && spec.command.any { it.contains(disksDir) })
            )
    }.map { it.name }

    /** Shell command that prints the disk usage of [dir] in KB, staying on its filesystem. */
    fun duCommand(dir: String): String = "du -skx ${RootCore.quote(dir)}"

    /** The KB in [duCommand]'s output, or null when it has none (messages about vanished files may come first). */
    fun parseDu(output: String): Long? = output.lineSequence()
        .mapNotNull { Regex("^(\\d+)\\s+/").find(it)?.groupValues?.get(1)?.toLongOrNull() }.lastOrNull()

    // ---- probe --------------------------------------------------------------------------------

    /** The launcher's `--probe` output: lines such as `ok chroot` or `fail links`. */
    class Probe(val ok: Boolean, val failed: String?, val links: String, val steps: List<String>)

    /** The steps in order; a probe passes when every one of them printed `ok`. */
    val PROBE_STEPS = listOf("tools", "rootfs", "private", "bind", "chroot", "links")

    fun parseProbe(output: String): Probe {
        val ok = mutableListOf<String>()
        var failed: String? = null
        var links = "unchecked"
        for (line in output.lines()) {
            val parts = line.trim().split(' ')
            if (parts.size != 2) continue
            when (parts[0]) {
                "ok" -> {
                    if (parts[1] == "nolinks") { ok += "links"; links = "none" } else ok += parts[1]
                    if (parts[1] == "links") links = "ok"
                }
                "fail" -> { if (failed == null) failed = parts[1]; if (parts[1] == "links") links = "broken" }
            }
        }
        if (failed == null) failed = PROBE_STEPS.firstOrNull { it !in ok }
        return Probe(failed == null, failed, links, ok)
    }

    // ---- when it runs -------------------------------------------------------------------------

    /**
     * Whether new module daemons are built for the chroot. A cheap, cached decision (no root calls): the feature and
     * root are on, root wasn't refused, and the last probe passed ([ready]) or did on the previous run ([hint]), which
     * lets a start go straight to chroot instead of starting under proot and restarting.
     */
    fun active(featureOn: Boolean, rootOn: Boolean, rootDenied: Boolean, ready: Boolean, hint: Boolean): Boolean =
        featureOn && rootOn && !rootDenied && (ready || hint)

    // ---- falling back -------------------------------------------------------------------------

    /**
     * Counts failed launches per daemon. A launch failed when the launcher reported a setup error, or the
     * command exited within [FAST_EXIT_MS] with an error (su refused, chroot missing a shell...). After
     * [FALLBACK_AFTER] in a row the daemon falls back to proot until the next probe or restart of the app.
     */
    class Fallback {
        private val failures = HashMap<String, Int>()
        private val reasons = LinkedHashMap<String, Reason>()

        @Synchronized fun isFallback(name: String) = name in reasons

        /** Daemons running under proot because the chroot failed, with the reason. */
        @Synchronized fun reasons(): Map<String, Reason> = LinkedHashMap(reasons)

        /** Records one exit; true when this one tipped [name] into the fallback list. */
        @Synchronized fun record(name: String, code: Int, ranMs: Long): Boolean {
            if (name in reasons) return false
            val failed = code == SETUP_FAILED || code == WORKDIR_FAILED || (code != 0 && ranMs < FAST_EXIT_MS)
            if (!failed) {
                if (ranMs >= FAST_EXIT_MS) failures.remove(name)
                return false
            }
            val n = (failures[name] ?: 0) + 1
            failures[name] = n
            if (n < FALLBACK_AFTER) return false
            reasons[name] = Reason(reasonCode(code), code)
            failures.remove(name)
            return true
        }

        /** Gives [names] a fresh start: the user changed whether their module runs in the chroot. */
        @Synchronized fun forget(names: Collection<String>) { names.forEach { failures.remove(it); reasons.remove(it) } }

        @Synchronized fun clear() { failures.clear(); reasons.clear() }
    }

    /** Why a daemon fell back: a short [code] the dashboard translates, and the exit status that tipped it. */
    data class Reason(val code: String, val exit: Int)

    fun reasonCode(exit: Int): String = when (exit) {
        SETUP_FAILED -> "setup_failed"
        WORKDIR_FAILED -> "workdir"
        else -> "exited"
    }
}
