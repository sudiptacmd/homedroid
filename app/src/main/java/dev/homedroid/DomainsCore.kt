package dev.homedroid

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * The user's Caddyfile has two writers, the load balancer ([DeployOps.refreshBalancer]) and
 * [Domains.apply]. Each reads, edits and writes it while holding [LOCK], so neither undoes the
 * other, and writes replace the file atomically, so Caddy never reads half of one.
 */
object CaddyfileStore {
    /** Reentrant: hold it around anything that may restore what it read, like a rollback. */
    val LOCK = Any()

    /**
     * Replaces [file] with what [transform] makes of it. False if there's no file or nothing
     * changed (a null result also means that); throws if the new text can't be written.
     */
    fun update(file: File, transform: (String) -> String?): Boolean = synchronized(LOCK) {
        if (!file.isFile) return false
        val old = file.readText()
        val next = transform(old)
        if (next == null || next == old) return false
        if (!writeDurably(file, next.toByteArray())) throw IOException("Couldn't write ${file.name}")
        true
    }
}

/** domains.json. A damaged file is kept as it is rather than replaced without its entries. */
object DomainsStore {
    const val DAMAGED = "domains.json is damaged or can't be read, so nothing was changed. Repair or move the file, then try again"

    /** The saved domains: empty if there's no file yet, null if it can't be read in full. */
    fun load(file: File): MutableList<JSONObject>? {
        if (!file.exists()) return mutableListOf()
        return try {
            val text = file.readText()
            if (text.isBlank()) return mutableListOf()
            val a = JSONObject(text).getJSONArray("domains")
            MutableList(a.length()) { i ->
                a.getJSONObject(i).also {
                    it.getString("id")
                    it.getString("host")
                    it.getString("token")
                    it.getJSONObject("target")
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    /** False, leaving the file alone, if it is damaged or can't be written. */
    fun save(file: File, list: List<JSONObject>): Boolean =
        load(file) != null && writeDurably(file, JSONObject().put("domains", JSONArray(list)).toString(2).toByteArray())
}
