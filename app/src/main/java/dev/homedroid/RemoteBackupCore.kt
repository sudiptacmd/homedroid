package dev.homedroid

import org.json.JSONObject
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.StringReader
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Pure configuration, validation, WebDAV XML parsing, SFTP output/quoting helpers, and remote
 * retention logic for offsite module backups. Zero Android imports and never holds raw secrets
 * (passwords, private keys, and passphrases live exclusively in [SecretStore]).
 */
object RemoteBackupCore {
    enum class RemoteKind(val id: String) {
        NONE("none"),
        WEBDAV("webdav"),
        SFTP("sftp");

        companion object {
            fun from(raw: String?): RemoteKind? = values().firstOrNull { it.id == raw?.trim()?.lowercase() }
        }
    }

    enum class SftpAuthMode(val id: String) {
        PASSWORD("password"),
        KEY("key");

        companion object {
            fun from(raw: String?): SftpAuthMode? = values().firstOrNull { it.id == raw?.trim()?.lowercase() }
        }
    }

    data class RemoteConfig(
        val kind: RemoteKind = RemoteKind.NONE,
        val webdavUrl: String = "",
        val webdavUser: String = "",
        val webdavPath: String = "",
        val sftpHost: String = "",
        val sftpPort: Int = DEFAULT_SFTP_PORT,
        val sftpUser: String = "",
        val sftpPath: String = "",
        val sftpAuthMode: SftpAuthMode = SftpAuthMode.PASSWORD,
        val sftpHostKeyFingerprint: String = "",
        val encrypt: Boolean = false,
        val keepLocal: Boolean = true,
        val wifiOnly: Boolean = false,
        val chargingOnly: Boolean = false,
    ) {
        /** Serializes non-secret settings for `backups.json` and the dashboard API. */
        fun toJson(): JSONObject = JSONObject()
            .put("kind", kind.id)
            .put("webdavUrl", webdavUrl)
            .put("webdavUser", webdavUser)
            .put("webdavPath", webdavPath)
            .put("sftpHost", sftpHost)
            .put("sftpPort", sftpPort)
            .put("sftpUser", sftpUser)
            .put("sftpPath", sftpPath)
            .put("sftpAuthMode", sftpAuthMode.id)
            .put("sftpHostKeyFingerprint", sftpHostKeyFingerprint)
            .put("encrypt", encrypt)
            .put("keepLocal", keepLocal)
            .put("wifiOnly", wifiOnly)
            .put("chargingOnly", chargingOnly)
    }

    data class RemoteFile(
        val name: String,
        val path: String,
        val bytes: Long,
        val modifiedMs: Long,
        val isDir: Boolean,
    )

    const val DEFAULT_SFTP_PORT = 22
    const val MAX_URL_LENGTH = 512
    const val MAX_PATH_LENGTH = 512
    const val MAX_USER_LENGTH = 256

    private val HOSTNAME_RE = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,252}")
    private val IPV6_RE = Regex("[0-9a-fA-F:]{2,45}")
    private val SFTP_USER_RE = Regex("[A-Za-z0-9._][A-Za-z0-9._-]{0,63}")
    private val FINGERPRINT_RE = Regex("SHA256:[A-Za-z0-9+/]{43}=?")
    private val DOCTYPE_OR_ENTITY_RE = Regex("<!\\s*(DOCTYPE|ENTITY)\\b", RegexOption.IGNORE_CASE)
    private val SFTP_LS_RE = Regex("^([dlcbps-])\\S+\\s+\\d+\\s+\\S+\\s+\\S+\\s+(\\d+)\\s+(?:[A-Z][a-z]{2}\\s+\\d{1,2}\\s+(?:\\d{2}:\\d{2}|\\d{4})|\\S+)\\s+(.+)$")

    private fun hasControlChars(s: String): Boolean = s.any { it.code < 0x20 || it.code == 0x7F }

    private fun <T> ok(value: T) = kotlin.Result.success(value)
    private fun <T> fail(message: String) = kotlin.Result.failure<T>(IllegalArgumentException(message))

    // --- validation -------------------------------------------------------------------------

    fun validateWebdavUrl(raw: String, required: Boolean): kotlin.Result<String> {
        if (hasControlChars(raw)) return fail("WebDAV URL contains invalid characters")
        val s = raw.trim()
        if (s.isEmpty()) return if (required) fail("Enter a WebDAV URL") else ok("")
        if (s.length > MAX_URL_LENGTH) return fail("WebDAV URL is too long")
        val uri = try { URI(s) } catch (_: Exception) { return fail("Enter a valid WebDAV URL (http:// or https://)") }
        val scheme = uri.scheme?.lowercase() ?: return fail("WebDAV URL must start with http:// or https://")
        if (scheme != "http" && scheme != "https") return fail("WebDAV URL must start with http:// or https://")
        if (uri.host.isNullOrBlank()) return fail("WebDAV URL is missing a host name")
        if (uri.rawUserInfo != null) return fail("Put the WebDAV username and password in the fields below, not in the URL")
        if (uri.rawQuery != null || uri.rawFragment != null) return fail("WebDAV URL cannot contain a query string or fragment")
        val port = uri.port
        if (port != -1 && port !in 1..65535) return fail("WebDAV port must be between 1 and 65535")
        val rawPath = (uri.rawPath ?: "").trimEnd('/')
        val decodedPath = try {
            URLDecoder.decode(rawPath.replace("+", "%2B"), Charsets.UTF_8.name())
        } catch (_: Exception) {
            return fail("WebDAV URL path contains invalid encoding")
        }
        if (hasControlChars(decodedPath) || '\\' in decodedPath) return fail("WebDAV URL path contains invalid characters")
        if (decodedPath.split('/').any { it == ".." || it == "." }) return fail("WebDAV URL path cannot contain '..'")
        val normalized = buildString {
            append(scheme).append("://")
            val host = uri.host
            append(if (':' in host && !host.startsWith("[")) "[$host]" else host)
            if (port != -1) append(':').append(port)
            append(rawPath)
        }
        return ok(normalized)
    }

    fun validateWebdavUser(raw: String): kotlin.Result<String> {
        if (hasControlChars(raw)) return fail("WebDAV username contains invalid characters")
        val s = raw.trim()
        if (s.isEmpty()) return ok("")
        if (':' in s) return fail("WebDAV username cannot contain ':'")
        if (s.length > MAX_USER_LENGTH) return fail("WebDAV username is too long")
        return ok(s)
    }

    fun validateRemotePath(raw: String, label: String = "Remote folder"): kotlin.Result<String> {
        if (hasControlChars(raw)) return fail("$label contains invalid characters")
        val s = raw.trim()
        if (s.isEmpty()) return ok("")
        if (s.length > MAX_PATH_LENGTH) return fail("$label is too long")
        if ('\\' in s) return fail("$label cannot contain backslashes")
        if (s.startsWith("-")) return fail("$label cannot start with '-'")
        val leadingSlash = s.startsWith("/")
        val parts = s.split('/').filter { it.isNotEmpty() }
        for (part in parts) {
            if (part == "." || part == "..") return fail("$label cannot contain '.' or '..'")
            if (part.startsWith("-")) return fail("$label segment cannot start with '-'")
        }
        val joined = parts.joinToString("/")
        return ok(if (leadingSlash && joined.isNotEmpty()) "/$joined" else joined)
    }

    fun validateSftpHost(raw: String, required: Boolean): kotlin.Result<String> {
        if (hasControlChars(raw)) return fail("Enter a valid SFTP host name or IP address")
        val s = raw.trim().removePrefix("[").removeSuffix("]")
        if (s.isEmpty()) return if (required) fail("Enter an SFTP host name or IP address") else ok("")
        if (s.startsWith("-") || s.any { it.isWhitespace() }) {
            return fail("Enter a valid SFTP host name or IP address")
        }
        if (s.contains("..")) return fail("Enter a valid SFTP host name or IP address")
        val valid = HOSTNAME_RE.matches(s) || (':' in s && IPV6_RE.matches(s))
        if (!valid) return fail("Enter a valid SFTP host name or IP address")
        return ok(s)
    }

    fun validateSftpUser(raw: String, required: Boolean): kotlin.Result<String> {
        if (hasControlChars(raw)) return fail("Enter a valid SFTP username")
        val s = raw.trim()
        if (s.isEmpty()) return if (required) fail("Enter an SFTP username") else ok("")
        if (!SFTP_USER_RE.matches(s)) return fail("Enter a valid SFTP username")
        return ok(s)
    }

    fun validateFingerprint(raw: String): kotlin.Result<String> {
        if (hasControlChars(raw)) return fail("Host key fingerprint must look like SHA256:<base64>")
        val s = raw.trim()
        if (s.isEmpty()) return ok("")
        if (!FINGERPRINT_RE.matches(s)) {
            return fail("Host key fingerprint must look like SHA256:<base64>")
        }
        return ok(s)
    }

    fun validateConfig(cfg: RemoteConfig): kotlin.Result<RemoteConfig> {
        val needDav = cfg.kind == RemoteKind.WEBDAV
        val needSftp = cfg.kind == RemoteKind.SFTP
        val davUrl = validateWebdavUrl(cfg.webdavUrl, needDav).getOrElse { return kotlin.Result.failure(it) }
        val davUser = validateWebdavUser(cfg.webdavUser).getOrElse { return kotlin.Result.failure(it) }
        val davPath = validateRemotePath(cfg.webdavPath, "WebDAV folder").getOrElse { return kotlin.Result.failure(it) }
        val sftpHost = validateSftpHost(cfg.sftpHost, needSftp).getOrElse { return kotlin.Result.failure(it) }
        if (cfg.sftpPort !in 1..65535) return fail("SFTP port must be between 1 and 65535")
        val sftpUser = validateSftpUser(cfg.sftpUser, needSftp).getOrElse { return kotlin.Result.failure(it) }
        val sftpPath = validateRemotePath(cfg.sftpPath, "SFTP folder").getOrElse { return kotlin.Result.failure(it) }
        val fp = validateFingerprint(cfg.sftpHostKeyFingerprint).getOrElse { return kotlin.Result.failure(it) }
        if (!cfg.keepLocal && cfg.kind == RemoteKind.NONE) {
            return fail("Configure an offsite destination before turning off local copies")
        }
        return ok(
            cfg.copy(
                webdavUrl = davUrl,
                webdavUser = davUser,
                webdavPath = davPath,
                sftpHost = sftpHost,
                sftpUser = sftpUser,
                sftpPath = sftpPath,
                sftpHostKeyFingerprint = fp,
            )
        )
    }

    fun parseConfig(o: JSONObject?): kotlin.Result<RemoteConfig> {
        if (o == null) return ok(RemoteConfig())
        val kind = RemoteKind.from(o.optString("kind", "none"))
            ?: return fail("Choose local only, WebDAV, or SFTP")
        val authMode = SftpAuthMode.from(o.optString("sftpAuthMode", "password"))
            ?: return fail("Choose password or SSH key authentication")
        val rawPort = o.opt("sftpPort")
        val port = when (rawPort) {
            null, JSONObject.NULL -> DEFAULT_SFTP_PORT
            is Number -> {
                val d = rawPort.toDouble()
                if (d != d.toInt().toDouble()) return fail("SFTP port must be between 1 and 65535")
                d.toInt()
            }
            is String -> if (rawPort.isBlank()) DEFAULT_SFTP_PORT else rawPort.trim().toIntOrNull()
                ?: return fail("SFTP port must be between 1 and 65535")
            else -> return fail("SFTP port must be between 1 and 65535")
        }
        return validateConfig(
            RemoteConfig(
                kind = kind,
                webdavUrl = o.optString("webdavUrl"),
                webdavUser = o.optString("webdavUser"),
                webdavPath = o.optString("webdavPath"),
                sftpHost = o.optString("sftpHost"),
                sftpPort = port,
                sftpUser = o.optString("sftpUser"),
                sftpPath = o.optString("sftpPath"),
                sftpAuthMode = authMode,
                sftpHostKeyFingerprint = o.optString("sftpHostKeyFingerprint"),
                encrypt = o.optBoolean("encrypt", false),
                keepLocal = if (o.has("keepLocal")) o.optBoolean("keepLocal", true) else true,
                wifiOnly = o.optBoolean("wifiOnly", false),
                chargingOnly = o.optBoolean("chargingOnly", false),
            )
        )
    }

    // --- secret origin scoping --------------------------------------------------------------

    /** Origin (`scheme://host:port`) used to detect when a WebDAV server changed and clear old credentials. */
    fun webdavOrigin(url: String): String {
        if (url.isBlank()) return ""
        return try {
            val u = URI(url)
            val scheme = u.scheme?.lowercase().orEmpty()
            val host = u.host?.lowercase().orEmpty()
            val port = if (u.port != -1) u.port else if (scheme == "https") 443 else 80
            "$scheme://$host:$port"
        } catch (_: Exception) {
            ""
        }
    }

    /** Server identity (`host:port:user`) used to detect when SFTP credentials no longer apply. */
    fun sftpIdentity(cfg: RemoteConfig): String =
        if (cfg.sftpHost.isBlank()) "" else "${cfg.sftpHost.lowercase()}:${cfg.sftpPort}:${cfg.sftpUser}"

    /** Server host+port identity (`host:port`) used to detect when a pinned SSH host key no longer applies. */
    fun sftpServer(cfg: RemoteConfig): String =
        if (cfg.sftpHost.isBlank()) "" else "${cfg.sftpHost.lowercase()}:${cfg.sftpPort}"

    // --- paths & URL encoding ---------------------------------------------------------------

    /** Encodes each path segment for HTTP/WebDAV (using `%20`, never `+`), preserving `/` separators. */
    fun encodePathSegments(path: String): String =
        path.split('/')
            .filter { it.isNotEmpty() }
            .joinToString("/") { seg ->
                URLEncoder.encode(seg, Charsets.UTF_8.name())
                    .replace("+", "%20")
                    .replace("%7E", "~")
            }

    /** Joins non-empty path segments cleanly without introducing traversal segments. */
    fun joinPath(vararg parts: String): String {
        val leadingSlash = parts.firstOrNull { it.isNotEmpty() }?.startsWith("/") == true
        val clean = parts.flatMap { it.split('/') }.filter { it.isNotEmpty() }
        val joined = clean.joinToString("/")
        return if (leadingSlash && joined.isNotEmpty()) "/$joined" else joined
    }

    /** `<basePath>/Homedroid backups/<module>` for a validated [module] ID. */
    fun remoteModuleDir(basePath: String, module: String): String {
        require(BackupsCore.validModuleId(module)) { "Invalid module id: $module" }
        return joinPath(basePath, BackupsCore.FOLDER, module)
    }

    /** `<basePath>/Homedroid backups/<module>/<fileName>` for a validated [module] ID and bare filename. */
    fun remoteFilePath(basePath: String, module: String, fileName: String): String {
        require(fileName.isNotEmpty() && '/' !in fileName && '\\' !in fileName && '\u0000' !in fileName && fileName != "." && fileName != "..") {
            "Invalid backup filename"
        }
        return joinPath(remoteModuleDir(basePath, module), fileName)
    }

    // --- WebDAV PROPFIND XML parsing (XXE-hardened) -----------------------------------------

    /**
     * Parses a WebDAV `PROPFIND` multistatus XML body into [RemoteFile] entries.
     * Rejects `DOCTYPE` / external entities to prevent XXE attacks.
     * Skips the entry matching [requestPath] itself (the collection being listed).
     */
    fun parsePropfind(xml: String, requestPath: String = ""): List<RemoteFile> {
        if (xml.isBlank()) return emptyList()
        if (DOCTYPE_OR_ENTITY_RE.containsMatchIn(xml)) {
            throw IllegalArgumentException("WebDAV XML response contained a disallowed DTD or entity declaration")
        }
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            try { isExpandEntityReferences = false } catch (_: UnsupportedOperationException) {}
            // Android's Expat/Harmony DocumentBuilderFactory throws UnsupportedOperationException on setXIncludeAware.
            try { isXIncludeAware = false } catch (_: UnsupportedOperationException) {}
            try { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) } catch (_: Exception) {}
            try { setFeature("http://xml.org/sax/features/external-general-entities", false) } catch (_: Exception) {}
            try { setFeature("http://xml.org/sax/features/external-parameter-entities", false) } catch (_: Exception) {}
            try { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) } catch (_: Exception) {}
        }
        val doc = factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
        val normReq = decodeHrefPath(requestPath)?.let(::normalizeDecodedPath).orEmpty()
        val responses = doc.getElementsByTagNameNS("*", "response")
        val out = mutableListOf<RemoteFile>()
        for (i in 0 until responses.length) {
            val el = responses.item(i) as? Element ?: continue
            val hrefRaw = childText(el, "href") ?: continue
            val decodedPath = decodeHrefPath(hrefRaw) ?: continue
            val normPath = normalizeDecodedPath(decodedPath)
            if (normReq.isNotEmpty() && normPath == normReq) continue
            val isDir = decodedPath.endsWith("/") || hasCollection(el)
            val name = normPath.substringAfterLast('/')
            if (name.isEmpty() || name == "." || name == "..") continue
            val bytes = childText(el, "getcontentlength")?.trim()?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            val modMs = childText(el, "getlastmodified")?.trim()?.let(::parseHttpDate) ?: 0L
            out += RemoteFile(name = name, path = normPath, bytes = bytes, modifiedMs = modMs, isDir = isDir)
        }
        return out
    }

    private fun childText(parent: Element, localName: String): String? {
        val list = parent.getElementsByTagNameNS("*", localName)
        if (list.length == 0) return null
        return list.item(0)?.textContent
    }

    private fun hasCollection(responseEl: Element): Boolean {
        val types = responseEl.getElementsByTagNameNS("*", "resourcetype")
        for (i in 0 until types.length) {
            val rt = types.item(i) as? Element ?: continue
            if (rt.getElementsByTagNameNS("*", "collection").length > 0) return true
        }
        return false
    }

    private fun decodeHrefPath(href: String): String? {
        val trimmed = href.trim()
        if (trimmed.isEmpty()) return null
        val pathPart = try {
            if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
                URI(trimmed).rawPath ?: ""
            } else {
                trimmed.substringBefore('?').substringBefore('#')
            }
        } catch (_: Exception) {
            return null
        }
        return try {
            URLDecoder.decode(pathPart.replace("+", "%2B"), Charsets.UTF_8.name())
        } catch (_: Exception) {
            null
        }
    }

    private fun normalizeDecodedPath(path: String): String =
        path.trim().replace('\\', '/').trimEnd('/')

    private fun parseHttpDate(value: String): Long = try {
        ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
    } catch (_: Exception) {
        0L
    }

    // --- SFTP helpers -----------------------------------------------------------------------

    /** Quotes an argument safely for OpenSSH `sftp -b` batch scripts (escapes `\`, `"`, and globs). */
    fun sftpQuote(arg: String): String {
        val sb = StringBuilder(arg.length + 2)
        sb.append('"')
        for (ch in arg) {
            if (ch == '\\' || ch == '"' || ch == '*' || ch == '?' || ch == '[' || ch == ']') sb.append('\\')
            sb.append(ch)
        }
        sb.append('"')
        return sb.toString()
    }

    /** Parses `ls -l` output from OpenSSH `sftp` into [RemoteFile] entries. */
    fun parseSftpLs(output: String, dirPath: String): List<RemoteFile> {
        val out = mutableListOf<RemoteFile>()
        for (rawLine in output.lineSequence()) {
            val line = rawLine.trimEnd('\r')
            if (line.isBlank() || line.startsWith("sftp>") || line.startsWith("Changing to:") || line.startsWith("Connected to")) continue
            val m = SFTP_LS_RE.matchEntire(line) ?: continue
            val kind = m.groupValues[1]
            val bytes = m.groupValues[2].toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            val name = m.groupValues[3].trim()
            if (name.isEmpty() || name == "." || name == ".." || '/' in name || '\\' in name) continue
            out += RemoteFile(
                name = name,
                path = joinPath(dirPath, name),
                bytes = bytes,
                modifiedMs = 0L,
                isDir = kind == "d",
            )
        }
        return out
    }

    /** Computes OpenSSH `SHA256:<base64>` fingerprint from a `known_hosts` / `ssh-keyscan` line. */
    fun sshFingerprint(line: String): String? {
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("#")) return null
        val fields = trimmed.split(Regex("\\s+"))
        if (fields.size < 3) return null
        val keyBytes = try {
            Base64.getDecoder().decode(fields[2])
        } catch (_: Exception) {
            return null
        }
        if (keyBytes.isEmpty()) return null
        val digest = MessageDigest.getInstance("SHA-256").digest(keyBytes)
        return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(digest)
    }

    /** Extracts valid `(rawLine, fingerprint)` pairs from `ssh-keyscan` output. */
    fun parseKeyscanLines(output: String): List<Pair<String, String>> =
        output.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .mapNotNull { line -> sshFingerprint(line)?.let { line to it } }
            .toList()

    // --- remote retention & listing ---------------------------------------------------------

    /**
     * Lists Homedroid's own backups and pre-restore archives for [module] from [files], newest first.
     * Foreign files and directories are ignored.
     */
    fun listRemoteModuleBackups(files: List<RemoteFile>, module: String): List<BackupsCore.Entry> {
        if (!BackupsCore.validModuleId(module)) return emptyList()
        return files.mapNotNull { f ->
            if (f.isDir) return@mapNotNull null
            BackupsCore.parseName(f.name, module)?.let { at ->
                BackupsCore.Entry(f.name, at, f.bytes, false, BackupsCore.isEncryptedName(f.name))
            } ?: BackupsCore.parsePreRestore(f.name, module)?.let { at ->
                BackupsCore.Entry(f.name, at, f.bytes, true, BackupsCore.isEncryptedName(f.name))
            }
        }.sortedWith(compareByDescending<BackupsCore.Entry> { it.time }.thenByDescending { it.name })
    }

    /**
     * Remote files for [module] that retention may delete: unfinished `.partial` files and regular
     * `.hdmove`/`.hdmove.enc` backups beyond the newest [keep] (by timestamp in the filename).
     * Never returns `.pre-restore.*`, directories, or foreign files.
     */
    fun remoteDeletable(files: List<RemoteFile>, module: String, keep: Int): List<RemoteFile> {
        if (!BackupsCore.validModuleId(module)) return emptyList()
        val regular = files.filterNot { it.isDir }
        val finished = regular.mapNotNull { f ->
            BackupsCore.parseName(f.name, module)?.let { it to f }
        }.sortedWith(compareByDescending<Pair<Instant, RemoteFile>> { it.first }.thenByDescending { it.second.name })
        val partials = regular.filter { BackupsCore.isPartial(it.name, module) }
        return partials + finished.drop(keep.coerceAtLeast(BackupsCore.MIN_KEEP)).map { it.second }
    }

    /** Returns a human-readable reason when a scheduled backup must wait, or null when allowed. */
    fun constraintReason(wifiOnly: Boolean, chargingOnly: Boolean, onWifi: Boolean, charging: Boolean): String? = when {
        wifiOnly && !onWifi -> "Waiting for Wi-Fi"
        chargingOnly && !charging -> "Waiting for charger"
        else -> null
    }
}
