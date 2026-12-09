package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream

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

    /** Phones at or below this much RAM (a Galaxy A12 with 3-4 GB) get the low-memory tips. */
    const val LOW_RAM_PHONE_MB = 4096L

    const val PROFILE_LOW_RAM = "low-ram"
    const val PROFILE_BALANCED = "balanced"
    const val PROFILE_CUSTOM = "custom"
    val PERFORMANCE_PROFILES = setOf(PROFILE_LOW_RAM, PROFILE_BALANCED, PROFILE_CUSTOM)

    const val VIEW_DISTANCE_MIN = 2
    const val VIEW_DISTANCE_MAX = 10
    const val SIMULATION_DISTANCE_MIN = 2
    const val SIMULATION_DISTANCE_MAX = 8

    /** `server.properties` reads -1 as "compress nothing"; anything else has to sit in 64..1024. */
    const val NET_COMPRESSION_UNSET = -1
    const val NET_COMPRESSION_MIN = 64
    const val NET_COMPRESSION_MAX = 1024

    const val GC_PROFILE_DEFAULT = "default"
    const val GC_PROFILE_LOW_RAM_G1GC = "low-ram-g1gc"
    val GC_PROFILES = setOf(GC_PROFILE_DEFAULT, GC_PROFILE_LOW_RAM_G1GC)

    const val ENTITY_DENSITY_MINIMAL = "minimal"
    const val ENTITY_DENSITY_REDUCED = "reduced"
    const val ENTITY_DENSITY_DEFAULT = "default"
    val ENTITY_DENSITIES = setOf(ENTITY_DENSITY_MINIMAL, ENTITY_DENSITY_REDUCED, ENTITY_DENSITY_DEFAULT)

    const val RESOURCE_PACK_URL_MAX = 512
    const val RESOURCE_PACK_PROMPT_MAX = 120

    /** Uploaded plugin jars are capped so a phone never fills its storage with one file. */
    const val PLUGIN_MAX_BYTES = 64L * 1024L * 1024L

    private const val DEFAULT_NETWORK_COMPRESSION = 256

    private const val PROFILE_ERROR = "The performance profile must be low-ram, balanced or custom"
    private const val VIEW_DISTANCE_ERROR = "View distance must be between 2 and 10"
    private const val SIMULATION_DISTANCE_ERROR = "Simulation distance must be between 2 and 8"
    private const val NET_COMPRESSION_ERROR = "Network compression must be -1 or between 64 and 1024"
    private const val GC_PROFILE_ERROR = "The GC profile must be default or low-ram-g1gc"
    private const val ENTITY_DENSITY_ERROR = "Entity density must be minimal, reduced or default"
    private const val RESOURCE_PACK_URL_ERROR =
        "The resource pack link must start with http:// or https:// and be 512 characters or fewer"
    private const val RESOURCE_PACK_SHA1_ERROR = "The resource pack SHA-1 must be 40 lowercase hex characters"
    private const val RESOURCE_PACK_PROMPT_ERROR = "The resource pack prompt must be 120 characters or fewer"
    private const val PLUGIN_NAME_ERROR = "Plugin name must be a .jar file name"
    private const val PLUGIN_SIZE_ERROR = "Plugins must be 64 MB or smaller"
    private const val PLUGIN_CONTENT_ERROR = "That file isn't a plugin .jar"
    private const val PLUGIN_NAME_MISSING_ERROR = "name must be text"

    const val DEFAULT_JAVA_MAJOR = 25
    val SUPPORTED_JAVA_MAJORS = setOf(17, 21, 25)
    private const val MIN_VERSION_STR = "1.17.1"

    private val VERSION_RE = Regex("^[0-9]+\\.[0-9]+(?:\\.[0-9]+)?$")
    private val SHA256_RE = Regex("^[0-9a-f]{64}$")
    private val DOWNLOAD_URL_RE =
        Regex("^https://fill-data\\.papermc\\.io/v1/objects/[0-9a-f]{64}/[A-Za-z0-9._-]+\\.jar$")
    private val SHA1_RE = Regex("^[0-9a-f]{40}$")
    private val PLUGIN_NAME_RE = Regex("^[A-Za-z0-9][A-Za-z0-9._-]*\\.jar$")
    private val LINE_BREAK_RE = Regex("[\\r\\n]+")
    private val YAML_LINE_RE = Regex("^( *)([A-Za-z0-9_.-]+):(?:\\s*(.*))?$")

    /** Every jar is a ZIP, so the first four bytes of a real plugin are always "PK\u0003\u0004". */
    private val ZIP_MAGIC = byteArrayOf(0x50, 0x4B, 0x03, 0x04)

    /** Phone-safe defaults matching the apps.json run script when server.properties doesn't exist yet. */
    private val DEFAULT_PROPERTIES = listOf(
        "online-mode=true",
        "enable-rcon=false",
        "max-players=$DEFAULT_PLAYERS",
        "view-distance=6",
        "simulation-distance=4",
    )

    /** The optimization values the low-RAM preset writes, keyed like the settings API names them. */
    private val LOW_RAM_PRESET = mapOf<String, Any?>(
        "viewDistance" to 4,
        "simulationDistance" to 3,
        "allowNether" to false,
        "networkCompressionThreshold" to 512,
        "gcProfile" to GC_PROFILE_LOW_RAM_G1GC,
        "entityDensity" to ENTITY_DENSITY_REDUCED,
    )

    /** The optimization values the balanced preset writes, and the fresh-install defaults. */
    private val BALANCED_PRESET = mapOf<String, Any?>(
        "viewDistance" to 6,
        "simulationDistance" to 4,
        "allowNether" to true,
        "networkCompressionThreshold" to DEFAULT_NETWORK_COMPRESSION,
        "gcProfile" to GC_PROFILE_DEFAULT,
        "entityDensity" to ENTITY_DENSITY_DEFAULT,
    )

    /** Whether the phone the server would run on is small enough to suggest the low-RAM preset. */
    fun isLowRamPhone(totalRamMb: Long): Boolean = totalRamMb in 1..LOW_RAM_PHONE_MB

    /**
     * The optimization values [profile] writes. `custom` writes nothing on its own; a phone-only
     * setting such as `memoryMb` is never part of a preset.
     */
    fun presetValues(profile: String): Map<String, Any?> = when (profile) {
        PROFILE_LOW_RAM -> LOW_RAM_PRESET
        PROFILE_BALANCED -> BALANCED_PRESET
        PROFILE_CUSTOM -> emptyMap()
        else -> throw IllegalArgumentException(PROFILE_ERROR)
    }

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
        val performanceProfile: String = PROFILE_BALANCED,
        val viewDistance: Int = 6,
        val simulationDistance: Int = 4,
        val allowNether: Boolean = true,
        val networkCompressionThreshold: Int = DEFAULT_NETWORK_COMPRESSION,
        val gcProfile: String = GC_PROFILE_DEFAULT,
        val entityDensity: String = ENTITY_DENSITY_DEFAULT,
        val resourcePack: String? = null,
        val resourcePackSha1: String? = null,
        val requireResourcePack: Boolean = false,
        val resourcePackPrompt: String? = null,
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
            .put("performanceProfile", performanceProfile)
            .put("viewDistance", viewDistance)
            .put("simulationDistance", simulationDistance)
            .put("allowNether", allowNether)
            .put("networkCompressionThreshold", networkCompressionThreshold)
            .put("gcProfile", gcProfile)
            .put("entityDensity", entityDensity)
            .put("resourcePack", resourcePack ?: JSONObject.NULL)
            .put("resourcePackSha1", resourcePackSha1 ?: JSONObject.NULL)
            .put("requireResourcePack", requireResourcePack)
            .put("resourcePackPrompt", resourcePackPrompt ?: JSONObject.NULL)
            .put("memoryMin", MEMORY_MIN_MB)
            .put("memoryMax", MEMORY_MAX_MB)
    }

    data class Patch(
        val acceptEula: Boolean? = null,
        val memoryMb: Int? = null,
        val players: Int? = null,
        val onlineMode: Boolean? = null,
        val motd: String? = null,
        val performanceProfile: String? = null,
        val viewDistance: Int? = null,
        val simulationDistance: Int? = null,
        val allowNether: Boolean? = null,
        val networkCompressionThreshold: Int? = null,
        val gcProfile: String? = null,
        val entityDensity: String? = null,
        val resourcePack: String? = null,
        val resourcePackSha1: String? = null,
        val requireResourcePack: Boolean? = null,
        val resourcePackPrompt: String? = null,
    ) {
        val hasSettingsChange get() = memoryMb != null || players != null || onlineMode != null ||
            motd != null || performanceProfile != null || viewDistance != null ||
            simulationDistance != null || allowNether != null || networkCompressionThreshold != null ||
            gcProfile != null || entityDensity != null || resourcePack != null ||
            resourcePackSha1 != null || requireResourcePack != null || resourcePackPrompt != null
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
        fun optChoice(key: String, allowed: Set<String>, message: String): String? {
            if (!body.has(key) || body.isNull(key)) return null
            val value = body.opt(key) as? String
            if (value == null || value !in allowed) throw IllegalArgumentException(message)
            return value
        }
        /** Settings the user can clear: JSON null or `""` removes the line instead of leaving it. */
        fun optClearable(key: String, message: String, clean: (String) -> String): String? = when {
            !body.has(key) -> null
            body.isNull(key) -> ""
            else -> clean(body.opt(key) as? String ?: throw IllegalArgumentException(message))
        }
        return Patch(
            acceptEula = optBool("acceptEula"),
            memoryMb = optWholeInt("memoryMb"),
            players = optWholeInt("players"),
            onlineMode = optBool("onlineMode"),
            motd = motd,
            performanceProfile = optChoice("performanceProfile", PERFORMANCE_PROFILES, PROFILE_ERROR),
            viewDistance = optWholeInt("viewDistance")?.also {
                if (it !in VIEW_DISTANCE_MIN..VIEW_DISTANCE_MAX) throw IllegalArgumentException(VIEW_DISTANCE_ERROR)
            },
            simulationDistance = optWholeInt("simulationDistance")?.also {
                if (it !in SIMULATION_DISTANCE_MIN..SIMULATION_DISTANCE_MAX) {
                    throw IllegalArgumentException(SIMULATION_DISTANCE_ERROR)
                }
            },
            allowNether = optBool("allowNether"),
            networkCompressionThreshold = optWholeInt("networkCompressionThreshold")?.also {
                if (it != NET_COMPRESSION_UNSET && it !in NET_COMPRESSION_MIN..NET_COMPRESSION_MAX) {
                    throw IllegalArgumentException(NET_COMPRESSION_ERROR)
                }
            },
            gcProfile = optChoice("gcProfile", GC_PROFILES, GC_PROFILE_ERROR),
            entityDensity = optChoice("entityDensity", ENTITY_DENSITIES, ENTITY_DENSITY_ERROR),
            resourcePack = optClearable("resourcePack", RESOURCE_PACK_URL_ERROR) { cleanResourcePack(it) },
            resourcePackSha1 = optClearable("resourcePackSha1", RESOURCE_PACK_SHA1_ERROR) { cleanResourcePackSha1(it) },
            requireResourcePack = optBool("requireResourcePack"),
            resourcePackPrompt = optClearable("resourcePackPrompt", RESOURCE_PACK_PROMPT_ERROR) {
                cleanResourcePackPrompt(it)
            },
        )
    }

    /** Reads the files the module keeps in its Minecraft folder and Paper runtime metadata. */
    fun state(root: File, storageDir: String? = null): State {
        val dir = dir(root, storageDir)
        val props = readProperties(File(dir, "server.properties"))
        val settings = File(dir, "homedroid.txt")
        val version = versionFile(root).takeIf { it.isFile }?.readText()?.trim()?.ifEmpty { null }
        val javaMajor = readJavaMajor(javaFile(root), version)
        val viewDistance = (props["view-distance"]?.toIntOrNull() ?: 6)
            .coerceIn(VIEW_DISTANCE_MIN, VIEW_DISTANCE_MAX)
        val simulationDistance = (props["simulation-distance"]?.toIntOrNull() ?: 4)
            .coerceIn(SIMULATION_DISTANCE_MIN, SIMULATION_DISTANCE_MAX)
        val allowNether = props["allow-nether"]?.equals("true", ignoreCase = true) ?: true
        val compression = props["network-compression-threshold"]?.toIntOrNull()
            ?.takeIf { it == NET_COMPRESSION_UNSET || it in NET_COMPRESSION_MIN..NET_COMPRESSION_MAX }
            ?: DEFAULT_NETWORK_COMPRESSION
        val gcProfile = settingValue(settings, "gc-profile")
            ?.takeIf { it in GC_PROFILES } ?: GC_PROFILE_DEFAULT
        val entityDensity = settingValue(settings, "entity-density")
            ?.takeIf { it in ENTITY_DENSITIES } ?: ENTITY_DENSITY_DEFAULT
        return State(
            eula = eulaAccepted(File(dir, "eula.txt")),
            version = version,
            javaMajor = javaMajor,
            hasWorld = hasWorld(root, storageDir),
            memoryMb = readMemory(settings),
            players = (props["max-players"]?.toIntOrNull() ?: DEFAULT_PLAYERS).coerceIn(1, PLAYERS_MAX),
            onlineMode = props["online-mode"]?.equals("true", ignoreCase = true) ?: true,
            motd = props["motd"]?.ifEmpty { null },
            performanceProfile = settingValue(settings, "performance-profile")
                ?.takeIf { it in PERFORMANCE_PROFILES }
                ?: matchProfile(viewDistance, simulationDistance, allowNether, compression, gcProfile, entityDensity),
            viewDistance = viewDistance,
            simulationDistance = simulationDistance,
            allowNether = allowNether,
            networkCompressionThreshold = compression,
            gcProfile = gcProfile,
            entityDensity = entityDensity,
            resourcePack = props["resource-pack"]?.ifEmpty { null },
            resourcePackSha1 = props["resource-pack-sha1"]?.ifEmpty { null },
            requireResourcePack = props["require-resource-pack"]?.equals("true", ignoreCase = true) ?: false,
            resourcePackPrompt = props["resource-pack-prompt"]?.ifEmpty { null },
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
     * file, the same as the EULA itself. A `low-ram` or `balanced` [performanceProfile] fills in
     * the optimization fields the call itself leaves out. Returns the state after the change.
     */
    fun apply(
        root: File,
        storageDir: String? = null,
        acceptEula: Boolean? = null,
        memoryMb: Int? = null,
        players: Int? = null,
        onlineMode: Boolean? = null,
        motd: String? = null,
        performanceProfile: String? = null,
        viewDistance: Int? = null,
        simulationDistance: Int? = null,
        allowNether: Boolean? = null,
        networkCompressionThreshold: Int? = null,
        gcProfile: String? = null,
        entityDensity: String? = null,
        resourcePack: String? = null,
        resourcePackSha1: String? = null,
        requireResourcePack: Boolean? = null,
        resourcePackPrompt: String? = null,
    ): State {
        // Validate every field before touching the disk so a bad one never half-writes the folder.
        if (memoryMb != null && memoryMb !in MEMORY_MIN_MB..MEMORY_MAX_MB)
            throw IllegalArgumentException("Memory must be between $MEMORY_MIN_MB and $MEMORY_MAX_MB MB")
        if (players != null && players !in 1..PLAYERS_MAX)
            throw IllegalArgumentException("Players must be between 1 and $PLAYERS_MAX")
        if (motd != null && cleanLineBreaks(motd).length > MOTD_MAX)
            throw IllegalArgumentException("The server name must be $MOTD_MAX characters or fewer")
        if (performanceProfile != null && performanceProfile !in PERFORMANCE_PROFILES)
            throw IllegalArgumentException(PROFILE_ERROR)
        if (viewDistance != null && viewDistance !in VIEW_DISTANCE_MIN..VIEW_DISTANCE_MAX)
            throw IllegalArgumentException(VIEW_DISTANCE_ERROR)
        if (simulationDistance != null && simulationDistance !in SIMULATION_DISTANCE_MIN..SIMULATION_DISTANCE_MAX)
            throw IllegalArgumentException(SIMULATION_DISTANCE_ERROR)
        if (networkCompressionThreshold != null && networkCompressionThreshold != NET_COMPRESSION_UNSET &&
            networkCompressionThreshold !in NET_COMPRESSION_MIN..NET_COMPRESSION_MAX
        ) throw IllegalArgumentException(NET_COMPRESSION_ERROR)
        if (gcProfile != null && gcProfile !in GC_PROFILES) throw IllegalArgumentException(GC_PROFILE_ERROR)
        if (entityDensity != null && entityDensity !in ENTITY_DENSITIES)
            throw IllegalArgumentException(ENTITY_DENSITY_ERROR)
        val cleanPack = resourcePack?.let(::cleanResourcePack)
        val cleanSha1 = resourcePackSha1?.let(::cleanResourcePackSha1)
        val cleanPrompt = resourcePackPrompt?.let(::cleanResourcePackPrompt)

        // A preset only fills the optimization fields this call didn't set itself.
        val preset = performanceProfile?.takeIf { it != PROFILE_CUSTOM }?.let(::presetValues).orEmpty()
        val newViewDistance = viewDistance ?: preset["viewDistance"] as? Int
        val newSimulationDistance = simulationDistance ?: preset["simulationDistance"] as? Int
        val newAllowNether = allowNether ?: preset["allowNether"] as? Boolean
        val newCompression = networkCompressionThreshold ?: preset["networkCompressionThreshold"] as? Int
        val newGcProfile = gcProfile ?: preset["gcProfile"] as? String
        val newEntityDensity = entityDensity ?: preset["entityDensity"] as? String

        val dir = dir(root, storageDir).also { it.mkdirs() }
        if (acceptEula == true) File(dir, "eula.txt").writeText("# $EULA_URL\neula=true\n")

        val settings = LinkedHashMap<String, String>()
        memoryMb?.let { settings["xmx-mb"] = it.toString() }
        newGcProfile?.let { settings["gc-profile"] = it }
        newEntityDensity?.let { settings["entity-density"] = it }
        performanceProfile?.let { settings["performance-profile"] = it }
        if (settings.isNotEmpty()) writeSettings(File(dir, "homedroid.txt"), settings)

        val changes = LinkedHashMap<String, String?>()
        players?.let { changes["max-players"] = it.toString() }
        onlineMode?.let { changes["online-mode"] = it.toString() }
        motd?.let { changes["motd"] = cleanLineBreaks(it).ifEmpty { null } }
        newViewDistance?.let { changes["view-distance"] = it.toString() }
        newSimulationDistance?.let { changes["simulation-distance"] = it.toString() }
        newAllowNether?.let { changes["allow-nether"] = it.toString() }
        newCompression?.let { changes["network-compression-threshold"] = it.toString() }
        requireResourcePack?.let { changes["require-resource-pack"] = it.toString() }
        if (cleanPack != null) {
            // Clearing the link drops the checksum and prompt it belonged to; the client would ignore them.
            changes["resource-pack"] = cleanPack.ifEmpty { null }
            if (cleanPack.isEmpty()) {
                changes["resource-pack-sha1"] = null
                changes["resource-pack-prompt"] = null
            }
        }
        if (cleanSha1 != null) changes["resource-pack-sha1"] = cleanSha1.ifEmpty { null }
        if (cleanPrompt != null) changes["resource-pack-prompt"] = cleanPrompt.ifEmpty { null }
        if (changes.isNotEmpty()) writeProperties(File(dir, "server.properties"), changes)

        newEntityDensity?.let { writeEntityDensity(dir, it) }

        // Without an explicit preset the profile is whatever the resulting fields add up to.
        if (performanceProfile == null && (viewDistance != null || simulationDistance != null ||
                allowNether != null || networkCompressionThreshold != null || gcProfile != null ||
                entityDensity != null)
        ) {
            val saved = state(root, storageDir)
            val derived = matchProfile(
                saved.viewDistance,
                saved.simulationDistance,
                saved.allowNether,
                saved.networkCompressionThreshold,
                saved.gcProfile,
                saved.entityDensity,
            )
            writeSettings(File(dir, "homedroid.txt"), mapOf("performance-profile" to derived))
        }
        return state(root, storageDir)
    }

    /** What a settings combination is expected to want from the phone: RAM, CPU, and advice. */
    data class LoadEstimate(val estimatedMb: Int, val cpuTier: String, val tips: List<String>) {
        fun toJson() = JSONObject()
            .put("estimatedMb", estimatedMb)
            .put("cpuTier", cpuTier)
            .put("tips", JSONArray(tips))
    }

    /**
     * Estimates the heap and CPU tier [state]'s settings need, plus the advice ids a phone with
     * little RAM should show. The web dashboard mirrors this formula so both read the same way.
     */
    fun estimateLoad(state: State, lowRamPhone: Boolean): LoadEstimate {
        var score = when {
            state.viewDistance <= 3 -> 0
            state.viewDistance <= 5 -> 1
            state.viewDistance <= 7 -> 2
            else -> 3
        }
        score += when {
            state.simulationDistance <= 3 -> 0
            state.simulationDistance <= 5 -> 1
            else -> 2
        }
        score += when (state.entityDensity) {
            ENTITY_DENSITY_MINIMAL -> 0
            ENTITY_DENSITY_REDUCED -> 1
            else -> 2
        }
        if (state.allowNether) score += 1
        score += when {
            state.players <= 5 -> 0
            state.players <= 12 -> 1
            else -> 2
        }
        if (state.networkCompressionThreshold == NET_COMPRESSION_UNSET) score += 1
        val cpuTier = when {
            score >= 7 -> "high"
            score >= 4 -> "medium"
            else -> "low"
        }
        val tips = ArrayList<String>()
        if (lowRamPhone) {
            if (state.memoryMb > 1280) tips.add("memory")
            if (state.allowNether) tips.add("nether")
            if (state.viewDistance > 5) tips.add("viewDistance")
        }
        return LoadEstimate(state.memoryMb + 256, cpuTier, tips)
    }

    /** [estimateLoad] as the `load` object the module endpoints serve. */
    fun loadJson(state: State, lowRamPhone: Boolean): JSONObject = estimateLoad(state, lowRamPhone).toJson()

    /** One jar in the module's `plugins` folder; disabled plugins sit on disk as `x.jar.disabled`. */
    data class PluginInfo(val name: String, val enabled: Boolean, val sizeBytes: Long) {
        fun toJson() = JSONObject()
            .put("name", name)
            .put("enabled", enabled)
            .put("sizeBytes", sizeBytes)
    }

    /** The plugins in `<minecraft dir>/plugins`, named without the `.disabled` suffix. */
    fun listPlugins(root: File, storageDir: String? = null): List<PluginInfo> {
        val folder = pluginsDir(root, storageDir)
        if (!folder.isDirectory) return emptyList()
        return folder.listFiles().orEmpty()
            .filter { it.isFile }
            .mapNotNull { file ->
                val name = file.name
                val enabled = !name.endsWith(".disabled")
                val jar = if (enabled) name else name.removeSuffix(".disabled")
                if (!PLUGIN_NAME_RE.matches(jar)) null else PluginInfo(jar, enabled, file.length())
            }
            .sortedBy { it.name.lowercase() }
    }

    /**
     * Enables or disables one plugin by renaming it between `x.jar` and `x.jar.disabled`. The
     * name has to be a single `.jar` file name, and both ends have to stay inside `plugins/`.
     */
    fun togglePlugin(root: File, storageDir: String? = null, name: String, enabled: Boolean): PluginInfo {
        val folder = pluginsDir(root, storageDir)
        val jar = name.trim().removeSuffix(".disabled")
        if (!PLUGIN_NAME_RE.matches(jar)) throw IllegalArgumentException(PLUGIN_NAME_ERROR)
        val base = folder.canonicalFile
        val source = File(folder, if (enabled) "$jar.disabled" else jar)
        val target = File(folder, if (enabled) jar else "$jar.disabled")
        if (!isInside(base, source) || !isInside(base, target)) throw IllegalArgumentException(PLUGIN_NAME_ERROR)
        if (target.isFile) return PluginInfo(jar, enabled, target.length())
        if (!source.isFile) throw IllegalArgumentException("Plugin not found: $jar")
        if (!source.renameTo(target)) throw IllegalArgumentException("Couldn't change the plugin state")
        return PluginInfo(jar, enabled, target.length())
    }

    /** Validates `POST /api/modules/minecraft/plugin` and returns the plugin name and its state. */
    fun parsePluginToggle(body: JSONObject): Pair<String, Boolean> {
        val name = body.opt("name") as? String ?: throw IllegalArgumentException("name must be text")
        val enabled = body.opt("enabled") as? Boolean
            ?: throw IllegalArgumentException("enabled must be true or false")
        return name to enabled
    }

    /**
     * Refuses an upload the moment its declared length is over [PLUGIN_MAX_BYTES], so an oversized
     * body is rejected before any of it reaches the disk.
     */
    fun checkPluginSize(contentLength: Long) {
        if (contentLength > PLUGIN_MAX_BYTES) throw IllegalArgumentException(PLUGIN_SIZE_ERROR)
    }

    /**
     * Saves an uploaded `.jar` as `plugins/<filename>`. The name is used exactly as the client sent
     * it, so `../evil.jar` is refused instead of being trimmed to `evil.jar`; the upload is capped
     * both by its declared length and while streaming, and a file that isn't a ZIP is dropped.
     */
    /**
     * The plugin file name exactly as sent, or a refusal: no separators or `..`, and a plain
     * `name.jar`. Checked before an upload is spooled, so a bad name costs no disk writes.
     */
    fun checkPluginName(filename: String): String {
        val name = filename.trim()
        val usable = name.isNotEmpty() && name.none { it == '/' || it == '\\' } && !name.contains("..") &&
            PLUGIN_NAME_RE.matches(name)
        if (!usable) throw IllegalArgumentException(PLUGIN_NAME_ERROR)
        return name
    }

    fun savePlugin(
        root: File,
        storageDir: String? = null,
        filename: String,
        stream: InputStream,
        contentLength: Long = -1L,
    ): PluginInfo {
        val name = checkPluginName(filename)
        checkPluginSize(contentLength)
        val folder = pluginsDir(root, storageDir).also { it.mkdirs() }
        val base = folder.canonicalFile
        val target = File(folder, name)
        if (!isInside(base, target)) throw IllegalArgumentException(PLUGIN_NAME_ERROR)
        val temp = File.createTempFile("homedroid-plugin-", ".part", folder)
        try {
            temp.outputStream().use { out ->
                val head = ByteArray(ZIP_MAGIC.size)
                var read = 0
                while (read < head.size) {
                    val n = stream.read(head, read, head.size - read)
                    if (n < 0) break
                    read += n
                }
                // Every jar is a ZIP, so its first four bytes are always "PK\u0003\u0004".
                if (read < head.size || !head.contentEquals(ZIP_MAGIC)) {
                    throw IllegalArgumentException(PLUGIN_CONTENT_ERROR)
                }
                out.write(head, 0, read)
                var written = read.toLong()
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val n = stream.read(buffer)
                    if (n < 0) break
                    written += n
                    // Cap the copy itself: a body longer than its Content-Length still can't fill the disk.
                    if (written > PLUGIN_MAX_BYTES) throw IllegalArgumentException(PLUGIN_SIZE_ERROR)
                    out.write(buffer, 0, n)
                }
            }
            // A replaced plugin comes back enabled, so its stale disabled copy goes away.
            File(folder, "$name.disabled").delete()
            if (!temp.renameTo(target) && !(target.delete() && temp.renameTo(target))) {
                throw IllegalArgumentException("Couldn't save the plugin")
            }
            return PluginInfo(name, true, target.length())
        } finally {
            temp.delete()
        }
    }

    /**
     * Deletes one plugin, enabled or disabled. The name has to be a single `.jar` file name that
     * stays inside `plugins/`, the same rule [togglePlugin] applies to its two ends.
     */
    fun deletePlugin(root: File, storageDir: String? = null, name: String): PluginInfo {
        val jar = checkPluginName(name.trim().removeSuffix(".disabled"))
        val folder = pluginsDir(root, storageDir)
        val base = folder.canonicalFile
        val enabled = File(folder, jar)
        val disabled = File(folder, "$jar.disabled")
        if (!isInside(base, enabled) || !isInside(base, disabled)) throw IllegalArgumentException(PLUGIN_NAME_ERROR)
        var removed: PluginInfo? = null
        if (enabled.isFile) {
            val size = enabled.length()
            if (!enabled.delete()) throw IllegalArgumentException("Couldn't delete the plugin")
            removed = PluginInfo(jar, true, size)
        }
        if (disabled.isFile) {
            val size = disabled.length()
            if (!disabled.delete()) throw IllegalArgumentException("Couldn't delete the plugin")
            if (removed == null) removed = PluginInfo(jar, false, size)
        }
        return removed ?: throw IllegalArgumentException("Plugin not found: $jar")
    }

    /** Validates `POST /api/modules/minecraft/plugin/delete` and returns the plugin name. */
    fun parsePluginDelete(body: JSONObject): String {
        val name = body.opt("name") as? String ?: throw IllegalArgumentException(PLUGIN_NAME_MISSING_ERROR)
        val clean = name.trim()
        if (clean.isEmpty()) throw IllegalArgumentException(PLUGIN_NAME_MISSING_ERROR)
        return clean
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

    /** A `key=value` value from homedroid.txt, tolerating CRLF line endings. */
    private fun settingValue(file: File, key: String): String? {
        if (!file.isFile) return null
        for (line in file.readLines()) {
            val trimmed = line.trimEnd('\r').trim()
            if (propertyKey(trimmed) != key) continue
            return trimmed.substring(trimmed.indexOf('=') + 1).trim()
        }
        return null
    }

    /**
     * Merges settings into homedroid.txt the way [writeProperties] treats server.properties:
     * written keys are replaced where they are, missing ones appended, and the keys a newer
     * version of the app added (or a person typed by hand) survive untouched.
     */
    private fun writeSettings(file: File, settings: Map<String, String>) {
        val written = settings.keys.associateWith { false }.toMutableMap()
        val lines = ArrayList<String>()
        val sourceLines = if (file.isFile) file.readLines() else emptyList()
        for (line in sourceLines) {
            val key = propertyKey(line)
            if (key != null && key in settings) {
                if (written[key] == true) continue // a repeated key keeps the first write
                written[key] = true
                lines.add("$key=${settings[key]}")
            } else {
                lines.add(line)
            }
        }
        for ((key, value) in settings) if (written[key] != true) lines.add("$key=$value")
        file.writeText(lines.joinToString("") { "$it\n" })
    }

    /** The preset whose six optimization values all match, or `custom` when none of them does. */
    private fun matchProfile(
        viewDistance: Int,
        simulationDistance: Int,
        allowNether: Boolean,
        networkCompressionThreshold: Int,
        gcProfile: String,
        entityDensity: String,
    ): String {
        for (profile in listOf(PROFILE_LOW_RAM, PROFILE_BALANCED)) {
            val values = presetValues(profile)
            val matches = values["viewDistance"] == viewDistance &&
                values["simulationDistance"] == simulationDistance &&
                values["allowNether"] == allowNether &&
                values["networkCompressionThreshold"] == networkCompressionThreshold &&
                values["gcProfile"] == gcProfile &&
                values["entityDensity"] == entityDensity
            if (matches) return profile
        }
        return PROFILE_CUSTOM
    }

    /** A server name or resource pack prompt on one line, however the user pasted it. */
    private fun cleanLineBreaks(raw: String): String = raw.trim().replace(LINE_BREAK_RE, " ")

    /**
     * The file name a resource pack link points at (`pack.zip`), or its host when the link has no
     * file name. Both the phone and the web dashboard label the active pack with it.
     */
    fun resourcePackName(url: String?): String {
        val raw = url?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        val path = raw.substringBefore('#').substringBefore('?')
            .removePrefix("https://").removePrefix("http://")
        val parts = path.split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return ""
        return if (parts.size > 1) parts.last() else parts.first()
    }

    /** A resource pack link: http(s), 512 characters at most, no control characters or backslashes. */
    private fun cleanResourcePack(raw: String): String {
        if (raw.isEmpty()) return raw
        val usable = raw.length <= RESOURCE_PACK_URL_MAX &&
            (raw.startsWith("http://") || raw.startsWith("https://")) &&
            raw.none { it < ' ' || it == '\u007f' || it == '\\' }
        if (!usable) throw IllegalArgumentException(RESOURCE_PACK_URL_ERROR)
        return raw
    }

    /** The pack checksum `server.properties` wants: 40 hex characters, lowercase. */
    private fun cleanResourcePackSha1(raw: String): String {
        if (raw.isEmpty()) return raw
        val clean = raw.trim().lowercase()
        if (!SHA1_RE.matches(clean)) throw IllegalArgumentException(RESOURCE_PACK_SHA1_ERROR)
        return clean
    }

    /** The prompt the client shows before downloading a pack, on one short line. */
    private fun cleanResourcePackPrompt(raw: String): String {
        val clean = cleanLineBreaks(raw)
        if (clean.length > RESOURCE_PACK_PROMPT_MAX) throw IllegalArgumentException(RESOURCE_PACK_PROMPT_ERROR)
        return clean
    }

    /** The jars live beside the world, in the folder Paper reads plugins from. */
    private fun pluginsDir(root: File, storageDir: String?) = File(dir(root, storageDir), "plugins")

    /** Whether [file] canonically sits inside [base]; a symlink that escapes it does not. */
    private fun isInside(base: File, file: File): Boolean {
        val path = file.canonicalPath
        val root = base.canonicalPath
        return path == root || path.startsWith(root + File.separator)
    }

    /**
     * Writes the spawn limits and activation ranges [density] asks for. Paper reads them from
     * bukkit.yml and spigot.yml on its next start, like every other setting here.
     */
    private fun writeEntityDensity(dir: File, density: String) {
        val limits: List<Int>
        val activation: List<Int>
        val spawnRange: Int
        when (density) {
            ENTITY_DENSITY_MINIMAL -> {
                limits = listOf(20, 4, 4)
                activation = listOf(16, 16, 8)
                spawnRange = 3
            }
            ENTITY_DENSITY_REDUCED -> {
                limits = listOf(45, 8, 8)
                activation = listOf(24, 24, 12)
                spawnRange = 4
            }
            else -> {
                limits = listOf(70, 10, 15)
                activation = listOf(32, 32, 16)
                spawnRange = 4
            }
        }
        writeYamlSection(
            File(dir, "bukkit.yml"),
            listOf("spawn-limits"),
            mapOf("monsters" to limits[0], "animals" to limits[1], "ambient" to limits[2]),
        )
        writeYamlSection(
            File(dir, "spigot.yml"),
            listOf("world-settings", "default", "entity-activation-range"),
            mapOf("animals" to activation[0], "monsters" to activation[1], "misc" to activation[2]),
        )
        writeYamlSection(
            File(dir, "spigot.yml"),
            listOf("world-settings", "default"),
            mapOf("mob-spawn-range" to spawnRange),
        )
    }

    /** A `key:` line as (indent width, key, trailing value), or null for comments and blanks. */
    private fun yamlLine(line: String): Triple<Int, String, String>? {
        val match = YAML_LINE_RE.find(line) ?: return null
        return Triple(match.groupValues[1].length, match.groupValues[2], match.groupValues[3].trim())
    }

    /** The index of the `key:` header at [indent], searching only [from] until [until]. */
    private fun yamlHeader(lines: List<String>, from: Int, until: Int, indent: Int, key: String): Int {
        for (i in from until until) {
            val parsed = yamlLine(lines[i]) ?: continue
            if (parsed.first == indent && parsed.second == key) return i
        }
        return -1
    }

    /** The first line after the section that starts at [header]; its own indent or less ends it. */
    private fun yamlSectionEnd(lines: List<String>, header: Int): Int {
        val indent = yamlLine(lines[header])?.first ?: 0
        var end = header + 1
        for (i in header + 1 until lines.size) {
            val trimmed = lines[i].trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                end = i + 1
                continue
            }
            val parsed = yamlLine(lines[i])
            if (parsed != null && parsed.first <= indent) break
            end = i + 1
        }
        return end
    }

    /**
     * Writes [values] under the nested YAML [path] of [file] and keeps everything else: known
     * keys are replaced in place, missing ones appended to the end of their section, and missing
     * sections appended to the end of their parent (or of a brand new file).
     */
    private fun writeYamlSection(file: File, path: List<String>, values: Map<String, Int>) {
        val lines = ArrayList<String>()
        if (file.isFile) lines.addAll(file.readLines())
        var start = 0
        var end = lines.size
        for (level in path.indices) {
            val header = yamlHeader(lines, start, end, level * 2, path[level])
            if (header >= 0) {
                start = header + 1
                end = yamlSectionEnd(lines, header)
            } else {
                lines.add(end, "  ".repeat(level) + path[level] + ":")
                start = end + 1
                end += 1
            }
        }
        for ((key, value) in values) {
            val line = "  ".repeat(path.size) + "$key: $value"
            val at = yamlHeader(lines, start, end, path.size * 2, key)
            if (at >= 0) {
                lines[at] = line
            } else {
                lines.add(end, line)
                end += 1
            }
        }
        file.writeText(lines.joinToString("") { "$it\n" })
    }
}
