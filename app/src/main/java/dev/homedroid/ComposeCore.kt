package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure Docker Compose (`compose.yaml`) parser, validator, and JSON codec for Homedroid's
 * native OCI Compose Stacks engine. Zero Android imports so it runs directly on the JVM.
 */
object ComposeCore {
    private val NAME_RE = Regex("^[a-z0-9][a-z0-9_-]{0,47}$")
    private val ENV_KEY_RE = Regex("^[A-Za-z_][A-Za-z0-9_]*$")
    /** The only host folders a stack may mount by path: shared storage, never Homedroid's own files or Android's. */
    private val HOST_ROOTS = listOf("/sdcard", "/storage")
    /** Guest folders proot fills from the phone. */
    private val BLOCKED_TARGETS = listOf("/proc", "/sys", "/dev", "/mnt/homedroid", "/data/data", "/system", "/apex", "/vendor", "/product")
    /** Folders an image can't start without; mounting something inside them is fine. */
    private val WHOLE_TARGETS = listOf("/", "/etc", "/bin", "/sbin", "/usr", "/lib", "/lib64")
    private val SLUG_BAD = Regex("[^a-z0-9]+")

    data class VolumeMount(val source: String, val target: String, val readOnly: Boolean = false)
    data class PortMapping(val hostPort: Int, val containerPort: Int, val raw: String)

    data class ServiceDef(
        val name: String,
        val image: String,
        val command: List<String>? = null,
        val entrypoint: List<String>? = null,
        val env: Map<String, String> = emptyMap(),
        val volumes: List<VolumeMount> = emptyList(),
        val ports: List<PortMapping> = emptyList(),
        val workingDir: String? = null,
        val dependsOn: List<String> = emptyList(),
        val restart: String = "unless-stopped",
    )

    data class StackDef(
        val id: String,
        val name: String,
        val yaml: String,
        val enabled: Boolean = true,
        val services: List<ServiceDef>,
        val createdAt: Long = 0L,
    )

    fun slugify(name: String): String {
        val slug = SLUG_BAD.replace(name.trim().lowercase(), "-").trim('-').take(40)
        require(slug.isNotEmpty()) { "Stack name must contain letters or digits" }
        return slug
    }

    fun daemonName(stackId: String, serviceName: String): String = "stack-$stackId-$serviceName"
    fun imageKey(stackId: String, serviceName: String): String = "stack-$stackId-$serviceName"

    /**
     * Parses a practical `compose.yaml` subset into validated [ServiceDef] entries.
     * Supports `services`, `image`, `command`, `entrypoint`, `environment` (map/list),
     * `volumes`, `ports`, `working_dir`, `depends_on` (list/map), and `restart`.
     */
    fun parseCompose(yaml: String): List<ServiceDef> {
        val rawLines = yaml.replace("\r\n", "\n").split('\n')
        val lines = rawLines.mapIndexedNotNull { idx, raw ->
            val stripped = stripComment(raw)
            if (stripped.isBlank()) null
            else Line(idx + 1, stripped.indexOfFirst { it != ' ' }, stripped.trim())
        }
        if (lines.isEmpty()) throw IllegalArgumentException("compose.yaml is empty")

        val svcIdx = lines.indexOfFirst { it.indent == 0 && it.text == "services:" }
        if (svcIdx < 0) throw IllegalArgumentException("Missing top-level 'services:' section")

        var i = svcIdx + 1
        val services = mutableListOf<ServiceDef>()
        var svcIndent = -1

        while (i < lines.size) {
            val l = lines[i]
            if (l.indent == 0) break // next top-level section (volumes:, networks:, etc.)
            if (svcIndent < 0) svcIndent = l.indent
            if (l.indent != svcIndent) {
                throw IllegalArgumentException("Line ${l.no}: unexpected indentation under services")
            }
            if (!l.text.endsWith(":")) {
                throw IllegalArgumentException("Line ${l.no}: expected service name followed by ':'")
            }
            val svcName = unquote(l.text.dropLast(1).trim())
            if (!NAME_RE.matches(svcName)) {
                throw IllegalArgumentException("Line ${l.no}: invalid service name '$svcName'")
            }
            if (services.any { it.name == svcName }) {
                throw IllegalArgumentException("Line ${l.no}: duplicate service '$svcName'")
            }
            i++
            val block = mutableListOf<Line>()
            while (i < lines.size && lines[i].indent > svcIndent) {
                block += lines[i]
                i++
            }
            services += parseService(svcName, block)
        }

        if (services.isEmpty()) throw IllegalArgumentException("No services defined under 'services:'")
        validateDependencies(services)
        return services
    }

    private data class Line(val no: Int, val indent: Int, val text: String)

    private fun parseService(name: String, block: List<Line>): ServiceDef {
        if (block.isEmpty()) throw IllegalArgumentException("Service '$name' has no configuration")
        val propIndent = block.first().indent
        var image: String? = null
        var command: List<String>? = null
        var entrypoint: List<String>? = null
        val env = linkedMapOf<String, String>()
        val volumes = mutableListOf<VolumeMount>()
        val ports = mutableListOf<PortMapping>()
        var workingDir: String? = null
        val dependsOn = mutableListOf<String>()
        var restart = "unless-stopped"

        var i = 0
        while (i < block.size) {
            val l = block[i]
            if (l.indent != propIndent) {
                throw IllegalArgumentException("Line ${l.no}: unexpected indentation in service '$name'")
            }
            val colon = l.text.indexOf(':')
            if (colon <= 0) {
                throw IllegalArgumentException("Line ${l.no}: expected 'key: value' in service '$name'")
            }
            val key = l.text.substring(0, colon).trim()
            val inlineVal = l.text.substring(colon + 1).trim()
            i++
            val children = mutableListOf<Line>()
            while (i < block.size && block[i].indent > propIndent) {
                children += block[i]
                i++
            }
            when (key) {
                "image" -> image = unquote(inlineVal).takeIf { it.isNotEmpty() }
                    ?.also { if (!CustomAppsCore.validImageRef(it)) throw IllegalArgumentException("Line ${l.no}: invalid image '$it'") }
                    ?: throw IllegalArgumentException("Line ${l.no}: service '$name' image cannot be empty")
                "working_dir" -> {
                    val wd = unquote(inlineVal)
                    if (!wd.startsWith("/") || wd.contains("..")) {
                        throw IllegalArgumentException("Line ${l.no}: invalid working_dir '$wd'")
                    }
                    workingDir = wd
                }
                "restart" -> restart = unquote(inlineVal).ifEmpty { "unless-stopped" }
                "command" -> command = parseArgList(inlineVal, children, l.no)
                "entrypoint" -> entrypoint = parseArgList(inlineVal, children, l.no)
                "environment" -> parseEnv(inlineVal, children, env, l.no)
                "volumes" -> {
                    for (item in parseStringList(inlineVal, children, l.no)) {
                        volumes += parseVolume(item, l.no)
                    }
                }
                "ports" -> {
                    for (item in parseStringList(inlineVal, children, l.no)) {
                        ports += parsePort(item, l.no)
                    }
                }
                "depends_on" -> parseDependsOn(inlineVal, children, dependsOn, l.no)
                else -> {
                    // Ignore unsupported Compose metadata keys (e.g. container_name, labels, networks, logging)
                    // so real-world compose.yaml files paste cleanly.
                }
            }
        }

        val finalImage = image ?: throw IllegalArgumentException("Service '$name' is missing required 'image'")
        return ServiceDef(
            name = name,
            image = finalImage,
            command = command,
            entrypoint = entrypoint,
            env = env,
            volumes = volumes,
            ports = ports,
            workingDir = workingDir,
            dependsOn = dependsOn.distinct(),
            restart = restart,
        )
    }

    private fun parseArgList(inlineVal: String, children: List<Line>, lineNo: Int): List<String> {
        if (inlineVal.startsWith("[") && inlineVal.endsWith("]")) {
            return parseInlineArray(inlineVal, lineNo)
        }
        if (inlineVal.isNotEmpty()) {
            return splitShellWords(unquote(inlineVal))
        }
        return parseStringList("", children, lineNo)
    }

    private fun parseStringList(inlineVal: String, children: List<Line>, lineNo: Int): List<String> {
        if (inlineVal.startsWith("[") && inlineVal.endsWith("]")) {
            return parseInlineArray(inlineVal, lineNo)
        }
        if (inlineVal.isNotEmpty()) return listOf(unquote(inlineVal))
        return children.map { c ->
            if (!c.text.startsWith("-")) {
                throw IllegalArgumentException("Line ${c.no}: expected list item starting with '-'")
            }
            unquote(c.text.removePrefix("-").trim())
        }
    }

    private fun parseEnv(inlineVal: String, children: List<Line>, out: MutableMap<String, String>, lineNo: Int) {
        if (inlineVal.startsWith("[") && inlineVal.endsWith("]")) {
            for (item in parseInlineArray(inlineVal, lineNo)) addEnvEntry(item, out, lineNo)
            return
        }
        for (c in children) {
            if (c.text.startsWith("-")) {
                addEnvEntry(unquote(c.text.removePrefix("-").trim()), out, c.no)
            } else {
                val colon = c.text.indexOf(':')
                if (colon <= 0) throw IllegalArgumentException("Line ${c.no}: invalid environment entry '${c.text}'")
                val k = unquote(c.text.substring(0, colon).trim())
                val v = unquote(c.text.substring(colon + 1).trim())
                if (!ENV_KEY_RE.matches(k)) throw IllegalArgumentException("Line ${c.no}: invalid environment name '$k'")
                out[k] = v
            }
        }
    }

    private fun addEnvEntry(entry: String, out: MutableMap<String, String>, lineNo: Int) {
        val eq = entry.indexOf('=')
        if (eq <= 0) throw IllegalArgumentException("Line $lineNo: environment list item must be KEY=VALUE")
        val k = entry.substring(0, eq).trim()
        if (!ENV_KEY_RE.matches(k)) throw IllegalArgumentException("Line $lineNo: invalid environment name '$k'")
        val v = entry.substring(eq + 1)
        out[k] = v
    }

    private fun parseDependsOn(inlineVal: String, children: List<Line>, out: MutableList<String>, lineNo: Int) {
        if (inlineVal.startsWith("[") && inlineVal.endsWith("]")) {
            out += parseInlineArray(inlineVal, lineNo)
            return
        }
        if (children.isEmpty()) return
        val firstIndent = children.first().indent
        for (c in children) {
            if (c.indent != firstIndent) continue // skip condition: service_started under map form
            if (c.text.startsWith("-")) {
                out += unquote(c.text.removePrefix("-").trim())
            } else if (c.text.endsWith(":")) {
                out += unquote(c.text.dropLast(1).trim())
            }
        }
    }

    private fun parseVolume(spec: String, lineNo: Int): VolumeMount {
        val parts = spec.split(':')
        if (parts.size !in 2..3) {
            throw IllegalArgumentException("Line $lineNo: invalid volume '$spec' (expected source:target[:ro|rw])")
        }
        val source = parts[0].trim()
        val target = parts[1].trim()
        val mode = parts.getOrNull(2)?.trim().orEmpty()
        if (source.isEmpty() || source.contains("..")) {
            throw IllegalArgumentException("Line $lineNo: unsafe volume source '$source'")
        }
        if (!target.startsWith("/") || target.contains("..")) {
            throw IllegalArgumentException("Line $lineNo: volume target must be a clean absolute path ('$target')")
        }
        if (source.startsWith("/") && HOST_ROOTS.none { source == it || source.startsWith("$it/") }) {
            throw IllegalArgumentException("Line $lineNo: '$source' can't be mounted; use a named volume or a folder under /sdcard or /storage")
        }
        if (source.removePrefix(".").trim('/').isEmpty()) {
            throw IllegalArgumentException("Line $lineNo: name the folder to mount instead of '$source'")
        }
        val cleanTarget = "/" + target.split('/').filter { it.isNotEmpty() && it != "." }.joinToString("/")
        if (cleanTarget in WHOLE_TARGETS || BLOCKED_TARGETS.any { cleanTarget == it || cleanTarget.startsWith("$it/") }) {
            throw IllegalArgumentException("Line $lineNo: a volume can't replace the system folder '$target'")
        }
        val ro = when (mode) {
            "", "rw" -> false
            "ro" -> true
            else -> throw IllegalArgumentException("Line $lineNo: unknown volume mode '$mode'")
        }
        return VolumeMount(source, target, ro)
    }

    private fun parsePort(spec: String, lineNo: Int): PortMapping {
        val clean = spec.substringBefore('/').trim()
        val parts = clean.split(':')
        val (hostStr, containerStr) = when (parts.size) {
            1 -> parts[0] to parts[0]
            2 -> parts[0] to parts[1]
            3 -> parts[1] to parts[2]
            else -> throw IllegalArgumentException("Line $lineNo: invalid port mapping '$spec'")
        }
        val host = hostStr.toIntOrNull()
            ?: throw IllegalArgumentException("Line $lineNo: invalid host port in '$spec'")
        val container = containerStr.toIntOrNull()
            ?: throw IllegalArgumentException("Line $lineNo: invalid container port in '$spec'")
        if (host !in 1..65535 || container !in 1..65535) {
            throw IllegalArgumentException("Line $lineNo: port out of range in '$spec'")
        }
        return PortMapping(host, container, spec)
    }

    private fun validateDependencies(services: List<ServiceDef>) {
        val byName = services.associateBy { it.name }
        for (s in services) {
            for (dep in s.dependsOn) {
                if (dep == s.name) throw IllegalArgumentException("Service '${s.name}' cannot depend on itself")
                if (dep !in byName) throw IllegalArgumentException("Service '${s.name}' depends_on unknown service '$dep'")
            }
        }
        val visited = mutableSetOf<String>()
        val stack = mutableListOf<String>()
        fun dfs(n: String) {
            if (n in stack) {
                val cycle = (stack.drop(stack.indexOf(n)) + n).joinToString(" -> ")
                throw IllegalArgumentException("depends_on cycle: $cycle")
            }
            if (!visited.add(n)) return
            stack += n
            for (dep in byName.getValue(n).dependsOn) dfs(dep)
            stack.removeAt(stack.lastIndex)
        }
        for (s in services) dfs(s.name)
    }

    /**
     * Resolves a volume [source] to a host directory path under [stackDirPath]/volumes/ for
     * named or relative sources, or returns the clean absolute path if explicitly rooted.
     */
    fun resolveHostVolume(stackDirPath: String, source: String): String {
        require(source.isNotEmpty() && !source.contains("..")) { "Unsafe volume source '$source'" }
        if (source.startsWith("/")) return source
        val clean = source.removePrefix("./").trim('/').replace('/', '_')
        require(clean.isNotEmpty() && !clean.contains("..")) { "Unsafe volume source '$source'" }
        return "$stackDirPath/volumes/$clean"
    }

    fun toJson(stack: StackDef): JSONObject = JSONObject()
        .put("id", stack.id)
        .put("name", stack.name)
        .put("yaml", stack.yaml)
        .put("enabled", stack.enabled)
        .put("createdAt", stack.createdAt)
        .put("services", JSONArray().apply {
            for (s in stack.services) {
                put(
                    JSONObject()
                        .put("name", s.name)
                        .put("image", s.image)
                        .put("command", s.command?.let { JSONArray(it) } ?: JSONObject.NULL)
                        .put("entrypoint", s.entrypoint?.let { JSONArray(it) } ?: JSONObject.NULL)
                        .put("env", JSONObject().apply { s.env.forEach { (k, v) -> put(k, v) } })
                        .put("volumes", JSONArray().apply {
                            s.volumes.forEach { v ->
                                put(JSONObject().put("source", v.source).put("target", v.target).put("readOnly", v.readOnly))
                            }
                        })
                        .put("ports", JSONArray().apply {
                            s.ports.forEach { p ->
                                put(JSONObject().put("hostPort", p.hostPort).put("containerPort", p.containerPort).put("raw", p.raw))
                            }
                        })
                        .put("workingDir", s.workingDir ?: JSONObject.NULL)
                        .put("dependsOn", JSONArray(s.dependsOn))
                        .put("restart", s.restart)
                )
            }
        })

    fun fromJson(o: JSONObject): StackDef {
        val svcs = mutableListOf<ServiceDef>()
        val arr = o.optJSONArray("services") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val s = arr.getJSONObject(i)
            val envObj = s.optJSONObject("env") ?: JSONObject()
            val env = linkedMapOf<String, String>()
            for (k in envObj.keys()) env[k] = envObj.optString(k)
            val vols = mutableListOf<VolumeMount>()
            val volArr = s.optJSONArray("volumes") ?: JSONArray()
            for (j in 0 until volArr.length()) {
                val v = volArr.getJSONObject(j)
                vols += VolumeMount(v.getString("source"), v.getString("target"), v.optBoolean("readOnly", false))
            }
            val ports = mutableListOf<PortMapping>()
            val portArr = s.optJSONArray("ports") ?: JSONArray()
            for (j in 0 until portArr.length()) {
                val p = portArr.getJSONObject(j)
                ports += PortMapping(p.getInt("hostPort"), p.getInt("containerPort"), p.optString("raw"))
            }
            svcs += ServiceDef(
                name = s.getString("name"),
                image = s.getString("image"),
                command = jsonStringList(s.optJSONArray("command")),
                entrypoint = jsonStringList(s.optJSONArray("entrypoint")),
                env = env,
                volumes = vols,
                ports = ports,
                workingDir = if (s.isNull("workingDir")) null else s.optString("workingDir").takeIf { it.isNotEmpty() },
                dependsOn = jsonStringList(s.optJSONArray("dependsOn")).orEmpty(),
                restart = s.optString("restart", "unless-stopped"),
            )
        }
        return StackDef(
            id = o.getString("id"),
            name = o.getString("name"),
            yaml = o.optString("yaml"),
            enabled = o.optBoolean("enabled", true),
            services = svcs,
            createdAt = o.optLong("createdAt", 0L),
        )
    }

    private fun jsonStringList(arr: JSONArray?): List<String>? =
        arr?.let { a -> (0 until a.length()).map { a.getString(it) } }

    private fun stripComment(raw: String): String {
        var inSingle = false
        var inDouble = false
        for (i in raw.indices) {
            val ch = raw[i]
            if (ch == '\'' && !inDouble) inSingle = !inSingle
            else if (ch == '"' && !inSingle && (i == 0 || raw[i - 1] != '\\')) inDouble = !inDouble
            else if (ch == '#' && !inSingle && !inDouble && (i == 0 || raw[i - 1].isWhitespace())) {
                return raw.substring(0, i)
            }
        }
        return raw
    }

    private fun unquote(s: String): String {
        val t = s.trim()
        if (t.length >= 2 && ((t.startsWith('"') && t.endsWith('"')) || (t.startsWith('\'') && t.endsWith('\'')))) {
            return t.substring(1, t.length - 1)
        }
        return t
    }

    private fun parseInlineArray(raw: String, lineNo: Int): List<String> {
        val inner = raw.substring(1, raw.length - 1).trim()
        if (inner.isEmpty()) return emptyList()
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var quote: Char? = null
        for (ch in inner) {
            when {
                quote != null -> {
                    if (ch == quote) quote = null else cur.append(ch)
                }
                ch == '"' || ch == '\'' -> quote = ch
                ch == ',' -> {
                    out += cur.toString().trim()
                    cur.setLength(0)
                }
                else -> cur.append(ch)
            }
        }
        if (quote != null) throw IllegalArgumentException("Line $lineNo: unclosed quote in inline array")
        out += cur.toString().trim()
        return out.filter { it.isNotEmpty() }
    }

    /** What [svc] runs from [image], or an empty list when there is nothing that can safely be started. */
    fun startCommand(svc: ServiceDef, image: ImageConfig): List<String> {
        val argv = CustomAppsCore.resolveArgv(image.entrypoint, image.cmd, svc.entrypoint, svc.command.orEmpty())
        return if (CustomAppsCore.safeArgv(argv) == argv) argv else emptyList()
    }

    private fun splitShellWords(cmd: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var quote: Char? = null
        for (ch in cmd) {
            when {
                quote != null -> if (ch == quote) quote = null else cur.append(ch)
                ch == '"' || ch == '\'' -> quote = ch
                ch.isWhitespace() -> if (cur.isNotEmpty()) { out += cur.toString(); cur.setLength(0) }
                else -> cur.append(ch)
            }
        }
        if (cur.isNotEmpty()) out += cur.toString()
        return out
    }
}
