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
    const val MAX_IMPORT_LEN = 64 * 1024

    /**
     * Every custom id starts with this, and no catalog id may (tests/apps-update.test.cjs): so a user's
     * container can never take over the data, images or process names of an app the catalog adds later.
     */
    const val ID_PREFIX = "custom-"

    /** Bind source of a shared library, followed by its key; resolved where the modules sharing it keep it. */
    const val LIBRARY_BIND = "@library/"

    /** Built-in non-catalog module IDs and route segments that a custom app ID must never collide with. */
    val RESERVED_IDS = setOf(
        "ssh", "web", "tunnel", "tailscale", "camera", "ai", "wol", "ir", "battery", "solver",
        "repeater", "network", "custom", "check-updates", "update-all", "minecraft",
    )

    private val RESERVED_PORTS = setOf(8080, 8800, 8801)
    private val ID_RE = Regex("^[a-z0-9][a-z0-9-]{1,39}$")
    private val VOL_NAME_RE = Regex("^[a-z0-9][a-z0-9_-]{0,31}$")
    private val LIBRARY_KEY_RE = Regex("^[A-Za-z0-9][A-Za-z0-9_-]{0,31}$")
    private const val UNKNOWN_LIBRARY = "Choose a shared library from the list"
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
        /** A library that catalog modules share ([AppDef.storageShared], such as "Media"), mounted at [sharedLibraryPath]. */
        val sharedLibrary: String? = null,
        val sharedLibraryPath: String? = null,
        val entrypoint: List<String> = emptyList(),
        val args: List<String> = emptyList(),
        val workdir: String? = null,
        val sysvipc: Boolean = false,
        val registryUser: String = "",
        val hasRegistryPassword: Boolean = false,
    )

    /** A warning as an English template with %1, %2 placeholders, so the dashboard can translate it. */
    data class Warning(val template: String, val args: List<String> = emptyList()) {
        val message get() = args.foldIndexed(template) { i, text, arg -> text.replace("%${i + 1}", arg) }
    }

    data class ImportResult(
        val config: CustomAppConfig,
        val warnings: List<Warning> = emptyList(),
    )

    private fun warning(template: String, vararg args: String) = Warning(template, args.map { it.take(120) })

    /** The id for [raw] (an id or a name): a slug under [ID_PREFIX], or "" when nothing usable is left. */
    fun customId(raw: String): String {
        val slug = slugify(raw).removePrefix(ID_PREFIX).take(40 - ID_PREFIX.length).trimEnd('-')
        return if (slug.isEmpty()) "" else ID_PREFIX + slug
    }

    /** The registry an image comes from, to tell when a saved password would go to a different server. */
    fun registryHost(image: String): String {
        val name = image.substringBefore('@')
        val first = name.substringBefore('/')
        val host = if ('/' in name && ('.' in first || ':' in first || first == "localhost")) first else "docker.io"
        return host.lowercase()
    }

    /** Why [port] cannot be given to a container: [taken] maps ports already used to who uses them. */
    fun portConflict(port: Int, taken: Map<Int, String>): String? =
        if (port == 0) null else taken[port]?.let { "Port $port is already used by $it" }

    /**
     * A command that starts with "-" would be read by proot as its own option (such as a host mount), and
     * one containing "=" by env as a variable, which makes env print every variable. Neither is run.
     */
    fun safeArgv(argv: List<String>): List<String> =
        if (argv.isEmpty() || argv[0].isEmpty() || argv[0].startsWith("-") || '=' in argv[0]) listOf("/homedroid-image-has-no-usable-command")
        else argv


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
        // A name without Latin letters or digits gives no id: use the image's name then.
        val id = if (raw.id.isNotBlank()) customId(raw.id)
        else customId(name).ifEmpty { customId(raw.image.substringBefore('@').substringAfterLast('/').substringBefore(':')) }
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
        // Sorted, so the process command (and with it Spec) stays the same however the request ordered it.
        val env = LinkedHashMap<String, String>()
        for ((k, v) in raw.env.entries.sortedBy { it.key }) {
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
        val sharedLibrary = raw.sharedLibrary?.trim()?.ifEmpty { null }
        val sharedLibraryPath = if (sharedLibrary == null) null else {
            if (!LIBRARY_KEY_RE.matches(sharedLibrary)) throw IllegalArgumentException(UNKNOWN_LIBRARY)
            val path = raw.sharedLibraryPath?.trim()?.ifEmpty { null }
                ?: throw IllegalArgumentException("Enter a container path for the shared library, such as /media")
            normalizeGuestPath(path).also { p ->
                // A mount inside the other one would put this container's folders into the shared library, or hide them.
                if (seenPaths.any { it == p || it.startsWith("$p/") || p.startsWith("$it/") }) {
                    throw IllegalArgumentException("The shared library needs a container path of its own, apart from the other folders")
                }
            }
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
            sharedLibrary = sharedLibrary,
            sharedLibraryPath = sharedLibraryPath,
            entrypoint = entrypoint,
            args = args,
            workdir = workdir,
            sysvipc = raw.sysvipc,
            registryUser = registryUser,
            hasRegistryPassword = raw.hasRegistryPassword,
        )
    }

    /** A library that installed catalog modules share, offered to containers. */
    data class SharedLibrary(val key: String, val label: String, val apps: List<String>)

    /** The shared libraries of [catalog] with the names of the modules in [installed] that use them; unused ones are left out. */
    fun sharedLibraries(catalog: List<AppDef>, installed: (AppDef) -> Boolean): List<SharedLibrary> =
        catalog.filter { it.storageShared != null && !it.custom && installed(it) }.groupBy { it.storageShared!! }
            .map { (key, apps) -> SharedLibrary(key, apps.first().storageLabel ?: key, apps.map { it.name }) }

    /** Only a library the catalog declares can be mounted, never a path of the caller's choosing. */
    fun requireKnownLibrary(c: CustomAppConfig, catalog: List<AppDef>): CustomAppConfig {
        val key = c.sharedLibrary?.trim()?.ifEmpty { null } ?: return c
        if (catalog.none { !it.custom && it.storageShared == key }) throw IllegalArgumentException(UNKNOWN_LIBRARY)
        return c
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
        // ":" separates host and guest in proot's -b argument.
        if (!trimmed.startsWith("/") || trimmed.any { it.isISOControl() } || ':' in trimmed) {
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
            if (c.sharedLibrary != null && c.sharedLibraryPath != null) add("$LIBRARY_BIND${c.sharedLibrary}" to c.sharedLibraryPath)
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
            description = c.description,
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
            usesLibrary = c.sharedLibrary,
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
        .put("sharedLibrary", c.sharedLibrary ?: JSONObject.NULL)
        .put("sharedLibraryPath", c.sharedLibraryPath ?: JSONObject.NULL)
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
        // Checked again on load: an edited or damaged file must not get past the rules above.
        return (0 until arr.length()).mapNotNull { i ->
            runCatching { validate(fromJson(arr.getJSONObject(i))) }.getOrNull()
        }.distinctBy { it.id }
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
            sharedLibrary = if (o.isNull("sharedLibrary")) null else o.optString("sharedLibrary").ifEmpty { null },
            sharedLibraryPath = if (o.isNull("sharedLibraryPath")) null else o.optString("sharedLibraryPath").ifEmpty { null },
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
        if (raw.length > MAX_IMPORT_LEN) throw IllegalArgumentException("That is too long to import; paste one command or service")
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) throw IllegalArgumentException("Paste a docker run command or docker-compose.yml snippet")
        val firstLine = trimmed.lineSequence().firstOrNull { it.trim().isNotEmpty() && !it.trim().startsWith("#") }.orEmpty().trim()
        return if (firstLine.startsWith("docker ") || firstLine.startsWith("podman ")) {
            parseDockerRun(trimmed)
        } else {
            parseCompose(trimmed)
        }
    }

    private const val NOT_APPLIED = "%1 is not supported and was skipped. The image runs with Homedroid’s own access"
    private const val IGNORED = "Ignored %1: it is not supported"
    private const val NETWORK = "Network setting %1 is ignored: the container shares the phone’s network"

    private val DROPPED_BOOL_FLAGS = setOf(
        "--init", "--privileged", "--read-only", "-P", "--publish-all", "--no-healthcheck", "--oom-kill-disable",
    )
    private val DROPPED_VALUE_FLAGS = setOf(
        "--restart", "--network", "--net", "--platform", "--pull", "-u", "--user", "-h", "--hostname", "-l", "--label",
        "--memory", "-m", "--cpus", "-c", "--cpu-shares", "--cpuset-cpus", "--memory-swap", "--shm-size", "--log-driver",
        "--log-opt", "--add-host", "--dns", "--cap-add", "--cap-drop", "--security-opt", "--device", "--pid", "--ipc",
        "--userns", "--uts", "--cgroupns", "--group-add", "--volumes-from", "--mount", "--tmpfs", "--env-file", "--gpus",
        "--expose", "--link", "--ulimit", "--sysctl", "--stop-signal", "--stop-timeout", "--health-cmd", "--health-interval",
        "--health-retries", "--health-timeout", "--ip", "--mac-address", "--runtime", "--cidfile", "--network-alias",
    )
    private val SECURITY_FLAGS = setOf(
        "--privileged", "--cap-add", "--cap-drop", "--security-opt", "--device", "--pid", "--ipc", "--userns", "--uts",
        "--cgroupns", "--group-add", "--volumes-from", "-u", "--user", "--read-only", "--gpus", "--runtime", "--sysctl",
    )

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
        val warnings = mutableListOf<Warning>()
        var image = ""
        val args = mutableListOf<String>()

        while (i < tokens.size) {
            val tok = tokens[i++]
            if (image.isNotEmpty()) { args += tok; continue }
            if (tok == "--") continue
            if (!tok.startsWith("-") || tok == "-") { image = tok; continue }

            var flag = tok
            var inlineVal: String? = null
            if (tok.startsWith("--")) {
                val eq = tok.indexOf('=')
                if (eq > 0) { flag = tok.substring(0, eq); inlineVal = tok.substring(eq + 1) }
            } else if (tok.length > 2) {
                if (tok.substring(1).all { it in "ditP" }) {
                    if ('P' in tok) warnings += warning(IGNORED, "-P")
                    continue
                }
                flag = tok.substring(0, 2)
                inlineVal = tok.substring(2).removePrefix("=")
            }
            fun value(): String = inlineVal ?: tokens.getOrNull(i++) ?: throw IllegalArgumentException("Missing value after $flag")

            when (flag) {
                "-d", "--detach", "-i", "--interactive", "-t", "--tty", "--rm" -> {}
                "--name" -> name = value()
                "-p", "--publish" -> port = addPort(value(), port, warnings)
                "-e", "--env" -> addEnv(value(), env, warnings)
                "-v", "--volume" -> parseVolumeSpec(value(), volumes, seenVolNames, warnings)
                "-w", "--workdir" -> workdir = value()
                "--entrypoint" -> entrypoint = splitShellArgs(value())
                "--network", "--net" -> warnings += warning(NETWORK, value())
                else -> when {
                    flag in DROPPED_BOOL_FLAGS -> {
                        if (inlineVal != "false") warnings += warning(if (flag in SECURITY_FLAGS) NOT_APPLIED else IGNORED, flag)
                    }
                    flag in DROPPED_VALUE_FLAGS -> {
                        val v = value()
                        warnings += warning(if (flag in SECURITY_FLAGS) NOT_APPLIED else IGNORED, "$flag $v")
                        if ("docker.sock" in v) warnings += warning(DOCKER_SOCKET, v)
                    }
                    else -> warnings += warning(IGNORED, flag)
                }
            }
        }

        if (image.isEmpty()) throw IllegalArgumentException("No container image found in docker run command")
        val derivedName = name.ifEmpty { defaultNameFromImage(image) }
        val config = CustomAppConfig(
            id = customId(derivedName),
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

    private val SILENT_COMPOSE_KEYS = setOf("image", "container_name", "working_dir", "ports", "environment", "volumes", "command", "entrypoint", "restart")
    private val SECURITY_COMPOSE_KEYS = setOf(
        "privileged", "cap_add", "cap_drop", "security_opt", "devices", "pid", "ipc", "user", "userns_mode", "group_add",
        "volumes_from", "read_only", "sysctls", "runtime", "cgroup", "uts",
    )

    /** Parses the first service from a `docker-compose.yml` snippet (zero third-party YAML deps). */
    fun parseCompose(yaml: String): ImportResult {
        val warnings = mutableListOf<Warning>()
        var inServices = false
        var servicesIndent = -1
        var serviceName = ""
        var serviceIndent = -1
        var keyIndent = -1
        var activeSection: String? = null

        var containerName = ""
        var image = ""
        var port = 0
        val env = LinkedHashMap<String, String>()
        val volumes = mutableListOf<VolumeMount>()
        val seenVolNames = HashSet<String>()
        var entrypoint = emptyList<String>()
        var args = emptyList<String>()
        var workdir: String? = null
        val longForm = Regex("^[a-z_]+:(\\s.*)?$")

        fun item(section: String, value: String) {
            if ((section == "ports" || section == "volumes") && longForm.matches(value)) {
                warnings += warning("A long-form %1 entry was skipped; add it by hand", section)
                return
            }
            when (section) {
                "ports" -> port = addPort(unquoteYaml(value), port, warnings)
                "environment" -> addEnv(unquoteYaml(value), env, warnings)
                "volumes" -> parseVolumeSpec(unquoteYaml(value), volumes, seenVolNames, warnings)
                "command" -> args = args + unquoteYaml(value)
                "entrypoint" -> entrypoint = entrypoint + unquoteYaml(value)
            }
        }

        for (rawLine in yaml.lines()) {
            val line = stripYamlComment(rawLine)
            if (line.trim().isEmpty()) continue
            val indent = line.indexOfFirst { !it.isWhitespace() }
            val content = line.trim()
            if (!inServices) {
                if (content == "services:") { inServices = true; servicesIndent = indent }
                continue
            }
            if (indent <= servicesIndent) break // another top-level key, such as volumes: or networks:
            if (serviceName.isEmpty()) {
                if (content.endsWith(":") && !content.startsWith("-")) {
                    serviceName = content.removeSuffix(":").trim().trim('"', '\'')
                    serviceIndent = indent
                }
                continue
            }
            if (indent <= serviceIndent) {
                warnings += warning("Compose file defines multiple services; imported the first one, %1", serviceName)
                break
            }
            if (keyIndent < 0) keyIndent = indent

            if (indent > keyIndent || content.startsWith("-")) {
                val section = activeSection ?: continue
                if (content.startsWith("-")) {
                    item(section, content.removePrefix("-").trim())
                } else if (section == "environment" && ':' in content) {
                    val key = content.substringBefore(':').trim().trim('"', '\'')
                    addEnv(key + "=" + unquoteYaml(content.substringAfter(':').trim()), env, warnings)
                }
                continue
            }

            activeSection = null
            if (':' !in content) continue
            val key = content.substringBefore(':').trim().trim('"', '\'')
            val value = content.substringAfter(':').trim()
            if (value.startsWith("|") || value.startsWith(">")) {
                warnings += warning(IGNORED, "$key: $value")
                continue
            }
            when (key) {
                "image" -> image = unquoteYaml(value)
                "container_name" -> containerName = unquoteYaml(value)
                "working_dir" -> workdir = unquoteYaml(value).ifEmpty { null }
                "ports", "environment", "volumes" -> when {
                    value.isEmpty() -> activeSection = key
                    value.startsWith("[") -> parseYamlStringOrList(value).forEach { item(key, it) }
                    else -> warnings += warning(IGNORED, "$key: $value")
                }
                "command" -> if (value.isEmpty()) activeSection = key else args = parseYamlStringOrList(value)
                "entrypoint" -> if (value.isEmpty()) activeSection = key else entrypoint = parseYamlStringOrList(value)
                "network_mode" -> warnings += warning(NETWORK, unquoteYaml(value))
                else -> if (key !in SILENT_COMPOSE_KEYS && value != "false") {
                    warnings += warning(if (key in SECURITY_COMPOSE_KEYS) NOT_APPLIED else IGNORED, key)
                }
            }
        }

        if (image.isEmpty()) throw IllegalArgumentException("No service with an \"image:\" field was found in the Compose YAML")
        if ("\${" in yaml) warnings += warning("Variables such as \${NAME} are not filled in; replace them by hand")
        if ("docker.sock" in yaml) warnings += warning(DOCKER_SOCKET, "docker.sock")

        val derivedName = containerName.ifEmpty { serviceName }.ifEmpty { defaultNameFromImage(image) }
        return ImportResult(
            CustomAppConfig(
                id = customId(derivedName),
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

    private const val DOCKER_SOCKET = "There is no Docker on the phone: %1 will not work"

    private fun defaultNameFromImage(image: String): String {
        val withoutDigest = image.substringBefore('@')
        val repo = withoutDigest.substringBeforeLast(':').let {
            if (withoutDigest.lastIndexOf(':') > withoutDigest.lastIndexOf('/')) it else withoutDigest
        }
        return repo.substringAfterLast('/').replaceFirstChar { it.uppercase() }
    }

    private fun addEnv(item: String, env: MutableMap<String, String>, warnings: MutableList<Warning>) {
        if ('=' !in item) {
            warnings += warning("Environment variable %1 has no value; set it by hand", item)
            return
        }
        val key = item.substringBefore('=').trim()
        if (ENV_KEY_RE.matches(key)) env[key] = item.substringAfter('=') else warnings += warning("Skipped invalid environment variable name %1", key)
    }

    /** Returns the port the card opens: [current] if already set, else the one [raw] publishes. */
    private fun addPort(raw: String, current: Int, warnings: MutableList<Warning>): Int {
        // Formats: "8080", "8080:80", "127.0.0.1:8080:80/tcp"
        val protocol = raw.substringAfter('/', "tcp").lowercase()
        val parts = raw.substringBefore('/').trim().split(':')
        val hostText = if (parts.size >= 2) parts[parts.size - 2] else parts.last()
        val hostPort = hostText.toIntOrNull()
        if (protocol != "tcp") warnings += warning("Port %1 is not TCP; only web ports can be opened from the card", raw)
        if (parts.size > 2) warnings += warning("The address in %1 is not applied: the app may listen on every interface", raw)
        if (hostPort == null) {
            warnings += warning("Skipped port %1: port ranges and variables are not supported", raw)
            return current
        }
        val containerPort = parts.last().toIntOrNull() ?: hostPort
        if (containerPort != hostPort) {
            warnings += warning("Without Docker networking, set the app to listen on port %1 (it listens on %2 by default)", "$hostPort", "$containerPort")
        }
        if (hostPort !in 1024..65535) {
            warnings += warning("Port %1 cannot be used: choose 1024 to 65535 and set the app to listen there", "$hostPort")
            return current
        }
        if (hostPort in RESERVED_PORTS) {
            warnings += warning("Port %1 is reserved by Homedroid; choose another port", "$hostPort")
            return current
        }
        if (protocol != "tcp") return current
        if (current != 0 && current != hostPort) {
            warnings += warning("Only one port is shown on the card (%1); %2 is not listed", "$current", "$hostPort")
            return current
        }
        return hostPort
    }

    private fun parseVolumeSpec(
        raw: String,
        out: MutableList<VolumeMount>,
        seenNames: MutableSet<String>,
        warnings: MutableList<Warning>,
    ) {
        val parts = raw.split(':')
        // A single path is an anonymous volume: give it a private folder.
        val host = if (parts.size < 2) "" else parts[0].trim()
        val guestRaw = (if (parts.size < 2) parts[0] else parts[1]).trim()
        if ("docker.sock" in raw) {
            warnings += warning(DOCKER_SOCKET, raw)
            return
        }
        val guest = try {
            normalizeGuestPath(guestRaw)
        } catch (e: IllegalArgumentException) {
            warnings += warning("Skipped volume %1: that container path cannot be used", raw)
            return
        }
        if (parts.getOrNull(2)?.split(',')?.contains("ro") == true) {
            warnings += warning("Read-only is not enforced: %1 is writable", guest)
        }
        if (out.any { it.guestPath == guest }) return
        val hostPath = host.startsWith("/") || host.startsWith(".") || host.startsWith("~") || host.startsWith("$")
        if (hostPath) warnings += warning("Phone folder %1 is not mounted at that path; a private app folder is used instead", host)
        val base = if (hostPath || host.isEmpty()) guest.substringAfterLast('/') else host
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
