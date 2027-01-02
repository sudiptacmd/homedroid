package dev.homedroid

import android.content.Context
import android.net.ConnectivityManager
import android.system.Os
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Alpine Linux userland run through proot. Nothing is downloaded until something needs it.
 *
 * proot's loader runs from nativeLibraryDir; guest binaries in app storage are then mapped
 * with mmap(PROT_EXEC), which SDK 29+ still allows (only execve() of app data is blocked).
 */
class Alpine(private val ctx: Context, private val paths: Paths) {
    val root = File(paths.root, "alpine")
    private val meta = File(root, ".homedroid")
    val helpersDir = File(meta, "helpers")

    val installed get() = File(root, "etc/alpine-release").exists()

    /**
     * Arguments to run [argv] as (fake) root inside Alpine, or inside another [rootfs] such as
     * a pulled container image. Pair with [processEnv]. [binds] maps host folders onto guest
     * paths; [sysvipc] emulates System V IPC, which Android kernels lack (PostgreSQL needs it).
     * [bindHome] mounts the SSH home at /mnt/homedroid: only for the user's own interactive shell,
     * never for modules, images or deployments (a compromised app could add an SSH key there).
     */
    fun command(
        argv: List<String>,
        env: Map<String, String> = emptyMap(),
        binds: List<Pair<String, String>> = emptyList(),
        rootfs: File = root,
        workdir: String = "/root",
        baseEnv: Map<String, String> = BASE_ENV,
        sysvipc: Boolean = false,
        bindHome: Boolean = false,
    ): List<String> = buildList {
        add(paths.exe("proot"))
        addAll(listOf("-0", "--link2symlink", "--kill-on-exit", "-r", rootfs.path, "-w", workdir))
        if (sysvipc) add("--sysvipc")
        for (bind in BINDS) addAll(listOf("-b", bind))
        // Android's /dev has no shm: give the rootfs a writable /dev/shm (POSIX semaphores, Python multiprocessing).
        addAll(ShmCore.bindArgs(shmDir(rootfs).path))
        // Android hides these from apps; programs that read them get plausible stand-ins.
        for (name in FAKE_PROC.keys + "meminfo") addAll(listOf("-b", "${File(meta, "proc/$name").path}:/proc/$name"))
        addAll(homeBind(paths.home.path, bindHome))
        // Android's own userland, so bionic programs (the MediaCodec FFmpeg) run in Alpine
        // too. The lib dir keeps its real path: the linker picks its namespace from it. Not in
        // images: they may mount their own data at /data, where the lib dir would appear.
        if (rootfs == root) {
            for (dir in ANDROID_DIRS) if (File(dir).exists()) addAll(listOf("-b", dir))
            if (File(LINKER_CONFIG).canRead()) addAll(listOf("-b", LINKER_CONFIG))
            addAll(listOf("-b", paths.libDir.path))
        }
        // With storage access, expose each volume at the path Android makes accessible.
        // (USB disks mounted by the root feature "disks" are skipped: mounting one must not change every module's command.)
        if (Storage.hasAccess(ctx)) for (v in Storage.volumes(ctx)) if (!v.privateMount) addAll(listOf("-b", v.root.path))
        // Root feature "disks": USB disks are mounted under this folder after modules start, so bind the folder itself.
        if (Config(ctx).rootFeatureEnabled("disks")) File(ctx.filesDir, RootDisksCore.DIR_NAME).also { it.mkdirs() }.let { addAll(listOf("-b", it.path)) }
        for ((host, guest) in binds) addAll(listOf("-b", "$host:$guest"))
        val envBin = RootfsCore.envBinary(rootfs)
        if (envBin != null) {
            add(envBin)
            add("-i")
            for ((k, v) in baseEnv + env) add("$k=$v")
        }
        addAll(argv)
    }

    /** App-private folder bound at /dev/shm for [rootfs]; created here so it exists before any process starts. */
    private fun shmDir(rootfs: File): File {
        val name = if (rootfs == root) "alpine" else rootfs.name
        return File(ShmCore.hostDir(ctx.filesDir.path, name)).also {
            if (!it.isDirectory) it.mkdirs()
            it.setReadable(true, false); it.setWritable(true, false); it.setExecutable(true, false)
        }
    }

    /**
     * [command] for a supervised module daemon. With the experimental chroot root feature on (see [RootChroot]) and the
     * daemon eligible (Alpine rootfs, no System V IPC), this is the launcher that runs it in a real chroot as root;
     * otherwise, and whenever root isn't ready, it is exactly [command]. The decision uses cached flags only.
     * [name] is the daemon's name in the Supervisor. Everything else (shell, installs, deployments) uses [command].
     */
    fun daemonCommand(
        name: String,
        argv: List<String>,
        env: Map<String, String> = emptyMap(),
        binds: List<Pair<String, String>> = emptyList(),
        rootfs: File = root,
        workdir: String = "/root",
        baseEnv: Map<String, String> = BASE_ENV,
        sysvipc: Boolean = false,
    ): List<String> {
        if (RootChroot.wants(ctx, name, rootfs == root, sysvipc)) {
            RootChroot.launchCommand(ctx, paths, this, name, argv, env, binds, workdir, baseEnv)?.let { return it }
        }
        return command(argv, env, binds, rootfs, workdir, baseEnv, sysvipc)
    }

    /** The folders a chroot daemon sees: what proot gets through -b in [command]. */
    fun chrootBinds(binds: List<Pair<String, String>>): List<RootChrootCore.Bind> = RootChrootCore.binds(
        systemDirs = BINDS,
        androidDirs = ANDROID_DIRS.filter { File(it).exists() },
        linkerConfig = LINKER_CONFIG.takeIf { File(it).canRead() },
        libDir = paths.libDir.path,
        volumeRoots = if (Storage.hasAccess(ctx)) Storage.volumes(ctx).map { it.root.path } else emptyList(),
        specBinds = binds,
    )

    /** Environment for the proot process itself. */
    fun processEnv(): Map<String, String> = buildMap {
        put("PROOT_LOADER", paths.exe("proot-loader"))
        File(paths.exe("proot-loader32")).takeIf { it.exists() }?.let { put("PROOT_LOADER_32", it.path) }
        put("PROOT_TMP_DIR", paths.tmp.path)
        putAll(prootFlags())
    }

    /** One-line shell command that opens a login shell in Alpine, for the `alpine` alias. */
    fun shellCommand(): String = shellPrefix(listOf("/bin/sh", "-l"))

    /**
     * Shell command prefix that runs a program inside Alpine; append the program and its
     * arguments. Uses shell assignment prefixes, not env(1): the APK path contains "==", which
     * env would mistake for another NAME=VALUE pair.
     */
    fun shellPrefix(argv: List<String> = emptyList()): String {
        val env = processEnv().entries.joinToString(" ") { "${it.key}=${it.value}" }
        return "$env " + command(argv, bindHome = true).joinToString(" ")
    }

    /**
     * Runs `/usr/local/bin/homedroid-isponsorblocktv-pair` inside the iSponsorBlockTV OCI image
     * with `appdata/isponsorblocktv/config` bound at `/data`, so pairing works directly from SSH
     * or the dashboard's Phone shell without exposing config outside the module's data directory.
     */
    private fun isponsorblocktvPairBody(): String {
        val imageDir = File(paths.root, "images/isponsorblocktv-server")
        val dataDir = File(paths.root, "appdata/isponsorblocktv/config")
        val shmDir = File(ShmCore.hostDir(ctx.filesDir.path, imageDir.name))
        val helper = File(imageDir, "usr/local/bin/homedroid-isponsorblocktv-pair")
        val q = PathsCore::shellQuote
        val env = processEnv().entries.joinToString(" ") { "${it.key}=${q(it.value)}" }
        val args = buildList {
            add(paths.exe("proot"))
            addAll(listOf("-0", "--link2symlink", "--kill-on-exit", "-r", imageDir.path, "-w", "/app"))
            for (bind in BINDS) addAll(listOf("-b", bind))
            addAll(ShmCore.bindArgs(shmDir.path))
            addAll(listOf("-b", "${dataDir.path}:/data"))
            addAll(listOf(
                "/usr/bin/env", "-i",
                "HOME=/root",
                "USER=root",
                "LANG=C.UTF-8",
                "TMPDIR=/tmp",
                "PATH=/usr/local/bin:/usr/bin:/bin",
                "iSPBTV_docker=True",
                "iSPBTV_data_dir=/data",
                "/usr/local/bin/homedroid-isponsorblocktv-pair",
            ))
        }.joinToString(" ", transform = q)
        return "[ -x ${q(helper.path)} ] || { echo \"iSponsorBlockTV is not installed or has not started yet.\" >&2; return 1; }; " +
            "mkdir -p ${q(dataDir.path)} ${q(shmDir.path)} && " +
            "chmod 700 ${q(dataDir.path)} && " +
            "$env $args \"\$@\""
    }

    /** Updates the startup file read by new Terminal and SSH sessions. */
    fun refreshShellRc() {
        if (installed) paths.writeShellRc(shellCommand(), shellPrefix(), isponsorblocktvPair = isponsorblocktvPairBody())
        else paths.writeShellRc(null, null)
    }

    /** Downloads and unpacks the minirootfs if needed, then refreshes per-boot config. */
    @Synchronized
    fun ensure(log: (String) -> Unit) {
        val firstInstall = !installed
        if (firstInstall) {
            val arch = arch()
            val base = "https://dl-cdn.alpinelinux.org/alpine/v$BRANCH/releases/$arch/"
            val name = "alpine-minirootfs-$VERSION-$arch.tar.gz"
            val tgz = File(paths.tmp, name)
            log("Downloading Alpine $VERSION ($arch)…")
            // A reading is only recorded while a job runs; the subject names this step in the progress label.
            download(base + name, tgz) { done, total -> Jobs.reportBytes(done, total, subject = "Alpine Linux") }
            val want = AlpineBranchCore.MINIROOTFS_SHA256[arch]
                ?: throw IOException("no pinned Alpine checksum for $arch")
            if (sha256(tgz) != want) {
                tgz.delete()
                throw IOException("Alpine download is corrupt (checksum mismatch)")
            }
            log("Unpacking…")
            val partial = File(paths.root, "alpine.partial")
            removeTree(partial)
            partial.mkdirs()
            // Our own extractor: Android 10's tar fails on the (impossible) chown.
            java.util.zip.GZIPInputStream(tgz.inputStream().buffered(), 64 * 1024).use { Tar(partial).extract(it) }
            tgz.delete()
            removeTree(root)
            if (!partial.renameTo(root)) throw IOException("could not move Alpine into place")
            log("Alpine $VERSION installed")
        }
        // Alpine's /media is the default media library, which shouldn't open on the empty mount
        // points the base layout ships. delete() leaves them alone once anything is inside.
        for (d in listOf("cdrom", "floppy", "usb")) File(root, "media/$d").delete()
        refresh()
        // The first module install might fail after Alpine itself was unpacked.
        if (firstInstall) refreshShellRc()
    }

    private val reposFile get() = File(root, "etc/apk/repositories")

    private fun readRepositories(): String = runCatching { reposFile.readText() }.getOrDefault("")

    /** Release branch this rootfs installs packages from (such as "3.24"), or null if unknown. */
    fun branch(): String? = AlpineBranchCore.branchOf(readRepositories())

    /** True when the rootfs was made by an older Homedroid and still uses an older Alpine branch. */
    fun migrationPending(): Boolean = installed && migrationStep() != AlpineBranchCore.Step.NONE

    private val migrationMarker get() = File(meta, "alpine-migrating")

    private fun migrationStep() = AlpineBranchCore.step(readRepositories(), migrationMarker.exists())

    /** Repositories text as it would be after the branch migration; for the update check. */
    fun migratedRepositories(): String = AlpineBranchCore.rewriteRepositories(readRepositories())

    /**
     * Upgrades every installed apk package. A rootfs on an older Alpine branch is first moved to
     * this build's branch (repositories rewritten, then `apk upgrade --available`, the standard
     * release upgrade); installed modules and their data stay as they are. If the new indexes
     * cannot be fetched the old repositories are put back, so an offline phone is left unchanged.
     * Returns the exit code of the failing step, or 0.
     */
    fun upgradePackages(log: (String) -> Unit): Int {
        val old = readRepositories()
        when (migrationStep()) {
            AlpineBranchCore.Step.NONE -> return run("apk update && apk upgrade --no-cache", log, progress = true)
            AlpineBranchCore.Step.MIGRATE -> {
                log("Moving ${AlpineBranchCore.label(AlpineBranchCore.branchOf(old))} to ${AlpineBranchCore.label(AlpineBranchCore.TARGET)}")
                meta.mkdirs()
                migrationMarker.writeText(old)
                reposFile.writeText(AlpineBranchCore.rewriteRepositories(old))
                val rc = run("apk update", log)
                if (rc != 0) {
                    reposFile.writeText(old)
                    migrationMarker.delete()
                    return rc
                }
            }
            AlpineBranchCore.Step.RESUME -> {
                log("Finishing the move to ${AlpineBranchCore.label(AlpineBranchCore.TARGET)}")
                val rc = run("apk update", log)
                if (rc != 0) return rc
            }
        }
        // The repositories now name the new branch; the marker stays until the upgrade has
        // succeeded, so an interrupted run is finished with --available next time.
        val rc = run("apk upgrade --available --no-cache", log, progress = true)
        if (rc == 0) migrationMarker.delete()
        return rc
    }

    /**
     * Runs a shell script inside Alpine, streaming output to [log]. Returns the exit code.
     * If an apk script fails with a TLS trust error (#28), the rootfs trust is repaired
     * ([repairTrust]) and the script runs once more.
     *
     * With [progress] (install and update jobs), `apk` and `wget` run through the [JobProgressCore.SHIM_DIR]
     * shims, which write progress lines this function turns into [Jobs] progress instead of log lines.
     * The programs, their arguments, output and exit codes are otherwise unchanged.
     */
    fun run(script: String, log: (String) -> Unit, env: Map<String, String> = emptyMap(), progress: Boolean = false): Int {
        val seen = StringBuilder()
        val tee: (String) -> Unit = { line -> if (seen.length < 64 * 1024) seen.append(line).append('\n'); log(line) }
        var rc = runOnce(script, tee, env, progress)
        var stage = 0
        while (rc != 0 && stage < 2 && AlpineTrustCore.runsApk(script) &&
            AlpineTrustCore.isTlsTrustError(seen.toString())
        ) {
            stage++
            if (!repairTrust(stage, log)) continue
            seen.setLength(0)
            rc = runOnce(script, tee, env, progress)
        }
        return rc
    }

    private fun runOnce(script: String, log: (String) -> Unit, env: Map<String, String>, progress: Boolean = false): Int {
        val argv = listOf("/bin/sh", "-euc", script)
        val cmd = if (!progress) command(argv, env) else command(
            argv,
            env + (JobProgressCore.SHIM_ENV to "1"),
            baseEnv = BASE_ENV + ("PATH" to JobProgressCore.SHIM_DIR + ":" + BASE_ENV.getValue("PATH")),
        )
        val sink: (String) -> Unit = if (!progress) log else { line ->
            val update = if (line.length < 80) JobProgressCore.parseLine(line) else null
            if (update != null) Jobs.report(update) else log(line)
        }
        val pb = ProcessBuilder(cmd)
            .directory(paths.home)
            .redirectErrorStream(true)
        pb.environment().putAll(processEnv())
        val p = pb.start()
        p.outputStream.close()
        p.inputStream.bufferedReader().forEachLine(sink)
        return p.waitFor()
    }

    /**
     * Recovery after apk could not verify the mirror's certificate. Stage 1 adds Android's own
     * CA certificates to the rootfs bundle. Stage 2 switches the mirrors to http: apk still
     * verifies the RSA signature of every index and the hash of every package against
     * Alpine's keys, so integrity does not depend on TLS. Returns false if nothing changed.
     */
    private fun repairTrust(stage: Int, log: (String) -> Unit): Boolean = try {
        if (stage == 1) {
            val files = ANDROID_CA_DIRS.flatMap { File(it).listFiles()?.toList().orEmpty() }
                .filter { it.isFile && it.length() in 1..65536 }
                .map { runCatching { it.readText() }.getOrDefault("") }
            val bundle = File(root, "etc/ssl/certs/ca-certificates.crt")
            val old = if (bundle.exists()) bundle.readText() else ""
            val merged = AlpineTrustCore.mergeBundle(old, files)
            val changed = merged != old
            if (changed) {
                bundle.parentFile!!.mkdirs()
                bundle.delete()
                bundle.writeText(merged)
                log("apk could not verify the mirror's certificate; added Android's CA certificates, retrying…")
            }
            changed
        } else {
            val repos = File(root, "etc/apk/repositories")
            val text = if (repos.exists()) repos.readText() else ""
            val changed = AlpineTrustCore.usesHttps(text)
            if (changed) {
                repos.writeText(AlpineTrustCore.httpRepositories(text))
                log("TLS still fails on this phone; fetching packages over http (apk verifies signatures), retrying…")
            }
            changed
        }
    } catch (e: IOException) {
        false
    }

    /**
     * Deletes paths inside Alpine from outside proot. proot fakes hard links as chains of
     * symlinks, and removing those from inside proot fails.
     */
    fun removeGuest(vararg guestPaths: String) {
        for (p in guestPaths) {
            val rel = p.trim('/')
            require(rel.isNotEmpty() && rel.split('/').none { it == ".." || it == "." }) { "bad path $p" }
            removeTree(File(root, rel))
        }
    }

    /** Rewrites config that depends on the current network and app paths. */
    fun refresh() {
        prepareRootfs(root)
        File(meta, "proc").mkdirs()
        for ((name, content) in FAKE_PROC) File(meta, "proc/$name").writeText(content)
        File(meta, "proc/meminfo").writeText(meminfo())
        writeFfmpegShim()
        writeMediaStack()
        writeHelpers()
    }

    /** The helper the media automation apps (Prowlarr, Radarr, Sonarr, Seerr) install and run with. */
    private fun writeMediaStack() {
        val f = File(root, MEDIA_STACK.removePrefix("/"))
        f.parentFile!!.mkdirs()
        ctx.assets.open("media-stack.sh").use { input -> f.outputStream().use { input.copyTo(it) } }
        f.setExecutable(true, false)
    }

    /** The apk and wget progress shims (see [run]); they do nothing unless a job switches them on. */
    private fun writeShims() {
        val dir = File(root, JobProgressCore.SHIM_DIR.removePrefix("/"))
        dir.mkdirs()
        for (name in listOf("apk", "wget")) {
            val f = File(dir, name)
            ctx.assets.open("shims/$name").use { input -> f.outputStream().use { input.copyTo(it) } }
            f.setExecutable(true, false)
        }
    }

    /** Helper scripts bound into OCI app containers that need Homedroid bootstrap logic. */
    private fun writeHelpers() {
        writeShims()
        helpersDir.mkdirs()
        val f = File(helpersDir, AUDIOBOOKSHELF_BOOTSTRAP)
        ctx.assets.open(AUDIOBOOKSHELF_BOOTSTRAP).use { input -> f.outputStream().use { input.copyTo(it) } }
        f.setExecutable(true, false)
    }

    /**
     * The phone's real memory size, which Android hides from apps in /proc/meminfo. Some programs
     * can't start without it: .NET 6 (Sonarr) fails with "Failed to create CoreCLR". Available
     * memory is as of the last start.
     */
    private fun meminfo(): String {
        val m = android.app.ActivityManager.MemoryInfo()
        (ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(m)
        return meminfoText(m.totalMem, m.availMem)
    }

    /** Deletes a host directory tree (such as an unpacked image) without following symlinks. */
    fun removeGuestHost(dir: File) = removeTree(dir)

    /** Network config for a rootfs (Alpine or an image); DNS servers change with the network. */
    fun prepareRootfs(dir: File) {
        // Images are untrusted: resolve their links inside the rootfs, and never write through one.
        val etc = RootfsCore.resolve(dir, "etc").also { it.mkdirs() }
        File(etc, "resolv.conf").let {
            val conf = DnsConfig.resolvConf(dnsServers())
            // Unchanged: leave it, so running programs never see it missing (auto-deploy checks call this every few minutes).
            if (!java.nio.file.Files.isSymbolicLink(it.toPath()) && it.isFile && runCatching { it.readText() }.getOrNull() == conf) return@let
            it.delete() // images often ship it as a symlink into /run
            it.writeText(conf)
        }
        File(etc, "hosts").let {
            if (java.nio.file.Files.isSymbolicLink(it.toPath())) it.delete()
            if (!it.exists() || it.length() == 0L) it.writeText("127.0.0.1 localhost\n::1 localhost\n")
        }
    }

    /**
     * Jellyfin can't drive MediaCodec, but it can drive V4L2 encoders. The shim takes their
     * place: commands naming a *_v4l2m2m encoder run Android's FFmpeg with the matching
     * *_mediacodec encoder, and everything else runs Alpine's jellyfin-ffmpeg.
     */
    private fun writeFfmpegShim() {
        val shim = File(root, FFMPEG_SHIM.removePrefix("/"))
        shim.parentFile!!.mkdirs()
        // env(1) would read the "==" in the APK path as an assignment, so go through a link.
        val link = File(shim.parentFile, "android-ffmpeg")
        link.delete()
        Os.symlink(paths.exe("ffmpeg"), link.path)
        // Jellyfin looks for ffprobe beside ffmpeg; probing needs no hardware.
        File(shim.parentFile, "ffprobe").let {
            it.delete()
            Os.symlink("/usr/lib/jellyfin-ffmpeg/ffprobe", it.path)
        }
        shim.writeText(
            """
            |#!/bin/sh
            |# Written by Homedroid on every start; edits are overwritten.
            |case " ${'$'}* " in
            |*_v4l2m2m*) ;;
            |*) exec /usr/lib/jellyfin-ffmpeg/ffmpeg "${'$'}@" ;;
            |esac
            |for arg do
            |	shift
            |	case ${'$'}arg in
            |	h264_v4l2m2m) arg=h264_mediacodec ;;
            |	hevc_v4l2m2m) arg=hevc_mediacodec ;;
            |	libfdk_aac) arg=aac ;;
            |	esac
            |	set -- "${'$'}@" "${'$'}arg"
            |done
            |exec env -i ANDROID_ROOT=/system ANDROID_DATA=/data \
            |	ANDROID_ART_ROOT=/apex/com.android.art ANDROID_I18N_ROOT=/apex/com.android.i18n \
            |	ANDROID_TZDATA_ROOT=/apex/com.android.tzdata PATH=/system/bin \
            |	${link.path.removePrefix(root.path)} "${'$'}@"
            |""".trimMargin()
        )
        shim.setExecutable(true, false)
    }

    private fun dnsServers(): List<String> {
        val custom = DnsConfig.parseCustom(Config(ctx).appsDns).orEmpty()
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val link = cm.activeNetwork?.let { cm.getLinkProperties(it) }
        val found = link?.dnsServers.orEmpty().mapNotNull { it.hostAddress?.substringBefore('%') }
        // IPv6-only mobile networks reach IPv4 servers only through 464XLAT, which may be missing.
        val ipv4 = link == null || link.linkAddresses.any { it.address is java.net.Inet4Address } ||
            link.routes.any { it.destination.address is java.net.Inet4Address }
        return DnsConfig.servers(found, custom, ipv4)
    }

    /** Probe fork and guest wall time once per process, preferring seccomp acceleration. */
    private fun prootFlags(): Map<String, String> =
        cachedProotFlags ?: AlpineClockCore.selectFlags(paths.libDir.name == "arm", ::probeProot)
            .also { cachedProotFlags = it }

    private fun probeProot(flags: Map<String, String>): Boolean = try {
        val pb = ProcessBuilder(command(listOf("/bin/sh", "-c", "/bin/true; /bin/true; date +%s")))
            .directory(paths.home).redirectErrorStream(true)
        pb.environment()["PROOT_LOADER"] = paths.exe("proot-loader")
        pb.environment()["PROOT_TMP_DIR"] = paths.tmp.path
        pb.environment().putAll(flags)
        val p = pb.start()
        val out = String(p.inputStream.readBytes())
        AlpineClockCore.probePassed(p.waitFor(), out, System.currentTimeMillis())
    } catch (_: IOException) {
        false
    }

    private fun arch(): String = when (File(ctx.applicationInfo.nativeLibraryDir).name) {
        "arm64" -> "aarch64"
        "arm" -> "armv7"
        "x86_64" -> "x86_64"
        else -> throw IOException("unsupported CPU: ${ctx.applicationInfo.nativeLibraryDir}")
    }

    private fun exec(argv: List<String>) {
        val p = ProcessBuilder(argv).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        if (p.waitFor() != 0) throw IOException("${argv.first()} failed: $out")
    }

    // rm(1) rather than File.deleteRecursively(), which would follow the rootfs's absolute
    // symlinks out into the host filesystem.
    private fun removeTree(dir: File) {
        if (dir.exists()) exec(listOf("/system/bin/rm", "-rf", dir.path))
    }

    companion object {
        /** proot arguments that mount the SSH [home] at /mnt/homedroid, or none. */
        fun homeBind(home: String, bind: Boolean): List<String> = if (bind) listOf("-b", "$home:/mnt/homedroid") else emptyList()

        private const val BRANCH = AlpineBranchCore.TARGET
        private const val VERSION = AlpineBranchCore.TARGET_VERSION

        @Volatile
        private var cachedProotFlags: Map<String, String>? = null

        private val ANDROID_CA_DIRS = listOf("/apex/com.android.conscrypt/cacerts", "/system/etc/security/cacerts")
        private val BINDS = listOf("/dev", "/proc", "/sys")
        private val ANDROID_DIRS = listOf("/system", "/apex", "/vendor", "/product", "/system_ext")

        // Apps can read this file but not list its directory, so bind just the file.
        private const val LINKER_CONFIG = "/linkerconfig/ld.config.txt"

        /** Path of the FFmpeg shim inside Alpine; see [writeFfmpegShim]. */
        const val FFMPEG_SHIM = "/usr/local/lib/homedroid/ffmpeg"
        const val MEDIA_STACK = "/usr/local/lib/homedroid/media-stack"
        const val AUDIOBOOKSHELF_BOOTSTRAP = "audiobookshelf-bootstrap.cjs"

        val BASE_ENV = mapOf(
            "HOME" to "/root",
            "USER" to "root",
            "LANG" to "C.UTF-8",
            "TERM" to "xterm-256color",
            "TMPDIR" to "/tmp",
            "PATH" to "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
        )

        /** /proc/meminfo for [total] and [available] bytes. */
        fun meminfoText(total: Long, available: Long): String {
            val t = total / 1024
            val a = available.coerceIn(0, total) / 1024
            return listOf(
                "MemTotal" to t, "MemFree" to a, "MemAvailable" to a, "Buffers" to 0L, "Cached" to 0L,
                "SwapCached" to 0L, "SwapTotal" to 0L, "SwapFree" to 0L,
            ).joinToString("") { (k, v) -> "%-16s%8d kB\n".format("$k:", v) }
        }

        private val FAKE_PROC = mapOf(
            "loadavg" to "0.12 0.07 0.02 2/165 765\n",
            "stat" to "cpu  1957 0 2877 93280 262 342 254 87 0 0\n" +
                "cpu0 1957 0 2877 93280 262 342 254 87 0 0\n" +
                "intr 0\nctxt 0\nbtime 0\nprocesses 0\nprocs_running 1\nprocs_blocked 0\nsoftirq 0\n",
            "uptime" to "124.08 932.80\n",
            "version" to "Linux version 6.1.0-homedroid (homedroid@android) #1 SMP PREEMPT\n",
            "vmstat" to "nr_free_pages 0\npgpgin 0\npgpgout 0\npswpin 0\npswpout 0\n",
        )


        private fun download(url: String, dest: File, onProgress: ((done: Long, total: Long?) -> Unit)? = null) {
            val conn = open(url)
            val total = conn.contentLengthLong.takeIf { it > 0 }
            conn.inputStream.use { input ->
                dest.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    onProgress?.invoke(0, total)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        onProgress?.invoke(done, total)
                    }
                }
            }
        }

        private fun open(url: String): HttpURLConnection =
            (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 60_000
                if (responseCode != 200) throw IOException("$url: HTTP $responseCode")
            }

        private fun sha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
