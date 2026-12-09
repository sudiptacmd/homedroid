package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Pure (Android-free) logic for Kiwix offline ZIM library management:
 * OPDS v2 catalog URL building and XML parsing, download URL and filename validation,
 * and local ZIM directory listing/deletion.
 */
object KiwixCore {
    const val CATALOG_BASE = "https://library.kiwix.org/catalog/v2/entries"
    const val DEFAULT_COUNT = 30
    const val MAX_COUNT = 50
    private val FILENAME_RE = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,199}\\.zim$")
    private val LANG_RE = Regex("^[a-z]{3}$")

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

    data class CatalogEntry(
        val id: String,
        val title: String,
        val summary: String,
        val language: String,
        val updated: String,
        val sizeBytes: Long,
        val url: String,
        val filename: String,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("id", id)
            .put("title", title)
            .put("summary", summary)
            .put("language", language)
            .put("updated", updated)
            .put("sizeBytes", sizeBytes)
            .put("url", url)
            .put("filename", filename)
    }

    data class CatalogResult(
        val totalResults: Int,
        val entries: List<CatalogEntry>,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("totalResults", totalResults)
            .put("entries", JSONArray().apply { entries.forEach { put(it.toJson()) } })
    }

    data class DownloadRequest(
        val url: String,
        val filename: String,
        val title: String,
    )

    fun resolveLibraryDir(alpineRoot: File, storageDir: String?): File =
        if (!storageDir.isNullOrBlank()) File(storageDir) else File(alpineRoot, "srv/kiwix")

    fun listLocalFiles(dir: File): List<LocalFile> {
        if (!dir.isDirectory) return emptyList()
        return (dir.listFiles() ?: emptyArray())
            .filter { it.isFile && it.name.endsWith(".zim", ignoreCase = true) }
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

    fun validateFilename(raw: String?): String {
        val name = raw?.trim().orEmpty()
        require(FILENAME_RE.matches(name)) { "Invalid ZIM filename" }
        return name
    }

    /**
     * Validates a Kiwix download URL. Only HTTPS links on kiwix.org hosts are allowed,
     * and trailing ".meta4" metalink suffixes are stripped so the raw .zim archive is fetched.
     */
    fun validateDownloadUrl(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        require(trimmed.isNotEmpty()) { "Download URL is required" }
        val uri = try {
            URI(trimmed)
        } catch (_: Exception) {
            throw IllegalArgumentException("Invalid download URL")
        }
        require(uri.scheme.equals("https", ignoreCase = true)) { "Only HTTPS Kiwix URLs are allowed" }
        val host = uri.host?.lowercase().orEmpty()
        require(host == "kiwix.org" || host.endsWith(".kiwix.org")) {
            "Download URL must be hosted on kiwix.org"
        }
        val path = uri.path.orEmpty()
        val normalized = when {
            path.endsWith(".zim.meta4") -> trimmed.removeSuffix(".meta4")
            path.endsWith(".zim") -> trimmed
            else -> throw IllegalArgumentException("Download URL must point to a .zim archive")
        }
        return normalized
    }

    fun filenameFromUrl(url: String): String {
        val path = URI(url).path.orEmpty()
        val seg = path.substringAfterLast('/').removeSuffix(".meta4")
        return validateFilename(seg)
    }

    fun parseDownloadRequest(body: JSONObject): DownloadRequest {
        val url = validateDownloadUrl(body.optString("url", ""))
        val rawName = body.optString("filename", "").trim()
        val filename = if (rawName.isNotEmpty()) validateFilename(rawName) else filenameFromUrl(url)
        val title = body.optString("title", "").trim().ifEmpty { filename }.take(120)
        return DownloadRequest(url = url, filename = filename, title = title)
    }

    /**
     * Parses either a batch `{ "items": [ ... ] }` payload or a single download object.
     * Deduplicates by filename while preserving selection order.
     */
    fun parseBatchDownloadRequest(body: JSONObject): List<DownloadRequest> {
        val arr = body.optJSONArray("items")
        if (arr == null) return listOf(parseDownloadRequest(body))
        require(arr.length() in 1..MAX_COUNT) { "Select between 1 and $MAX_COUNT ZIM archives" }
        val seen = LinkedHashSet<String>()
        val result = mutableListOf<DownloadRequest>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: throw IllegalArgumentException("Invalid download item at index $i")
            val req = parseDownloadRequest(obj)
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
        require(canonicalTarget.parentFile == canonicalDir) { "Path escapes ZIM library" }
        require(target.isFile) { "ZIM file not found: $name" }
        val info = LocalFile(target.name, target.length(), target.lastModified())
        if (!target.delete()) throw IllegalStateException("Could not delete $name")
        return info
    }

    fun buildCatalogUrl(query: String?, lang: String?, count: Int = DEFAULT_COUNT): String {
        val safeCount = count.coerceIn(1, MAX_COUNT)
        val params = mutableListOf("count=$safeCount")
        val cleanLang = lang?.trim()?.lowercase().orEmpty()
        if (cleanLang.isNotEmpty() && cleanLang != "all") {
            require(LANG_RE.matches(cleanLang)) { "Invalid language code" }
            params += "lang=$cleanLang"
        }
        val cleanQuery = query?.trim().orEmpty().take(120)
        if (cleanQuery.isNotEmpty()) {
            params += "q=${URLEncoder.encode(cleanQuery, StandardCharsets.UTF_8.name())}"
        }
        return "$CATALOG_BASE?${params.joinToString("&")}"
    }

    fun parseCatalogXml(xml: String): CatalogResult {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            isExpandEntityReferences = false
        }
        val doc = factory.newDocumentBuilder().parse(ByteArrayInputStream(xml.toByteArray(StandardCharsets.UTF_8)))
        val root = doc.documentElement
        val total = childText(root, "totalResults")?.toIntOrNull() ?: 0
        val entries = mutableListOf<CatalogEntry>()
        val children = root.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node.nodeType != Node.ELEMENT_NODE) continue
            val el = node as Element
            if (el.localName != "entry" && el.tagName != "entry") continue
            val parsed = parseEntry(el) ?: continue
            entries += parsed
        }
        return CatalogResult(totalResults = if (total > 0) total else entries.size, entries = entries)
    }

    private fun parseEntry(el: Element): CatalogEntry? {
        var href: String? = null
        var length = 0L
        val links = el.childNodes
        for (i in 0 until links.length) {
            val n = links.item(i)
            if (n.nodeType != Node.ELEMENT_NODE) continue
            val child = n as Element
            if (child.localName != "link" && child.tagName != "link") continue
            if (child.getAttribute("type") == "application/x-zim") {
                href = child.getAttribute("href")
                length = child.getAttribute("length").toLongOrNull() ?: 0L
                break
            }
        }
        val url = runCatching { validateDownloadUrl(href) }.getOrNull() ?: return null
        val filename = runCatching { filenameFromUrl(url) }.getOrNull() ?: return null
        val title = childText(el, "title")?.trim().orEmpty().ifEmpty { filename }
        val summary = childText(el, "summary")?.trim().orEmpty()
        val language = childText(el, "language")?.trim().orEmpty()
        val updated = childText(el, "updated")?.trim().orEmpty().take(10)
        val id = childText(el, "id")?.trim().orEmpty().ifEmpty { filename }
        return CatalogEntry(
            id = id,
            title = title,
            summary = summary,
            language = language,
            updated = updated,
            sizeBytes = length,
            url = url,
            filename = filename,
        )
    }

    private fun childText(parent: Element, localName: String): String? {
        val nodes = parent.childNodes
        for (i in 0 until nodes.length) {
            val n = nodes.item(i)
            if (n.nodeType != Node.ELEMENT_NODE) continue
            val el = n as Element
            if (el.localName == localName || el.tagName == localName) return el.textContent
        }
        return null
    }
}
