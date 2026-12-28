package dev.homedroid

import org.json.JSONObject

/**
 * Pure per-architecture catalog variant resolution for apps.json (no Android imports).
 *
 * A catalog entry can declare an optional `"variants"` object keyed by registry arch
 * (`"arm64"`, `"arm"`, `"amd64"`). When resolved for a matching arch, keys in that
 * variant override the entry's top-level fields before [Apps.parse] constructs [AppDef].
 * Leaving [arch] null keeps the top-level definition intact.
 */
object AppVariantCore {
    fun archForNativeLibDir(name: String): String? = when (name) {
        "arm64" -> "arm64"
        "arm" -> "arm"
        "x86_64" -> "amd64"
        else -> null
    }

    fun resolveCatalogEntry(entry: JSONObject, arch: String?): JSONObject {
        val variants = entry.optJSONObject("variants") ?: return entry
        val override = arch?.let { variants.optJSONObject(it) } ?: return entry
        val merged = JSONObject(entry.toString())
        for (key in override.keys()) {
            merged.put(key, override.get(key))
        }
        return merged
    }
}
