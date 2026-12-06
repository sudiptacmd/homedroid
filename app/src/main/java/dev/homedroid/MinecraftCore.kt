package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The Paper server's on-disk settings, version/Java helpers, and PaperMC Fill v3 payload
 * parsers/script builders. All pure text, JSON, and file handling lives here without Android
 * imports so the dashboard, the phone app, and JVM unit tests share one implementation.
 */
object MinecraftCore {
    const val EULA_URL = "https://aka.ms/MinecraftEULA"
    const val FILL_BASE = "https://fill.papermc.io/v3"
    const val USER_AGENT = "Homedroid"

    /** The heap the run script gives Java when homedroid.txt doesn't say otherwise. */
    const val DEFAULT_MEMORY_MB = 1024
    const val MEMORY_MIN_MB = 512
    const val MEMORY_MAX_MB = 2048

    /** The players and online-mode defaults the run script writes to a fresh server.properties. */
    const val DEFAULT_PLAYERS = 5
    const val PLAYERS_MAX = 100

    /** The server list cuts the MOTD off after about this many characters. */
    const val MOTD_MAX = 59

    const val DEFAULT_JAVA_MAJOR = 25
    val SUPPORTED_JAVA_MAJORS = setOf(17, 21, 25)
    private const val MIN_VERSION_STR = "1.17.1"

    private val VERSION_RE = Regex("^[0-9]+\\.[0-9]+(?:\\.[0-9]+)?$")
    private val SHA256_RE = Regex("^[0-9a-f]{64}$")
    private val DOWNLOAD_URL_RE =
        Regex("^https://fill-data\\.papermc\\.io/v1/objects/[0-9a-f]{64}/[A-Za-z0-9._-]+\\.jar$")

    /** Phone-safe defaults matching the apps.json run script when server.properties doesn't exist yet. */
    private val DEFAULT_PROPERTIES = listOf(
        "online-mode=true",
        "enable-rcon=false",
        "max-players=$DEFAULT_PLAYERS",
        "view-distance=6",
        "simulation-distance=4",
    )

    /**
     * The module's Minecraft folder (`storage.path` in apps.json): an external storage folder
     * when the user moved it to an SD card or USB drive, otherwise inside the Alpine root.
     */
    fun dir(root: File, storageDir: String? = null) =
        storageDir?.takeIf { it.isNotBlank() }?.let(::File) ?: File(root, "srv/minecraft")

    private fun paperDir(root: File) = File(root, "opt/homedroid-paper")

    /** The installed jar's stamp (`<mcVersion>-<build>`), inside the Alpine root. */
    private fun versionFile(root: File) = File(paperDir(root), ".version")

    /** The Alpine Java major (`17`, `21`, or `25`) matching the installed Paper jar. */
    private fun javaFile(root: File) = File(paperDir(root), ".java")

    data class State(
        val eula: Boolean,
        val version: String?,
        val javaMajor: Int,
        val hasWorld: Boolean,
        val memoryMb: Int,
        val players: Int,
        val onlineMode: Boolean,
        val motd: String?,
    ) {
        fun toJson() = JSONObject()
            .put("eula", eula)
            .put("version", version ?: JSONObject.NULL)
            .put("javaMajor", javaMajor)
            .put("hasWorld", hasWorld)
            .put("memoryMb", memoryMb)
            .put("players", players)
            .put("onlineMode", onlineMode)
            .put("motd", motd ?: JSONObject.NULL)
            .put("memoryMin", MEMORY_MIN_MB)
            .put("memoryMax", MEMORY_MAX_MB)
    }

    data class Patch(
        val acceptEula: Boolean? = null,
        val memoryMb: Int? = null,
        val players: Int? = null,
        val onlineMode: Boolean? = null,
        val motd: String? = null,
    ) {
        val hasSettingsChange get() = memoryMb != null || players != null || onlineMode != null || motd != null
    }

    data class PaperBuild(
        val mcVersion: String,
        val build: Int,
        val stamp: String,
        val sha256: String,
        val downloadUrl: String,
        val javaMajor: Int,
        val javaPackage: String,
    )

    /** Fast check for whether the EULA has been accepted on disk. */
    fun isEulaAccepted(root: File, storageDir: String? = null): Boolean =
        eulaAccepted(File(dir(root, storageDir), "eula.txt"))

    /** Whether world data already exists in the Minecraft folder. */
    fun hasWorld(root: File, storageDir: String? = null): Boolean {
        val mcDir = dir(root, storageDir)
        return File(mcDir, "world").isDirectory ||
            File(mcDir, "world_nether").isDirectory ||
            File(mcDir, "world_the_end").isDirectory ||
            File(mcDir, "level.dat").isFile
    }

    /** Extracts the Minecraft version from an installed stamp such as `26.3-273` -> `26.3`. */
    fun minecraftVersion(stampOrVersion: String?): String? {
        val raw = stampOrVersion?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val mc = raw.substringBefore('-')
        return mc.takeIf(::isValidVersion)
    }

    fun isValidVersion(version: String): Boolean = VERSION_RE.matches(version.trim())

    fun parseVersionParts(version: String): List<Int>? {
        val clean = version.trim()
        if (!VERSION_RE.matches(clean)) return null
        return clean.split('.').map { it.toIntOrNull() ?: return null }
    }

    fun compareVersions(a: String, b: String): Int {
        val pa = parseVersionParts(a) ?: throw IllegalArgumentException("Invalid version: $a")
        val pb = parseVersionParts(b) ?: throw IllegalArgumentException("Invalid version: $b")
        val len = maxOf(pa.size, pb.size)
        for (i in 0 until len) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    /** Release versions supported by Alpine's Java 17 / 21 / 25 runtimes (1.17.1 and newer). */
    fun isSupportedReleaseVersion(version: String): Boolean {
        val clean = version.trim()
        return isValidVersion(clean) && compareVersions(clean, MIN_VERSION_STR) >= 0
    }

    fun isDowngrade(fromStampOrVersion: String?, toVersion: String): Boolean {
        val from = minecraftVersion(fromStampOrVersion) ?: return false
        val cleanTo = toVersion.trim()
        if (!isValidVersion(cleanTo)) return false
        return compareVersions(cleanTo, from) < 0
    }

    /** Maps Paper's minimum Java requirement onto Alpine v3.24 `openjdk*-jre-headless` packages. */
    fun javaPackageForMinimum(minJava: Int): Pair<Int, String> = when {
        minJava in 1..17 -> 17 to "openjdk17-jre-headless"
        minJava in 18..21 -> 21 to "openjdk21-jre-headless"
        minJava in 22..25 -> 25 to "openjdk25-jre-headless"
        else -> throw IllegalArgumentException("Unsupported Java version $minJava required by Paper")
    }

    /** Parses `/v3/projects/paper` and returns supported release versions ordered newest first. */
    fun parseProjectVersions(json: String): List<String> {
        val root = JSONObject(json)
        val versionsObj = root.optJSONObject("versions")
            ?: throw IllegalArgumentException("Missing versions object in PaperMC response")
        val seen = LinkedHashSet<String>()
        val keys = versionsObj.keys()
        while (keys.hasNext()) {
            val group = versionsObj.optJSONArray(keys.next()) ?: continue
            for (i in 0 until group.length()) {
                val ver = group.optString(i).trim()
                if (isSupportedReleaseVersion(ver)) seen.add(ver)
            }
        }
        return seen.sortedWith { a, b -> compareVersions(b, a) }
    }

    /** Parses `/v3/projects/paper/versions/{version}` to extract `version.java.version.minimum`. */
    fun parseVersionJavaMinimum(json: String): Int {
        val root = JSONObject(json)
        val min = root.optJSONObject("version")
            ?.optJSONObject("java")
            ?.optJSONObject("version")
            ?.optInt("minimum", -1)
            ?: -1
        if (min <= 0) throw IllegalArgumentException("Missing Java requirement in PaperMC version metadata")
        return min
    }

    /** Parses and strictly validates `/v3/projects/paper/versions/{version}/builds/latest`. */
    fun parseBuild(mcVersion: String, minJava: Int, json: String): PaperBuild {
        val cleanVersion = mcVersion.trim()
        require(isSupportedReleaseVersion(cleanVersion)) { "Unsupported Paper version: $mcVersion" }
        val root = JSONObject(json)
        val build = root.optInt("id", -1)
        require(build > 0) { "Invalid PaperMC build id" }
        val serverDefault = root.optJSONObject("downloads")?.optJSONObject("server:default")
            ?: throw IllegalArgumentException("Missing server download in PaperMC build")
        val url = serverDefault.optString("url").trim()
        val sha256 = serverDefault.optJSONObject("checksums")?.optString("sha256")?.trim()?.lowercase().orEmpty()
        require(SHA256_RE.matches(sha256)) { "Invalid SHA-256 checksum from PaperMC" }
        require(DOWNLOAD_URL_RE.matches(url)) { "Unexpected PaperMC download URL: $url" }
        require(url.contains("/objects/$sha256/")) { "PaperMC URL does not match its SHA-256 checksum" }
        val (javaMajor, javaPkg) = javaPackageForMinimum(minJava)
        return PaperBuild(
            mcVersion = cleanVersion,
            build = build,
            stamp = "$cleanVersion-$build",
            sha256 = sha256,
            downloadUrl = url,
            javaMajor = javaMajor,
            javaPackage = javaPkg,
        )
    }

    /** Validates `POST /api/modules/minecraft/version` request body and returns the chosen version. */
    fun parseVersionRequest(body: JSONObject): String {
        val raw = body.opt("version") as? String
            ?: throw IllegalArgumentException("version must be text")
        val clean = raw.trim()
        if (!isSupportedReleaseVersion(clean)) {
            throw IllegalArgumentException("Choose a supported Paper release version ($MIN_VERSION_STR or newer)")
        }
        return clean
    }

    /** Builds the Alpine install script for a validated [PaperBuild], keeping world data intact. */
    fun installBuildScript(build: PaperBuild): String {
        require(isSupportedReleaseVersion(build.mcVersion)) { "Invalid Paper version: ${build.mcVersion}" }
        require(build.build > 0 && build.stamp == "${build.mcVersion}-${build.build}") { "Invalid Paper build stamp" }
        require(SHA256_RE.matches(build.sha256)) { "Invalid Paper SHA-256" }
        require(DOWNLOAD_URL_RE.matches(build.downloadUrl)) { "Invalid Paper download URL" }
        require(build.javaMajor in SUPPORTED_JAVA_MAJORS) { "Unsupported Java runtime ${build.javaMajor}" }
        require(build.javaPackage == "openjdk${build.javaMajor}-jre-headless") { "Invalid Java package ${build.javaPackage}" }
        return """
            set -eu
            apk add --no-cache ${build.javaPackage} ca-certificates
            dir=/opt/homedroid-paper
            mkdir -p "${'$'}dir" /srv/minecraft
            chmod u+w "${'$'}dir" 2>/dev/null || true
            tmp=${'$'}(mktemp -d "${'$'}dir/.download.XXXXXX")
            trap 'rm -rf "${'$'}tmp"' EXIT
            wget -q -O "${'$'}tmp/paper.jar" '${build.downloadUrl}'
            printf '%s  %s\n' '${build.sha256}' "${'$'}tmp/paper.jar" | sha256sum -c -
            mv "${'$'}tmp/paper.jar" "${'$'}dir/paper.jar"
            printf '%s' '${build.stamp}' > "${'$'}dir/.version.new"
            printf '%s' '${build.javaMajor}' > "${'$'}dir/.java.new"
            rm -rf "${'$'}tmp"
            trap - EXIT
            mv "${'$'}dir/.java.new" "${'$'}dir/.java"
            mv "${'$'}dir/.version.new" "${'$'}dir/.version"
        """.trimIndent()
    }

    /** Parses and strictly validates the JSON payload for `POST /api/modules/minecraft/server`. */
    fun parsePatch(body: JSONObject): Patch {
        fun optBool(key: String): Boolean? {
            if (!body.has(key) || body.isNull(key)) return null
            return body.opt(key) as? Boolean
                ?: throw IllegalArgumentException("$key must be true or false")
        }
        fun optWholeInt(key: String): Int? {
            if (!body.has(key) || body.isNull(key)) return null
            val raw = body.opt(key)
            if (raw is Boolean || raw !is Number) {
                throw IllegalArgumentException("$key must be a whole number")
            }
            val d = raw.toDouble()
            if (!d.isFinite() || d % 1.0 != 0.0 || d < Int.MIN_VALUE || d > Int.MAX_VALUE) {
                throw IllegalArgumentException("$key must be a whole number")
            }
            return d.toInt()
        }
        val motd = when {
            !body.has("motd") -> null
            body.isNull("motd") -> ""
            else -> body.opt("motd") as? String
                ?: throw IllegalArgumentException("Server name must be text")
        }
        return Patch(
            acceptEula = optBool("acceptEula"),
            memoryMb = optWholeInt("memoryMb"),
            players = optWholeInt("players"),
            onlineMode = optBool("onlineMode"),
            motd = motd,
        )
    }

    /** Reads the files the module keeps in its Minecraft folder and Paper runtime metadata. */
    fun state(root: File, storageDir: String? = null): State {
        val dir = dir(root, storageDir)
        val props = readProperties(File(dir, "server.properties"))
        val version = versionFile(root).takeIf { it.isFile }?.readText()?.trim()?.ifEmpty { null }
        val javaMajor = readJavaMajor(javaFile(root), version)
        return State(
            eula = eulaAccepted(File(dir, "eula.txt")),
            version = version,
            javaMajor = javaMajor,
            hasWorld = hasWorld(root, storageDir),
            memoryMb = readMemory(File(dir, "homedroid.txt")),
            players = (props["max-players"]?.toIntOrNull() ?: DEFAULT_PLAYERS).coerceIn(1, PLAYERS_MAX),
            onlineMode = props["online-mode"]?.equals("true", ignoreCase = true) ?: true,
            motd = props["motd"]?.ifEmpty { null },
        )
    }

    private fun readJavaMajor(file: File, versionStamp: String?): Int {
        val recorded = file.takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull()
        if (recorded in SUPPORTED_JAVA_MAJORS) return recorded!!
        val mc = minecraftVersion(versionStamp) ?: return DEFAULT_JAVA_MAJOR
        return when {
            compareVersions(mc, "1.20.5") < 0 -> 17
            compareVersions(mc, "26.0") < 0 -> 21
            else -> 25
        }
    }

    /**
     * Applies the settings the module card sent, validating each one and leaving every field it
     * didn't send alone. [acceptEula] only turns the gate on; un-accepting means editing the
     * file, the same as the EULA itself. Returns the state after the change.
     */
    fun apply(
        root: File,
        storageDir: String? = null,
        acceptEula: Boolean? = null,
        memoryMb: Int? = null,
        players: Int? = null,
        onlineMode: Boolean? = null,
        motd: String? = null,
    ): State {
        if (memoryMb != null && memoryMb !in MEMORY_MIN_MB..MEMORY_MAX_MB)
            throw IllegalArgumentException("Memory must be between $MEMORY_MIN_MB and $MEMORY_MAX_MB MB")
        if (players != null && players !in 1..PLAYERS_MAX)
            throw IllegalArgumentException("Players must be between 1 and $PLAYERS_MAX")
        if (motd != null) {
            val clean = motd.trim().replace(Regex("[\\r\\n]+"), " ")
            if (clean.length > MOTD_MAX)
                throw IllegalArgumentException("The server name must be $MOTD_MAX characters or fewer")
        }
        val dir = dir(root, storageDir).also { it.mkdirs() }
        if (acceptEula == true) File(dir, "eula.txt").writeText("# $EULA_URL\neula=true\n")
        if (memoryMb != null) File(dir, "homedroid.txt").writeText("xmx-mb=$memoryMb\n")
        if (players != null || onlineMode != null || motd != null) {
            val changes = buildMap<String, String?> {
                players?.let { put("max-players", it.toString()) }
                onlineMode?.let { put("online-mode", it.toString()) }
                motd?.let { trimmed ->
                    val clean = trimmed.trim().replace(Regex("[\\r\\n]+"), " ")
                    put("motd", clean.ifEmpty { null })
                }
            }
            writeProperties(File(dir, "server.properties"), changes)
        }
        return state(root, storageDir)
    }

    fun versionListJson(state: State, versions: List<String>): JSONObject = JSONObject()
        .put("current", state.version ?: JSONObject.NULL)
        .put("currentVersion", minecraftVersion(state.version) ?: JSONObject.NULL)
        .put("javaMajor", state.javaMajor)
        .put("hasWorld", state.hasWorld)
        .put("versions", JSONArray(versions))

    /** Exactly the line the run script's `grep -q '^eula=true$'` looks for (tolerating CRLF). */
    private fun eulaAccepted(file: File): Boolean =
        file.isFile && file.readLines().any { it.trimEnd('\r') == "eula=true" }

    /** The heap from homedroid.txt, as the run script reads it; anything else falls back. */
    private fun readMemory(file: File): Int {
        if (!file.isFile) return DEFAULT_MEMORY_MB
        val mb = file.readLines().firstNotNullOfOrNull { line ->
            Regex("^xmx-mb=(\\d{1,7})$").find(line.trimEnd('\r'))?.groupValues?.get(1)?.toIntOrNull()
        }
        return mb?.coerceIn(MEMORY_MIN_MB, MEMORY_MAX_MB) ?: DEFAULT_MEMORY_MB
    }

    /** server.properties as a map; comments and unknown keys are not its business. */
    private fun readProperties(file: File): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        if (!file.isFile) return map
        for (line in file.readLines()) {
            val key = propertyKey(line) ?: continue
            val trimmed = line.trim()
            map[key] = trimmed.substring(trimmed.indexOf('=') + 1)
        }
        return map
    }

    /**
     * Rewrites server.properties one line at a time so comments, blank lines and unknown keys
     * survive: changed keys are replaced where they are, missing ones appended, and a null
     * value removes the line. When server.properties does not exist yet, seeds phone-safe
     * defaults so pre-EULA saves never drop view-distance=6 or simulation-distance=4.
     */
    private fun writeProperties(file: File, changes: Map<String, String?>) {
        val written = changes.keys.associateWith { false }.toMutableMap()
        val lines = ArrayList<String>()
        val sourceLines = if (file.isFile) file.readLines() else DEFAULT_PROPERTIES
        for (line in sourceLines) {
            val key = propertyKey(line)
            if (key != null && key in changes) {
                val value = changes[key]
                if (value == null) continue // removed
                if (written[key] == true) continue // a repeated key keeps the first write
                written[key] = true
                lines.add("$key=$value")
            } else {
                lines.add(line)
            }
        }
        for ((key, value) in changes) if (value != null && !written[key]!!) lines.add("$key=$value")
        file.writeText(lines.joinToString("") { "$it\n" })
    }

    /** The key of a `key=value` line, or null for comments, blanks and anything else. */
    private fun propertyKey(line: String): String? {
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("#")) return null
        val i = trimmed.indexOf('=')
        if (i <= 0) return null
        return trimmed.substring(0, i).trim()
    }
}
