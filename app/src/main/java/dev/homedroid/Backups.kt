package dev.homedroid

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneId

/**
 * Scheduled backups of chosen modules to a folder on internal storage or a USB drive.
 *
 * A backup is the archive a module move produces ([AppArchive]), written to
 * `<destination>/Homedroid backups/<module>/<module>-<UTC time>.hdmove`. [BackupsCore] decides
 * names, schedule and retention; this class reads and writes the files and answers the dashboard.
 *
 * The schedule is checked from [ServerService]'s clock, so it runs while the server runs and stops
 * with it. Backups run as one job on the installer queue, behind any install or update, and each
 * module is held stopped only while its own archive is written.
 */
class Backups(context: Context) {
    private val ctx: Context = context.applicationContext

    companion object {
        private val lock = Any()
        @Volatile var running = false
            private set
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
        save(BackupsCore.State(st.settings, st.lastSlot, st.results + (r.module to r)))
    }

    /** The modules whose scheduled backup is due now; the slot is marked handled, so each runs once. */
    fun due(now: Instant = Instant.now()): List<String> = synchronized(lock) {
        val st = state(); val s = st.settings
        if (!s.enabled || s.modules.isEmpty()) return emptyList()
        val slot = s.schedule.due(st.lastSlot, now, ZoneId.systemDefault()) ?: return emptyList()
        save(BackupsCore.State(s, slot.toEpochMilli(), st.results))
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
        val targets = ids.distinct()
        Jobs.begin(if (targets.size == 1) "Backing up ${apps.catalog.firstOrNull { it.id == targets[0] }?.name ?: targets[0]}" else "Backing up ${targets.size} modules")
        running = true
        val failed = mutableListOf<Pair<String, String>>()
        try {
            val dest = try { destinationFor(settings.destination) } catch (e: IOException) {
                for (id in targets) {
                    val name = apps.catalog.firstOrNull { it.id == id }?.name ?: id
                    failed += name to (e.message ?: "")
                    record(BackupsCore.Result(id, System.currentTimeMillis(), false, e.message, null, 0, scheduled))
                }
                return
            }
            targets.forEachIndexed { i, id ->
                val app = apps.catalog.firstOrNull { it.id == id }
                val name = app?.name ?: id
                Jobs.step("Backing up (${i + 1}/${targets.size}): $name", name)
                val result = try {
                    if (app == null) throw IOException("There is no module called $id")
                    backUp(app, apps, alpine, cfg, settings, dest, scheduled, pause)
                } catch (e: Exception) {
                    BackupsCore.Result(id, System.currentTimeMillis(), false, e.message ?: e.toString(), null, 0, scheduled)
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
        app: AppDef, apps: Apps, alpine: Alpine, cfg: Config, s: BackupsCore.Settings, dest: File, scheduled: Boolean,
        pause: (AppDef, () -> Unit) -> Unit,
    ): BackupsCore.Result {
        if (!apps.isInstalled(app)) throw IOException("${app.name} isn't installed")
        val roots = apps.archiveRoots(app, cfg, alpine, s.library)
        val dir = BackupsCore.backupDir(dest, app.id)
        // Never write the archive into what it is archiving (a library kept on the drive itself).
        if (roots.any { BackupsCore.isInside(dir, it.dir) }) throw IOException("The backup folder is inside ${app.name}'s own data; pick another destination")
        val root = targets().first { BackupsCore.isInside(dest, it.root) }.root
        if (!root.isDirectory) throw IOException("The drive isn't connected")
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Could not create ${dir.path}")
        if (!dir.canWrite()) throw IOException("Can't write to ${dir.path}")
        val bytes = AppArchive.size(roots)
        val estimate = BackupsCore.estimate(bytes)
        val free = dir.usableSpace
        if (!BackupsCore.hasRoom(estimate, free)) {
            throw IOException("Not enough space: ${app.name} needs about ${mb(estimate)} and the drive has ${mb(free)} free")
        }
        Jobs.line("${app.name}: ${mb(bytes)} of ${if (s.library) "settings, data and library" else "settings and data"} to ${dir.path}")
        var at = Instant.now()
        while (File(dir, BackupsCore.fileName(app.id, at)).exists()) at = at.plusSeconds(1)
        val final = File(dir, BackupsCore.fileName(app.id, at))
        val partial = File(dir, BackupsCore.partialName(app.id, at))
        var shown = 0L
        try {
            // Only this module's own services are stopped, and only while its archive is written.
            pause(app) {
                FileOutputStream(partial).use { out ->
                    AppArchive.write(roots, out) { done ->
                        Jobs.reportBytes(done, bytes.takeIf { it > 0 }, JobProgressCore.PHASE_COPY)
                        if (done - shown >= maxOf(bytes / 10, 64L shl 20)) { shown = done; Jobs.line("  ${mb(done)} of ${mb(bytes)}") }
                    }
                    out.flush()
                    out.fd.sync()
                }
            }
            Files.move(partial.toPath(), final.toPath())
        } catch (e: Exception) {
            partial.delete()
            throw e
        }
        Jobs.line("Wrote ${final.name} (${mb(final.length())})")
        prune(dir, app.id, s.keep)
        return BackupsCore.Result(app.id, System.currentTimeMillis(), true, null, final.name, final.length(), scheduled)
    }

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
        return JSONObject()
            .put("settings", s.toJson())
            .put("modules", JSONArray(apps.installed().map { JSONObject().put("id", it.id).put("name", it.name).put("library", it.storagePath != null) }))
            .put("volumes", JSONArray(all.map { t ->
                JSONObject().put("label", t.label).put("path", t.root.path).put("removable", t.volume.removable)
                    .put("free", t.root.freeSpace).put("needsAccess", Storage.needsAccess(t.volume) && !granted)
            }))
            .put("results", JSONObject().also { r -> st.results.values.forEach { r.put(it.module, it.toJson()) } })
            .put("nextRun", if (s.enabled && s.modules.isNotEmpty()) s.schedule.next(Instant.now(), ZoneId.systemDefault())?.toEpochMilli() ?: JSONObject.NULL else JSONObject.NULL)
            .put("destinationError", error ?: JSONObject.NULL)
            .put("running", running)
            .put("folder", BackupsCore.FOLDER).put("ext", BackupsCore.EXT)
            .put("minKeep", BackupsCore.MIN_KEEP).put("maxKeep", BackupsCore.MAX_KEEP)
    }

    fun handle(r: Request, seg: List<String>): Response {
        return when {
            r.method == "GET" && seg.isEmpty() -> Response.json(json())
            r.method == "POST" && seg.isEmpty() -> {
                val known = Apps(ctx, Paths(ctx)).catalog.map { it.id }.toSet()
                val s = BackupsCore.settings(r.json(), known).getOrElse { return Response.error(400, it.message ?: "Invalid settings") }
                val dest = if (s.destination.isEmpty()) "" else BackupsCore.destination(s.destination, targets().map { it.root })
                    .getOrElse { return Response.error(400, it.message ?: "Invalid destination") }.path
                synchronized(lock) {
                    val st = state()
                    // Saving starts the clock from now: a slot that already passed isn't owed.
                    save(BackupsCore.State(BackupsCore.Settings(s.enabled, s.modules, dest, s.keep, s.library, s.schedule), System.currentTimeMillis(), st.results))
                }
                Response.json(json())
            }
            r.method == "POST" && seg == listOf("run") -> {
                val st = state(); val s = st.settings
                val installed = Apps(ctx, Paths(ctx)).installed().map { it.id }.toSet()
                val asked = r.json().optJSONArray("modules")?.let { a -> (0 until a.length()).map { a.optString(it) } }
                val ids = (asked ?: s.modules).distinct().filter { it in installed }
                if (s.destination.isEmpty()) return Response.error(400, "Pick where to keep the backups first")
                if (ids.isEmpty()) return Response.error(400, "Pick at least one installed module to back up")
                if (Jobs.running) return Response.error(409, "Another job is running; wait for it to finish")
                try { destinationFor(s.destination) } catch (e: IOException) { return Response.error(409, e.message ?: "The destination isn't available") }
                ServerService.backup(ctx, ids, false)
                Response.ok()
            }
            else -> Response.error(404, "no such endpoint")
        }
    }
}
