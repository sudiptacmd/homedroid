package dev.homedroid

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Mounts USB drives Android does not mount itself (ext4, f2fs, NTFS; exFAT and vfat when Android skipped them) so
 * modules can keep media on them through the usual storage volumes. See [RootDisksCore] for the rules.
 *
 * Mounts live in the app's own mount namespace and vanish when the app process dies; [Root.refresh] mounts them again
 * on every server start. Disks are mounted at `<files>/disks/<uuid>` (a folder the app created, so it has the app's
 * SELinux label) with `context=` set to that label, and proot reaches them because Alpine binds the `disks` folder.
 * Only disks this feature mounted are ever unmounted; ones Android or anyone else mounted are only reported.
 */
object RootDisks : RootFeature {
    override val id = "disks"

    @Volatile private var scan: RootDisksCore.Scan? = null
    @Volatile private var scanAt = 0L
    /** Disk uuid -> short note code for the dashboard ("android", "other", "absent", "unsupported", "failed", "readonly_fallback"). */
    private val notes = ConcurrentHashMap<String, String>()
    private val noteDetail = ConcurrentHashMap<String, String>()
    private val owned = ConcurrentHashMap<String, Boolean>()
    private val labels = ConcurrentHashMap<String, String>()
    /** Ejected by the user: not mounted again until the settings are saved (the dashboard saves mount=false). */
    private val ejected = ConcurrentHashMap.newKeySet<String>()

    override fun settings(posted: JSONObject, current: JSONObject): JSONObject {
        val next = RootDisksCore.settings(posted, current)
        if (posted.has("disks")) ejected.clear()
        return next
    }

    private fun disksRoot(ctx: Context): String {
        val dir = File(ctx.filesDir, RootDisksCore.DIR_NAME)
        dir.mkdirs()
        return try { dir.canonicalPath } catch (_: Exception) { dir.absolutePath }
    }

    /** Scans and caches; returns a failed outcome, or null when it worked. */
    private fun readScan(ctx: Context, shell: RootShell): RootCore.Outcome? {
        val pid = android.os.Process.myPid()
        val r = shell.run(RootDisksCore.scanScript(pid))
        if (!r.ok) return r.outcome
        val s = RootDisksCore.parseScan(r.output, disksRoot(ctx), pid)
        scan = s; scanAt = System.currentTimeMillis()
        for (p in s.parts) if (p.uuid.isNotEmpty()) labels[p.uuid] = p.label
        return null
    }

    private fun ns() = scan?.ns ?: RootDisksCore.Ns.UNKNOWN

    private fun name(p: RootDisksCore.Part) = p.label.ifEmpty { p.uuid }

    override fun apply(ctx: Context, shell: RootShell, settings: JSONObject): RootCore.Outcome {
        val fresh = !File(ctx.filesDir, RootDisksCore.DIR_NAME).exists()
        val root = disksRoot(ctx)
        // Alpine binds the folder only while the feature is on: reconcile so running modules see later mounts.
        if (fresh) ServerService.reconcile(ctx)
        readScan(ctx, shell)?.let { return it }
        val pid = android.os.Process.myPid()
        val uid = android.os.Process.myUid()
        val failures = ArrayList<String>()
        val newlyMounted = ArrayList<String>()
        var changed = false
        notes.clear(); noteDetail.clear()
        for (e in RootDisksCore.entries(settings)) {
            val part = scan?.parts?.firstOrNull { it.uuid.equals(e.uuid, true) }
            if (part == null) { notes[e.uuid] = "absent"; continue }
            when {
                !e.mount -> if (part.state == RootDisksCore.State.OURS) {
                    unmount(shell, part.mountPoint, pid)?.let { failures += "${name(part)}: $it" }
                    changed = true
                }
                e.uuid in ejected -> {}
                part.state == RootDisksCore.State.ANDROID -> notes[e.uuid] = "android"
                part.state == RootDisksCore.State.OTHER -> notes[e.uuid] = "other"
                !part.mountable -> notes[e.uuid] = "unsupported"
                part.state == RootDisksCore.State.OURS -> {
                    if (part.readOnly == e.writable) {
                        val r = shell.run(RootDisksCore.remountScript(ns(), pid, part.mountPoint, e.writable))
                        if (!r.ok) { notes[e.uuid] = "failed"; noteDetail[e.uuid] = r.outcome.detail; failures += "${name(part)}: ${r.outcome.detail}" }
                        changed = true
                    }
                }
                else -> {
                    val err = mount(shell, part, e.writable, root, pid, uid)
                    if (err != null) { notes[e.uuid] = "failed"; noteDetail[e.uuid] = err; failures += "${name(part)}: $err" } else newlyMounted += RootDisksCore.mountPoint(root, part.uuid)
                    changed = true
                }
            }
        }
        if (changed) readScan(ctx, shell)
        refreshOwners(shell, pid, uid)
        for (e in RootDisksCore.entries(settings)) {
            val p = scan?.parts?.firstOrNull { it.uuid.equals(e.uuid, true) }
            if (e.mount && e.writable && p != null && p.state == RootDisksCore.State.OURS && p.readOnly && !notes.containsKey(e.uuid)) notes[e.uuid] = "readonly_fallback"
        }
        restartModulesOn(ctx, newlyMounted)
        return if (failures.isEmpty()) RootCore.Outcome.OK else RootCore.Outcome.failed(failures.joinToString("; "))
    }

    /**
     * Modules start before the disk is mounted (at server start) and would then write under the empty mount folder,
     * on internal storage. Once a disk is mounted, restart just the modules whose library lives on it: the mount is
     * a change outside their command, so only those daemons cycle.
     */
    private fun restartModulesOn(ctx: Context, mountPoints: List<String>) {
        if (mountPoints.isEmpty()) return
        val cfg = Config(ctx)
        val names = Apps(ctx, Paths(ctx)).installed()
            .filter { app ->
                val dirs = listOf(cfg.storageDir(app), app.usesLibrary?.let(cfg::libraryStorageDir))
                mountPoints.any { mount -> dirs.any { RootDisksCore.isUnder(it, mount) } }
            }
            .flatMap { it.serviceNames }
        if (names.isNotEmpty()) ServerService.reconcile(ctx, forceRestart = names)
    }

    /** Mounts [part]; null on success, else the error text. */
    private fun mount(shell: RootShell, part: RootDisksCore.Part, writable: Boolean, root: String, pid: Int, uid: Int): String? {
        val dir = File(RootDisksCore.mountPoint(root, part.uuid))
        if (!dir.isDirectory && !dir.mkdirs()) return "Could not create ${dir.path}"
        val z = shell.run("ls -Zd ${RootCore.quote(dir.path)}")
        val context = RootDisksCore.parseLsZ(z.output) ?: return "No SELinux context for the mount folder"
        val attempts = RootDisksCore.attempts(part.type, writable, uid, uid, context)
        val r = shell.run(RootDisksCore.mountScript(ns(), pid, part.device, dir.path, attempts), 60_000)
        return if (r.ok) null else r.outcome.detail
    }

    private fun unmount(shell: RootShell, point: String, pid: Int): String? {
        val r = shell.run(RootDisksCore.unmountScript(ns(), pid, point), 60_000)
        return if (r.ok) null else r.outcome.detail
    }

    private fun refreshOwners(shell: RootShell, pid: Int, uid: Int) {
        for (p in scan?.parts.orEmpty()) {
            if (p.state != RootDisksCore.State.OURS || p.uuid.isEmpty()) continue
            val r = shell.run(RootDisksCore.ownerScript(ns(), pid, p.mountPoint))
            owned[p.uuid] = r.ok && RootDisksCore.ownedBy(r.output, uid)
        }
    }

    override fun revert(ctx: Context, shell: RootShell, settings: JSONObject): RootCore.Outcome {
        val pid = android.os.Process.myPid()
        val root = disksRoot(ctx)
        readScan(ctx, shell)?.let { return it }
        val mounts = shell.run("cat /proc/$pid/mounts")
        val failures = ArrayList<String>()
        for (v in RootDisksCore.mountedVolumes(mounts.output, root)) unmount(shell, v.dir, pid)?.let { failures += "${v.uuid}: $it" }
        readScan(ctx, shell)
        if (!Config(ctx).rootFeatureEnabled(id)) {
            // Feature switched off: drop the empty mount folders; Alpine stops binding the folder on the next reconcile.
            File(root).listFiles()?.forEach { if (it.isDirectory) it.delete() }
            File(root).delete()
            ServerService.reconcile(ctx)
        }
        return if (failures.isEmpty()) RootCore.Outcome.OK else RootCore.Outcome.failed(failures.joinToString("; "))
    }

    override fun status(ctx: Context, settings: JSONObject): JSONObject {
        val s = scan
        val disks = JSONArray()
        for (p in s?.parts.orEmpty()) {
            val u = p.uuid
            val isOwned = owned[u] ?: false
            disks.put(p.json()
                .put("note", notes[u] ?: "").put("noteDetail", noteDetail[u] ?: "")
                .put("owned", isOwned)
                .put("hint", RootDisksCore.hint(p.type, p.state == RootDisksCore.State.OURS, p.readOnly, isOwned))
                .put("ejected", u.isNotEmpty() && u in ejected))
        }
        return JSONObject().put("scanned", s != null).put("time", scanAt / 1000).put("ns", s?.ns?.id ?: "unknown").put("disks", disks)
    }

    override fun action(ctx: Context, shell: RootShell, settings: JSONObject, action: String, body: JSONObject): RootCore.Outcome? {
        val pid = android.os.Process.myPid()
        val uid = android.os.Process.myUid()
        return when (action) {
            "scan" -> readScan(ctx, shell) ?: run { refreshOwners(shell, pid, uid); RootCore.Outcome.OK }
            "own", "eject" -> {
                val uuid = body.optString("uuid")
                if (!RootDisksCore.validUuid(uuid)) return RootCore.Outcome(false, "invalid_uuid", "Not a valid disk UUID")
                readScan(ctx, shell)?.let { return it }
                val part = scan?.parts?.firstOrNull { it.uuid.equals(uuid, true) }
                if (part == null || part.state != RootDisksCore.State.OURS) return RootCore.Outcome(false, "not_ours", "That disk isn't mounted by Homedroid")
                if (action == "eject") {
                    ejected += part.uuid
                    val err = unmount(shell, part.mountPoint, pid)
                    readScan(ctx, shell)
                    if (err != null) RootCore.Outcome.failed(err) else RootCore.Outcome.OK
                } else {
                    if (part.readOnly) return RootCore.Outcome(false, "read_only", "The disk is mounted read-only")
                    val r = shell.run(RootDisksCore.ownScript(ns(), pid, part.mountPoint, uid, uid, part.type))
                    refreshOwners(shell, pid, uid)
                    r.outcome
                }
            }
            else -> null
        }
    }

    /** Disks this feature has mounted, for [Storage.volumes]. Reads only the app's own mount table; never blocks on root. */
    fun volumes(ctx: Context): List<Volume> {
        val root = try { File(ctx.filesDir, RootDisksCore.DIR_NAME).canonicalPath } catch (_: Exception) { return emptyList() }
        val text = try { File("/proc/self/mounts").readText() } catch (_: Exception) { return emptyList() }
        return RootDisksCore.mountedVolumes(text, root).map { v ->
            val dir = File(v.dir)
            Volume(ctx.getString(R.string.storage_usb_disk, RootDisksCore.volumeLabel(labels[v.uuid], v.uuid)), dir, removable = true, appDir = dir, appDirOnly = false, privateMount = true)
        }
    }
}
