package dev.homedroid

import java.io.File
import java.nio.file.Files

/**
 * Finds and stops daemons that outlived an earlier Homedroid process (Android restarted the app without
 * killing its children), so they don't keep the ports and database locks the new ones need.
 *
 * Signalling the wrong process is worse than leaving one behind, so a process is only a leftover when:
 * - it has our UID and is neither this process, its descendant, nor in its process group; and
 * - it is in the session of a [Record] written when the daemon started: same boot, and either the leader
 *   is still the recorded process (same pid and start time), or the leader is gone and the member started
 *   after it and runs a program of ours. The kernel doesn't reuse a pid while it still names a session,
 *   so a leader pid with another start time means that session is gone; or
 * - with no record (older versions, a lost file): it leads its own session and runs the same command as a
 *   daemon that is about to start (see [signature]).
 *
 * Only that session is touched. sshd is the exception: commands run without a terminal (`ssh phone cmd`)
 * stay in its session, so only sshd itself is stopped, and nothing once it has gone. Shells on a PTY have
 * sessions of their own.
 */
object LeftoversCore {
    /** A daemon's session leader as it was when it started. [bootId] is empty when it couldn't be read. */
    data class Record(val name: String, val pgid: Int, val startTime: Long, val bootId: String)

    /** /proc/<pid>/stat: fields 3 to 6 and 22 (start time, in clock ticks since boot). */
    data class Stat(val state: Char, val ppid: Int, val pgrp: Int, val session: Int, val startTime: Long)

    class Proc(
        val pid: Int,
        val uid: Int,
        val stat: Stat,
        argv: () -> List<String> = { emptyList() },
        exe: () -> String? = { null },
    ) {
        val argv by lazy(argv)
        val exe by lazy(exe)
        val alive get() = stat.state != 'Z' && stat.state != 'X'
    }

    /** Where this install's programs live, including the library folders of earlier app versions. */
    class AppPaths(packageName: String, private val libDir: String, private val filesDirs: List<String>) {
        private val installLib = Regex("^/data/app/(~~[^/]+/)?${Regex.escape(packageName)}-[^/]+/lib/[^/]+/")

        /** [path] with our library folder, of this or an earlier version, replaced by "@lib/". */
        fun normalize(path: String): String =
            if (path.startsWith("$libDir/")) "@lib/" + path.removePrefix("$libDir/") else installLib.replace(path, "@lib/")

        fun owns(path: String): Boolean =
            normalize(path).startsWith("@lib/") || filesDirs.any { path.startsWith("$it/") }
    }

    fun parseStat(text: String): Stat? {
        // The command name may itself contain spaces and parentheses.
        val close = text.lastIndexOf(')')
        if (close < 0) return null
        val f = text.substring(close + 1).trim().split(' ')
        // f[0] is field 3 (state), so field 22 is f[19].
        if (f.size < 20) return null
        return Stat(
            f[0].singleOrNull() ?: return null,
            f[1].toIntOrNull() ?: return null,
            f[2].toIntOrNull() ?: return null,
            f[3].toIntOrNull() ?: return null,
            f[19].toLongOrNull() ?: return null,
        )
    }

    fun formatRecord(r: Record) = "1 ${r.pgid} ${r.startTime} ${r.bootId.ifEmpty { "-" }} ${r.name}\n"

    /** Null for anything that isn't a whole record, such as a file cut short. */
    fun parseRecord(text: String): Record? {
        if (!text.endsWith("\n")) return null
        val f = text.trimEnd('\n').split(' ', limit = 5)
        if (f.size != 5 || f[0] != "1" || f[4].isEmpty()) return null
        val pgid = f[1].toIntOrNull()?.takeIf { it > 1 } ?: return null
        val start = f[2].toLongOrNull() ?: return null
        return Record(f[4], pgid, start, f[3].takeIf { it != "-" }.orEmpty())
    }

    /**
     * What identifies a daemon's command across app versions: for proot, the rootfs and the program it runs
     * (its own options change between versions); otherwise the arguments, without sshd's per-process
     * terminal port. Null unless [argv] (possibly behind a shell wrapper) runs one of our daemon binaries.
     */
    fun signature(argv: List<String>, paths: AppPaths): List<String>? {
        val at = argv.indexOfFirst { DAEMON.matches(paths.normalize(it)) }
        if (at < 0) return null
        val args = argv.drop(at).map(paths::normalize)
        if (args[0] == "@lib/libproot.so") {
            val root = args.indexOf("-r")
            // Images without env (scratch, distroless) run their program straight after proot's options.
            val guest = args.indexOf("/usr/bin/env").takeIf { it >= 0 } ?: guestStart(args)
            if (root < 0 || guest < 0 || root + 1 >= args.size) return null
            return listOf(args[0], args[root + 1]) + args.drop(guest)
        }
        val port = args.indexOf("-terminal-listen")
        return if (port < 0) args else args.take(port) + args.drop(port + 2)
    }

    /** Where the guest command starts: the first argument that isn't one of the options [Alpine.command] passes. */
    private fun guestStart(args: List<String>): Int {
        var i = 1
        while (i < args.size && args[i].startsWith("-")) i += if (args[i] in setOf("-r", "-w", "-b")) 2 else 1
        return if (i < args.size) i else -1
    }

    private val DAEMON = Regex("""@lib/lib(sshd|caddy|cloudflared|tailscaled|proot)\.so""")

    /** True when [p] is [self], was started by it (however indirectly), or shares its process group. */
    private fun ownedByUs(p: Proc, self: Proc, table: Map<Int, Proc>): Boolean {
        if (p.pid <= 1 || p.stat.pgrp == self.stat.pgrp) return true
        var current: Proc? = p
        val seen = HashSet<Int>()
        while (current != null && seen.add(current.pid)) {
            if (current.pid == self.pid || current.stat.ppid == self.pid) return true
            current = table[current.stat.ppid]
        }
        return false
    }

    /**
     * The live leftover processes and the service each belongs to. [commands] is only asked for when some
     * unrecorded process looks like a daemon, so a normal start doesn't build the service list twice.
     */
    fun leftovers(
        procs: List<Proc>,
        selfPid: Int,
        records: List<Record>,
        bootId: String,
        paths: AppPaths,
        commands: () -> Map<String, List<String>>,
        log: (String) -> Unit = {},
    ): Map<Proc, String> {
        val table = procs.associateBy { it.pid }
        val self = table[selfPid] ?: return emptyMap()
        val others = procs.filter { it.uid == self.uid && !ownedByUs(it, self, table) }
        val out = LinkedHashMap<Proc, String>()
        val recorded = HashSet<Int>()
        for (r in records) {
            if (r.bootId.isNotEmpty() && bootId.isNotEmpty() && r.bootId != bootId) continue
            // Without both boot ids, only a leader that still matches and runs our program will do.
            val sameBoot = r.bootId.isNotEmpty() && r.bootId == bootId
            val leader = table[r.pgid]
            if (leader != null && leader.stat.startTime != r.startTime) continue // pid reused
            if (leader == null && !sameBoot) continue
            if (leader != null && !sameBoot && !runsOurs(leader, paths)) continue
            recorded += r.pgid
            for (p in others) {
                if (p.stat.session != r.pgid || !p.alive || holdsUserSessions(r.name, p, r.pgid)) continue
                if (leader == null && (p.stat.startTime < r.startTime || !runsOurs(p, paths))) continue
                out[p] = r.name
            }
        }

        val candidates = others.filter {
            it.alive && it.pid == it.stat.session && it.pid !in recorded &&
                it.stat.startTime <= self.stat.startTime && signature(it.argv, paths) != null
        }
        if (candidates.isEmpty()) return out
        val wanted = try {
            commands().mapNotNull { (name, argv) -> signature(argv, paths)?.let { it to name } }.toMap()
        } catch (e: Exception) {
            log("Couldn't list services to look for leftovers: ${e.message ?: e.javaClass.simpleName}")
            return out
        }
        for (c in candidates) {
            val name = wanted[signature(c.argv, paths)]
            if (name == null) {
                log("Leaving pid ${c.pid} (${c.argv.firstOrNull()?.substringAfterLast('/')}) running: not recognised as a service")
                continue
            }
            for (p in others) if (p.stat.session == c.pid && p.alive && !holdsUserSessions(name, p, c.pid)) out[p] = name
        }
        return out
    }

    /** True for a member of sshd's session other than sshd: a user's command, which is left alone. */
    private fun holdsUserSessions(service: String, p: Proc, leader: Int) = service == "sshd" && p.pid != leader

    private fun runsOurs(p: Proc, paths: AppPaths) =
        p.exe?.let { paths.owns(it.removeSuffix(" (deleted)")) } == true || p.argv.firstOrNull()?.let(paths::owns) == true

    /**
     * Stops every leftover: SIGTERM, up to [graceMs] for all of them together, then SIGKILL. Returns at once
     * when there are none. [signal] gets one verified pid at a time, never a group.
     */
    fun sweep(
        procs: () -> List<Proc>,
        selfPid: Int,
        store: RecordStore,
        paths: AppPaths,
        commands: () -> Map<String, List<String>>,
        signal: (pid: Int, force: Boolean) -> Unit,
        log: (String) -> Unit,
        graceMs: Long = 3_000,
        killWaitMs: Long = 500,
        clockMs: () -> Long = { System.nanoTime() / 1_000_000 },
        sleep: (Long) -> Unit = { Thread.sleep(it) },
    ) {
        val records = store.read(log)
        val first = leftovers(procs(), selfPid, records, store.bootId, paths, commands, log)
        // Once seen as a leftover, the same process (pid and start time) stays one, even if its leader has gone.
        val seen = HashMap<Pair<Int, Long>, String>()
        first.forEach { (p, name) -> seen[p.pid to p.stat.startTime] = name }

        fun remaining(): Map<Proc, String> {
            if (seen.isEmpty()) return emptyMap()
            val now = procs()
            val found = LinkedHashMap(leftovers(now, selfPid, records, store.bootId, paths, { emptyMap() }))
            for (p in now) seen[p.pid to p.stat.startTime]?.let { if (p.alive) found[p] = it }
            found.forEach { (p, name) -> seen[p.pid to p.stat.startTime] = name }
            return found
        }

        fun send(targets: Map<Proc, String>, force: Boolean) {
            for ((p, name) in targets) try {
                signal(p.pid, force)
            } catch (e: Exception) {
                log("Couldn't signal leftover $name (pid ${p.pid}): ${e.message ?: e.javaClass.simpleName}")
            }
        }

        fun await(ms: Long): Map<Proc, String> {
            val deadline = clockMs() + ms
            var left = remaining()
            while (left.isNotEmpty() && clockMs() < deadline) {
                sleep(50)
                left = remaining()
            }
            return left
        }

        var left = first
        if (left.isNotEmpty()) {
            for ((name, list) in first.entries.groupBy({ it.value }, { it.key.pid })) {
                log("Stopping leftover $name from a previous Homedroid process (pid ${list.joinToString()})")
            }
            send(left, force = false)
            left = await(graceMs)
            if (left.isNotEmpty()) {
                send(left, force = true)
                left = await(killWaitMs)
            }
            for ((name, list) in left.entries.groupBy({ it.value }, { it.key.pid })) {
                log("Leftover $name is still running (pid ${list.joinToString()})")
            }
        }
        store.keepOnly(left.values.toSet())
    }

    // ---- reading /proc and the records -----------------------------------------------------------

    /** Every process this one can see; with Android's hidepid that is our UID. Unreadable entries are skipped. */
    fun readProcs(proc: File = File("/proc")): List<Proc> = proc.list().orEmpty().mapNotNull { name ->
        val pid = name.toIntOrNull() ?: return@mapNotNull null
        val dir = File(proc, name)
        val stat = readStat(pid, proc) ?: return@mapNotNull null
        val uid = try {
            File(dir, "status").useLines { lines -> lines.firstOrNull { it.startsWith("Uid:") } }
                ?.split(Regex("\\s+"))?.getOrNull(1)?.toIntOrNull()
        } catch (_: Exception) {
            null
        } ?: return@mapNotNull null
        Proc(
            pid, uid, stat,
            argv = {
                try { File(dir, "cmdline").readText().split('\u0000').dropLastWhile { it.isEmpty() } }
                catch (_: Exception) { emptyList() }
            },
            exe = { try { Files.readSymbolicLink(File(dir, "exe").toPath()).toString() } catch (_: Exception) { null } },
        )
    }

    fun readStat(pid: Int, proc: File = File("/proc")): Stat? = try {
        parseStat(File(proc, "$pid/stat").readText())
    } catch (_: Exception) {
        null
    }

    fun readBootId(file: File = File("/proc/sys/kernel/random/boot_id")): String =
        try { file.readText().trim() } catch (_: Exception) { "" }

    /** One small file per service in [dir], so a damaged one only loses that service's record. */
    class RecordStore(private val dir: File, val bootId: String = readBootId()) {
        private fun file(name: String) = File(dir, name.replace(Regex("[^A-Za-z0-9._-]"), "_"))

        /** Records [name]'s leader [pid], if it leads its own session; returns what to [clear] later. */
        fun add(name: String, pid: Int, proc: File = File("/proc")): Record? {
            val stat = readStat(pid, proc)?.takeIf { it.session == pid } ?: return null
            val record = Record(name, pid, stat.startTime, bootId)
            synchronized(LOCK) {
                dir.mkdirs()
                // Reaches storage before the rename: a phone that resets must not leave a record of null bytes.
                if (!writeDurably(file(name), formatRecord(record).toByteArray())) throw java.io.IOException("couldn't save ${file(name)}")
            }
            return record
        }

        /** Forgets [record], unless a newer daemon of the same name has replaced it. */
        fun clear(record: Record) = synchronized(LOCK) {
            val f = file(record.name)
            if (f.isFile && parseRecord(f.readText()) == record) f.delete()
        }

        fun read(log: (String) -> Unit = {}): List<Record> = dir.listFiles().orEmpty()
            .filterNot { it.name.endsWith(TMP) }
            .mapNotNull { f ->
                val record = try { parseRecord(f.readText()) } catch (_: Exception) { null }
                if (record == null) log("Ignoring a damaged process record: ${f.name}")
                record
            }

        /** Drops every record except those of [names] (leftovers that wouldn't die). */
        fun keepOnly(names: Set<String>) = synchronized(LOCK) {
            val keep = names.map { file(it).name }.toSet()
            dir.listFiles().orEmpty().filterNot { it.name in keep }.forEach { it.delete() }
        }

        private companion object {
            val LOCK = Any()
            const val TMP = ".tmp"
        }
    }
}
