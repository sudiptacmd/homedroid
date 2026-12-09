package dev.homedroid

import android.content.Context
import java.io.File
import java.io.IOException

/**
 * The file and proot side of the optional auto-update of installed modules: the idle probe run
 * inside Alpine, the settings snapshot taken before an update, putting it back, and pruning old
 * snapshots. The rules live in [AutoUpdatesCore].
 *
 * A snapshot holds a module's settings and database (the same parts [AppArchive] copies between
 * phones) and its version record. Media libraries are never included: they are the bulk of the
 * data on the phone and an update never rewrites them.
 */
object AutoUpdate {
    /**
     * Asks the phone, inside Alpine, whether anything is connected to [app]'s port right now.
     * Only a positive "nobody is connected" answer allows an unattended update: a module whose
     * state cannot be read is left alone.
     */
    fun probe(alpine: Alpine, app: AppDef): AutoUpdatesCore.Probe {
        val spec = app.idle
        if (spec != null && !spec.supported) return AutoUpdatesCore.Probe.UNKNOWN
        val port = AutoUpdatesCore.probePort(spec, app.port)
        if (port !in 1..65535) return AutoUpdatesCore.Probe.UNKNOWN
        val output = StringBuilder()
        val rc = try {
            alpine.run(AutoUpdatesCore.idleProbeScript(), log = { line -> output.append(line).append('\n') })
        } catch (_: Exception) {
            return AutoUpdatesCore.Probe.UNKNOWN
        }
        if (rc != 0) return AutoUpdatesCore.Probe.UNKNOWN
        return AutoUpdatesCore.parseProbe(output.toString(), port)
    }

    /** The folder [app]'s snapshots live in. */
    fun backupDir(ctx: Context, app: AppDef) = File(File(Paths(ctx).root, AutoUpdatesCore.BACKUP_DIR), app.id)

    /** Saves [app]'s settings, database and version into a new snapshot folder. */
    fun snapshot(ctx: Context, apps: Apps, alpine: Alpine, cfg: Config, app: AppDef, status: AppUpdatesCore.UpdateInfo): File {
        val now = System.currentTimeMillis()
        val dir = File(File(Paths(ctx).root, AutoUpdatesCore.BACKUP_DIR), AutoUpdatesCore.backupName(app.id, now))
        if (!dir.mkdirs() && !dir.isDirectory) throw IOException("could not create the backup folder")
        // Settings and database only: the library is untouched by an update and can be huge.
        val roots = apps.archiveRoots(app, cfg, alpine, library = false)
        var written = 0L
        File(dir, AutoUpdatesCore.ARCHIVE_FILE).outputStream().buffered().use { out ->
            AppArchive.write(roots, out) { bytes -> written = bytes }
        }
        File(dir, AutoUpdatesCore.META_FILE).writeText(
            AutoUpdatesCore.meta(
                appId = app.id,
                appName = app.name,
                kind = app.update.kind,
                fromVersion = status.installedVersion,
                toVersion = status.availableVersion,
                createdAtMs = now,
                bytes = written,
            ).toString()
        )
        // Keep the folder bounded even when updates keep failing.
        prune(ctx, app)
        return dir
    }

    /** Bytes of a snapshot's settings archive. */
    fun size(backup: File): Long = File(backup, AutoUpdatesCore.ARCHIVE_FILE).length()

    /**
     * Puts [app]'s saved settings and database back, replacing what the new version wrote. The
     * caller stops the app's services first. Returns an error, or null.
     */
    fun restore(apps: Apps, alpine: Alpine, cfg: Config, app: AppDef, backup: File): String? {
        val archive = File(backup, AutoUpdatesCore.ARCHIVE_FILE)
        if (!archive.isFile) return "the settings backup is missing"
        val roots = apps.archiveRoots(app, cfg, alpine, library = false)
        // Nothing the new version left behind may survive into the old configuration.
        for (p in app.data) alpine.removeGuest(p)
        val library = apps.libraryDir(app, cfg, alpine)?.canonicalFile
        apps.dataDir(app).listFiles().orEmpty()
            .filter { library == null || it.canonicalFile != library }
            .forEach(alpine::removeGuestHost)
        return try {
            archive.inputStream().buffered().use { AppArchive.read(roots, it) }
            null
        } catch (e: Exception) {
            e.message ?: e.javaClass.simpleName
        }
    }

    /** Deletes the oldest snapshots of [app], keeping [AutoUpdatesCore.KEEP_BACKUPS] of them. */
    fun prune(ctx: Context, app: AppDef) {
        val dir = File(Paths(ctx).root, AutoUpdatesCore.BACKUP_DIR)
        for (name in AutoUpdatesCore.staleBackups(dir.list()?.toList().orEmpty(), app.id)) {
            File(dir, name).deleteRecursively()
        }
    }
}
