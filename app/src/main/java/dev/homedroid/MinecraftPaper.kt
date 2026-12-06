package dev.homedroid

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Queries PaperMC's Fill v3 API on demand for supported Paper releases and resolves the latest
 * verified build and Java runtime for a selected version. Never called from polled endpoints.
 */
object MinecraftPaper {
    private const val TIMEOUT_MS = 10_000
    private const val CACHE_TTL_MS = 10 * 60 * 1000L

    private val lock = Any()
    private var cachedVersions: List<String>? = null
    private var cachedAtMs: Long = 0L

    /** Fetches release versions `1.17.1` and newer (newest first), cached for 10 minutes. */
    fun listVersions(force: Boolean = false): List<String> {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val cached = cachedVersions
            if (!force && cached != null && now - cachedAtMs < CACHE_TTL_MS) return cached
        }
        val body = fetchJson("${MinecraftCore.FILL_BASE}/projects/paper")
        val parsed = MinecraftCore.parseProjectVersions(body)
        if (parsed.isEmpty()) throw IOException("PaperMC Fill API returned no supported Paper versions")
        synchronized(lock) {
            cachedVersions = parsed
            cachedAtMs = System.currentTimeMillis()
        }
        return parsed
    }

    /** Resolves the Java runtime requirement and latest SHA-256 verified build for [version]. */
    fun resolveLatestBuild(version: String): MinecraftCore.PaperBuild {
        val clean = version.trim()
        if (!MinecraftCore.isSupportedReleaseVersion(clean)) {
            throw IllegalArgumentException("Unsupported Paper version: $version")
        }
        val metaBody = fetchJson("${MinecraftCore.FILL_BASE}/projects/paper/versions/$clean")
        val minJava = MinecraftCore.parseVersionJavaMinimum(metaBody)
        val buildBody = fetchJson("${MinecraftCore.FILL_BASE}/projects/paper/versions/$clean/builds/latest")
        return MinecraftCore.parseBuild(clean, minJava, buildBody)
    }

    private fun fetchJson(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = false
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            setRequestProperty("User-Agent", MinecraftCore.USER_AGENT)
            setRequestProperty("Accept", "application/json")
        }
        return try {
            val code = conn.responseCode
            if (code in 300..399) {
                throw IOException("Unexpected redirect (HTTP $code) from PaperMC Fill API")
            }
            val stream = if (code == HttpURLConnection.HTTP_OK) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code != HttpURLConnection.HTTP_OK) {
                throw IOException("PaperMC Fill API returned HTTP $code")
            }
            text
        } finally {
            conn.disconnect()
        }
    }
}
