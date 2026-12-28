package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle

/**
 * Scheduled backups of modules (see [Backups]): when one is due, how files are named and found
 * again, which old ones go, and how settings and results are saved. No Android imports.
 *
 * A backup is the same archive a module move uses ([AppArchive]); this file only decides what to
 * call it, where it goes, and which of our own files may be deleted.
 */
object BackupsCore {
    /** Folder made under the destination; everything this feature writes or deletes is inside it. */
    const val FOLDER = "Homedroid backups"
    const val EXT = "hdmove"
    const val ENC_SUFFIX = ".enc"
    const val ENC_EXT = "$EXT$ENC_SUFFIX"
    const val PARTIAL_EXT = "partial"
    const val MIN_KEEP = 1
    const val MAX_KEEP = 50
    const val DEFAULT_KEEP = 7
    const val DEFAULT_TIME = "03:00"

    /** Kept free on the drive after a backup, so a full drive is reported instead of filled to the brim. */
    const val MARGIN_BYTES = 64L shl 20

    /** No colons: FAT and exFAT drives (most USB sticks) refuse them in names. */
    private val STAMP = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC).withResolverStyle(ResolverStyle.STRICT)
    private val MODULE_ID = Regex("[a-z0-9][a-z0-9-]{0,63}")
    private val TIME = Regex("([01]?\\d|2[0-3]):([0-5]\\d)")

    fun validModuleId(id: String) = MODULE_ID.matches(id)

    fun isEncryptedName(name: String) = name.endsWith(".$ENC_EXT")

    // --- names ------------------------------------------------------------------------------

    /** `<module>-<UTC timestamp>.hdmove` (or `.hdmove.enc` when [encrypted]), to the second. */
    fun fileName(module: String, at: Instant, encrypted: Boolean = false) =
        "$module-${STAMP.format(at.truncatedTo(java.time.temporal.ChronoUnit.SECONDS))}.${if (encrypted) ENC_EXT else EXT}"

    fun partialName(module: String, at: Instant, encrypted: Boolean = false) = fileName(module, at, encrypted) + ".$PARTIAL_EXT"

    /** When a backup of [module] named [name] (`.hdmove` or `.hdmove.enc`) was made, or null for any other name. */
    fun parseName(name: String, module: String): Instant? {
        if (!validModuleId(module)) return null
        val m = Regex("${Regex.escape(module)}-(\\d{8}T\\d{6}Z)\\.$EXT(?:\\.enc)?").matchEntire(name) ?: return null
        return try { Instant.from(STAMP.parse(m.groupValues[1])) } catch (_: Exception) { null }
    }

    /** Whether [name] is an unfinished backup of [module] left behind by a failed or interrupted run. */
    fun isPartial(name: String, module: String): Boolean =
        name.endsWith(".$PARTIAL_EXT") && parseName(name.removeSuffix(".$PARTIAL_EXT"), module) != null

    /** Backup made automatically before a restore: not counted by retention and never deleted by it. */
    fun preRestoreName(module: String, at: Instant, encrypted: Boolean = false) =
        "$module-${STAMP.format(at.truncatedTo(java.time.temporal.ChronoUnit.SECONDS))}.pre-restore.${if (encrypted) ENC_EXT else EXT}"

    /** When the pre-restore archive [name] of [module] was made, or null for any other name. */
    fun parsePreRestore(name: String, module: String): Instant? = when {
        name.endsWith(".pre-restore.$ENC_EXT") -> parseName(name.removeSuffix(".pre-restore.$ENC_EXT") + ".$ENC_EXT", module)
        name.endsWith(".pre-restore.$EXT") -> parseName(name.removeSuffix(".pre-restore.$EXT") + ".$EXT", module)
        else -> null
    }

    /** A backup file as listed on the Restore screen. */
    class Entry(val name: String, val time: Instant, val bytes: Long, val preRestore: Boolean, val encrypted: Boolean = false) {
        fun toJson(): JSONObject = JSONObject()
            .put("name", name)
            .put("time", time.toEpochMilli())
            .put("bytes", bytes)
            .put("preRestore", preRestore)
            .put("encrypted", encrypted)
    }

    /** The backups and pre-restore archives of [module] in [dir], newest first; only regular files with our exact names. */
    fun list(dir: File, module: String): List<Entry> {
        if (!validModuleId(module)) return emptyList()
        val base = try { dir.canonicalFile } catch (_: Exception) { return emptyList() }
        return base.listFiles().orEmpty().mapNotNull { f ->
            val path = f.toPath()
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(path)) return@mapNotNull null
            parseName(f.name, module)?.let { Entry(f.name, it, f.length(), false, isEncryptedName(f.name)) }
                ?: parsePreRestore(f.name, module)?.let { Entry(f.name, it, f.length(), true, isEncryptedName(f.name)) }
        }.sortedWith(compareByDescending<Entry> { it.time }.thenByDescending { it.name })
    }

    /** The file to restore: a listed backup (or pre-restore archive) of [module] in [dir] (a bare name, not a path), or null. */
    fun restoreSource(dir: File, module: String, name: String): File? =
        if (name.contains('/') || name.contains('\\') || name.contains('\u0000')) null
        else list(dir, module).firstOrNull { it.name == name }?.let { File(dir.canonicalFile, it.name) }

    /**
     * Checks the roots an archive holds against those [module]'s data has ([dataCount] settings folders, "appdata",
     * and "library" when it has one). Returns an error, or null when the archive can be unpacked into them.
     */
    fun checkRoots(found: Set<String>, dataCount: Int, hasLibrary: Boolean): String? {
        if (found.isEmpty()) return "This backup is empty"
        val allowed = (0 until dataCount).map { "data$it" } + "appdata" + (if (hasLibrary) listOf("library") else emptyList())
        val extra = found.filter { it !in allowed }
        return if (extra.isEmpty()) null else "This backup doesn't belong to this module (it holds ${extra.first()})"
    }

    /** Whether typed [text] confirms restoring [moduleName]. */
    fun confirms(text: String?, moduleName: String) = text != null && text.trim().equals(moduleName.trim(), ignoreCase = true) && moduleName.isNotBlank()

    /** Where backups of [module] go under [destination]. */
    fun backupDir(destination: File, module: String) = File(File(destination, FOLDER), module)

    // --- retention --------------------------------------------------------------------------

    /**
     * Files in [dir] that retention may delete for [module]: unfinished backups, and the backups
     * beyond the newest [keep] (by the time in the name, not the file's date). Only regular files
     * with exactly our name are ever listed; links, folders and everything else are left alone.
     */
    fun deletable(dir: File, module: String, keep: Int): List<File> {
        if (!validModuleId(module)) return emptyList()
        val base = try { dir.canonicalFile } catch (_: Exception) { return emptyList() }
        val own = base.listFiles().orEmpty().filter { f ->
            val path = f.toPath()
            Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(path) && f.parentFile.canonicalFile == base
        }
        val finished = own.mapNotNull { f -> parseName(f.name, module)?.let { it to f } }
            .sortedWith(compareByDescending<Pair<Instant, File>> { it.first }.thenByDescending { it.second.name })
        val partials = own.filter { isPartial(it.name, module) }
        return partials + finished.drop(keep.coerceAtLeast(MIN_KEEP)).map { it.second }
    }

    // --- space and destination --------------------------------------------------------------

    /** What an archive of [bytes] of files takes: entry headers add a little. */
    fun estimate(bytes: Long) = bytes + bytes / 50 + (1L shl 20)

    fun hasRoom(estimate: Long, free: Long) = free >= estimate + MARGIN_BYTES

    /** [child] is [parent] or lies inside it, comparing real paths (links resolved). */
    fun isInside(child: File, parent: File): Boolean = try {
        val c = child.canonicalFile.toPath(); val p = parent.canonicalFile.toPath()
        c.startsWith(p)
    } catch (_: Exception) { false }

    /**
     * The real path of [path] if it is one of [roots] or inside one (links resolved, so a link
     * on a drive can't point somewhere else), or an error text.
     */
    fun destination(path: String, roots: List<File>): kotlin.Result<File> {
        fun fail(m: String) = kotlin.Result.failure<File>(IllegalArgumentException(m))
        val p = path.trim()
        if (p.isEmpty()) return fail("Pick where to keep the backups")
        if (!p.startsWith("/") || '\u0000' in p) return fail("That folder isn't on a drive Homedroid can see")
        val dir = try { File(p).canonicalFile } catch (_: Exception) { return fail("That folder isn't on a drive Homedroid can see") }
        if (roots.none { isInside(dir, it) }) return fail("That folder isn't on a drive Homedroid can see")
        return kotlin.Result.success(dir)
    }

    // --- schedule ---------------------------------------------------------------------------

    /** Every day, or the listed [days] of the week, at [time] on the phone's clock. */
    class Schedule(val weekly: Boolean, days: Set<DayOfWeek>, val time: LocalTime) {
        val days: Set<DayOfWeek> = if (weekly) days else DayOfWeek.values().toSet()

        /** The slot on [date]: a time that doesn't exist that day (clocks going forward) moves on by the gap; one that happens twice is the first. */
        private fun slot(date: LocalDate, zone: ZoneId) = ZonedDateTime.of(date, time, zone).toInstant()

        /** The newest slot at or before [now], looking back a week and a day. */
        fun latest(now: Instant, zone: ZoneId): Instant? {
            val today = now.atZone(zone).toLocalDate()
            for (back in 0L..8L) {
                val date = today.minusDays(back)
                if (date.dayOfWeek !in days) continue
                val s = slot(date, zone)
                if (!s.isAfter(now)) return s
            }
            return null
        }

        /** The first slot strictly after [after]. */
        fun next(after: Instant, zone: ZoneId): Instant? {
            val today = after.atZone(zone).toLocalDate()
            for (ahead in 0L..8L) {
                val date = today.plusDays(ahead)
                if (date.dayOfWeek !in days) continue
                val s = slot(date, zone)
                if (s.isAfter(after)) return s
            }
            return null
        }

        /**
         * The slot to run now, or null. [lastSlot] is the slot (epoch ms) already handled, or the
         * time the settings were saved, so a missed slot (phone off) runs once when the phone is
         * back, never once per day missed, and a repeated hour when clocks go back runs nothing twice.
         */
        fun due(lastSlot: Long, now: Instant, zone: ZoneId): Instant? =
            latest(now, zone)?.takeIf { it.toEpochMilli() > lastSlot }

        fun toJson(): JSONObject = JSONObject().put("kind", if (weekly) "weekly" else "daily")
            .put("days", JSONArray(this.days.sortedBy { it.value }.map { it.value }))
            .put("time", "%02d:%02d".format(time.hour, time.minute))
    }

    fun parseSchedule(o: JSONObject?): kotlin.Result<Schedule> {
        fun fail(m: String) = kotlin.Result.failure<Schedule>(IllegalArgumentException(m))
        if (o == null) return fail("Choose when to back up")
        val weekly = when (o.optString("kind", "daily")) { "daily" -> false; "weekly" -> true; else -> return fail("Choose daily or weekly") }
        val m = TIME.matchEntire(o.optString("time", DEFAULT_TIME).trim()) ?: return fail("Enter a time like 03:00")
        val days = o.optJSONArray("days")?.let { a -> (0 until a.length()).map { a.optInt(it, 0) } }.orEmpty()
        if (days.any { it !in 1..7 }) return fail("Pick days of the week")
        if (weekly && days.isEmpty()) return fail("Pick at least one day of the week")
        return kotlin.Result.success(Schedule(weekly, days.map { DayOfWeek.of(it) }.toSet(), LocalTime.of(m.groupValues[1].toInt(), m.groupValues[2].toInt())))
    }

    // --- settings, results and the saved state ------------------------------------------------

    class Settings(
        val enabled: Boolean, val modules: List<String>, val destination: String, val keep: Int,
        val library: Boolean, val schedule: Schedule,
        val remote: RemoteBackupCore.RemoteConfig = RemoteBackupCore.RemoteConfig(),
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("enabled", enabled)
            .put("modules", JSONArray(modules))
            .put("destination", destination)
            .put("keep", keep)
            .put("library", library)
            .put("schedule", schedule.toJson())
            .put("remote", remote.toJson())
    }

    val DEFAULT = Settings(false, emptyList(), "", DEFAULT_KEEP, false, Schedule(false, emptySet(), LocalTime.of(3, 0)))

    /**
     * Settings from the dashboard. Turning backups on needs a destination (unless offsite is configured
     * with local copies turned off) and at least one module; while off, a half-filled form can still be
     * saved. [known] are the module ids that exist.
     */
    fun settings(o: JSONObject, known: Set<String>): kotlin.Result<Settings> {
        fun fail(m: String) = kotlin.Result.failure<Settings>(IllegalArgumentException(m))
        val enabled = o.optBoolean("enabled")
        val ids = o.optJSONArray("modules")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty().distinct()
        val bad = ids.firstOrNull { !validModuleId(it) || it !in known }
        if (bad != null) return fail("There is no module called $bad")
        val keep = o.optInt("keep", DEFAULT_KEEP)
        if (keep !in MIN_KEEP..MAX_KEEP) return fail("Keep between $MIN_KEEP and $MAX_KEEP backups of each module")
        val schedule = parseSchedule(o.optJSONObject("schedule")).getOrElse { return fail(it.message ?: "Choose when to back up") }
        val remote = RemoteBackupCore.parseConfig(o.optJSONObject("remote")).getOrElse { return fail(it.message ?: "Invalid offsite settings") }
        val destination = o.optString("destination").trim()
        val needsLocalDest = remote.kind == RemoteBackupCore.RemoteKind.NONE || remote.keepLocal
        if (enabled && ids.isEmpty()) return fail("Pick at least one module to back up")
        if (enabled && destination.isEmpty() && needsLocalDest) return fail("Pick where to keep the backups")
        return kotlin.Result.success(Settings(enabled, ids, destination, keep, o.optBoolean("library"), schedule, remote))
    }

    /** The outcome of the last backup (or restore) of one module. */
    class Result(
        val module: String,
        val time: Long,
        val ok: Boolean,
        val error: String?,
        val file: String?,
        val bytes: Long,
        val scheduled: Boolean,
        val uploadOk: Boolean? = null,
        val uploadError: String? = null,
        val remoteFile: String? = null,
        val encrypted: Boolean = false,
        val localKept: Boolean = true,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("module", module)
            .put("time", time)
            .put("ok", ok)
            .put("error", error ?: JSONObject.NULL)
            .put("file", file ?: JSONObject.NULL)
            .put("bytes", bytes)
            .put("scheduled", scheduled)
            .put("uploadOk", uploadOk ?: JSONObject.NULL)
            .put("uploadError", uploadError ?: JSONObject.NULL)
            .put("remoteFile", remoteFile ?: JSONObject.NULL)
            .put("encrypted", encrypted)
            .put("localKept", localKept)

        companion object {
            fun from(o: JSONObject) = Result(
                module = o.getString("module"),
                time = o.optLong("time"),
                ok = o.optBoolean("ok"),
                error = o.optString("error").ifEmpty { null }.takeIf { !o.isNull("error") },
                file = o.optString("file").ifEmpty { null }.takeIf { !o.isNull("file") },
                bytes = o.optLong("bytes"),
                scheduled = o.optBoolean("scheduled"),
                uploadOk = if (!o.has("uploadOk") || o.isNull("uploadOk")) null else o.optBoolean("uploadOk"),
                uploadError = o.optString("uploadError").ifEmpty { null }.takeIf { o.has("uploadError") && !o.isNull("uploadError") },
                remoteFile = o.optString("remoteFile").ifEmpty { null }.takeIf { o.has("remoteFile") && !o.isNull("remoteFile") },
                encrypted = o.optBoolean("encrypted", false),
                localKept = if (o.has("localKept")) o.optBoolean("localKept", true) else true,
            )
        }
    }

    /** Everything saved between runs: settings, the last handled slot, and each module's last result. */
    class State(val settings: Settings, val lastSlot: Long, val results: Map<String, Result>, val restores: Map<String, Result> = emptyMap()) {
        fun toJson(): JSONObject = JSONObject().put("settings", settings.toJson()).put("lastSlot", lastSlot)
            .put("results", JSONObject().also { r -> results.values.forEach { r.put(it.module, it.toJson()) } })
            .put("restores", JSONObject().also { r -> restores.values.forEach { r.put(it.module, it.toJson()) } })
    }

    /** The saved state, or the defaults for text that is missing or damaged. */
    fun parseState(text: String?): State = try {
        val o = JSONObject(text ?: "")
        val raw = o.getJSONObject("settings")
        // Saved settings were valid when saved; a module that has left the catalog since is reported when its backup runs.
        val ids = raw.optJSONArray("modules")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty().filter(::validModuleId)
        val s = settings(JSONObject(raw.toString()).put("modules", JSONArray(ids)).put("enabled", false), ids.toSet()).getOrThrow()
        State(Settings(raw.optBoolean("enabled"), s.modules, s.destination, s.keep, s.library, s.schedule, s.remote), o.optLong("lastSlot"),
            results(o.optJSONObject("results")), results(o.optJSONObject("restores")))
    } catch (_: Exception) {
        State(DEFAULT, 0, emptyMap())
    }

    private fun results(r: JSONObject?): Map<String, Result> =
        r?.keys()?.asSequence()?.mapNotNull { k -> runCatching { Result.from(r.getJSONObject(k)) }.getOrNull() }?.associateBy { it.module }.orEmpty()

    /** The job's closing line: null when every backup worked, else what failed. */
    fun summary(total: Int, failed: List<Pair<String, String>>): String? = when {
        failed.isEmpty() -> null
        failed.size == 1 && total == 1 -> failed[0].second
        else -> "${failed.size} of $total backups failed: " + failed.joinToString("; ") { "${it.first}: ${it.second}" }
    }
}
