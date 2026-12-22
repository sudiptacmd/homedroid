package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure validation, conversion, serialization, and `docker run` / Compose import helpers for
 * user-defined OCI container modules. Zero Android imports so everything is directly unit-tested.
 */
object CustomAppsCore {
    const val MAX_APPS = 64
    const val MAX_ENV = 64
    const val MAX_VOLUMES = 16
    const val MAX_ARGS = 32
    const val MAX_VALUE_LEN = 4096

    /** Built-in non-catalog module IDs and route segments that a custom app ID must never collide with. */
    val RESERVED_IDS = setOf(
        "ssh", "web", "tunnel", "tailscale", "camera", "ai", "wol", "ir", "battery", "solver",
        "repeater", "network", "custom", "check-updates", "update-all", "minecraft",
    )

    private val RESERVED_PORTS = setOf(8800, 8801)
    private val ID_RE = Regex("^[a-z0-9][a-z0-9-]{1,39}$")
    private val VOL_NAME_RE = Regex("^[a-z0-9][a-z0-9_-]{0,31}$")
    private val ENV_KEY_RE = Regex("^[A-Za-z_][A-Za-z0-9_]{0,127}$")
    private val IMAGE_REF_RE = Regex(
        "^(?:(?:localhost(?::[0-9]{1,5})?|[a-zA-Z0-9-]+(?:\\.[a-zA-Z0-9-]+)+(?::[0-9]{1,5})?|[a-zA-Z0-9-]+:[0-9]{1,5})/)?[a-z0-9]+(?:[._-][a-z0-9]+)*(?:/[a-z0-9]+(?:[._-][a-z0-9]+)*)*(?::[A-Za-z0-9_][A-Za-z0-9._-]{0,127})?(?:@sha256:[0-9a-f]{64})?$",
    )

    private val FORBIDDEN_GUEST_PREFIXES = listOf(
        "/proc", "/sys", "/dev", "/etc", "/bin", "/sbin", "/usr", "/lib", "/lib64",
        "/mnt/homedroid", "/data/data", "/system", "/apex", "/vendor", "/product",
    )

    data class VolumeMount(
        val name: String,
        val guestPath: String,
    )

    data class CustomAppConfig(
        val id: String,
        val name: String,
        val image: String,
        val description: String = "",
        val port: Int = 0,
        val openable: Boolean = true,
        val env: Map<String, String> = emptyMap(),
        val volumes: List<VolumeMount> = emptyList(),
        val storageGuestPath: String? = null,
        val storageLabel: String? = null,
        val entrypoint: List<String> = emptyList(),
        val args: List<String> = emptyList(),
        val workdir: String? = null,
        val sysvipc: Boolean = false,
        val registryUser: String = "",
        val hasRegistryPassword: Boolean = false,
    )

    data class ImportResult(
        val config: CustomAppConfig,
        val warnings: List<String> = emptyList(),
    )

    /** Turns a display name or image name into a valid lowercase module ID slug. */
    fun slugify(raw: String): String {
        val cleaned = raw.trim().lowercase()
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .take(40)
            .trimEnd('-')
        return if (cleaned.length >= 2) cleaned else ""
    }

    /** Validates and normalizes [raw]; throws [IllegalArgumentException] with an actionable message on error. */
    fun validate(raw: CustomAppConfig, reservedIds: Set<String> = RESERVED_IDS): CustomAppConfig {
        val name = raw.name.trim()
        if (name.isEmpty() || name.length > 60 || name.any { it.isISOControl() }) {
            throw IllegalArgumentException("Enter a name (1–60 characters without control characters)")
        }
        val id = raw.id.trim().lowercase().ifEmpty { slugify(name) }
        if (!ID_RE.matches(id)) {
            throw IllegalArgumentException("Module ID must be 2–40 lowercase letters, numbers or hyphens")
        }
        if (id in RESERVED_IDS || id in reservedIds) {
            throw IllegalArgumentException("The ID \"$id\" is reserved by a built-in module; choose another name or ID")
        }
        val image = raw.image.trim()
        if (!validImageRef(image)) {
            throw IllegalArgumentException("Enter a valid container image, like traefik/whoami:v1.10.3 or ghcr.io/org/app:tag")
        }
        val description = raw.description.trim()
        if (description.length > 240 || description.any { it.isISOControl() && it != '\n' }) {
            throw IllegalArgumentException("Description must be 240 characters or fewer")
        }
        if (raw.port != 0 && (raw.port !in 1024..65535 || raw.port in RESERVED_PORTS)) {
            throw IllegalArgumentException("Choose port 0 (none) or a port between 1024 and 65535 not reserved by Homedroid")
        }
        if (raw.env.size > MAX_ENV) {
            throw IllegalArgumentException("At most $MAX_ENV environment variables are allowed")
        }
        val env = LinkedHashMap<String, String>()
        for ((k, v) in raw.env) {
            val key = k.trim()
            if (!ENV_KEY_RE.matches(key)) {
                throw IllegalArgumentException("Invalid environment variable name \"$key\"")
            }
            if ('\u0000' in v || v.length > MAX_VALUE_LEN) {
                throw IllegalArgumentException("Invalid value for environment variable \"$key\"")
            }
            env[key] = v
        }
        val storageGuestPath = raw.storageGuestPath?.trim()?.ifEmpty { null }?.let(::normalizeGuestPath)
        val storageLabel = if (storageGuestPath == null) null else {
            val lbl = raw.storageLabel?.trim()?.ifEmpty { null } ?: "$name data"
            if (lbl.length > 60 || lbl.any { it.isISOControl() }) {
                throw IllegalArgumentException("Library label must be 60 characters or fewer")
            }
            lbl
        }
        if (raw.volumes.size > MAX_VOLUMES) {
            throw IllegalArgumentException("At most $MAX_VOLUMES persistent folders are allowed")
        }
        val seenNames = HashSet<String>()
        val seenPaths = HashSet<String>()
        if (storageGuestPath != null) seenPaths.add(storageGuestPath)
        val volumes = raw.volumes.map { v ->
            val vName = v.name.trim().lowercase()
            if (!VOL_NAME_RE.matches(vName) || vName == "storage") {
                throw IllegalArgumentException("Folder name \"$vName\" must use lowercase letters, digits, hyphens or underscores (not \"storage\")")
            }
            val gPath = normalizeGuestPath(v.guestPath)
            if (!seenNames.add(vName)) throw IllegalArgumentException("Duplicate folder name \"$vName\"")
            if (!seenPaths.add(gPath)) throw IllegalArgumentException("Duplicate container mount path \"$gPath\"")
            VolumeMount(vName, gPath)
        }
        val entrypoint = validateArgs(raw.entrypoint, "Command")
        val args = validateArgs(raw.args, "Arguments")
        val workdir = raw.workdir?.trim()?.ifEmpty { null }?.let { w ->
            val norm = normalizeWorkdir(w)
            norm
        }
        val registryUser = raw.registryUser.trim()
        if (registryUser.length > 128 || registryUser.any { it.isISOControl() } || ':' in registryUser) {
            throw IllegalArgumentException("Registry username cannot contain colons or control characters")
        }
        return CustomAppConfig(
            id = id,
            name = name,
            image = image,
            description = description.replace('\n', ' '),
            port = raw.port,
            openable = raw.port > 0 && raw.openable,
            env = env,
            volumes = volumes,
            storageGuestPath = storageGuestPath,
            storageLabel = storageLabel,
            entrypoint = entrypoint,
            args = args,
            workdir = workdir,
            sysvipc = raw.sysvipc,
            registryUser = registryUser,
            hasRegistryPassword = raw.hasRegistryPassword,
        )
    }

    fun validImageRef(ref: String): Boolean {
        if (ref.isEmpty() || ref.length > 255) return false
        if (ref.any { it.isWhitespace() || it.isISOControl() }) return false
        if (".." in ref || "//" in ref) return false
        return IMAGE_REF_RE.matches(ref)
    }

    /** Validates a guest container path for persistent data mounts (strictly inside container, never host/system paths). */
    fun normalizeGuestPath(raw: String): String {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("/") || trimmed.any { it.isISOControl() } || '\u0000' in trimmed) {
            throw IllegalArgumentException("Container mount path \"$raw\" must be an absolute path starting with /")
        }
        val parts = trimmed.split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty() || parts.any { it == "." || it == ".." }) {
            throw IllegalArgumentException("Container mount path \"$raw\" cannot be / or contain ..")
        }
        val normalized = "/" + parts.joinToString("/")
        if (FORBIDDEN_GUEST_PREFIXES.any { normalized == it || normalized.startsWith("$it/") }) {
            throw IllegalArgumentException("Container mount path \"$normalized\" cannot target a system directory")
        }
        return normalized
    }

    private fun normalizeWorkdir(raw: String): String {
        if (!raw.startsWith("/") || raw.any { it.isISOControl() } || '\u0000' in raw) {
            throw IllegalArgumentException("Working directory must be an absolute path starting with /")
        }
        val parts = raw.split('/').filter { it.isNotEmpty() }
        if (parts.any { it == "." || it == ".." }) {
            throw IllegalArgumentException("Working directory cannot contain . or ..")
        }
        return if (parts.isEmpty()) "/" else "/" + parts.joinToString("/")
    }

    private fun validateArgs(list: List<String>, label: String): List<String> {
        if (list.size > MAX_ARGS) throw IllegalArgumentException("$label supports at most $MAX_ARGS arguments")
        for (a in list) {
            if ('\u0000' in a || a.length > MAX_VALUE_LEN) {
                throw IllegalArgumentException("$label contains an invalid argument")
            }
        }
        return list
    }

    /**
     * Resolves container argv using standard Docker/OCI semantics:
     * - If [customEntrypoint] is set, it replaces the image entrypoint + cmd, with [customArgs] appended.
     * - Else if [customArgs] is non-empty, it replaces the image CMD (keeping image ENTRYPOINT if present).
     * - Else uses image ENTRYPOINT + CMD.
     */
    fun resolveArgv(
        imageEntrypoint: List<String>,
        imageCmd: List<String>,
        customEntrypoint: List<String>?,
        customArgs: List<String>,
    ): List<String> = when {
        !customEntrypoint.isNullOrEmpty() -> customEntrypoint + customArgs
        customArgs.isNotEmpty() -> imageEntrypoint + customArgs
        else -> imageEntrypoint + imageCmd
    }

    /** Converts a validated [CustomAppConfig] into a first-class [AppDef] for Supervisor, Backups, Domains, etc. */
    fun toAppDef(c: CustomAppConfig): AppDef {
        val binds = buildList {
            for (v in c.volumes) add("@data/${v.name}" to v.guestPath)
            if (c.storageGuestPath != null) add("@storage" to c.storageGuestPath)
        }
        val svc = ServiceDef(
            name = "server",
            image = "server",
            run = c.entrypoint.takeIf { it.isNotEmpty() },
            args = c.args,
            env = c.env,
            binds = binds,
            sysvipc = c.sysvipc,
            workdir = c.workdir,
            replaceCmdWithArgs = true,
        )
        return AppDef(
            id = c.id,
            name = c.name,
            description = c.description.ifEmpty { "Custom OCI container (${c.image})." },
            port = c.port,
            size = "",
            install = "true",
            uninstall = "true",
            data = emptyList(),
            run = emptyList(),
            env = emptyMap(),
            storagePath = c.storageGuestPath,
            storageLabel = c.storageLabel,
            storageShared = null,
            noticePattern = null,
            noticeText = null,
            images = mapOf("server" to c.image),
            services = listOf(svc),
            arches = emptyList(),
            update = UpdateSpec(kind = "oci-remote"),
            openable = c.port > 0 && c.openable,
            custom = true,
        )
    }

    // --- JSON serialization ---------------------------------------------------------------

    /** Full on-disk JSON (never contains registry passwords — those live in [SecretStore]). */
    fun toStoredJson(c: CustomAppConfig): JSONObject = JSONObject()
        .put("id", c.id)
        .put("name", c.name)
        .put("image", c.image)
        .put("description", c.description)
        .put("port", c.port)
        .put("openable", c.openable)
        .put("env", JSONObject().apply { c.env.forEach { (k, v) -> put(k, v) } })
        .put("volumes", JSONArray().apply {
            c.volumes.forEach { put(JSONObject().put("name", it.name).put("guestPath", it.guestPath)) }
        })
        .put("storageGuestPath", c.storageGuestPath ?: JSONObject.NULL)
        .put("storageLabel", c.storageLabel ?: JSONObject.NULL)
        .put("entrypoint", JSONArray(c.entrypoint))
        .put("args", JSONArray(c.args))
        .put("workdir", c.workdir ?: JSONObject.NULL)
        .put("sysvipc", c.sysvipc)
        .put("registryUser", c.registryUser)

    /** Admin-only editable JSON returned by GET /api/modules/custom/<id> (still never returns the password). */
    fun toEditableJson(c: CustomAppConfig): JSONObject =
        toStoredJson(c).put("hasRegistryPassword", c.hasRegistryPassword)

    fun parseStoredList(json: String): List<CustomAppConfig> {
        val text = json.trim()
        if (text.isEmpty()) return emptyList()
        val arr = JSONArray(text)
        return (0 until arr.length()).mapNotNull { i ->
            runCatching { fromJson(arr.getJSONObject(i)) }.getOrNull()
        }
    }

    fun fromJson(o: JSONObject, existingId: String? = null): CustomAppConfig {
        val env = LinkedHashMap<String, String>()
        o.optJSONObject("env")?.let { e ->
            e.keys().asSequence().sorted().forEach { k -> env[k] = e.optString(k) }
        }
        val volumes = mutableListOf<VolumeMount>()
        o.optJSONArray("volumes")?.let { arr ->
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                volumes += VolumeMount(
                    name = item.optString("name"),
                    guestPath = item.optString("guestPath"),
                )
            }
        }
        fun stringList(key: String): List<String> {
            val raw = o.opt(key) ?: return emptyList()
            return when (raw) {
                is JSONArray -> (0 until raw.length()).map { raw.optString(it) }.filter { it.isNotEmpty() }
                is String -> splitShellArgs(raw)
                else -> emptyList()
            }
        }
        return CustomAppConfig(
            id = existingId ?: o.optString("id"),
            name = o.optString("name"),
            image = o.optString("image"),
            description = o.optString("description"),
            port = o.optInt("port", 0),
            openable = o.optBoolean("openable", true),
            env = env,
            volumes = volumes,
            storageGuestPath = if (o.isNull("storageGuestPath")) null else o.optString("storageGuestPath").ifEmpty { null },
            storageLabel = if (o.isNull("storageLabel")) null else o.optString("storageLabel").ifEmpty { null },
            entrypoint = stringList("entrypoint"),
            args = stringList("args"),
            workdir = if (o.isNull("workdir")) null else o.optString("workdir").ifEmpty { null },
            sysvipc = o.optBoolean("sysvipc", false),
            registryUser = o.optString("registryUser"),
            hasRegistryPassword = o.optBoolean("hasRegistryPassword", false),
        )
    }

    // --- Shell tokenization + docker run / docker-compose.yml import ----------------------

    /** Splits a shell-style command line respecting single quotes, double quotes, and backslash escapes. */
    fun splitShellArgs(input: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var inSingle = false
        var inDouble = false
        var escape = false
        var hasToken = false
        val normalized = input.replace("\\\r\n", " ").replace("\\\n", " ")
        for (ch in normalized) {
            when {
                escape -> {
                    cur.append(ch); hasToken = true; escape = false
                }
                inSingle -> if (ch == '\'') inSingle = false else { cur.append(ch); hasToken = true }
                inDouble -> when (ch) {
                    '"' -> inDouble = false
                    '\\' -> escape = true
                    else -> { cur.append(ch); hasToken = true }
                }
                ch == '\\' -> { escape = true; hasToken = true }
                ch == '\'' -> { inSingle = true; hasToken = true }
                ch == '"' -> { inDouble = true; hasToken = true }
                ch.isWhitespace() -> if (hasToken) { out += cur.toString(); cur.setLength(0); hasToken = false }
                else -> { cur.append(ch); hasToken = true }
            }
        }
        if (inSingle || inDouble) throw IllegalArgumentException("Unclosed quote in command")
        if (hasToken) out += cur.toString()
        return out
    }

    /** Auto-detects `docker run ...` vs `docker-compose.yml` YAML and parses into a prefilled [ImportResult]. */
    fun parseImport(raw: String): ImportResult {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) throw IllegalArgumentException("Paste a docker run command or docker-compose.yml snippet")
        val firstLine = trimmed.lineSequence().firstOrNull { it.trim().isNotEmpty() && !it.trim().startsWith("#") }.orEmpty().trim()
        return if (firstLine.startsWith("docker ") || firstLine.startsWith("podman ")) {
            parseDockerRun(trimmed)
        } else {
            parseCompose(trimmed)
        }
    }

    /** Parses a `docker run` (or `podman run`) command into a [CustomAppConfig] + helpful warnings. */
    fun parseDockerRun(command: String): ImportResult {
        val tokens = splitShellArgs(command)
        var i = 0
        if (i < tokens.size && (tokens[i] == "docker" || tokens[i] == "podman")) i++
        if (i < tokens.size && tokens[i] == "container") i++
        if (i < tokens.size && tokens[i] == "run") i++
        else throw IllegalArgumentException("Command must start with \"docker run\"")

        var name = ""
        var port = 0
        val env = LinkedHashMap<String, String>()
        val volumes = mutableListOf<VolumeMount>()
        val seenVolNames = HashSet<String>()
        var entrypoint = emptyList<String>()
        var workdir: String? = null
        val warnings = mutableListOf<String>()
        var image = ""
        val args = mutableListOf<String>()

        fun nextVal(flag: String): String {
            if (i + 1 >= tokens.size) throw IllegalArgumentException("Missing value after $flag")
            return tokens[++i]
        }

        val valueFlagsToIgnore = setOf(
            "--restart", "--network", "--net", "--platform", "--pull", "-u", "--user",
            "-h", "--hostname", "-l", "--label", "--memory", "-m", "--cpus", "--log-driver",
            "--log-opt", "--add-host", "--dns", "--cap-add", "--cap-drop", "--security-opt",
        )
        val boolFlagsToIgnore = setOf(
            "-d", "--detach", "-i", "--interactive", "-t", "--tty", "-it", "-ti", "-dit", "-dti",
            "--rm", "--init", "--privileged", "--read-only",
        )

        while (i < tokens.size) {
            val tok = tokens[i]
            if (image.isNotEmpty()) {
                args += tok
                i++
                continue
            }
            if (!tok.startsWith("-") || tok == "-") {
                image = tok
                i++
                continue
            }
            val eq = tok.indexOf('=')
            val flag = if (eq > 0) tok.substring(0, eq) else tok
            val inlineVal = if (eq > 0) tok.substring(eq + 1) else null
            fun getVal() = inlineVal ?: nextVal(flag)

            when (flag) {
                "--name" -> name = getVal()
                "-p", "--publish" -> {
                    val pSpec = getVal()
                    val parsed = parsePortMapping(pSpec, warnings)
                    if (port == 0 && parsed > 0) port = parsed
                }
                "-e", "--env" -> {
                    val kv = getVal()
                    if ('=' in kv) {
                        val k = kv.substringBefore('=').trim()
                        val v = kv.substringAfter('=')
                        if (ENV_KEY_RE.matches(k)) env[k] = v else warnings += "Skipped invalid env key \"$k\""
                    } else {
                        warnings += "Environment variable \"$kv\" has no value; set it manually"
                    }
                }
                "-v", "--volume" -> {
                    parseVolumeSpec(getVal(), volumes, seenVolNames, warnings)
                }
                "-w", "--workdir" -> workdir = getVal()
                "--entrypoint" -> entrypoint = splitShellArgs(getVal())
                else -> when {
                    flag in boolFlagsToIgnore -> {}
                    flag in valueFlagsToIgnore -> {
                        if (inlineVal == null) nextVal(flag)
                        if (flag == "--privileged" || flag == "--cap-add") warnings += "Flag $flag is not supported without root and was skipped"
                    }
                    else -> {
                        warnings += "Ignored flag $flag"
                        if (inlineVal == null && flag.startsWith("--") && i + 1 < tokens.size && !tokens[i + 1].startsWith("-") && i + 2 < tokens.size) {
                            // Best-effort skip unknown --key val only if another token remains for the image
                            i++
                        }
                    }
                }
            }
            i++
        }

        if (image.isEmpty()) throw IllegalArgumentException("No container image found in docker run command")
        val derivedName = name.ifEmpty { defaultNameFromImage(image) }
        val config = CustomAppConfig(
            id = slugify(derivedName),
            name = derivedName,
            image = image,
            port = port,
            openable = port > 0,
            env = env,
            volumes = volumes,
            entrypoint = entrypoint,
            args = args,
            workdir = workdir,
        )
        return ImportResult(config, warnings)
    }

    /** Parses the first service from a `docker-compose.yml` snippet (zero third-party YAML deps). */
    fun parseCompose(yaml: String): ImportResult {
        val lines = yaml.lines()
        val warnings = mutableListOf<String>()
        var inServices = false
        var servicesIndent = -1
        var serviceName = ""
        var serviceIndent = -1
        var extraServices = 0
        var activeSection: String? = null
        var sectionIndent = -1

        var containerName = ""
        var image = ""
        var port = 0
        val env = LinkedHashMap<String, String>()
        val volumes = mutableListOf<VolumeMount>()
        val seenVolNames = HashSet<String>()
        var entrypoint = emptyList<String>()
        var args = emptyList<String>()
        var workdir: String? = null

        for (rawLine in lines) {
            val line = stripYamlComment(rawLine)
            if (line.trim().isEmpty()) continue
            val indent = line.indexOfFirst { !it.isWhitespace() }
            val content = line.trim()

            if (!inServices) {
                if (content == "services:" || content.startsWith("services:")) {
                    inServices = true
                    servicesIndent = indent
                }
                continue
            }
            if (indent <= servicesIndent) {
                // Reached another top-level key like volumes: or networks:
                break
            }
            if (serviceIndent < 0 || indent == serviceIndent) {
                if (content.endsWith(":") && !content.startsWith("-")) {
                    if (serviceName.isEmpty()) {
                        serviceName = content.removeSuffix(":").trim().trim('"', '\'')
                        serviceIndent = indent
                        activeSection = null
                        continue
                    } else {
                        extraServices++
                        break
                    }
                }
            }
            if (serviceName.isEmpty()) continue

            if (activeSection != null && indent > sectionIndent) {
                when (activeSection) {
                    "ports" -> if (content.startsWith("-")) {
                        val p = parsePortMapping(unquoteYaml(content.removePrefix("-").trim()), warnings)
                        if (port == 0 && p > 0) port = p
                    }
                    "environment" -> if (content.startsWith("-")) {
                        val item = unquoteYaml(content.removePrefix("-").trim())
                        if ('=' in item) {
                            val k = item.substringBefore('=').trim()
                            val v = item.substringAfter('=')
                            if (ENV_KEY_RE.matches(k)) env[k] = v else warnings += "Skipped invalid env key \"$k\""
                        }
                    } else if (':' in content) {
                        val k = content.substringBefore(':').trim().trim('"', '\'')
                        val v = unquoteYaml(content.substringAfter(':').trim())
                        if (ENV_KEY_RE.matches(k)) env[k] = v else warnings += "Skipped invalid env key \"$k\""
                    }
                    "volumes" -> if (content.startsWith("-")) {
                        parseVolumeSpec(unquoteYaml(content.removePrefix("-").trim()), volumes, seenVolNames, warnings)
                    }
                    "command" -> if (content.startsWith("-")) {
                        args = args + unquoteYaml(content.removePrefix("-").trim())
                    }
                    "entrypoint" -> if (content.startsWith("-")) {
                        entrypoint = entrypoint + unquoteYaml(content.removePrefix("-").trim())
                    }
                }
                continue
            }

            activeSection = null
            if (':' !in content || content.startsWith("-")) continue
            val key = content.substringBefore(':').trim()
            val value = content.substringAfter(':').trim()

            when (key) {
                "image" -> image = unquoteYaml(value)
                "container_name" -> containerName = unquoteYaml(value)
                "working_dir" -> workdir = unquoteYaml(value).ifEmpty { null }
                "ports", "environment", "volumes" -> {
                    activeSection = key
                    sectionIndent = indent
                }
                "command" -> if (value.isEmpty()) {
                    activeSection = "command"; sectionIndent = indent
                } else {
                    args = parseYamlStringOrList(value)
                }
                "entrypoint" -> if (value.isEmpty()) {
                    activeSection = "entrypoint"; sectionIndent = indent
                } else {
                    entrypoint = parseYamlStringOrList(value)
                }
            }
        }

        if (image.isEmpty()) throw IllegalArgumentException("No service with an \"image:\" field was found in the Compose YAML")
        if (extraServices > 0) warnings += "Compose file defines multiple services; imported the first service (\"$serviceName\")"

        val derivedName = containerName.ifEmpty { serviceName }.ifEmpty { defaultNameFromImage(image) }
        return ImportResult(
            CustomAppConfig(
                id = slugify(derivedName),
                name = derivedName,
                image = image,
                port = port,
                openable = port > 0,
                env = env,
                volumes = volumes,
                entrypoint = entrypoint,
                args = args,
                workdir = workdir,
            ),
            warnings,
        )
    }

    private fun defaultNameFromImage(image: String): String {
        val withoutDigest = image.substringBefore('@')
        val repo = withoutDigest.substringBeforeLast(':').let {
            if (withoutDigest.lastIndexOf(':') > withoutDigest.lastIndexOf('/')) it else withoutDigest
        }
        return repo.substringAfterLast('/').replaceFirstChar { it.uppercase() }
    }

    private fun parsePortMapping(raw: String, warnings: MutableList<String>): Int {
        // Formats: "8080", "8080:80", "127.0.0.1:8080:80/tcp"
        val clean = raw.substringBefore('/').trim()
        val parts = clean.split(':')
        val hostPort = when (parts.size) {
            1 -> parts[0].toIntOrNull()
            2 -> parts[0].toIntOrNull()
            3 -> parts[1].toIntOrNull()
            else -> null
        } ?: return 0
        val containerPort = parts.last().toIntOrNull() ?: hostPort
        if (containerPort != hostPort) {
            warnings += "Container port $containerPort differs from host port $hostPort: without Docker networking, configure the app to listen directly on port $hostPort"
        }
        if (hostPort in 1..1023) {
            warnings += "Port $hostPort is below 1024; unrooted Android requires ports 1024–65535 (configure the app to listen on a higher port)"
            return 0
        }
        if (hostPort in RESERVED_PORTS) {
            warnings += "Port $hostPort is reserved by Homedroid; choose another port"
            return 0
        }
        return if (hostPort in 1024..65535) hostPort else 0
    }

    private fun parseVolumeSpec(
        raw: String,
        out: MutableList<VolumeMount>,
        seenNames: MutableSet<String>,
        warnings: MutableList<String>,
    ) {
        val parts = raw.split(':')
        if (parts.size < 2) return
        val host = parts[0].trim()
        val guestRaw = parts[1].trim()
        val guest = try {
            normalizeGuestPath(guestRaw)
        } catch (e: IllegalArgumentException) {
            warnings += "Skipped volume \"$raw\": ${e.message}"
            return
        }
        if (out.any { it.guestPath == guest }) return
        val base = if (host.startsWith("/") || host.startsWith(".")) {
            warnings += "Host mount \"$host\" was mapped to an app-private data folder for safety"
            guest.substringAfterLast('/')
        } else {
            host
        }
        var name = base.lowercase().replace(Regex("[^a-z0-9_-]+"), "-").trim('-').take(28)
        if (name.isEmpty() || !name[0].isLetterOrDigit() || name == "storage") name = "data"
        var unique = name
        var suffix = 2
        while (!seenNames.add(unique)) unique = "${name.take(26)}-${suffix++}"
        out += VolumeMount(unique, guest)
    }

    private fun stripYamlComment(line: String): String {
        var inSingle = false
        var inDouble = false
        for (i in line.indices) {
            val c = line[i]
            if (c == '\'' && !inDouble) inSingle = !inSingle
            else if (c == '"' && !inSingle) inDouble = !inDouble
            else if (c == '#' && !inSingle && !inDouble && (i == 0 || line[i - 1].isWhitespace())) {
                return line.substring(0, i)
            }
        }
        return line
    }

    private fun unquoteYaml(s: String): String =
        if (s.length >= 2 && ((s.startsWith("\"") && s.endsWith("\"")) || (s.startsWith("'") && s.endsWith("'")))) {
            s.substring(1, s.length - 1)
        } else s

    private fun parseYamlStringOrList(value: String): List<String> {
        val trimmed = value.trim()
        if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
            val inner = trimmed.substring(1, trimmed.length - 1).trim()
            if (inner.isEmpty()) return emptyList()
            return try {
                val arr = JSONArray(trimmed)
                (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotEmpty() }
            } catch (_: Exception) {
                inner.split(',').map { unquoteYaml(it.trim()) }.filter { it.isNotEmpty() }
            }
        }
        return splitShellArgs(unquoteYaml(trimmed))
    }
}
