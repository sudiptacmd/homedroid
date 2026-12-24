package dev.homedroid

import android.content.Context
import org.json.JSONArray
import java.io.File
import java.io.IOException

/**
 * Persistence and Keystore-backed registry credential storage for user-defined OCI containers.
 * Definitions live in `files/custom-apps.json`; registry passwords live encrypted in [SecretStore]
 * and are never written to JSON or returned to the dashboard.
 */
class CustomApps(context: Context) {
    private val ctx: Context = context.applicationContext
    private val file = File(ctx.filesDir, "custom-apps.json")
    private val secrets = SecretStore(ctx.getSharedPreferences("custom_apps_secrets", Context.MODE_PRIVATE))

    private fun passwordKey(id: String) = "reg_pw_$id"

    private fun hasPassword(id: String): Boolean {
        val k = passwordKey(id)
        return !secrets.get(k).isNullOrEmpty() || secrets.unreadable(k)
    }

    /** Every saved custom container, cached by file mtime+length so 5 s status polling is cheap. */
    fun all(): List<CustomAppsCore.CustomAppConfig> = synchronized(LOCK) {
        if (!file.isFile) {
            cachedStamp = null
            cachedList = emptyList()
            return emptyList()
        }
        val stamp = "${file.lastModified()}:${file.length()}"
        val base = if (stamp == cachedStamp) cachedList else {
            val parsed = runCatching { CustomAppsCore.parseStoredList(file.readText()) }.getOrDefault(emptyList())
            cachedStamp = stamp
            cachedList = parsed
            parsed
        }
        // No password lookup here: this runs on every status poll, and reading it would decrypt it.
        base
    }

    /** One definition, with whether a registry password is saved for it. */
    fun get(id: String): CustomAppsCore.CustomAppConfig? =
        all().firstOrNull { it.id == id }?.let { it.copy(hasRegistryPassword = hasPassword(it.id)) }

    /** Registry Basic/Bearer credentials for [id], or null for anonymous pulls. */
    fun registryAuth(id: String): Oci.Auth? {
        val cfg = get(id) ?: return null
        val user = cfg.registryUser.trim()
        val pass = secrets.get(passwordKey(id)).orEmpty()
        if (user.isEmpty() && pass.isEmpty()) return null
        return Oci.Auth(user, pass)
    }

    /** Creates a new custom container. Throws [IllegalArgumentException] on invalid input or ID collision. */
    fun create(
        raw: CustomAppsCore.CustomAppConfig,
        registryPassword: String?,
        reservedIds: Set<String>,
        takenPorts: Map<Int, String> = emptyMap(),
    ): CustomAppsCore.CustomAppConfig = synchronized(LOCK) {
        val current = readRaw()
        if (current.size >= CustomAppsCore.MAX_APPS) {
            throw IllegalArgumentException("At most ${CustomAppsCore.MAX_APPS} custom containers are supported")
        }
        val existingIds = current.map { it.id }.toSet()
        val validated = CustomAppsCore.validate(raw, reservedIds)
        if (validated.id in existingIds) {
            throw IllegalArgumentException("A custom container with ID \"${validated.id}\" already exists")
        }
        CustomAppsCore.portConflict(validated.port, takenPorts + otherPorts(current, validated.id))
            ?.let { throw IllegalArgumentException(it) }
        if (!registryPassword.isNullOrEmpty()) {
            secrets.put(passwordKey(validated.id), registryPassword)
        }
        writeRaw(current + validated)
        validated.copy(hasRegistryPassword = hasPassword(validated.id))
    }

    /** Updates an existing custom container's configuration (ID is immutable). */
    fun update(
        id: String,
        raw: CustomAppsCore.CustomAppConfig,
        registryPassword: String?,
        clearRegistryPassword: Boolean,
        reservedIds: Set<String>,
        takenPorts: Map<Int, String> = emptyMap(),
    ): Pair<CustomAppsCore.CustomAppConfig, CustomAppsCore.CustomAppConfig> = synchronized(LOCK) {
        val current = readRaw()
        val idx = current.indexOfFirst { it.id == id }
        if (idx < 0) throw NoSuchElementException("No custom container \"$id\"")
        val previous = current[idx].copy(hasRegistryPassword = hasPassword(id))
        val validated = CustomAppsCore.validate(raw.copy(id = id), reservedIds)
        // Only a new port is checked, so an app installed later on the same one doesn't block other edits.
        if (validated.port != previous.port) {
            CustomAppsCore.portConflict(validated.port, takenPorts + otherPorts(current, id))
                ?.let { throw IllegalArgumentException(it) }
        }
        // A saved password belongs to one registry: never send it to another one.
        val moved = CustomAppsCore.registryHost(previous.image) != CustomAppsCore.registryHost(validated.image)
        if (moved) secrets.remove(passwordKey(id))
        when {
            clearRegistryPassword -> secrets.remove(passwordKey(id))
            !registryPassword.isNullOrEmpty() -> secrets.put(passwordKey(id), registryPassword)
        }
        val next = current.toMutableList().apply { this[idx] = validated }
        writeRaw(next)
        previous to validated.copy(hasRegistryPassword = hasPassword(id))
    }

    /** Deletes a custom container definition and its stored registry password. */
    fun delete(id: String): Boolean = synchronized(LOCK) {
        val current = readRaw()
        val next = current.filterNot { it.id == id }
        if (next.size == current.size) return false
        secrets.remove(passwordKey(id))
        writeRaw(next)
        true
    }

    private fun otherPorts(list: List<CustomAppsCore.CustomAppConfig>, id: String): Map<Int, String> =
        list.filter { it.id != id && it.port > 0 }.associate { it.port to it.name }

    /** For changes: a file that can't be read in full is left alone rather than rewritten without its entries. */
    private fun readRaw(): List<CustomAppsCore.CustomAppConfig> {
        if (!file.isFile) return emptyList()
        val text = file.readText()
        val list = runCatching { CustomAppsCore.parseStoredList(text) }.getOrNull()
        val count = if (text.isBlank()) 0 else runCatching { JSONArray(text).length() }.getOrNull()
        if (list == null || list.size != count) {
            throw IllegalArgumentException("The saved custom containers file is damaged; nothing was changed")
        }
        return list
    }

    private fun writeRaw(list: List<CustomAppsCore.CustomAppConfig>) {
        val arr = JSONArray().apply { list.forEach { put(CustomAppsCore.toStoredJson(it)) } }
        val tmp = File(file.parentFile, "custom-apps.json.tmp")
        tmp.writeText(arr.toString())
        if (!tmp.renameTo(file)) throw IOException("Could not save custom-apps.json")
        cachedStamp = "${file.lastModified()}:${file.length()}"
        cachedList = list
    }

    companion object {
        private val LOCK = Any()
        private var cachedStamp: String? = null
        private var cachedList: List<CustomAppsCore.CustomAppConfig> = emptyList()
    }
}
