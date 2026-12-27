package dev.homedroid

import android.content.Context
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * Resolves update status for installed catalog apps without blocking dashboard polling.
 *
 * Pinned apps (`oci`, `stamp`) and `manual` apps are evaluated locally in memory; online apps
 * (`apk`, `pypi`) are checked asynchronously and cached for [CHECK_EVERY_MS].
 */
object AppUpdates {
    private const val CHECK_EVERY_MS = 6 * 3600_000L
    /** A mirror that never answers must not hold the update check (and its "checking" flag) forever. */
    private const val CHECK_TIMEOUT_MS = 10 * 60_000L
    private val ONLINE_KINDS = setOf("apk", "pypi", "npm", "oci-remote")

    private val onlineCache = ConcurrentHashMap<String, AppUpdatesCore.UpdateInfo>()
    private val generations = AppUpdatesCore.CheckGenerations()
    private val stampFileCache = StatFileCache<String?>()
    private val apkInstalledCache = StatFileCache<Map<String, String>>(maxEntries = 4)
    @Volatile var checking = false; private set
    @Volatile private var lastNetworkCheckMs = 0L
    @Volatile private var mediaStackTargets: Map<Pair<String, String>, AppUpdatesCore.MediaStackTarget>? = null

    fun statusFor(ctx: Context, apps: Apps, alpine: Alpine, app: AppDef): AppUpdatesCore.UpdateInfo? {
        if (!apps.isInstalled(app)) return null
        // Local evaluations carry no `checkedAt`: a per-call time would change the polled
        // /api/modules body every second, so its ETag would never match.
        val spec = app.update
        return when (spec.kind) {
            "manual" -> AppUpdatesCore.UpdateInfo(AppUpdatesCore.STATUS_UNKNOWN)
            "oci" -> {
                val refs = app.images.keys.associateWith { key -> Oci.installedRef(apps.imageDir(app, key)) }
                AppUpdatesCore.checkOci(app.images, refs)
            }
            "oci-remote" -> {
                val refs = app.images.keys.associateWith { key -> Oci.installedRef(apps.imageDir(app, key)) }
                // If the user edited the image ref locally, surface outdated immediately without network I/O.
                val localCheck = AppUpdatesCore.checkOci(app.images, refs)
                if (localCheck.status == AppUpdatesCore.STATUS_OUTDATED) localCheck
                else onlineCache[app.id] ?: AppUpdatesCore.UpdateInfo(
                    status = if (checking) AppUpdatesCore.STATUS_CHECKING else AppUpdatesCore.STATUS_UNKNOWN,
                    installedVersion = localCheck.installedVersion,
                )
            }
            "stamp" -> stampStatus(ctx, alpine, app, spec)
            "apk" -> onlineCache[app.id] ?: AppUpdatesCore.UpdateInfo(
                status = if (checking) AppUpdatesCore.STATUS_CHECKING else AppUpdatesCore.STATUS_UNKNOWN,
                installedVersion = spec.packages.firstOrNull()?.let { readApkInstalled(alpine)[it] },
            )
            "pypi" -> onlineCache[app.id] ?: AppUpdatesCore.UpdateInfo(
                status = if (checking) AppUpdatesCore.STATUS_CHECKING else AppUpdatesCore.STATUS_UNKNOWN,
                installedVersion = readPypiInstalled(alpine, spec).first,
            )
            "npm" -> onlineCache[app.id] ?: AppUpdatesCore.UpdateInfo(
                status = if (checking) AppUpdatesCore.STATUS_CHECKING else AppUpdatesCore.STATUS_UNKNOWN,
                installedVersion = AppUpdatesCore.readNpmInstalled(alpine.root, spec.packageName),
            )
            else -> AppUpdatesCore.UpdateInfo(AppUpdatesCore.STATUS_UNKNOWN)
        }
    }

    fun eligibleApps(ctx: Context, apps: Apps, alpine: Alpine): List<AppDef> =
        apps.installed().filter { statusFor(ctx, apps, alpine, it)?.eligible == true }

    fun invalidate(appId: String? = null) {
        synchronized(this) {
            generations.invalidate(appId)
            if (appId == null) onlineCache.clear() else onlineCache.remove(appId)
            stampFileCache.clear()
            apkInstalledCache.clear()
            AppUpdatesCore.clearCaches()
            lastNetworkCheckMs = 0L
        }
    }

    /** Starts a background check for installed `apk` and `pypi` apps if due or [force]d; never blocks. */
    fun maybeCheckAsync(ctx: Context, force: Boolean = false): Boolean {
        val appCtx = ctx.applicationContext
        val paths = Paths(appCtx)
        val apps = Apps(appCtx, paths)
        val onlineInstalled = apps.installed().filter { it.update.kind in ONLINE_KINDS }
        if (onlineInstalled.isEmpty() || Jobs.running) return false

        val previous = HashMap<String, AppUpdatesCore.UpdateInfo?>()
        val tokens = HashMap<String, AppUpdatesCore.CheckGenerations.Token>()
        synchronized(this) {
            if (checking) return true
            if (Jobs.running) return false
            val now = System.currentTimeMillis()
            val allCached = onlineInstalled.all { onlineCache.containsKey(it.id) }
            if (!force && allCached && now - lastNetworkCheckMs <= CHECK_EVERY_MS) return false
            checking = true
            val alpine = Alpine(appCtx, paths)
            val apkInstalled = if (onlineInstalled.any { it.update.kind == "apk" }) readApkInstalled(alpine) else emptyMap()
            for (app in onlineInstalled) {
                val prev = onlineCache[app.id]
                previous[app.id] = prev
                tokens[app.id] = generations.token(app.id)
                val instVer = prev?.installedVersion ?: when (app.update.kind) {
                    "apk" -> app.update.packages.firstOrNull()?.let { apkInstalled[it] }
                    "pypi" -> readPypiInstalled(alpine, app.update).first
                    "npm" -> AppUpdatesCore.readNpmInstalled(alpine.root, app.update.packageName)
                    "oci-remote" -> app.images.keys.firstOrNull()?.let { Oci.installedRef(apps.imageDir(app, it)) }?.let(AppUpdatesCore::shortImageVersion)
                    else -> null
                }
                onlineCache[app.id] = AppUpdatesCore.UpdateInfo(
                    status = AppUpdatesCore.STATUS_CHECKING,
                    installedVersion = instVer,
                    availableVersion = prev?.availableVersion,
                    checkedAt = prev?.checkedAt ?: 0L,
                )
            }
        }

        Thread({
            var completed = false
            try {
                completed = runOnlineChecks(appCtx, previous, tokens)
            } finally {
                synchronized(this) {
                    for ((id, prev) in previous) {
                        if (onlineCache[id]?.status == AppUpdatesCore.STATUS_CHECKING) {
                            if (prev != null) onlineCache[id] = prev else onlineCache.remove(id)
                        }
                    }
                    // Something was invalidated meanwhile: its answer was dropped, so check again.
                    val stale = tokens.any { (id, token) -> generations.token(id) != token }
                    lastNetworkCheckMs = if (completed && !stale) System.currentTimeMillis() else 0L
                    checking = false
                    if (stale) runCatching { maybeCheckAsync(appCtx) }
                }
            }
        }, "app-update-check").apply { isDaemon = true; start() }
        return true
    }

    /** Stores a background check's answer unless [appId] was invalidated since it started. */
    private fun publish(appId: String, token: AppUpdatesCore.CheckGenerations.Token?, info: AppUpdatesCore.UpdateInfo?) {
        synchronized(this) {
            if (token != generations.token(appId)) return
            if (info != null) onlineCache[appId] = info else onlineCache.remove(appId)
        }
    }

    private fun runOnlineChecks(
        ctx: Context,
        previous: Map<String, AppUpdatesCore.UpdateInfo?>,
        tokens: Map<String, AppUpdatesCore.CheckGenerations.Token>,
    ): Boolean {
        val paths = Paths(ctx)
        val apps = Apps(ctx, paths)
        val alpine = Alpine(ctx, paths)
        val installed = apps.installed().filter { it.id in tokens }
        val nowSec = System.currentTimeMillis() / 1000
        var completed = true

        fun restore(appsToRestore: List<AppDef>) {
            completed = false
            for (app in appsToRestore) publish(app.id, tokens[app.id], previous[app.id])
        }

        val apkApps = installed.filter { it.update.kind == "apk" }
        if (apkApps.isNotEmpty()) {
            val apkInstalled = readApkInstalled(alpine)
            if (!alpine.installed) {
                for (app in apkApps) {
                    publish(app.id, tokens[app.id], AppUpdatesCore.UpdateInfo(
                        status = AppUpdatesCore.STATUS_ERROR,
                        error = "Alpine is not installed",
                        checkedAt = nowSec,
                    ))
                }
            } else if (Jobs.running) {
                restore(apkApps)
            } else {
                val lines = mutableListOf<String>()
                try {
                    // A rootfs still on an older Alpine branch is compared with the new branch's
                    // indexes (nothing is changed on disk); if that fails, check its own branch, which can
                    // still find updates but cannot say an app is up to date.
                    val migrating = alpine.migrationPending()
                    var migrationError: String? = null
                    var rc = if (migrating) {
                        alpine.run(AlpineBranchCore.migrationCheckScript(alpine.migratedRepositories()), lines::add, timeoutMs = CHECK_TIMEOUT_MS)
                    } else -1
                    if (rc != 0) {
                        if (migrating) migrationError = lines.lastOrNull { it.isNotBlank() }?.trim() ?: "apk update exited with $rc"
                        lines.clear()
                        rc = alpine.run("apk update && apk version -l '<'", lines::add, timeoutMs = CHECK_TIMEOUT_MS)
                    }
                    if (rc == 0) {
                        val upgradable = AppUpdatesCore.parseApkUpgradable(lines.joinToString("\n"), apkInstalled)
                        for (app in apkApps) {
                            val info = AppUpdatesCore.checkApk(app.update.packages, apkInstalled, upgradable, nowSec)
                            publish(app.id, tokens[app.id], migrationError?.let { AppUpdatesCore.unverifiedBranch(info, it) } ?: info)
                        }
                    } else if (Jobs.running) {
                        restore(apkApps)
                    } else {
                        val reason = lines.lastOrNull { it.isNotBlank() }?.trim() ?: "apk update exited with $rc"
                        for (app in apkApps) {
                            val instVer = app.update.packages.firstOrNull()?.let { apkInstalled[it] }
                            publish(app.id, tokens[app.id], AppUpdatesCore.UpdateInfo(
                                status = AppUpdatesCore.STATUS_ERROR,
                                installedVersion = instVer,
                                error = reason,
                                checkedAt = nowSec,
                            ))
                        }
                    }
                } catch (e: Exception) {
                    if (Jobs.running) {
                        restore(apkApps)
                    } else {
                        val reason = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                        for (app in apkApps) {
                            val instVer = app.update.packages.firstOrNull()?.let { apkInstalled[it] }
                            publish(app.id, tokens[app.id], AppUpdatesCore.UpdateInfo(
                                status = AppUpdatesCore.STATUS_ERROR,
                                installedVersion = instVer,
                                error = reason,
                                checkedAt = nowSec,
                            ))
                        }
                    }
                }
            }
        }

        val pypiApps = installed.filter { it.update.kind == "pypi" }
        if (pypiApps.isNotEmpty()) {
            val versionName = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }
                .getOrNull().orEmpty().ifEmpty { "unknown" }
            val userAgent = "Homedroid/$versionName"
            for (app in pypiApps) {
                val (instVer, pyVer) = readPypiInstalled(alpine, app.update)
                val pkg = app.update.packageName
                if (pkg == null) {
                    publish(app.id, tokens[app.id], AppUpdatesCore.UpdateInfo(AppUpdatesCore.STATUS_UNKNOWN, instVer, checkedAt = nowSec))
                    continue
                }
                try {
                    val conn = (URL("https://pypi.org/pypi/$pkg/json").openConnection() as HttpURLConnection).apply {
                        connectTimeout = 15_000
                        readTimeout = 30_000
                        setRequestProperty("User-Agent", userAgent)
                        setRequestProperty("Accept", "application/json")
                    }
                    try {
                        if (conn.responseCode != 200) throw IOException("PyPI returned HTTP ${conn.responseCode}")
                        val body = conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
                        publish(app.id, tokens[app.id], AppUpdatesCore.checkPypi(instVer, body, pyVer, nowSec))
                    } finally {
                        conn.disconnect()
                    }
                } catch (e: Exception) {
                    val reason = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                    publish(app.id, tokens[app.id], AppUpdatesCore.UpdateInfo(
                        status = AppUpdatesCore.STATUS_ERROR,
                        installedVersion = instVer,
                        error = reason,
                        checkedAt = nowSec,
                    ))
                }
            }
        }
        val npmApps = installed.filter { it.update.kind == "npm" }
        if (npmApps.isNotEmpty()) {
            val versionName = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }
                .getOrNull().orEmpty().ifEmpty { "unknown" }
            val userAgent = "Homedroid/$versionName"
            for (app in npmApps) {
                val pkg = app.update.packageName
                if (pkg == null) {
                    publish(app.id, tokens[app.id], AppUpdatesCore.UpdateInfo(AppUpdatesCore.STATUS_UNKNOWN, checkedAt = nowSec))
                    continue
                }
                val results = (listOf(pkg) + app.update.extraPackages).map { checkNpmPackage(alpine, it, userAgent, nowSec) }
                publish(app.id, tokens[app.id], AppUpdatesCore.combineNpm(results))
            }
        }

        val ociRemoteApps = installed.filter { it.update.kind == "oci-remote" }
        if (ociRemoteApps.isNotEmpty()) {
            val arch = runCatching { Oci.archFor(paths.libDir) }.getOrNull()
            val customApps = CustomApps(ctx)
            for (app in ociRemoteApps) {
                val refs = app.images.keys.associateWith { key -> Oci.installedRef(apps.imageDir(app, key)) }
                val digests = app.images.keys.associateWith { key -> Oci.installedDigest(apps.imageDir(app, key)) }
                val primaryVer = refs["server"]?.let(AppUpdatesCore::shortImageVersion)
                if (arch == null) {
                    publish(app.id, tokens[app.id], AppUpdatesCore.UpdateInfo(AppUpdatesCore.STATUS_UNKNOWN, primaryVer, checkedAt = nowSec))
                    continue
                }
                try {
                    val oci = Oci(arch, auth = customApps.registryAuth(app.id))
                    val remote = app.images.mapValues { (_, ref) -> oci.resolveDigest(ref) }
                    publish(app.id, tokens[app.id], AppUpdatesCore.checkOciRemote(app.images, refs, digests, remote, nowSec))
                } catch (e: Exception) {
                    val reason = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                    publish(app.id, tokens[app.id], AppUpdatesCore.UpdateInfo(
                        status = AppUpdatesCore.STATUS_ERROR,
                        installedVersion = primaryVer,
                        error = reason,
                        checkedAt = nowSec,
                    ))
                }
            }
        }
        return completed
    }

    private fun checkNpmPackage(alpine: Alpine, pkg: String, userAgent: String, nowSec: Long): AppUpdatesCore.UpdateInfo {
        val instVer = AppUpdatesCore.readNpmInstalled(alpine.root, pkg)
        return try {
            val conn = (URL("https://registry.npmjs.org/$pkg/latest").openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", userAgent)
                setRequestProperty("Accept", "application/json")
            }
            try {
                if (conn.responseCode != 200) throw IOException("npm registry returned HTTP ${conn.responseCode}")
                val body = conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
                AppUpdatesCore.checkNpm(instVer, body, nowSec)
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            val reason = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            AppUpdatesCore.UpdateInfo(
                status = AppUpdatesCore.STATUS_ERROR,
                installedVersion = instVer,
                error = reason,
                checkedAt = nowSec,
            )
        }
    }

    private fun stampStatus(
        ctx: Context,
        alpine: Alpine,
        app: AppDef,
        spec: UpdateSpec,
    ): AppUpdatesCore.UpdateInfo {
        val file = AppUpdatesCore.guestFile(alpine.root, spec.file)
        val installedStamp = if (alpine.installed && file != null) {
            stampFileCache.get(file) { runCatching { it.readText() }.getOrNull() }
        } else {
            null
        }
        val (expectedStamp, displayVersion) = when {
            spec.source == "media-stack" -> {
                val arch = AppUpdatesCore.alpineArchFor(Paths(ctx).libDir.name)
                val target = arch?.let { mediaTargets(ctx)[app.id to it] }
                    ?: return AppUpdatesCore.UpdateInfo(AppUpdatesCore.STATUS_UNKNOWN)
                target.sha256 to target.version
            }
            spec.target != null -> spec.target to null
            else -> return AppUpdatesCore.UpdateInfo(AppUpdatesCore.STATUS_UNKNOWN)
        }
        return AppUpdatesCore.checkStamp(installedStamp, expectedStamp, displayVersion)
    }

    private fun mediaTargets(ctx: Context): Map<Pair<String, String>, AppUpdatesCore.MediaStackTarget> {
        mediaStackTargets?.let { return it }
        val text = ctx.assets.open("media-stack.sh").bufferedReader().use { it.readText() }
        return AppUpdatesCore.parseMediaStackTargets(text).also { mediaStackTargets = it }
    }

    /** The package database's versions with the file stamp they were read at: status polls ask every few seconds. */

    private fun readApkInstalled(alpine: Alpine): Map<String, String> {
        if (!alpine.installed) return emptyMap()
        val db = File(alpine.root, "lib/apk/db/installed")
        return apkInstalledCache.get(db) {
            runCatching { AppUpdatesCore.parseApkInstalled(it.readText()) }.getOrDefault(emptyMap())
        } ?: emptyMap()
    }

    private fun readPypiInstalled(alpine: Alpine, spec: UpdateSpec): Pair<String?, String?> =
        if (alpine.installed) AppUpdatesCore.readPypiInstalled(alpine.root, spec.venv, spec.packageName) else null to null
}
