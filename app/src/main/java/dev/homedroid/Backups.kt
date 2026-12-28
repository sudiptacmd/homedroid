package dev.homedroid

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Scheduled and manual backups of chosen modules to a local folder/USB drive and optionally an
 * offsite WebDAV or SFTP server, with optional client-side AES-256-GCM encryption (`HDENC1`).
 *
 * Raw offsite secrets (WebDAV password, SFTP password/private key, encryption passphrase) are
 * stored exclusively in [SecretStore] and never written to `backups.json` or returned over HTTP.
 *
 * The schedule is checked from [ServerService]'s clock, so it runs while the server runs and stops
 * with it. Backups and restores run sequentially on the installer queue, behind any install or update.
 */
class Backups(context: Context) {
    private val ctx: Context = context.applicationContext
    private val secrets = SecretStore(ctx.getSharedPreferences("backup_secrets", Context.MODE_PRIVATE))

    companion object {
        private val lock = Any()
        private val pendingPassphrases = ConcurrentHashMap<String, String>()
        private const val SECRET_WEBDAV_PASS = "webdav_password"
        private const val SECRET_SFTP_PASS = "sftp_password"
        private const val SECRET_SFTP_KEY = "sftp_private_key"
        private const val SECRET_PASSPHRASE = "encryption_passphrase"

        @Volatile var running = false
            private set

        /** Holds a one-off restore passphrase in memory so it is never placed in an Android Intent extra. */
        fun stashPassphrase(passphrase: String): String {
            val token = UUID.randomUUID().toString()
            pendingPassphrases[token] = passphrase
            return token
        }

        fun takePassphrase(token: String?): String? =
            if (token.isNullOrEmpty()) null else pendingPassphrases.remove(token)
    }

    private val file = File(ctx.filesDir, "backups.json")

    // --- saved state ----------------------------------------------------------------------

    fun state(): BackupsCore.State = synchronized(lock) { BackupsCore.parseState(runCatching { file.readText() }.getOrNull()) }

    private fun save(s: BackupsCore.State) = synchronized(lock) {
        val tmp = File(file.parentFile, "backups.json.tmp")
        tmp.writeText(s.toJson().toString())
        if (!tmp.renameTo(file)) throw IOException("Could not save the backup settings")
    }

    private fun record(r: BackupsCore.Result) = synchronized(lock) {
        val st = state()
        save(BackupsCore.State(st.settings, st.lastSlot, st.results + (r.module to r), st.restores))
    }

    private fun recordRestore(r: BackupsCore.Result) = synchronized(lock) {
        val st = state()
        save(BackupsCore.State(st.settings, st.lastSlot, st.results, st.restores + (r.module to r)))
    }

    private fun pinSftpFingerprint(serverId: String, fingerprint: String) = synchronized(lock) {
        val st = state()
        val cur = st.settings.remote
        if (cur.kind == RemoteBackupCore.RemoteKind.SFTP &&
            RemoteBackupCore.sftpServer(cur) == serverId &&
            cur.sftpHostKeyFingerprint.isEmpty()
        ) {
            val nextSettings = BackupsCore.Settings(
                st.settings.enabled, st.settings.modules, st.settings.destination,
                st.settings.keep, st.settings.library, st.settings.schedule,
                cur.copy(sftpHostKeyFingerprint = fingerprint),
            )
            save(BackupsCore.State(nextSettings, st.lastSlot, st.results, st.restores))
        }
    }

    private fun hasSecret(key: String): Boolean = !secrets.get(key).isNullOrEmpty() || secrets.unreadable(key)

    // --- device constraints ---------------------------------------------------------------

    private fun isOnWifi(): Boolean {
        return try {
            val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return false
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        } catch (_: Exception) {
            false
        }
    }

    private fun isCharging(): Boolean {
        return try {
            val bm = ctx.getSystemService(BatteryManager::class.java)
            if (bm != null && bm.isCharging) return true
            val intent = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return false
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
            status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL || plugged != 0
        } catch (_: Exception) {
            false
        }
    }

    /** The modules whose scheduled backup is due now; defers without consuming the slot if constraints aren't met. */
    fun due(now: Instant = Instant.now()): List<String> = synchronized(lock) {
        val st = state(); val s = st.settings
        if (!s.enabled || s.modules.isEmpty()) return emptyList()
        val slot = s.schedule.due(st.lastSlot, now, ZoneId.systemDefault()) ?: return emptyList()
        if (RemoteBackupCore.constraintReason(s.remote.wifiOnly, s.remote.chargingOnly, isOnWifi(), isCharging()) != null) {
            return emptyList()
        }
        save(BackupsCore.State(s, slot.toEpochMilli(), st.results, st.restores))
        s.modules
    }

    // --- destination ----------------------------------------------------------------------

    /** A volume as backups see it: where to write on it (a pre-Android-11 secondary volume only allows its own folder). */
    private class Target(val label: String, val root: File, val volume: Volume)

    private fun targets(): List<Target> = Storage.volumes(ctx).mapNotNull { v ->
        val root = (if (v.appDirOnly) v.appDir else v.root) ?: return@mapNotNull null
        Target(v.label, try { root.canonicalFile } catch (_: Exception) { root }, v)
    }

    /** The folder to write under, or why not: drive missing, or All files access not given. */
    private fun destinationFor(path: String): File {
        val all = targets()
        val dest = BackupsCore.destination(path, all.map { it.root }).getOrElse {
            throw IOException("The backup destination isn't available: is the drive connected?")
        }
        val t = all.first { BackupsCore.isInside(dest, it.root) }
        if (!t.root.isDirectory) throw IOException("${t.label} isn't connected")
        if (Storage.needsAccess(t.volume) && !Storage.hasAccess(ctx)) {
            throw IOException("Homedroid needs All files access to write to ${t.label}; allow it in the phone's settings")
        }
        return dest
    }

    // --- running ---------------------------------------------------------------------------

    /**
     * Backs up [ids] one after another as a job and records each module's result. [pause] runs a
     * block with that module's own services stopped and brings them back afterwards, however it
     * ends; nothing else is stopped. Runs on the installer thread.
     */
    fun run(ids: List<String>, scheduled: Boolean, pause: (AppDef, () -> Unit) -> Unit) {
        val paths = Paths(ctx)
        val apps = Apps(ctx, paths)
        val alpine = Alpine(ctx, paths)
        val cfg = Config(ctx)
        val settings = state().settings
        val useRemote = settings.remote.kind != RemoteBackupCore.RemoteKind.NONE
        val remoteOnlyStage = settings.destination.isEmpty() && useRemote && !settings.remote.keepLocal
        val targets = ids.distinct()
        Jobs.begin(if (targets.size == 1) "Backing up ${apps.catalog.firstOrNull { it.id == targets[0] }?.name ?: targets[0]}" else "Backing up ${targets.size} modules")
        running = true
        val failed = mutableListOf<Pair<String, String>>()
        try {
            val dest = if (remoteOnlyStage) {
                null
            } else {
                try { destinationFor(settings.destination) } catch (e: IOException) {
                    for (id in targets) {
                        val name = apps.catalog.firstOrNull { it.id == id }?.name ?: id
                        failed += name to (e.message ?: "")
                        record(BackupsCore.Result(id, System.currentTimeMillis(), false, e.message, null, 0, scheduled))
                    }
                    return
                }
            }
            val passphrase = if (settings.remote.encrypt) {
                val pw = secrets.get(SECRET_PASSPHRASE)
                val problem = when {
                    pw.isNullOrEmpty() && secrets.unreadable(SECRET_PASSPHRASE) -> "Saved encryption passphrase can't be read on this phone; re-enter it in Backups"
                    pw.isNullOrEmpty() -> "Enter an encryption passphrase in Backups first"
                    else -> BackupCryptoCore.validatePassphrase(pw)
                }
                if (problem != null) {
                    for (id in targets) {
                        val name = apps.catalog.firstOrNull { it.id == id }?.name ?: id
                        failed += name to problem
                        record(BackupsCore.Result(id, System.currentTimeMillis(), false, problem, null, 0, scheduled, encrypted = true))
                    }
                    return
                }
                pw
            } else null

            targets.forEachIndexed { i, id ->
                val app = apps.catalog.firstOrNull { it.id == id }
                val name = app?.name ?: id
                Jobs.step("Backing up (${i + 1}/${targets.size}): $name", name)
                val result = try {
                    if (app == null) throw IOException("There is no module called $id")
                    backUp(app, apps, alpine, cfg, paths, settings, dest, scheduled, passphrase, pause)
                } catch (e: Exception) {
                    BackupsCore.Result(id, System.currentTimeMillis(), false, e.message ?: e.toString(), null, 0, scheduled, encrypted = settings.remote.encrypt)
                }
                record(result)
                if (!result.ok) { Jobs.line("$name failed: ${result.error}"); failed += name to (result.error ?: "") }
            }
        } finally {
            running = false
            Jobs.finish(BackupsCore.summary(targets.size, failed))
        }
    }

    private fun backUp(
        app: AppDef, apps: Apps, alpine: Alpine, cfg: Config, paths: Paths,
        s: BackupsCore.Settings, dest: File?, scheduled: Boolean, passphrase: String?,
        pause: (AppDef, () -> Unit) -> Unit,
    ): BackupsCore.Result {
        if (!apps.isInstalled(app)) throw IOException("${app.name} isn't installed")
        val encrypted = s.remote.encrypt && passphrase != null
        val useRemote = s.remote.kind != RemoteBackupCore.RemoteKind.NONE
        val roots = apps.archiveRoots(app, cfg, alpine, s.library)
        val stageOnly = dest == null
        val dir = if (dest != null) BackupsCore.backupDir(dest, app.id) else File(paths.tmp, "bk-stage/${app.id}")

        if (dest != null) {
            // Never write the archive into what it is archiving (a library kept on the drive itself).
            if (roots.any { BackupsCore.isInside(dir, it.dir) }) throw IOException("The backup folder is inside ${app.name}'s own data; pick another destination")
            val root = targets().first { BackupsCore.isInside(dest, it.root) }.root
            if (!root.isDirectory) throw IOException("The drive isn't connected")
        }
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Could not create ${dir.path}")
        if (!dir.canWrite()) throw IOException("Can't write to ${dir.path}")

        val bytes = AppArchive.size(roots)
        val estimate = BackupsCore.estimate(bytes)
        val free = dir.usableSpace
        if (!BackupsCore.hasRoom(estimate, free)) {
            val where = if (stageOnly) "this phone" else "the drive"
            throw IOException("Not enough space: ${app.name} needs about ${mb(estimate)} and $where has ${mb(free)} free")
        }
        val kindDesc = if (s.library) "settings, data and library" else "settings and data"
        Jobs.line("${app.name}: ${mb(bytes)} of $kindDesc${if (encrypted) " (encrypted)" else ""} to ${if (stageOnly) "temporary staging" else dir.path}")
        var at = Instant.now()
        while (File(dir, BackupsCore.fileName(app.id, at, encrypted)).exists()) at = at.plusSeconds(1)
        val final = File(dir, BackupsCore.fileName(app.id, at, encrypted))
        val partial = File(dir, BackupsCore.partialName(app.id, at, encrypted))
        try {
            // Only this module's own services are stopped, and only while its archive is written.
            pause(app) { writeArchive(roots, partial, bytes, passphrase) }
            Files.move(partial.toPath(), final.toPath())
        } catch (e: Exception) {
            partial.delete()
            throw e
        }
        val fileSize = final.length()
        Jobs.line("Wrote ${final.name} (${mb(fileSize)})")

        if (!useRemote) {
            prune(dir, app.id, s.keep)
            return BackupsCore.Result(
                app.id, System.currentTimeMillis(), true, null, final.name, fileSize, scheduled,
                uploadOk = null, uploadError = null, remoteFile = null, encrypted = encrypted, localKept = true,
            )
        }

        // Upload to the configured offsite destination.
        val uploadResult = try {
            uploadAndPrune(app.id, final, s, alpine, paths)
            null
        } catch (e: Exception) {
            e.message ?: e.toString()
        }
        if (uploadResult != null) {
            if (stageOnly) {
                final.delete()
                return BackupsCore.Result(
                    app.id, System.currentTimeMillis(), false, "Upload failed: $uploadResult",
                    null, 0, scheduled, uploadOk = false, uploadError = uploadResult,
                    remoteFile = null, encrypted = encrypted, localKept = false,
                )
            }
            prune(dir, app.id, s.keep)
            return BackupsCore.Result(
                app.id, System.currentTimeMillis(), false, "Saved locally, upload failed: $uploadResult",
                final.name, fileSize, scheduled, uploadOk = false, uploadError = uploadResult,
                remoteFile = null, encrypted = encrypted, localKept = true,
            )
        }

        var localKept = true
        if (!s.remote.keepLocal) {
            if (final.delete()) {
                localKept = false
                Jobs.line("Removed local copy ${final.name} after upload")
            } else {
                Jobs.line("Couldn't remove local copy ${final.name}")
            }
        }
        if (localKept && dest != null) prune(dir, app.id, s.keep)
        return BackupsCore.Result(
            app.id, System.currentTimeMillis(), true, null,
            if (localKept) final.name else null, fileSize, scheduled,
            uploadOk = true, uploadError = null, remoteFile = final.name,
            encrypted = encrypted, localKept = localKept,
        )
    }

    private fun uploadAndPrune(module: String, localFile: File, s: BackupsCore.Settings, alpine: Alpine, paths: Paths) {
        val remote = s.remote
        val total = localFile.length()
        when (remote.kind) {
            RemoteBackupCore.RemoteKind.WEBDAV -> {
                val client = WebDavClient(remote.webdavUrl, remote.webdavUser, secrets.get(SECRET_WEBDAV_PASS).orEmpty())
                val dirPath = RemoteBackupCore.remoteModuleDir(remote.webdavPath, module)
                val targetPath = RemoteBackupCore.remoteFilePath(remote.webdavPath, module, localFile.name)
                Jobs.line("Uploading ${localFile.name} to WebDAV…")
                FileInputStream(localFile).use { input ->
                    client.put(targetPath, input, total) { done ->
                        Jobs.reportBytes(done, total.takeIf { it > 0 }, JobProgressCore.PHASE_COPY)
                    }
                }
                Jobs.line("Uploaded ${localFile.name} to WebDAV")
                val listing = runCatching { client.list(dirPath) }.getOrNull().orEmpty()
                for (old in RemoteBackupCore.remoteDeletable(listing, module, s.keep)) {
                    runCatching { client.delete(RemoteBackupCore.remoteFilePath(remote.webdavPath, module, old.name)) }
                        .onSuccess { Jobs.line("Removed old remote backup ${old.name}") }
                        .onFailure { Jobs.line("Couldn't remove old remote backup ${old.name}: ${it.message}") }
                }
            }
            RemoteBackupCore.RemoteKind.SFTP -> {
                val client = sftpClientFor(alpine, paths, remote)
                client.ensureReady(autoInstall = true, log = Jobs::line)
                val dirPath = RemoteBackupCore.remoteModuleDir(remote.sftpPath, module)
                val targetPath = RemoteBackupCore.remoteFilePath(remote.sftpPath, module, localFile.name)
                Jobs.line("Uploading ${localFile.name} to SFTP…")
                val hk = client.put(localFile, targetPath)
                if (hk.tofu) {
                    pinSftpFingerprint(RemoteBackupCore.sftpServer(remote), hk.fingerprint)
                    Jobs.line("Pinned SFTP host key ${hk.fingerprint}")
                }
                Jobs.line("Uploaded ${localFile.name} to SFTP")
                val listing = runCatching { client.list(dirPath).first }.getOrNull().orEmpty()
                for (old in RemoteBackupCore.remoteDeletable(listing, module, s.keep)) {
                    runCatching { client.rm(RemoteBackupCore.remoteFilePath(remote.sftpPath, module, old.name)) }
                        .onSuccess { Jobs.line("Removed old remote backup ${old.name}") }
                        .onFailure { Jobs.line("Couldn't remove old remote backup ${old.name}: ${it.message}") }
                }
            }
            RemoteBackupCore.RemoteKind.NONE -> Unit
        }
    }

    /** Writes the archive of [roots] to [partial] (streaming through AES-256-GCM when [passphrase] is set) and syncs it. */
    private fun writeArchive(roots: List<AppArchive.Root>, partial: File, bytes: Long, passphrase: String? = null) {
        var shown = 0L
        val onProgress: (Long) -> Unit = { done ->
            Jobs.reportBytes(done, bytes.takeIf { it > 0 }, JobProgressCore.PHASE_COPY)
            if (done - shown >= maxOf(bytes / 10, 64L shl 20)) { shown = done; Jobs.line("  ${mb(done)} of ${mb(bytes)}") }
        }
        FileOutputStream(partial).use { out ->
            if (passphrase != null) {
                BackupCryptoCore.encryptFrom(passphrase, out) { plainOut ->
                    AppArchive.write(roots, plainOut, onProgress)
                }
            } else {
                AppArchive.write(roots, out, onProgress)
            }
            out.flush()
            out.fd.sync()
        }
    }

    /**
     * Restores [module] from local or remote backup [fileName] as a job. Encrypted `.hdmove.enc`
     * backups are decrypted to a temporary file (deleted in `finally`) before unpacking.
     */
    fun restore(
        module: String,
        fileName: String,
        pause: (AppDef, () -> Unit) -> Unit,
        install: (AppDef) -> Unit,
        enable: (AppDef) -> Unit,
        sourceKind: String = "local",
        passphrase: String? = null,
    ) {
        val paths = Paths(ctx)
        val apps = Apps(ctx, paths)
        val alpine = Alpine(ctx, paths)
        val cfg = Config(ctx)
        val st = state(); val s = st.settings
        val app = apps.catalog.firstOrNull { it.id == module }
        Jobs.begin("Restoring ${app?.name ?: module}", app?.name)
        running = true
        var sourceBytes = 0L
        val temps = mutableListOf<File>()
        val error = try {
            if (app == null) throw IOException("There is no module called $module")
            val arch = Oci.archFor(paths.libDir)
            if (app.arches.isNotEmpty() && arch !in app.arches) throw IOException("${app.name} isn't available for this phone's CPU ($arch)")

            val localDest = if (s.destination.isNotEmpty()) runCatching { destinationFor(s.destination) }.getOrNull() else null
            val rawFile = if (sourceKind == "remote") {
                if (s.remote.kind == RemoteBackupCore.RemoteKind.NONE) throw IOException("No offsite destination is configured")
                val validName = BackupsCore.parseName(fileName, module) != null || BackupsCore.parsePreRestore(fileName, module) != null
                if (!validName || '/' in fileName || '\\' in fileName || '\u0000' in fileName) {
                    throw IOException("That backup name isn't valid for ${app.name}")
                }
                val tmpDl = File(paths.tmp, "bk-restore-${UUID.randomUUID()}-${fileName}")
                temps += tmpDl
                downloadRemote(module, fileName, tmpDl, s.remote, alpine, paths)
                tmpDl
            } else {
                val dest = destinationFor(s.destination)
                val dir = BackupsCore.backupDir(dest, module)
                BackupsCore.restoreSource(dir, module, fileName) ?: throw IOException("That backup isn't in the backup folder")
            }
            sourceBytes = rawFile.length()

            val needsDecrypt = BackupsCore.isEncryptedName(fileName) || BackupCryptoCore.isEncrypted(rawFile)
            val effectivePw = passphrase?.takeIf { it.isNotEmpty() } ?: secrets.get(SECRET_PASSPHRASE)
            val archiveFile = if (needsDecrypt) {
                if (effectivePw.isNullOrEmpty()) throw IOException("Enter the decryption passphrase for this backup")
                val roomForDecrypt = paths.root.usableSpace - (256L shl 20)
                if (rawFile.length() > roomForDecrypt) {
                    throw IOException("Not enough space on this phone to decrypt the backup: needs about ${mb(rawFile.length())}, ${mb(roomForDecrypt)} free")
                }
                val tmpDec = File(paths.tmp, "bk-decrypt-${UUID.randomUUID()}.${BackupsCore.EXT}")
                temps += tmpDec
                Jobs.line("Decrypting ${fileName}…")
                try {
                    FileInputStream(rawFile).use { input ->
                        FileOutputStream(tmpDec).use { out ->
                            BackupCryptoCore.decrypt(input, out, effectivePw)
                            out.flush()
                            out.fd.sync()
                        }
                    }
                } catch (e: Exception) {
                    tmpDec.delete()
                    throw e
                }
                tmpDec
            } else {
                rawFile
            }

            val found = FileInputStream(archiveFile).use { AppArchive.rootNames(it) }
            BackupsCore.checkRoots(found, app.data.size, apps.libraryDir(app, cfg, alpine) != null)?.let { throw IOException(it) }
            val withLibrary = "library" in found
            val room = paths.root.usableSpace - (256L shl 20)
            if (archiveFile.length() > room) throw IOException("Not enough space on this phone: the backup is ${mb(archiveFile.length())} and ${mb(room)} is free")
            val fresh = !apps.isInstalled(app)
            if (fresh) { Jobs.line("Installing ${app.name} first"); install(app) }
            val roots = apps.archiveRoots(app, cfg, alpine, withLibrary)
            var pre: File? = null
            var prePassphrase: String? = null
            if (!fresh && localDest != null) {
                val dir = BackupsCore.backupDir(localDest, module)
                if (dir.isDirectory || dir.mkdirs()) {
                    // Keep what is there now, so a restore that goes wrong or was a mistake can be undone.
                    val bytes = AppArchive.size(roots)
                    val estimate = BackupsCore.estimate(bytes)
                    if (!BackupsCore.hasRoom(estimate, dir.usableSpace)) {
                        throw IOException("Not enough space on the drive to keep the current state first: needs about ${mb(estimate)}, ${mb(dir.usableSpace)} free")
                    }
                    val encryptPre = s.remote.encrypt && effectivePw != null && BackupCryptoCore.validatePassphrase(effectivePw) == null
                    prePassphrase = if (encryptPre) effectivePw else null
                    pre = File(dir, BackupsCore.preRestoreName(module, Instant.now(), encryptPre))
                }
            } else if (!fresh) {
                Jobs.line("No local drive configured; skipping pre-restore archive")
            }
            Jobs.line("Restoring $fileName (${mb(sourceBytes)})")
            pause(app) {
                if (pre != null) {
                    val partial = File(pre.path + ".${BackupsCore.PARTIAL_EXT}")
                    try {
                        Jobs.line("Keeping the current state as ${pre.name}")
                        writeArchive(roots, partial, AppArchive.size(roots), prePassphrase)
                        Files.move(partial.toPath(), pre.toPath())
                    } catch (e: Exception) { partial.delete(); throw e }
                }
                try {
                    // Replace the settings and database; a library is merged, never emptied.
                    for (p in app.data) alpine.removeGuest(p)
                    val lib = apps.libraryDir(app, cfg, alpine)?.canonicalFile
                    apps.dataDir(app).listFiles().orEmpty().filter { lib == null || it.canonicalFile != lib }.forEach(alpine::removeGuestHost)
                    val total = archiveFile.length()
                    FileInputStream(archiveFile).use { input ->
                        AppArchive.read(roots, input, foldersOnly = true) { done ->
                            Jobs.reportBytes(done, total.takeIf { it > 0 }, JobProgressCore.PHASE_COPY)
                        }
                    }
                } catch (e: Exception) {
                    throw IOException((e.message ?: e.toString()) + if (pre != null) "; the state from before is kept in ${pre.name}" else "")
                }
            }
            if (fresh) enable(app)
            Jobs.line("${app.name} restored")
            null
        } catch (e: Exception) {
            e.message ?: e.toString()
        } finally {
            for (t in temps) runCatching { t.delete() }
        }
        recordRestore(BackupsCore.Result(module, System.currentTimeMillis(), error == null, error, fileName, sourceBytes, false, encrypted = BackupsCore.isEncryptedName(fileName)))
        running = false
        Jobs.finish(error)
    }

    private fun downloadRemote(module: String, fileName: String, destFile: File, remote: RemoteBackupCore.RemoteConfig, alpine: Alpine, paths: Paths) {
        when (remote.kind) {
            RemoteBackupCore.RemoteKind.WEBDAV -> {
                val client = WebDavClient(remote.webdavUrl, remote.webdavUser, secrets.get(SECRET_WEBDAV_PASS).orEmpty())
                val path = RemoteBackupCore.remoteFilePath(remote.webdavPath, module, fileName)
                Jobs.line("Downloading $fileName from WebDAV…")
                FileOutputStream(destFile).use { out ->
                    client.get(path, out) { done -> Jobs.reportBytes(done, null, JobProgressCore.PHASE_COPY) }
                    out.flush()
                    out.fd.sync()
                }
            }
            RemoteBackupCore.RemoteKind.SFTP -> {
                val client = sftpClientFor(alpine, paths, remote)
                client.ensureReady(autoInstall = true, log = Jobs::line)
                val path = RemoteBackupCore.remoteFilePath(remote.sftpPath, module, fileName)
                Jobs.line("Downloading $fileName from SFTP…")
                val hk = client.get(path, destFile)
                if (hk.tofu) pinSftpFingerprint(RemoteBackupCore.sftpServer(remote), hk.fingerprint)
            }
            RemoteBackupCore.RemoteKind.NONE -> throw IOException("No offsite destination is configured")
        }
    }

    private fun sftpClientFor(
        alpine: Alpine,
        paths: Paths,
        remote: RemoteBackupCore.RemoteConfig,
        overridePass: String? = null,
        overrideKey: String? = null,
    ): SftpClient = SftpClient(
        alpine = alpine,
        paths = paths,
        config = remote,
        password = overridePass ?: secrets.get(SECRET_SFTP_PASS),
        privateKey = overrideKey ?: secrets.get(SECRET_SFTP_KEY),
    )

    /** Deletes older backups of [module] beyond [keep], and its unfinished ones; only our own files, see [BackupsCore.deletable]. */
    private fun prune(dir: File, module: String, keep: Int) {
        for (f in BackupsCore.deletable(dir, module, keep)) {
            if (f.delete()) Jobs.line("Removed old backup ${f.name}") else Jobs.line("Couldn't remove ${f.name}")
        }
    }

    private fun mb(bytes: Long) = if (bytes >= 1L shl 30) "%.1f GB".format(java.util.Locale.ROOT, bytes / 1073741824.0) else "${(bytes shr 20).coerceAtLeast(if (bytes > 0) 1 else 0)} MB"

    // --- the dashboard's endpoints -----------------------------------------------------------

    private fun json(): JSONObject {
        val st = state(); val s = st.settings
        val apps = Apps(ctx, Paths(ctx))
        val all = targets()
        val granted = Storage.hasAccess(ctx)
        val error = if (s.destination.isEmpty()) null else try { destinationFor(s.destination); null } catch (e: IOException) { e.message }
        val onWifi = isOnWifi()
        val charging = isCharging()
        val waitingFor = RemoteBackupCore.constraintReason(s.remote.wifiOnly, s.remote.chargingOnly, onWifi, charging)
        return JSONObject()
            .put("settings", s.toJson())
            .put("secrets", JSONObject()
                .put("webdavPassword", hasSecret(SECRET_WEBDAV_PASS))
                .put("sftpPassword", hasSecret(SECRET_SFTP_PASS))
                .put("sftpPrivateKey", hasSecret(SECRET_SFTP_KEY))
                .put("passphrase", hasSecret(SECRET_PASSPHRASE)))
            .put("constraints", JSONObject()
                .put("onWifi", onWifi)
                .put("charging", charging)
                .put("wifiOnly", s.remote.wifiOnly)
                .put("chargingOnly", s.remote.chargingOnly)
                .put("waitingFor", waitingFor ?: JSONObject.NULL))
            .put("names", JSONObject().also { n -> apps.catalog.forEach { n.put(it.id, it.name) } })
            .put("modules", JSONArray(apps.installed().map { JSONObject().put("id", it.id).put("name", it.name).put("library", it.storagePath != null) }))
            .put("volumes", JSONArray(all.map { t ->
                JSONObject().put("label", t.label).put("path", t.root.path).put("removable", t.volume.removable)
                    .put("free", t.root.freeSpace).put("needsAccess", Storage.needsAccess(t.volume) && !granted)
            }))
            .put("results", JSONObject().also { r -> st.results.values.forEach { r.put(it.module, it.toJson()) } })
            .put("restores", JSONObject().also { r -> st.restores.values.forEach { r.put(it.module, it.toJson()) } })
            .put("nextRun", if (s.enabled && s.modules.isNotEmpty()) s.schedule.next(Instant.now(), ZoneId.systemDefault())?.toEpochMilli() ?: JSONObject.NULL else JSONObject.NULL)
            .put("destinationError", error ?: JSONObject.NULL)
            .put("running", running)
            .put("folder", BackupsCore.FOLDER).put("ext", BackupsCore.EXT).put("encExt", BackupsCore.ENC_EXT)
            .put("minKeep", BackupsCore.MIN_KEEP).put("maxKeep", BackupsCore.MAX_KEEP)
    }

    fun handle(r: Request, seg: List<String>): Response {
        return when {
            r.method == "GET" && seg.isEmpty() -> Response.json(json())
            r.method == "POST" && seg.isEmpty() -> saveFromDashboard(r)
            r.method == "POST" && seg == listOf("remote-test") -> testRemoteFromDashboard(r)
            r.method == "GET" && seg == listOf("files") -> {
                val module = r.query["module"].orEmpty()
                if (!BackupsCore.validModuleId(module)) return Response.error(400, "Pick a module")
                val dest = state().settings.destination
                if (dest.isEmpty()) return Response.json(JSONObject().put("files", JSONArray()))
                val dir = try { BackupsCore.backupDir(destinationFor(dest), module) } catch (e: IOException) { return Response.error(409, e.message ?: "The destination isn't available") }
                Response.json(JSONObject().put("files", JSONArray(BackupsCore.list(dir, module).map { it.toJson() })))
            }
            r.method == "GET" && seg == listOf("remote-files") -> listRemoteFiles(r)
            r.method == "POST" && seg == listOf("restore") -> restoreFromDashboard(r)
            r.method == "POST" && seg == listOf("run") -> {
                val st = state(); val s = st.settings
                val installed = Apps(ctx, Paths(ctx)).installed().map { it.id }.toSet()
                val asked = r.json().optJSONArray("modules")?.let { a -> (0 until a.length()).map { a.optString(it) } }
                val ids = (asked ?: s.modules).distinct().filter { it in installed }
                val hasRemoteOnly = s.remote.kind != RemoteBackupCore.RemoteKind.NONE && !s.remote.keepLocal
                if (s.destination.isEmpty() && !hasRemoteOnly) return Response.error(400, "Pick where to keep the backups first")
                if (ids.isEmpty()) return Response.error(400, "Pick at least one installed module to back up")
                if (Jobs.running) return Response.error(409, "Another job is running; wait for it to finish")
                if (s.destination.isNotEmpty()) {
                    try { destinationFor(s.destination) } catch (e: IOException) { return Response.error(409, e.message ?: "The destination isn't available") }
                }
                ServerService.backup(ctx, ids, false)
                Response.ok()
            }
            else -> Response.error(404, "no such endpoint")
        }
    }

    private fun saveFromDashboard(r: Request): Response {
        val body = r.json()
        val known = Apps(ctx, Paths(ctx)).catalog.map { it.id }.toSet()
        val s = BackupsCore.settings(body, known).getOrElse { return Response.error(400, it.message ?: "Invalid settings") }
        val dest = if (s.destination.isEmpty()) "" else BackupsCore.destination(s.destination, targets().map { it.root })
            .getOrElse { return Response.error(400, it.message ?: "Invalid destination") }.path
        val sec = body.optJSONObject("secrets")
        val newPassphrase = sec?.optString("passphrase")?.takeIf { it.isNotEmpty() }
        val clearPassphrase = sec?.optBoolean("clearPassphrase") == true
        if (newPassphrase != null) {
            BackupCryptoCore.validatePassphrase(newPassphrase)?.let { return Response.error(400, it) }
        }
        if (s.remote.encrypt) {
            val existing = if (clearPassphrase) null else secrets.get(SECRET_PASSPHRASE)
            val usable = newPassphrase ?: existing
            when {
                usable.isNullOrEmpty() && !clearPassphrase && secrets.unreadable(SECRET_PASSPHRASE) ->
                    return Response.error(400, "Saved encryption passphrase can't be read on this phone; enter it again")
                usable.isNullOrEmpty() ->
                    return Response.error(400, "Enter an encryption passphrase (at least ${BackupCryptoCore.MIN_PASSPHRASE_LENGTH} characters)")
                else -> BackupCryptoCore.validatePassphrase(usable)?.let { return Response.error(400, it) }
            }
        }

        synchronized(lock) {
            val st = state()
            val prevRemote = st.settings.remote
            val nextRemote = if (RemoteBackupCore.sftpServer(s.remote) != RemoteBackupCore.sftpServer(prevRemote) &&
                s.remote.sftpHostKeyFingerprint == prevRemote.sftpHostKeyFingerprint
            ) {
                s.remote.copy(sftpHostKeyFingerprint = "")
            } else {
                s.remote
            }

            // Never send saved credentials to a different server or username.
            val davChanged = RemoteBackupCore.webdavOrigin(nextRemote.webdavUrl) != RemoteBackupCore.webdavOrigin(prevRemote.webdavUrl) ||
                nextRemote.webdavUser != prevRemote.webdavUser
            val sftpChanged = RemoteBackupCore.sftpIdentity(nextRemote) != RemoteBackupCore.sftpIdentity(prevRemote)

            val newDavPass = sec?.optString("webdavPassword")?.takeIf { it.isNotEmpty() }
            if (sec?.optBoolean("clearWebdavPassword") == true || (davChanged && newDavPass == null)) {
                secrets.remove(SECRET_WEBDAV_PASS)
            } else if (newDavPass != null) {
                secrets.put(SECRET_WEBDAV_PASS, newDavPass)
            }

            val newSftpPass = sec?.optString("sftpPassword")?.takeIf { it.isNotEmpty() }
            if (sec?.optBoolean("clearSftpPassword") == true || (sftpChanged && newSftpPass == null)) {
                secrets.remove(SECRET_SFTP_PASS)
            } else if (newSftpPass != null) {
                secrets.put(SECRET_SFTP_PASS, newSftpPass)
            }

            val newSftpKey = sec?.optString("sftpPrivateKey")?.takeIf { it.isNotEmpty() }
            if (sec?.optBoolean("clearSftpPrivateKey") == true || (sftpChanged && newSftpKey == null)) {
                secrets.remove(SECRET_SFTP_KEY)
            } else if (newSftpKey != null) {
                secrets.put(SECRET_SFTP_KEY, newSftpKey)
            }

            if (clearPassphrase) {
                secrets.remove(SECRET_PASSPHRASE)
            } else if (newPassphrase != null) {
                secrets.put(SECRET_PASSPHRASE, newPassphrase)
            }

            // Saving starts the clock from now: a slot that already passed isn't owed.
            save(BackupsCore.State(
                BackupsCore.Settings(s.enabled, s.modules, dest, s.keep, s.library, s.schedule, nextRemote),
                System.currentTimeMillis(), st.results, st.restores,
            ))
        }
        return Response.json(json())
    }

    private fun testRemoteFromDashboard(r: Request): Response {
        val body = r.json()
        val saved = state().settings.remote
        val remote = if (body.has("remote") && !body.isNull("remote")) {
            RemoteBackupCore.parseConfig(body.optJSONObject("remote")).getOrElse {
                return Response.error(400, it.message ?: "Invalid offsite settings")
            }
        } else {
            saved
        }
        if (remote.kind == RemoteBackupCore.RemoteKind.NONE) {
            return Response.error(400, "Choose WebDAV or SFTP first")
        }
        val sec = body.optJSONObject("secrets")
        return try {
            when (remote.kind) {
                RemoteBackupCore.RemoteKind.WEBDAV -> {
                    val sameServer = RemoteBackupCore.webdavOrigin(remote.webdavUrl) == RemoteBackupCore.webdavOrigin(saved.webdavUrl) &&
                        remote.webdavUser == saved.webdavUser
                    val draftPass = sec?.optString("webdavPassword")?.takeIf { it.isNotEmpty() }
                    val pw = draftPass ?: if (sameServer && sec?.optBoolean("clearWebdavPassword") != true) secrets.get(SECRET_WEBDAV_PASS).orEmpty() else ""
                    val msg = WebDavClient(remote.webdavUrl, remote.webdavUser, pw, connectTimeoutMs = 10_000, readTimeoutMs = 15_000)
                        .test(remote.webdavPath)
                    Response.json(JSONObject().put("ok", true).put("message", msg).put("fingerprint", JSONObject.NULL).put("tofu", false))
                }
                RemoteBackupCore.RemoteKind.SFTP -> {
                    val sameId = RemoteBackupCore.sftpIdentity(remote) == RemoteBackupCore.sftpIdentity(saved)
                    val draftPass = sec?.optString("sftpPassword")?.takeIf { it.isNotEmpty() }
                    val draftKey = sec?.optString("sftpPrivateKey")?.takeIf { it.isNotEmpty() }
                    val pw = draftPass ?: if (sameId && sec?.optBoolean("clearSftpPassword") != true) secrets.get(SECRET_SFTP_PASS) else null
                    val key = draftKey ?: if (sameId && sec?.optBoolean("clearSftpPrivateKey") != true) secrets.get(SECRET_SFTP_KEY) else null
                    val paths = Paths(ctx)
                    val res = SftpClient(Alpine(ctx, paths), paths, remote, pw, key).test(autoInstall = false)
                    Response.json(JSONObject().put("ok", true).put("message", res.message).put("fingerprint", res.fingerprint).put("tofu", res.tofu))
                }
                RemoteBackupCore.RemoteKind.NONE -> Response.error(400, "Choose WebDAV or SFTP first")
            }
        } catch (e: Exception) {
            Response.error(502, e.message ?: "Connection failed")
        }
    }

    private fun listRemoteFiles(r: Request): Response {
        val module = r.query["module"].orEmpty()
        if (!BackupsCore.validModuleId(module)) return Response.error(400, "Pick a module")
        val remote = state().settings.remote
        if (remote.kind == RemoteBackupCore.RemoteKind.NONE) return Response.json(JSONObject().put("files", JSONArray()))
        return try {
            val raw = when (remote.kind) {
                RemoteBackupCore.RemoteKind.WEBDAV -> {
                    val dirPath = RemoteBackupCore.remoteModuleDir(remote.webdavPath, module)
                    WebDavClient(remote.webdavUrl, remote.webdavUser, secrets.get(SECRET_WEBDAV_PASS).orEmpty(), connectTimeoutMs = 10_000, readTimeoutMs = 20_000)
                        .list(dirPath)
                }
                RemoteBackupCore.RemoteKind.SFTP -> {
                    val paths = Paths(ctx)
                    val client = sftpClientFor(Alpine(ctx, paths), paths, remote)
                    client.ensureReady(autoInstall = false)
                    val (list, hk) = client.list(RemoteBackupCore.remoteModuleDir(remote.sftpPath, module))
                    if (hk.tofu) pinSftpFingerprint(RemoteBackupCore.sftpServer(remote), hk.fingerprint)
                    list
                }
                RemoteBackupCore.RemoteKind.NONE -> emptyList()
            }
            val entries = RemoteBackupCore.listRemoteModuleBackups(raw, module)
            Response.json(JSONObject().put("files", JSONArray(entries.map { it.toJson().put("remote", true) })))
        } catch (e: Exception) {
            Response.error(502, e.message ?: "Could not list remote backups")
        }
    }

    private fun restoreFromDashboard(r: Request): Response {
        val o = r.json()
        val module = o.optString("module"); val name = o.optString("file")
        val sourceKind = o.optString("source", "local").ifBlank { "local" }
        if (sourceKind != "local" && sourceKind != "remote") return Response.error(400, "Invalid backup source")
        val app = Apps(ctx, Paths(ctx)).catalog.firstOrNull { it.id == module } ?: return Response.error(404, "There is no module called $module")
        if (!BackupsCore.confirms(o.optString("confirm"), app.name)) return Response.error(400, "Type the module's name to confirm")
        if (Jobs.running) return Response.error(409, "Another job is running; wait for it to finish")
        val s = state().settings
        if (sourceKind == "remote") {
            if (s.remote.kind == RemoteBackupCore.RemoteKind.NONE) return Response.error(400, "No offsite destination is configured")
            val validName = BackupsCore.parseName(name, module) != null || BackupsCore.parsePreRestore(name, module) != null
            if (!validName || '/' in name || '\\' in name || '\u0000' in name) {
                return Response.error(404, "That backup isn't valid for ${app.name}")
            }
        } else {
            val dest = s.destination
            if (dest.isEmpty()) return Response.error(400, "Pick where the backups are kept first")
            val dir = try { BackupsCore.backupDir(destinationFor(dest), module) } catch (e: IOException) { return Response.error(409, e.message ?: "The destination isn't available") }
            BackupsCore.restoreSource(dir, module, name) ?: return Response.error(404, "That backup isn't in the backup folder")
        }
        val givenPassphrase = o.optString("passphrase").takeIf { it.isNotEmpty() }
        if (BackupsCore.isEncryptedName(name) && givenPassphrase == null && secrets.get(SECRET_PASSPHRASE).isNullOrEmpty()) {
            return Response.error(400, "Enter the decryption passphrase for this backup")
        }
        val token = givenPassphrase?.let { stashPassphrase(it) }
        try {
            ServerService.restoreBackup(ctx, module, name, sourceKind, token)
        } catch (e: Exception) {
            takePassphrase(token)
            throw e
        }
        return Response.ok()
    }
}
