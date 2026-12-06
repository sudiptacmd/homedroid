package dev.homedroid

import org.json.JSONObject
import java.io.File

/**
 * The Paper server's on-disk settings: the EULA gate the run script checks, the Java heap it
 * reads and the server.properties the module card edits. All text and file handling lives here
 * so the dashboard, the phone app and the JVM tests share one implementation, and so nothing
 * runs inside Alpine: reading and writing four small files is enough.
 */
object MinecraftCore {
    const val EULA_URL = "https://aka.ms/MinecraftEULA"

    /** The heap the run script gives Java when homedroid.txt doesn't say otherwise. */
    const val DEFAULT_MEMORY_MB = 1024
    const val MEMORY_MIN_MB = 512
    const val MEMORY_MAX_MB = 2048

    /** The players and online-mode defaults the run script writes to a fresh server.properties. */
    const val DEFAULT_PLAYERS = 5
    const val PLAYERS_MAX = 100

    /** The server list cuts the MOTD off after about this many characters. */
    const val MOTD_MAX = 59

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

    /** The pinned jar's stamp (`update.file` in apps.json), inside the Alpine root. */
    private fun versionFile(root: File) = File(root, "opt/homedroid-paper/.version")

    data class State(
        val eula: Boolean,
        val version: String?,
        val memoryMb: Int,
        val players: Int,
        val onlineMode: Boolean,
        val motd: String?,
    ) {
        fun toJson() = JSONObject()
            .put("eula", eula)
            .put("version", version ?: JSONObject.NULL)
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

    /** Fast check for whether the EULA has been accepted on disk. */
    fun isEulaAccepted(root: File, storageDir: String? = null): Boolean =
        eulaAccepted(File(dir(root, storageDir), "eula.txt"))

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

    /** Reads the files the module keeps in its Minecraft folder; missing ones fall back to the
     *  defaults the install and run scripts write on a fresh install. */
    fun state(root: File, storageDir: String? = null): State {
        val dir = dir(root, storageDir)
        val props = readProperties(File(dir, "server.properties"))
        return State(
            eula = eulaAccepted(File(dir, "eula.txt")),
            version = versionFile(root).takeIf { it.isFile }?.readText()?.trim()?.ifEmpty { null },
            memoryMb = readMemory(File(dir, "homedroid.txt")),
            players = (props["max-players"]?.toIntOrNull() ?: DEFAULT_PLAYERS).coerceIn(1, PLAYERS_MAX),
            onlineMode = props["online-mode"]?.equals("true", ignoreCase = true) ?: true,
            motd = props["motd"]?.ifEmpty { null },
        )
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
