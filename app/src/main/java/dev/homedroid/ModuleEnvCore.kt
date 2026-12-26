package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure declarative catalog environment/secret-field driver (no Android imports).
 * Apps in assets/apps.json declare optional `envFields`; configured values are stored via
 * [Config] (secrets encrypted with [SecretStore]) and merged deterministically into [Spec.env].
 * Values are never emitted in API responses, error messages, or logs.
 */
object ModuleEnvCore {
    const val MAX_FIELDS = 32
    const val MAX_VALUE_LEN = 4096
    const val MAX_LABEL_LEN = 80
    const val MAX_HINT_LEN = 240
    const val MAX_URL_LEN = 256

    private val APP_ID_RE = Regex("^[a-z0-9][a-z0-9_-]{0,63}$")
    private val KEY_RE = Regex("^[A-Z_][A-Z0-9_]{0,127}$")

    private val RESERVED_KEYS = setOf(
        "PATH", "HOME", "SHELL", "USER", "LOGNAME", "PWD", "OLDPWD",
        "TMPDIR", "TEMP", "TMP", "IFS", "ENV", "BASH_ENV", "CDPATH",
        "GLOBIGNORE", "PROMPT_COMMAND", "PS1", "PS2", "PS4",
        "HOSTALIASES", "LOCALDOMAIN", "RES_OPTIONS", "RESOLV_HOST_CONF",
        "GCONV_PATH", "LOCPATH", "NLSPATH",
        "PYTHONPATH", "PYTHONHOME", "PYTHONSTARTUP",
        "NODE_OPTIONS", "NODE_PATH", "RUBYOPT", "RUBYLIB", "PERL5OPT", "PERL5LIB",
        "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS",
        "OPENSSL_CONF", "OPENSSL_ENGINES", "SSL_CERT_FILE", "SSL_CERT_DIR",
        "GIT_SSH", "GIT_SSH_COMMAND", "GIT_ASKPASS", "GIT_EXEC_PATH",
        "MALLOC_OPTIONS", "MALLOC_CONF",
        "TERM", "TZ", "LANG",
        "HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY", "NO_PROXY", "FTP_PROXY",
    )

    private val RESERVED_PREFIXES = listOf(
        "LD_", "DYLD_", "PROOT_", "HOMEDROID_", "LC_", "GLIBC_",
    )

    data class EnvField(
        val key: String,
        val label: String,
        val secret: Boolean = false,
        val hint: String? = null,
        val url: String? = null,
        val services: List<String> = emptyList(),
    )

    data class UpdatePlan(
        val toSet: Map<String, String>,
        val toClear: Set<String>,
    )

    fun isValidKey(key: String): Boolean =
        KEY_RE.matches(key) &&
            key !in RESERVED_KEYS &&
            RESERVED_PREFIXES.none { key.startsWith(it) }

    fun storageKey(appId: String, envKey: String): String {
        require(APP_ID_RE.matches(appId)) { "Invalid module id" }
        require(isValidKey(envKey)) { "Invalid environment variable name" }
        return "mod_env.$appId.$envKey"
    }

    /** Parses and validates `envFields` from a catalog app JSON object. */
    fun parseFields(
        arr: JSONArray?,
        serviceNames: Set<String> = emptySet(),
        appId: String = "",
    ): List<EnvField> {
        if (arr == null) return emptyList()
        val prefix = if (appId.isNotEmpty()) "$appId: " else ""
        require(arr.length() <= MAX_FIELDS) { "${prefix}too many envFields (max $MAX_FIELDS)" }
        val seen = HashSet<String>()
        return (0 until arr.length()).map { i ->
            val o = arr.optJSONObject(i) ?: throw IllegalArgumentException("${prefix}envFields[$i] must be an object")
            val key = o.opt("key") as? String ?: throw IllegalArgumentException("${prefix}envFields[$i].key must be a string")
            require(isValidKey(key)) { "${prefix}invalid or reserved envFields key \"$key\"" }
            require(seen.add(key)) { "${prefix}duplicate envFields key \"$key\"" }

            val rawLabel = o.opt("label") as? String ?: throw IllegalArgumentException("${prefix}envFields[$i].label must be a string")
            val label = rawLabel.trim()
            require(label.isNotEmpty() && label.length <= MAX_LABEL_LEN && label.none { it.isISOControl() }) {
                "${prefix}invalid label for envFields key \"$key\""
            }

            val secret = o.opt("secret") as? Boolean
                ?: throw IllegalArgumentException("${prefix}envFields[$i].secret must be a boolean")

            val hint = if (!o.has("hint") || o.isNull("hint")) null else {
                val h = o.opt("hint") as? String ?: throw IllegalArgumentException("${prefix}hint for \"$key\" must be a string")
                val trimmed = h.trim()
                require(trimmed.length <= MAX_HINT_LEN && trimmed.none { it.isISOControl() }) {
                    "${prefix}invalid hint for envFields key \"$key\""
                }
                trimmed.ifEmpty { null }
            }

            val url = if (!o.has("url") || o.isNull("url")) null else {
                val u = o.opt("url") as? String ?: throw IllegalArgumentException("${prefix}url for \"$key\" must be a string")
                val trimmed = u.trim()
                if (trimmed.isEmpty()) null else {
                    require(
                        trimmed.startsWith("https://") &&
                            trimmed.length <= MAX_URL_LEN &&
                            trimmed.none { it.isWhitespace() || it.isISOControl() },
                    ) { "${prefix}invalid https url for envFields key \"$key\"" }
                    trimmed
                }
            }

            val services = if (!o.has("services") || o.isNull("services")) emptyList() else {
                val sArr = o.optJSONArray("services")
                    ?: throw IllegalArgumentException("${prefix}services for \"$key\" must be an array")
                require(sArr.length() > 0) { "${prefix}services for \"$key\" must not be empty when specified" }
                val seenSvc = HashSet<String>()
                (0 until sArr.length()).map { j ->
                    val name = sArr.opt(j) as? String
                        ?: throw IllegalArgumentException("${prefix}services[$j] for \"$key\" must be a string")
                    require(name.isNotEmpty() && seenSvc.add(name)) {
                        "${prefix}invalid or duplicate service \"$name\" for envFields key \"$key\""
                    }
                    if (serviceNames.isNotEmpty()) {
                        require(name in serviceNames) {
                            "${prefix}unknown service \"$name\" for envFields key \"$key\""
                        }
                    }
                    name
                }
            }

            EnvField(key = key, label = label, secret = secret, hint = hint, url = url, services = services)
        }
    }

    /** Validates a single field value without ever echoing it in error messages. */
    fun validateValue(key: String, raw: String): String {
        if (raw.length > MAX_VALUE_LEN) {
            throw IllegalArgumentException("Value for $key is too long (maximum $MAX_VALUE_LEN characters)")
        }
        if (raw.any { it == '\u0000' || it == '\r' || it == '\n' || it.isISOControl() }) {
            throw IllegalArgumentException("Value for $key cannot contain newlines or control characters")
        }
        return raw
    }

    /**
     * Parses a `POST /api/modules/<id>/env` payload:
     * - Keys omitted from both `values` and `clear` stay unchanged.
     * - Keys in `values` with `null` or `""`, or listed in `clear`, are cleared.
     * - Keys in `values` with a non-empty string are validated and saved.
     */
    fun parseUpdate(fields: List<EnvField>, body: JSONObject): UpdatePlan {
        val allowed = fields.associateBy { it.key }
        val toSet = sortedMapOf<String, String>()
        val toClear = sortedSetOf<String>()

        if (body.has("values") && !body.isNull("values")) {
            val values = body.optJSONObject("values")
                ?: throw IllegalArgumentException("values must be an object")
            for (key in values.keys().asSequence().sorted()) {
                if (key !in allowed || !isValidKey(key)) {
                    throw IllegalArgumentException("Unknown setting \"$key\"")
                }
                if (values.isNull(key)) {
                    toClear += key
                    continue
                }
                val raw = values.opt(key) as? String
                    ?: throw IllegalArgumentException("Value for $key must be text")
                if (raw.isEmpty()) toClear += key
                else toSet[key] = validateValue(key, raw)
            }
        }

        if (body.has("clear") && !body.isNull("clear")) {
            val clear = body.optJSONArray("clear")
                ?: throw IllegalArgumentException("clear must be an array")
            for (i in 0 until clear.length()) {
                val key = clear.opt(i) as? String
                    ?: throw IllegalArgumentException("clear entries must be setting names")
                if (key !in allowed || !isValidKey(key)) {
                    throw IllegalArgumentException("Unknown setting \"$key\"")
                }
                if (key in toSet) {
                    throw IllegalArgumentException("Cannot both set and clear $key")
                }
                toClear += key
            }
        }

        return UpdatePlan(toSet = toSet, toClear = toClear)
    }

    /**
     * Merges configured [fields] into [baseEnv] deterministically (sorted by key).
     * Managed catalog keys already in [baseEnv] always win and are never overwritten.
     */
    fun mergeServiceEnv(
        baseEnv: Map<String, String>,
        fields: List<EnvField>,
        serviceName: String?,
        configured: Map<String, String>,
    ): Map<String, String> {
        if (fields.isEmpty() || configured.isEmpty()) return baseEnv
        val matching = fields
            .filter { f -> serviceName == null || f.services.isEmpty() || serviceName in f.services }
            .sortedBy { it.key }
        val additions = LinkedHashMap<String, String>()
        for (f in matching) {
            if (f.key in baseEnv) continue
            val value = configured[f.key]
            if (!value.isNullOrEmpty() && isValidKey(f.key) && runCatching { validateValue(f.key, value) }.isSuccess) {
                additions[f.key] = value
            }
        }
        if (additions.isEmpty()) return baseEnv
        additions.putAll(baseEnv)
        return additions
    }

    /** Redacted schema + `configured` flags for API responses. Never includes any values. */
    fun toApiJson(fields: List<EnvField>, isConfigured: (EnvField) -> Boolean): JSONArray =
        JSONArray().apply {
            for (f in fields) {
                val o = JSONObject()
                    .put("key", f.key)
                    .put("label", f.label)
                    .put("secret", f.secret)
                    .put("configured", isConfigured(f))
                if (f.hint != null) o.put("hint", f.hint)
                if (f.url != null) o.put("url", f.url)
                put(o)
            }
        }
}
