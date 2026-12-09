package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.util.Locale

/**
 * Pure (Android-free) logic for Protomaps offline .pmtiles library management:
 * curated countries/states/cities catalog, Nominatim search parsing for any place
 * worldwide, Protomaps daily planet build lookup, bbox/filename validation, and
 * local .pmtiles file listing/deletion.
 */
object ProtomapsCore {
    const val BUILDS_URL = "https://build-metadata.protomaps.dev/builds.json"
    const val BUILD_BASE_URL = "https://build.protomaps.com/"
    const val NOMINATIM_BASE = "https://nominatim.openstreetmap.org/search"
    const val MAX_BATCH = 20
    private val FILENAME_RE = Regex("^[a-z0-9][a-z0-9._-]{0,120}\\.pmtiles$")
    private val BUILD_KEY_RE = Regex("^[0-9]{8}\\.pmtiles$")

    data class LocalFile(
        val name: String,
        val sizeBytes: Long,
        val modified: Long,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("name", name)
            .put("sizeBytes", sizeBytes)
            .put("modified", modified)
    }

    /** Bounding box in Protomaps CLI order: westLon,southLat,eastLon,northLat. */
    data class BBox(
        val west: Double,
        val south: Double,
        val east: Double,
        val north: Double,
    ) {
        fun toCliArg(): String =
            String.format(Locale.US, "%.5f,%.5f,%.5f,%.5f", west, south, east, north)
    }

    data class MapEntry(
        val id: String,
        val title: String,
        val subtitle: String,
        val kind: String, // "country" | "state" | "city"
        val bbox: String,
        val maxZoom: Int,
        val filename: String,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("id", id)
            .put("title", title)
            .put("subtitle", subtitle)
            .put("kind", kind)
            .put("bbox", bbox)
            .put("maxZoom", maxZoom)
            .put("filename", filename)
    }

    data class ExtractRequest(
        val filename: String,
        val title: String,
        val bbox: BBox,
        val maxZoom: Int,
    )

    /** Curated starter list spanning countries, states/regions and major cities. */
    val CURATED: List<MapEntry> = listOf(
        // Countries
        MapEntry("br", "Brasil", "South America · zoom 0–10", "country", "-73.98723,-33.75118,-34.79299,5.27184", 10, "brasil.pmtiles"),
        MapEntry("pt", "Portugal", "Europe · zoom 0–11", "country", "-9.50053,36.96125,-6.18916,42.15431", 11, "portugal.pmtiles"),
        MapEntry("ar", "Argentina", "South America · zoom 0–10", "country", "-73.56003,-55.05738,-53.63745,-21.78117", 10, "argentina.pmtiles"),
        MapEntry("us", "United States", "North America · zoom 0–9", "country", "-125.00000,24.39631,-66.93457,49.38436", 9, "united-states.pmtiles"),
        MapEntry("es", "Spain", "Europe · zoom 0–10", "country", "-9.30152,36.00010,4.32778,43.79136", 10, "spain.pmtiles"),
        MapEntry("gb", "United Kingdom", "Europe · zoom 0–10", "country", "-8.64936,49.86474,1.76891,60.86078", 10, "united-kingdom.pmtiles"),
        // States / Regions
        MapEntry("br-sp", "São Paulo (Estado)", "Brasil · zoom 0–12", "state", "-53.10900,-25.48958,-44.16137,-19.78233", 12, "estado-sao-paulo.pmtiles"),
        MapEntry("br-rj", "Rio de Janeiro (Estado)", "Brasil · zoom 0–12", "state", "-44.88890,-23.36893,-40.95681,-20.76321", 12, "estado-rio-de-janeiro.pmtiles"),
        MapEntry("br-mg", "Minas Gerais", "Brasil · zoom 0–11", "state", "-51.04607,-22.92276,-39.85683,-14.23318", 11, "estado-minas-gerais.pmtiles"),
        MapEntry("br-pr", "Paraná", "Brasil · zoom 0–12", "state", "-54.61930,-26.71712,-48.02353,-22.51630", 12, "estado-parana.pmtiles"),
        MapEntry("br-rs", "Rio Grande do Sul", "Brasil · zoom 0–12", "state", "-57.64928,-33.75118,-49.69163,-27.08060", 12, "estado-rio-grande-do-sul.pmtiles"),
        // Cities (street-level detail)
        MapEntry("city-sp", "São Paulo", "SP, Brasil · street level (z14)", "city", "-46.82627,-24.00790,-46.36509,-23.35776", 14, "sao-paulo.pmtiles"),
        MapEntry("city-rj", "Rio de Janeiro", "RJ, Brasil · street level (z14)", "city", "-43.79625,-23.08271,-43.09908,-22.74609", 14, "rio-de-janeiro.pmtiles"),
        MapEntry("city-bsb", "Brasília", "DF, Brasil · street level (z14)", "city", "-48.28709,-16.05176,-47.30819,-15.50017", 14, "brasilia.pmtiles"),
        MapEntry("city-bh", "Belo Horizonte", "MG, Brasil · street level (z14)", "city", "-44.06329,-20.05946,-43.85686,-19.77654", 14, "belo-horizonte.pmtiles"),
        MapEntry("city-cwb", "Curitiba", "PR, Brasil · street level (z14)", "city", "-49.38914,-25.64446,-49.18527,-25.34576", 14, "curitiba.pmtiles"),
        MapEntry("city-lis", "Lisboa", "Portugal · street level (z14)", "city", "-9.22984,38.69140,-9.09057,38.79676", 14, "lisboa.pmtiles"),
        MapEntry("city-nyc", "New York City", "NY, USA · street level (z14)", "city", "-74.25909,40.47740,-73.70018,40.91758", 14, "new-york-city.pmtiles"),
        MapEntry("city-lon", "London", "UK · street level (z14)", "city", "-0.51038,51.28676,0.33402,51.69187", 14, "london.pmtiles"),
    )

    fun resolveLibraryDir(alpineRoot: File, storageDir: String?): File =
        if (!storageDir.isNullOrBlank()) File(storageDir) else File(alpineRoot, "srv/protomaps")

    fun listLocalFiles(dir: File): List<LocalFile> {
        if (!dir.isDirectory) return emptyList()
        return (dir.listFiles() ?: emptyArray())
            .filter { it.isFile && it.name.endsWith(".pmtiles", ignoreCase = true) }
            .sortedBy { it.name.lowercase() }
            .map { LocalFile(it.name, it.length(), it.lastModified()) }
    }

    fun libraryJson(dir: File): JSONObject {
        val files = listLocalFiles(dir)
        val freeBytes = if (dir.exists()) dir.usableSpace else dir.parentFile?.usableSpace ?: 0L
        return JSONObject()
            .put("files", JSONArray().apply { files.forEach { put(it.toJson()) } })
            .put("freeBytes", freeBytes)
            .put("path", dir.absolutePath)
    }

    /** Writes `/var/lib/protomaps/maps.json` atomically so the web viewer immediately sees current .pmtiles files. */
    fun writeMapsIndex(alpineRoot: File, dir: File) {
        val dataDir = File(alpineRoot, "var/lib/protomaps")
        if (!dataDir.exists()) dataDir.mkdirs()
        val arr = JSONArray()
        for (f in listLocalFiles(dir)) arr.put(f.name)
        val tmp = File(dataDir, "maps.json.new")
        val dest = File(dataDir, "maps.json")
        tmp.writeText(arr.toString() + "\n")
        tmp.setReadable(true, false)
        if (!tmp.renameTo(dest)) {
            tmp.copyTo(dest, overwrite = true)
            tmp.delete()
        }
        dest.setReadable(true, false)
    }

    fun curatedEntries(kind: String?): List<MapEntry> {
        val clean = kind?.trim()?.lowercase().orEmpty()
        return if (clean.isEmpty() || clean == "all") CURATED
        else CURATED.filter { it.kind == clean }
    }

    fun catalogJson(entries: List<MapEntry>): JSONObject =
        JSONObject().put("entries", JSONArray().apply { entries.forEach { put(it.toJson()) } })

    fun buildSearchUrl(query: String, limit: Int = 15): String {
        val clean = query.trim().take(120)
        require(clean.isNotEmpty()) { "Search query is required" }
        val encoded = URLEncoder.encode(clean, StandardCharsets.UTF_8.name())
        return "$NOMINATIM_BASE?format=jsonv2&limit=${limit.coerceIn(1, 25)}&q=$encoded"
    }

    fun parseBuildsJson(json: String): String {
        val arr = JSONArray(json)
        for (i in arr.length() - 1 downTo 0) {
            val key = arr.optJSONObject(i)?.optString("key", "")?.trim().orEmpty()
            if (BUILD_KEY_RE.matches(key)) return BUILD_BASE_URL + key
        }
        throw IllegalStateException("No valid Protomaps planet build found")
    }

    fun parseNominatimJson(json: String, kindFilter: String? = null): List<MapEntry> {
        val arr = JSONArray(json)
        val filter = kindFilter?.trim()?.lowercase().orEmpty()
        val seen = LinkedHashSet<String>()
        val out = mutableListOf<MapEntry>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val bb = obj.optJSONArray("boundingbox") ?: continue
            if (bb.length() != 4) continue
            val south = bb.optString(0).toDoubleOrNull() ?: continue
            val north = bb.optString(1).toDoubleOrNull() ?: continue
            val west = bb.optString(2).toDoubleOrNull() ?: continue
            val east = bb.optString(3).toDoubleOrNull() ?: continue
            val bbox = runCatching { validateBbox(west, south, east, north) }.getOrNull() ?: continue

            val addrType = obj.optString("addresstype", obj.optString("type", "")).lowercase()
            val kind = classifyKind(addrType)
            if (filter.isNotEmpty() && filter != "all" && kind != filter) continue

            val display = obj.optString("display_name", "").trim()
            val name = obj.optString("name", "").trim().ifEmpty { display.substringBefore(',').trim() }
            if (name.isEmpty()) continue
            val subtitle = display.substringAfter(',', "").trim().ifEmpty { kind }
            val maxZoom = defaultZoomFor(kind, bbox)
            val slug = slugify(name)
            val suffix = if (kind == "state") "-state" else if (kind == "country") "" else ""
            val filename = "${slug}${suffix}.pmtiles"
            if (!FILENAME_RE.matches(filename) || !seen.add(filename)) continue

            out += MapEntry(
                id = obj.optString("place_id", filename),
                title = name,
                subtitle = "$subtitle · z$maxZoom",
                kind = kind,
                bbox = bbox.toCliArg(),
                maxZoom = maxZoom,
                filename = filename,
            )
        }
        return out
    }

    private fun classifyKind(addrType: String): String = when (addrType) {
        "country" -> "country"
        "state", "province", "region", "state_district", "territory" -> "state"
        else -> "city"
    }

    private fun defaultZoomFor(kind: String, bbox: BBox): Int {
        val span = maxOf(kotlin.math.abs(bbox.east - bbox.west), kotlin.math.abs(bbox.north - bbox.south))
        return when (kind) {
            "country" -> if (span > 20.0) 10 else 11
            "state" -> if (span > 8.0) 11 else 12
            else -> if (span > 2.0) 13 else 14
        }
    }

    fun slugify(raw: String): String {
        val normalized = Normalizer.normalize(raw, Normalizer.Form.NFD)
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .take(80)
        return normalized.ifEmpty { "map" }
    }

    fun validateFilename(raw: String?): String {
        val name = raw?.trim()?.lowercase(Locale.US).orEmpty()
        require(FILENAME_RE.matches(name)) { "Invalid PMTiles filename" }
        return name
    }

    fun validateBbox(west: Double, south: Double, east: Double, north: Double): BBox {
        require(west.isFinite() && south.isFinite() && east.isFinite() && north.isFinite()) { "Invalid bounding box" }
        require(west in -180.0..180.0 && east in -180.0..180.0) { "Longitude out of range" }
        require(south in -85.0511..85.0511 && north in -85.0511..85.0511) { "Latitude out of range" }
        require(east > west && north > south) { "Bounding box must have positive area" }
        return BBox(west, south, east, north)
    }

    fun parseBbox(raw: String?): BBox {
        val parts = raw?.trim()?.split(",")?.map { it.trim().toDoubleOrNull() }
        require(parts != null && parts.size == 4 && parts.all { it != null }) {
            "Bounding box must be west,south,east,north"
        }
        return validateBbox(parts[0]!!, parts[1]!!, parts[2]!!, parts[3]!!)
    }

    fun parseExtractRequest(body: JSONObject): ExtractRequest {
        val bbox = parseBbox(body.optString("bbox", ""))
        val rawTitle = body.optString("title", "").trim()
        val rawFile = body.optString("filename", "").trim()
        val filename = if (rawFile.isNotEmpty()) validateFilename(rawFile)
        else validateFilename("${slugify(rawTitle)}.pmtiles")
        val title = rawTitle.ifEmpty { filename.removeSuffix(".pmtiles") }.take(120)
        val maxZoom = body.optInt("maxZoom", 12).coerceIn(6, 15)
        return ExtractRequest(filename = filename, title = title, bbox = bbox, maxZoom = maxZoom)
    }

    fun parseBatchExtractRequest(body: JSONObject): List<ExtractRequest> {
        val arr = body.optJSONArray("items")
        if (arr == null) return listOf(parseExtractRequest(body))
        require(arr.length() in 1..MAX_BATCH) { "Select between 1 and $MAX_BATCH maps" }
        val seen = LinkedHashSet<String>()
        val result = mutableListOf<ExtractRequest>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: throw IllegalArgumentException("Invalid map item at index $i")
            val req = parseExtractRequest(obj)
            if (seen.add(req.filename)) result += req
        }
        return result
    }

    fun parseDeleteRequest(body: JSONObject): String = validateFilename(body.optString("filename", ""))

    fun deleteLocalFile(dir: File, rawFilename: String): LocalFile {
        val name = validateFilename(rawFilename)
        val target = File(dir, name)
        val canonicalDir = dir.canonicalFile
        val canonicalTarget = target.canonicalFile
        require(canonicalTarget.parentFile == canonicalDir) { "Path escapes Maps library" }
        require(target.isFile) { "PMTiles file not found: $name" }
        val info = LocalFile(target.name, target.length(), target.lastModified())
        if (!target.delete()) throw IllegalStateException("Could not delete $name")
        return info
    }
}
