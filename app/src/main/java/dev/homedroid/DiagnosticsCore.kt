package dev.homedroid

/**
 * Android-free pieces of the diagnostics report: masking secrets in log lines and laying the
 * report out as plain text. The phone gathers the data ([Report]); everything the user may paste
 * into a bug report goes through [redact] first. Redaction is best effort, so the dashboard tells
 * people to read the report before sharing it.
 */
object DiagnosticsCore {
    const val MASK = "***"
    const val MAX_SERVICE_LINES = 60
    const val MAX_JOB_LINES = 100
    const val MAX_BYTES = 256 * 1024
    private const val MAX_LINE_CHARS = 1000
    private const val MAX_INPUT_CHARS = 8000

    data class Service(val name: String, val state: String, val restarts: Int, val log: List<String>)
    data class Job(val title: String?, val running: Boolean, val error: String?, val log: List<String>)
    data class Module(val id: String, val state: String, val update: String?)

    data class Report(
        val generatedAt: String,
        val appVersion: String,
        val versionCode: Long,
        val androidRelease: String,
        val sdk: Int,
        val deviceModel: String,
        val abi: String,
        val serverRunning: Boolean,
        val uptimeS: Long,
        val ramFreeMb: Long,
        val ramTotalMb: Long,
        val storageFreeMb: Long,
        val storageTotalMb: Long,
        val batteryPercent: Int,
        val charging: Boolean,
        val batteryTempC: Double,
        val services: List<Service>,
        val job: Job?,
        val modules: List<Module>,
        val solverLog: List<String> = emptyList(),
        /** Root steps noted by [RootAuditCore]; empty unless root features were used. */
        val rootLog: List<String> = emptyList(),
        /** Logs kept in memory only: the report then has no history from before the last start. */
        val memoryOnlyLogs: Boolean = false,
    )

    // ---- Redaction -----------------------------------------------------------------------

    /** Words that make a name (`api_key`, `adminToken`, `rpc-secret`) a secret's name. */
    private val SECRET_WORDS = setOf(
        "password", "passwd", "passphrase", "secret", "token", "apikey", "key", "auth", "authorization",
        "bearer", "cookie", "credential", "credentials", "psk", "signature",
    )

    /** Names that run the words together (`rpcsecret`, `accesstoken`, `privatekey`). */
    private val SECRET_SUFFIXES = listOf(
        "password", "passwd", "passphrase", "secret", "token", "apikey", "secretkey", "privatekey", "accesskey",
    )
    private val NAME_SPLIT = Regex("""[_.\-]+|(?<=[a-z0-9])(?=[A-Z])""")
    private val NAME_JOIN = Regex("""[_.\-]""")

    private const val VALUE = """"(?:[^"\\]|\\.)*"|'[^']*'|[^\s,;&)}\]"']+"""
    private val KEY_VALUE = Regex("""(?<![\w.])(["']?)([A-Za-z_][\w.-]*)\1(\s*[=:]\s*)($VALUE)""")
    private val FLAG = Regex(
        """(?i)(--(?:[a-z0-9]+-)*(?:[a-z0-9]*(?:password|passwd|secret|token|apikey)|key|auth))(\s+|=)(?!-)($VALUE)""",
    )
    private val WHOLE_LINE_HEADER = Regex("""(?i)(?<![\w.])((?:proxy-)?authorization|(?:set-)?cookie)(\s*[=:]\s*)(?!["'])(.+)$""")
    private val URL_USERINFO = Regex("""(?i)\b([a-z][a-z0-9+.-]*://)([^/\s:@]*):([^/\s@]+)@""")
    private val BEARER = Regex("""(?i)\b(bearer)\s+[A-Za-z0-9._~+/=-]{8,}""")
    private val TOKEN_SHAPES = listOf(
        Regex("""\bhd[tm]_[A-Za-z0-9_-]{20,}"""),
        Regex("""\btskey-[A-Za-z0-9_-]+"""),
        Regex("""\beyJ[A-Za-z0-9_=-]{16,}(?:\.[A-Za-z0-9_=-]+){0,2}"""),
        Regex("""\bgh[pousr]_[A-Za-z0-9]{20,}"""),
        Regex("""\bgithub_pat_[A-Za-z0-9_]{20,}"""),
        Regex("""\bsk-[A-Za-z0-9_-]{20,}"""),
        Regex("""\bAKIA[0-9A-Z]{16}\b"""),
    )

    // Lines our own launchers print for the module cards.
    /** "Mail admin login: admin / pass", "AdGuard Home login: admin / pass", "Syncthing login: ...". */
    private val LOGIN_PAIR = Regex("""(?i)(\blogin:\s*\S+\s*/\s*).+$""")

    /** qBittorrent: "A temporary password is provided for this session: abc". */
    private val TEMP_PASSWORD = Regex("""(?i)(temporary password[^\n:]*:\s*)\S+""")

    /** Media stack key list: "Prowlarr: <api key>". */
    private val ARR_KEY = Regex("""(?i)\b(prowlarr|radarr|sonarr|lidarr|readarr|bazarr|seerr):\s*[0-9A-Za-z+/=_-]{20,}""")
    private val PRIVATE_KEY = Regex("""-----BEGIN [A-Z ]*PRIVATE KEY-----.*""")

    // Identifiers: what ties a report to a person, a network or a device.
    const val IP = "[ip]"
    const val EMAIL = "[email]"
    const val ID = "[id]"
    private val EMAIL_ADDRESS = Regex("""(?i)\b[a-z0-9._%+-]+@[a-z0-9-]+(?:\.[a-z0-9-]+)*\.[a-z]{2,}\b""")
    // "-" comes first in [-:] because Android's ICU engine reads "[:" as the start of a [:property:] set.
    private val MAC = Regex("""(?i)(?<![\w:])(?:[0-9a-f]{2}[-:]){5}[0-9a-f]{2}(?![\w:])""")
    private val UUID = Regex("""(?i)\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\b""")
    /** Tailscale node, disco and machine keys, stable node ids, and MagicDNS names (which carry the tailnet name). */
    private val TAILSCALE_KEY = Regex("""(?i)\b(nodekey|discokey|machinekey|nlpub|privkey|mkey|dkey|nkey):\[?[0-9a-z]+]?""")
    private val TAILSCALE_NODE_ID = Regex("""\bn[A-Za-z0-9]{5,}CNTRL\b""")
    private val TAILNET_NAME = Regex("""(?i)\b(?:[a-z0-9-]+\.)+ts\.net\b""")
    private val IPV4 = Regex("""(?<![\w.])(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})(?![\w]|\.\d)""")
    private val IPV6 = Regex("""(?<![\w:.])[0-9A-Fa-f]{0,4}(?::[0-9A-Fa-f]{0,4}){2,7}(?![\w:])""")

    /** Private, loopback, link-local and multicast IPv4 addresses say nothing about who you are; the rest are masked. */
    private fun localIpv4(o: List<Int>) = o[0] == 0 || o[0] == 10 || o[0] == 127 || (o[0] == 169 && o[1] == 254) ||
        (o[0] == 172 && o[1] in 16..31) || (o[0] == 192 && o[1] == 168) || o[0] >= 224

    private fun ipv6(candidate: String): Boolean {
        val groups = candidate.split(":")
        if (groups.any { it.length > 4 } || groups.all { it.isEmpty() }) return false
        return candidate.contains("::") || groups.size == 8
    }

    /** [line] with public and tailnet IP addresses, emails, MAC addresses, UUIDs and Tailscale node identities masked. */
    fun redactIdentifiers(line: String): String {
        var s = EMAIL_ADDRESS.replace(line, EMAIL)
        s = TAILSCALE_KEY.replace(s) { "${it.groupValues[1]}:$ID" }
        s = TAILSCALE_NODE_ID.replace(s, ID)
        s = TAILNET_NAME.replace(s, "[tailnet host]")
        s = UUID.replace(s, ID)
        s = MAC.replace(s, "[mac]")
        s = IPV4.replace(s) { m ->
            val octets = m.groupValues.drop(1).map { it.toInt() }
            if (octets.any { it > 255 } || localIpv4(octets)) m.value else IP
        }
        s = IPV6.replace(s) { m -> if (ipv6(m.value) && m.value != "::1" && m.value != "::") IP else m.value }
        return s
    }

    private fun secretName(name: String): Boolean {
        if (name.split(NAME_SPLIT).any { it.lowercase() in SECRET_WORDS }) return true
        val joined = NAME_JOIN.replace(name, "").lowercase()
        return SECRET_SUFFIXES.any { joined.endsWith(it) }
    }

    /** [line] with passwords, keys, tokens and credentials in URLs replaced by `***`, and identifiers by [redactIdentifiers]; the rest is kept. */
    fun redact(line: String): String {
        var s = if (line.length > MAX_INPUT_CHARS) line.substring(0, MAX_INPUT_CHARS) else line
        s = PRIVATE_KEY.replace(s, "[private key removed]")
        s = URL_USERINFO.replace(s) { "${it.groupValues[1]}${it.groupValues[2]}:$MASK@" }
        for (shape in TOKEN_SHAPES) s = shape.replace(s, MASK)
        s = BEARER.replace(s) { "${it.groupValues[1]} $MASK" }
        s = LOGIN_PAIR.replace(s) { it.groupValues[1] + MASK }
        s = TEMP_PASSWORD.replace(s) { it.groupValues[1] + MASK }
        s = ARR_KEY.replace(s) { "${it.groupValues[1]}: $MASK" }
        s = WHOLE_LINE_HEADER.replace(s) { it.groupValues[1] + it.groupValues[2] + MASK }
        s = FLAG.replace(s) { it.groupValues[1] + it.groupValues[2] + masked(it.groupValues[3]) }
        return redactIdentifiers(maskKeyValues(s))
    }

    /** Masks the value of every `name=value` / `name: value` whose name is a secret's; a plain name's value is still searched. */
    private fun maskKeyValues(s: String): String {
        val sb = StringBuilder()
        var copied = 0
        var m = KEY_VALUE.find(s)
        while (m != null) {
            val value = m.groups[4]!!
            if (secretName(m.groupValues[2])) {
                sb.append(s, copied, value.range.first).append(masked(value.value))
                copied = value.range.last + 1
                m = KEY_VALUE.find(s, copied)
            } else {
                m = KEY_VALUE.find(s, value.range.first)
            }
        }
        return sb.append(s, copied, s.length).toString()
    }

    private fun masked(value: String) = if (value.isNotEmpty() && value[0] in "\"'") "${value[0]}$MASK${value[0]}" else MASK

    /** Like [redact] for a whole log: also hides the body of a multi-line private key. */
    fun redactAll(lines: List<String>): List<String> {
        var inKey = false
        return lines.map { line ->
            when {
                inKey -> { if (line.contains("-----END")) inKey = false; MASK }
                PRIVATE_KEY.containsMatchIn(line) -> { inKey = !line.contains("-----END"); redact(line) }
                else -> redact(line)
            }
        }
    }

    // ---- Formatting ----------------------------------------------------------------------

    private val ANSI = Regex("""\u001B\[[0-9;?]*[ -/]*[@-~]""")
    private val CONTROL = Regex("""[\u0000-\u0008\u000B-\u001F\u007F]""")

    private fun clean(line: String): String {
        val s = CONTROL.replace(ANSI.replace(line, ""), "")
        return if (s.length > MAX_LINE_CHARS) s.take(MAX_LINE_CHARS) + " [line truncated]" else s
    }

    /** Redacted, cleaned last [max] lines, with a marker first when earlier ones were dropped. */
    private fun tail(lines: List<String>, max: Int): List<String> {
        val kept = redactAll(lines).takeLast(max).map(::clean)
        val dropped = lines.size - kept.size
        return (if (dropped > 0) listOf("[truncated: $dropped earlier lines omitted]") else emptyList()) +
            kept.ifEmpty { listOf("(no output)") }
    }

    private fun field(value: String) = clean(redact(value))

    fun duration(seconds: Long): String {
        val s = seconds.coerceAtLeast(0)
        val d = s / 86400
        val h = s % 86400 / 3600
        val m = s % 3600 / 60
        return if (d > 0) "${d}d ${h}h ${m}m" else if (h > 0) "${h}h ${m}m" else "${m}m"
    }

    /** A file-name safe form of [stamp] (like 20261210-134501) for the download. */
    fun fileName(stamp: String) =
        "homedroid-diagnostics-${stamp.filter { (it in 'a'..'z') || (it in 'A'..'Z') || (it in '0'..'9') || it == '-' }.take(32)}.txt"

    /** The report as plain text, at most [maxBytes] of UTF-8. Every log line is redacted. */
    fun format(report: Report, maxBytes: Int = MAX_BYTES): String {
        val out = ArrayList<String>()
        fun section(title: String) {
            if (out.isNotEmpty()) out.add("")
            out.add("== $title ==")
        }
        out.add("Homedroid diagnostics")
        out.add("Generated: ${field(report.generatedAt)}")
        out.add("Passwords, keys, tokens, public IP addresses, emails and device IDs are removed from the logs. Read the report before you share it.")
        section("App")
        out.add("Version: ${field(report.appVersion)} (${report.versionCode})")
        section("Device")
        out.add("Model: ${field(report.deviceModel)}")
        out.add("Android: ${field(report.androidRelease)} (SDK ${report.sdk})")
        out.add("ABI: ${field(report.abi)}")
        out.add("RAM: ${report.ramFreeMb} MB free of ${report.ramTotalMb} MB")
        out.add("Storage: ${report.storageFreeMb} MB free of ${report.storageTotalMb} MB")
        val temp = "%.1f".format(java.util.Locale.US, report.batteryTempC)
        out.add("Battery: ${report.batteryPercent}%, ${if (report.charging) "charging" else "not charging"}, $temp C")
        section("Server")
        out.add("Running: ${if (report.serverRunning) "yes" else "no"}")
        out.add("Uptime: ${duration(report.uptimeS)}")
        out.add("Logs: ${if (report.memoryOnlyLogs) "memory only" else "saved to storage"}")
        section("Modules")
        if (report.modules.isEmpty()) out.add("(none installed)")
        for (m in report.modules) {
            out.add("${field(m.id)}: ${field(m.state)}${m.update?.let { ", update: ${field(it)}" }.orEmpty()}")
        }
        section("Job")
        val job = report.job
        if (job == null) out.add("(none)") else {
            out.add("Title: ${job.title?.let(::field) ?: "(none)"}")
            out.add("Running: ${if (job.running) "yes" else "no"}")
            out.add("Error: ${job.error?.let(::field) ?: "(none)"}")
            out.add("Log:")
            tail(job.log, MAX_JOB_LINES).mapTo(out) { "  $it" }
        }
        section("Services")
        if (report.services.isEmpty()) out.add("(none running)")
        for (svc in report.services) {
            out.add("-- ${field(svc.name)}: ${field(svc.state)}, ${svc.restarts} restarts --")
            tail(svc.log, MAX_SERVICE_LINES).mapTo(out) { "  $it" }
        }
        section("Cloudflare solver log")
        tail(report.solverLog, MAX_SERVICE_LINES).mapTo(out) { "  $it" }
        if (report.rootLog.isNotEmpty()) {
            section("Root steps")
            tail(report.rootLog, MAX_SERVICE_LINES).mapTo(out) { "  $it" }
        }
        return capBytes(out, maxBytes)
    }

    private fun capBytes(lines: List<String>, maxBytes: Int): String {
        val sizes = lines.map { it.toByteArray().size + 1 }
        if (sizes.sum() <= maxBytes) return lines.joinToString("\n", postfix = "\n")
        val marker = "[truncated: the report is limited to ${maxBytes / 1024} KB]"
        val budget = maxBytes - marker.toByteArray().size - 1
        var used = 0
        val sb = StringBuilder()
        for ((i, line) in lines.withIndex()) {
            if (used + sizes[i] > budget) break
            sb.append(line).append('\n')
            used += sizes[i]
        }
        return sb.append(marker).append('\n').toString()
    }
}
