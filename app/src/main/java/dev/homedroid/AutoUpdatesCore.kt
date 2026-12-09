package dev.homedroid

import org.json.JSONObject

/**
 * Rules for the optional auto-update of installed modules: the schedule, the idle probe and what
 * it prints, the restart verdict and the backup record. Pure: the files and the proot side live in
 * [AutoUpdate], so everything here is exercised by JVM unit tests.
 */
object AutoUpdatesCore {
    /** Intervals offered in Settings and on the web dashboard, in minutes: 30 minutes to a day. */
    val INTERVALS = listOf(30, 60, 180, 360, 720, 1440)
    const val DEFAULT_INTERVAL_MINUTES = 60

    /** Backups kept per module; an older snapshot is deleted once a newer one is written. */
    const val KEEP_BACKUPS = 2

    /** The only idle probe the catalog's `idle` field may ask for: no clients on a port. */
    const val IDLE_CONNECTIONS = "connections"

    /** Printed by the probe when Alpine has no tool to read the phone's socket table. */
    const val PROBE_NO_TOOL = "HOMEDROID_NO_SOCKET_TOOL"

    private val WHITESPACE = Regex("\\s+")

    /** How to tell that nobody is using an app; `null` in the catalog means "watch its main port". */
    data class IdleSpec(val kind: String = IDLE_CONNECTIONS, val port: Int? = null) {
        val supported get() = kind == IDLE_CONNECTIONS
    }

    enum class Probe { IDLE, BUSY, UNKNOWN }

    enum class Health { RUNNING, WAITING, FAILED }

    /** A stored snapshot: enough to say what it holds and which version it came from. */
    data class Backup(
        val appId: String,
        val name: String,
        val kind: String,
        val fromVersion: String?,
        val toVersion: String?,
        val createdAtMs: Long,
        val bytes: Long,
    )

    /** A stored interval, or the default when it isn't one this app offers. */
    fun intervalMinutes(stored: Int): Int = if (stored in INTERVALS) stored else DEFAULT_INTERVAL_MINUTES

    fun offeredInterval(minutes: Int) = minutes in INTERVALS

    /** Whether another check is due at [nowMs]; [lastRunMs] of 0 means it never ran. */
    fun due(lastRunMs: Long, nowMs: Long, intervalMinutes: Int): Boolean {
        if (intervalMinutes <= 0) return false
        if (lastRunMs <= 0L) return true
        // A phone whose clock jumped backwards checks once rather than never again.
        if (nowMs < lastRunMs) return true
        return nowMs - lastRunMs >= intervalMinutes * 60_000L
    }

    /** The port the probe watches: the catalog's choice, or the module's own port. */
    fun probePort(spec: IdleSpec?, appPort: Int): Int = spec?.port ?: appPort

    /**
     * Shell snippet for [Alpine.run]: one `netstat -tn` line per TCP socket, or [PROBE_NO_TOOL]
     * when the applet is missing or the socket table is not readable. Android 10+ denies apps
     * `/proc/net`, and busybox `netstat` still exits 0 after printing "Permission denied" and
     * its two header lines, so an unreadable table would otherwise look like an empty one —
     * the `-r` tests keep that from ever being read as "nobody is connected".
     */
    fun idleProbeScript(): String =
        "if command -v netstat >/dev/null 2>&1 && [ -r /proc/net/tcp ] && [ -r /proc/net/tcp6 ]; " +
            "then netstat -tn; else echo $PROBE_NO_TOOL; fi"

    /**
     * Established connections to [port], from `netstat -tn` output. A module listens on that port,
     * so anyone using it — from this phone, another phone or through Caddy — appears here. A
     * listening socket, a closing one, or traffic this phone opened to somewhere else does not
     * count.
     */
    fun countClients(netstatOutput: String, port: Int): Int {
        var count = 0
        for (raw in netstatOutput.lineSequence()) {
            val parts = raw.trim().split(WHITESPACE)
            if (parts.size < 5) continue
            if (!parts[0].startsWith("tcp")) continue
            if (!parts.last().equals("ESTABLISHED", ignoreCase = true)) continue
            val local = endpoint(parts[3]) ?: continue
            if (local.second == port) count++
        }
        return count
    }

    /**
     * What the probe said. Anything but a clear "nobody is connected" is [Probe.UNKNOWN]: an
     * unattended update only runs when the phone can prove the module is free.
     */
    fun parseProbe(output: String, port: Int): Probe {
        if (output.isBlank() || PROBE_NO_TOOL in output) return Probe.UNKNOWN
        if (!hasSocketTable(output)) return Probe.UNKNOWN
        return if (countClients(output, port) > 0) Probe.BUSY else Probe.IDLE
    }

    /** The socket table is only readable if netstat printed its header. */
    private fun hasSocketTable(output: String) =
        output.contains("Active Internet connections") ||
            output.lineSequence().any { it.trim().split(WHITESPACE).firstOrNull() == "Proto" }

    /** "host:port" as netstat prints it; IPv6 hosts keep their brackets. */
    private fun endpoint(field: String): Pair<String, Int>? {
        val colon = field.lastIndexOf(':')
        if (colon <= 0 || colon == field.length - 1) return null
        val port = field.substring(colon + 1).toIntOrNull() ?: return null
        if (port !in 1..65535) return null
        return field.substring(0, colon).trim('[', ']') to port
    }

    /**
     * Verdict for a module's daemons after it restarted: a service that is retrying or that is
     * missing (the supervisor dropped it) is a failure, not a slow start.
     */
    fun health(states: List<String>, expected: Int): Health {
        if (expected <= 0) return Health.FAILED
        if (states.size != expected) return Health.FAILED
        val lower = states.map { it.lowercase() }
        if (lower.any { it == "backoff" || it == "stopped" }) return Health.FAILED
        return if (lower.all { it == "running" }) Health.RUNNING else Health.WAITING
    }

    /** Folder under the app's private files holding every module snapshot. */
    const val BACKUP_DIR = "module-backups"
    const val ARCHIVE_FILE = "config.hdm"
    const val META_FILE = "meta.json"

    fun backupName(appId: String, nowMs: Long): String = "$appId-$nowMs"

    fun meta(
        appId: String,
        appName: String,
        kind: String,
        fromVersion: String?,
        toVersion: String?,
        createdAtMs: Long,
        bytes: Long,
    ): JSONObject = JSONObject()
        .put("app", appId)
        .put("name", appName)
        .put("kind", kind)
        .put("fromVersion", fromVersion ?: JSONObject.NULL)
        .put("toVersion", toVersion ?: JSONObject.NULL)
        .put("createdAt", createdAtMs)
        .put("bytes", bytes)

    /** Null when the file isn't a backup record this version understands. */
    fun parseMeta(text: String): Backup? = try {
        val o = JSONObject(text)
        val appId = o.optString("app").trim()
        if (appId.isEmpty()) {
            null
        } else {
            Backup(
                appId = appId,
                name = o.optString("name").ifEmpty { appId },
                kind = o.optString("kind"),
                fromVersion = o.optString("fromVersion").ifEmpty { null },
                toVersion = o.optString("toVersion").ifEmpty { null },
                createdAtMs = o.optLong("createdAt"),
                bytes = o.optLong("bytes"),
            )
        }
    } catch (_: Exception) {
        null
    }

    /**
     * Snapshots of [appId] to delete: every one but the newest [keep]. A name that isn't one of
     * ours is left alone, and so is a backup that never got a timestamp.
     */
    fun staleBackups(names: List<String>, appId: String, keep: Int = KEEP_BACKUPS): List<String> {
        val mine = names.mapNotNull { name ->
            val stamp = name.removePrefix("$appId-").takeIf { it != name }?.toLongOrNull()
            if (stamp == null) null else stamp to name
        }.sortedByDescending { it.first }
        return mine.drop(keep).map { it.second }
    }

    /** "12 MB", for the job log. */
    fun sizeLabel(bytes: Long): String = when {
        bytes >= 1L shl 30 -> "%.1f GB".format(bytes / 1073741824.0)
        bytes >= 1L shl 20 -> "${bytes shr 20} MB"
        bytes >= 1L shl 10 -> "${bytes shr 10} KB"
        else -> "$bytes B"
    }
}
