package dev.homedroid

import java.io.File
import java.io.IOException

/** Reads the generated default password explicitly, outside the polled module status. */
class ModuleConnection(val username: String, val passwordPath: String) {
    fun password(alpineRoot: File, appDataDir: File? = null): String? = try {
        val (base, rel) = if (passwordPath.startsWith("@data/")) {
            (appDataDir ?: return null) to passwordPath.removePrefix("@data/")
        } else {
            alpineRoot to passwordPath.trimStart('/')
        }
        val root = base.canonicalFile
        val file = File(root, rel).canonicalFile
        if (!(file == root || file.path.startsWith(root.path + "/")) || !file.isFile || file.length() !in 1L..129L) null
        else file.readText().removeSuffix("\n").takeIf { text ->
            text.length in 1..128 && text.all { it in '!'..'~' }
        }
    } catch (_: IOException) {
        null
    }
}
