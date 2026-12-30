package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure rules for the root feature "disks": finding USB mass-storage partitions, reading `blkid` and
 * mount tables, validating the saved settings and building the shell commands that mount them.
 * No Android imports; [RootDisks] runs the scripts built here and parses what they print.
 *
 * Safety rules baked in here: only block devices whose sysfs path has a `/usb` component are ever
 * listed (internal UFS/eMMC such as /dev/block/sda* on some phones is never a candidate), and only
 * mount points directly under the app's own `disks` folder are ever unmounted.
 */
object RootDisksCore {
    const val MAX_DISKS = 16
    /** Folder name under the app's files dir that holds one mount point per disk UUID. */
    const val DIR_NAME = "disks"
    /** Folder on the disk that the "own" action creates and hands to the app. */
    const val HOME_DIR = "Homedroid"
    /** Filesystems offered for mounting. exFAT and vfat are mounted by Android itself when it can; we only fill gaps. */
    val SUPPORTED = setOf("ext2", "ext3", "ext4", "f2fs", "ntfs", "ntfs3", "vfat", "exfat")
    /** Filesystems that keep Unix owners: files on them must be owned by the app to be writable ("own" action). */
    val UNIX_OWNERS = setOf("ext2", "ext3", "ext4", "f2fs")

    // --- settings ------------------------------------------------------------------------------------

    class Entry(val uuid: String, val mount: Boolean, val writable: Boolean)

    /** UUIDs as blkid prints them: "1A2B-3C4D", "01D9...", a canonical GUID. Used in a path, so no slashes or dots. */
    fun validUuid(uuid: String) = Regex("[A-Za-z0-9][A-Za-z0-9-]{2,39}").matches(uuid)

    fun entries(settings: JSONObject): List<Entry> {
        val list = settings.optJSONArray("disks") ?: return emptyList()
        return (0 until list.length()).mapNotNull { i ->
            val o = list.optJSONObject(i) ?: return@mapNotNull null
            val uuid = o.optString("uuid")
            if (!validUuid(uuid)) null else Entry(uuid, o.optBoolean("mount", false), o.optBoolean("writable", false))
        }
    }

    /** Validates the posted `{disks: [{uuid, mount, writable}]}`; the result carries only those three keys per disk. */
    fun settings(posted: JSONObject, current: JSONObject): JSONObject {
        if (!posted.has("disks")) return current
        val list = posted.optJSONArray("disks") ?: throw RootCore.Invalid("invalid", "\"disks\" must be a list")
        if (list.length() > MAX_DISKS) throw RootCore.Invalid("too_many", "At most $MAX_DISKS disks")
        val out = JSONArray()
        val seen = HashSet<String>()
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: throw RootCore.Invalid("invalid", "Each disk must be an object")
            val uuid = o.optString("uuid")
            if (!validUuid(uuid)) throw RootCore.Invalid("invalid_uuid", "Not a valid disk UUID: ${uuid.take(48)}")
            if (!seen.add(uuid.lowercase())) throw RootCore.Invalid("duplicate", "Disk listed twice: $uuid")
            out.put(JSONObject().put("uuid", uuid).put("mount", o.optBoolean("mount", false)).put("writable", o.optBoolean("writable", false)))
        }
        return JSONObject().put("disks", out)
    }

    // --- sysfs, blkid and mount tables ---------------------------------------------------------------

    /** Whether a resolved /sys/block/<dev> path sits below a USB host controller (a "/usb1" style component). */
    fun isUsbPath(realPath: String): Boolean = Regex("/usb\\d*(/|$)").containsMatchIn(realPath)

    /** Whole-disk names we look at: SCSI disks (USB mass storage always appears as sdX). Never mmcblk0, loop, dm-, zram, ram. */
    fun isCandidateName(name: String) = Regex("sd[a-z]{1,2}").matches(name)

    class Blkid(val device: String, val label: String, val uuid: String, val type: String)

    /**
     * Parses `blkid` output: `/dev/block/sdb1: LABEL="My Disk" UUID="1A2B-3C4D" TYPE="vfat"`. Labels may hold
     * spaces and quotes; a value ends at a quote that is followed by the next `KEY="` or the end of the line.
     */
    fun parseBlkid(output: String): List<Blkid> = output.lineSequence().mapNotNull { line ->
        val colon = line.indexOf(": ")
        if (colon <= 0 || !line.startsWith("/")) return@mapNotNull null
        val fields = HashMap<String, String>()
        for (m in Regex("""([A-Z_]+)="(.*?)"(?=\s+[A-Z_]+="|\s*$)""").findAll(line.substring(colon + 2))) fields[m.groupValues[1]] = m.groupValues[2]
        Blkid(line.substring(0, colon), fields["LABEL"] ?: "", fields["UUID"] ?: "", (fields["TYPE"] ?: "").lowercase())
    }.toList()

    class MountEntry(val source: String, val point: String, val type: String, val options: String) {
        val readOnly get() = options.split(',').contains("ro")
    }

    /** /proc/mounts: fields are space separated with `\040` style octal escapes for spaces and the like. */
    fun parseMounts(text: String): List<MountEntry> = text.lineSequence().mapNotNull { line ->
        val f = line.split(' ')
        if (f.size < 4) null else MountEntry(unescape(f[0]), unescape(f[1]), f[2], f[3])
    }.toList()

    fun unescape(s: String): String = Regex("""\\([0-7]{3})""").replace(s) { it.groupValues[1].toInt(8).toChar().toString() }

    // --- scanning ------------------------------------------------------------------------------------

    /** How the root shell's mount namespace relates to the app's. */
    enum class Ns(val id: String) {
        /** su runs in the app's namespace (or could not be compared): plain `mount` is visible to the app. */
        SAME("same"),
        /** su has the global namespace: wrap mounts in `nsenter -t <app pid> -m`. */
        NSENTER("nsenter"),
        UNKNOWN("unknown"),
    }

    fun nsMode(self: String, app: String): Ns = when {
        self.isBlank() || app.isBlank() -> Ns.UNKNOWN
        self == app -> Ns.SAME
        else -> Ns.NSENTER
    }

    enum class State(val id: String) { FREE("free"), OURS("ours"), ANDROID("android"), OTHER("other") }

    class Part(
        val name: String, val sizeBytes: Long, val majMin: String, val type: String, val label: String, val uuid: String,
        val state: State, val mountPoint: String, val readOnly: Boolean,
    ) {
        val device get() = "/dev/block/$name"
        val mountable get() = uuid.isNotEmpty() && validUuid(uuid) && type in SUPPORTED
        fun json(): JSONObject = JSONObject().put("name", name).put("device", device).put("size", sizeBytes).put("type", type)
            .put("label", label).put("uuid", uuid).put("mountable", mountable).put("state", state.id)
            .put("mounted", state == State.OURS).put("mountPoint", if (state == State.FREE) "" else mountPoint).put("readOnly", readOnly)
    }

    class Scan(val parts: List<Part>, val ns: Ns, val appPid: Int)

    /** The script that prints everything [parseScan] needs, as root. No internal storage is ever read beyond the sdX names. */
    fun scanScript(appPid: Int): String = """
for b in /sys/block/sd*; do
  [ -e "${'$'}b" ] || continue
  n=${'$'}{b##*/}
  echo "B ${'$'}n ${'$'}(readlink -f ${'$'}b)"
  for p in ${'$'}b/${'$'}n*; do
    [ -f "${'$'}p/partition" ] && echo "P ${'$'}{p##*/} ${'$'}(cat ${'$'}p/size) ${'$'}(cat ${'$'}p/dev)"
  done
  echo "S ${'$'}n ${'$'}(cat ${'$'}b/size) ${'$'}(cat ${'$'}b/dev)"
done
echo "NS ${'$'}(readlink /proc/self/ns/mnt) ${'$'}(readlink /proc/$appPid/ns/mnt)"
echo "@@BLKID"
blkid 2>/dev/null
echo "@@MOUNTS"
cat /proc/mounts
echo "@@APPMOUNTS"
cat /proc/$appPid/mounts 2>/dev/null
true
""".trimIndent()

    private val volMount = Regex("""/dev/block/vold/\w+:(\d+),(\d+)""")

    /**
     * Turns [scanScript] output into the USB partitions found. [disksRoot] is the app's mount folder: a partition
     * mounted at `<disksRoot>/<uuid>` is [State.OURS]; one Android mounted through vold ([State.ANDROID]) or any
     * other mount ([State.OTHER]) is reported but never touched.
     */
    fun parseScan(output: String, disksRoot: String, appPid: Int): Scan {
        val sections = HashMap<String, StringBuilder>()
        var cur = "head"
        for (line in output.lineSequence()) {
            if (line.startsWith("@@")) { cur = line.trim(); continue }
            sections.getOrPut(cur) { StringBuilder() }.append(line).append('\n')
        }
        val head = sections["head"]?.toString().orEmpty().lines()
        val usb = HashSet<String>()
        val partInfo = ArrayList<Triple<String, Long, String>>()
        val diskInfo = HashMap<String, Pair<Long, String>>()
        var ns = Ns.UNKNOWN
        for (line in head) {
            val f = line.trim().split(' ').filter { it.isNotEmpty() }
            when (f.firstOrNull()) {
                "B" -> if (f.size >= 3 && isCandidateName(f[1]) && isUsbPath(f[2])) usb += f[1]
                "P" -> if (f.size >= 4) partInfo += Triple(f[1], (f[2].toLongOrNull() ?: 0) * 512, f[3])
                "S" -> if (f.size >= 4) diskInfo[f[1]] = (f[2].toLongOrNull() ?: 0) * 512 to f[3]
                "NS" -> ns = nsMode(f.getOrElse(1) { "" }, f.getOrElse(2) { "" })
            }
        }
        val blk = parseBlkid(sections["@@BLKID"]?.toString().orEmpty()).associateBy { it.device.substringAfterLast('/') }
        val mounts = parseMounts(sections["@@MOUNTS"]?.toString().orEmpty()) + parseMounts(sections["@@APPMOUNTS"]?.toString().orEmpty())
        val out = ArrayList<Part>()
        for (disk in usb.sorted()) {
            val mine = partInfo.filter { Regex(Regex.escape(disk) + "\\d+").matches(it.first) }.sortedBy { it.first }
            val candidates = if (mine.isEmpty()) listOfNotNull(diskInfo[disk]?.let { Triple(disk, it.first, it.second) }) else mine
            for ((name, size, majMin) in candidates) {
                val b = blk[name]
                val type = b?.type.orEmpty()
                if (type.isEmpty() && size < (1L shl 20)) continue
                val (state, point, ro) = mountState(name, majMin, b?.uuid.orEmpty(), disksRoot, mounts)
                out += Part(name, size, majMin, type, b?.label.orEmpty(), b?.uuid.orEmpty(), state, point, ro)
            }
        }
        return Scan(out, ns, appPid)
    }

    private fun mountState(name: String, majMin: String, uuid: String, disksRoot: String, mounts: List<MountEntry>): Triple<State, String, Boolean> {
        val dev = setOf("/dev/block/$name", "/dev/$name")
        val mm = majMin.split(':').takeIf { it.size == 2 }
        var other: MountEntry? = null
        var android: MountEntry? = null
        for (m in mounts) {
            if (m.point.startsWith("$disksRoot/") && isOurMountPoint(m.point, disksRoot) && (m.source in dev || (uuid.isNotEmpty() && m.point.endsWith("/$uuid")))) {
                return Triple(State.OURS, m.point, m.readOnly)
            }
            val vold = volMount.matchEntire(m.source)
            val viaVold = vold != null && mm != null && vold.groupValues[1] == mm[0] && vold.groupValues[2] == mm[1]
            val viaUuid = uuid.isNotEmpty() && Regex("^/(mnt/media_rw|storage|mnt/runtime/\\w+|mnt/pass_through/\\d+)/" + Regex.escape(uuid) + "$", RegexOption.IGNORE_CASE).containsMatchIn(m.point)
            if (viaVold || viaUuid) { if (android == null) android = m } else if (m.source in dev && other == null) other = m
        }
        android?.let { return Triple(State.ANDROID, it.point, it.readOnly) }
        other?.let { return Triple(State.OTHER, it.point, it.readOnly) }
        return Triple(State.FREE, "", false)
    }

    // --- mount points --------------------------------------------------------------------------------

    fun mountPoint(disksRoot: String, uuid: String) = "$disksRoot/$uuid"

    /** Whether [path] is [mountPoint] or inside it: modules with such a library must restart once the disk is mounted. */
    fun isUnder(path: String?, mountPoint: String) = path != null && (path == mountPoint || path.startsWith("$mountPoint/"))

    /** Only `<disksRoot>/<single valid uuid>` counts as ours; used before every unmount. */
    fun isOurMountPoint(path: String, disksRoot: String): Boolean {
        if (!path.startsWith("$disksRoot/")) return false
        val rest = path.removePrefix("$disksRoot/")
        return validUuid(rest)
    }

    /** `ls -Zd` prints `u:object_r:app_data_file:s0:c37,c257,c512,c768 /path`; the SELinux context is the first word. */
    fun parseLsZ(output: String): String? =
        Regex("""(?:^|\s)(u:object_r:[\w.]+:s0(?::c\d+(?:,c\d+)*)?)(?:\s|$)""").find(output)?.groupValues?.get(1)

    // --- commands ------------------------------------------------------------------------------------

    /** Runs [cmd] in the app's mount namespace when su has another one. */
    /** The `--` keeps toybox's nsenter from reading [cmd]'s own options (`mount -t`, `-o`) as its own. */
    fun inNs(ns: Ns, appPid: Int, cmd: String) = if (ns == Ns.NSENTER) "nsenter -t $appPid -m -- $cmd" else cmd

    class Attempt(val fsType: String, val options: String)

    /**
     * Mount attempts in order for [fsType]. [context] is the app directory's SELinux context: without it the
     * app's SELinux domain can't read the files. Contexts hold commas, so the value is double-quoted.
     * Block-device filesystems with Unix owners get no uid/gid options (they would be rejected); the "own"
     * action hands the disk's Homedroid folder to the app instead.
     */
    fun attempts(fsType: String, writable: Boolean, uid: Int, gid: Int, context: String): List<Attempt> {
        val rw = if (writable) "rw" else "ro"
        val base = "$rw,nosuid,nodev,noexec,noatime"
        val ctx = "context=\"$context\""
        val own = "uid=$uid,gid=$gid,umask=007"
        return when (fsType) {
            "ext2", "ext3", "ext4", "f2fs" -> listOf(Attempt(fsType, "$base,$ctx"))
            "vfat" -> listOf(Attempt("vfat", "$base,$own,$ctx,iocharset=utf8,shortname=mixed"))
            "exfat" -> listOf(Attempt("exfat", "$base,$own,$ctx"), Attempt("sdfat", "$base,$own,$ctx"))
            // Kernels without ntfs3 only have the old read-only "ntfs" driver: rw is tried first, then ro.
            "ntfs", "ntfs3" -> buildList {
                add(Attempt("ntfs3", "$base,$own,$ctx"))
                add(Attempt("ntfs", "$base,$own,$ctx"))
                if (writable) add(Attempt("ntfs", "ro,nosuid,nodev,noexec,noatime,$own,$ctx"))
            }
            else -> emptyList()
        }
    }

    /** Mounts [device] on [dir], trying each attempt in turn. Exit status 0 when one worked; else the last error is printed. */
    fun mountScript(ns: Ns, appPid: Int, device: String, dir: String, attempts: List<Attempt>): String {
        if (attempts.isEmpty()) return "echo 'Unsupported filesystem'; exit 1"
        return realDirCheck(dir) + " && { " + attempts.joinToString(" || ") { a ->
            inNs(ns, appPid, "mount -t ${a.fsType} -o ${RootCore.quote(a.options)} ${RootCore.quote(device)} ${RootCore.quote(dir)}")
        } + "; }"
    }

    /**
     * Mount points live in the app's files, which anything running as the app can change: root mounts only on a real
     * folder whose canonical path is [dir] itself, never through a symlink planted in its place or above it.
     */
    fun realDirCheck(dir: String): String {
        val d = RootCore.quote(dir)
        return "{ [ -d $d ] && [ ! -L $d ] && [ \"\$(readlink -f $d)\" = $d ] || { echo 'The mount point is not a plain folder'; false; }; }"
    }

    /** Switches an existing mount between read-write and read-only without unmounting. */
    fun remountScript(ns: Ns, appPid: Int, dir: String, writable: Boolean) =
        inNs(ns, appPid, "mount -o remount,${if (writable) "rw" else "ro"} ${RootCore.quote(dir)}")

    /** Flushes, then unmounts [dir]; if it is busy, detaches it lazily. */
    fun unmountScript(ns: Ns, appPid: Int, dir: String) =
        "sync; ${inNs(ns, appPid, "umount ${RootCore.quote(dir)}")} || ${inNs(ns, appPid, "umount -l ${RootCore.quote(dir)}")}"

    /** Creates `<mount>/Homedroid` and gives it to the app. Only that folder, never the whole disk. */
    fun ownScript(ns: Ns, appPid: Int, dir: String, uid: Int, gid: Int, fsType: String): String {
        val home = RootCore.quote("$dir/$HOME_DIR")
        // vfat, exFAT and NTFS already show every file as the app's (mount options); only Unix filesystems need chown.
        val steps = buildList {
            // A crafted disk can hold a "Homedroid" symlink to anywhere: never follow one as root.
            add(inNs(ns, appPid, "mkdir -p -m 770 $home"))
            add("[ ! -L $home ] && [ -d $home ]")
            if (fsType in UNIX_OWNERS) { add(inNs(ns, appPid, "chown -h $uid:$gid $home")) }
        }
        return steps.joinToString(" && ")
    }

    /** `stat -c %u` of the Homedroid folder, run in the app's namespace. */
    fun ownerScript(ns: Ns, appPid: Int, dir: String) =
        inNs(ns, appPid, "stat -c %u ${RootCore.quote("$dir/$HOME_DIR")} 2>/dev/null")

    /** Whether the Homedroid folder on a disk is owned by [uid] (output of `stat -c %u`). */
    fun ownedBy(statOutput: String, uid: Int) = statOutput.trim().toIntOrNull() == uid

    // --- storage volumes -----------------------------------------------------------------------------

    class DiskVolume(val uuid: String, val dir: String, val type: String, val readOnly: Boolean)

    /** The disks we mounted, read from the app's own /proc/self/mounts: one entry per mount point under [disksRoot]. */
    fun mountedVolumes(mountsText: String, disksRoot: String): List<DiskVolume> =
        parseMounts(mountsText).filter { isOurMountPoint(it.point, disksRoot) }
            .distinctBy { it.point }.map { DiskVolume(it.point.removePrefix("$disksRoot/"), it.point, it.type, it.readOnly) }
            .sortedBy { it.uuid }

    /** The disk's name in the storage picker (shown as "USB disk %1$s", R.string.storage_usb_disk): its label, or the UUID. */
    fun volumeLabel(label: String?, uuid: String): String = label?.trim().orEmpty().ifEmpty { uuid }

    // --- status --------------------------------------------------------------------------------------

    /** Per-disk hint the dashboard turns into advice; empty when nothing is needed. */
    fun hint(fsType: String, mounted: Boolean, readOnly: Boolean, owned: Boolean): String = when {
        !mounted || readOnly -> ""
        fsType in UNIX_OWNERS && !owned -> "own"
        else -> ""
    }
}
