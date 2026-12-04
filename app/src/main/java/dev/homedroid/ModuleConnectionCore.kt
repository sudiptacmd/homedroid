package dev.homedroid

import java.io.File
import java.io.IOException

/** Reads the generated default password explicitly, outside the polled module status. */
class ModuleConnection(val username: String, private val passwordPath: String) {
    fun password(alpineRoot: File): String? = try {
        val root = alpineRoot.canonicalFile
        val file = File(root, passwordPath.trimStart('/')).canonicalFile
        if (!file.toPath().startsWith(root.toPath()) || !file.isFile || file.length() !in 1L..129L) null
        else file.readText().removeSuffix("\n").takeIf { text ->
            text.length in 1..128 && text.all { it in '!'..'~' }
        }
    } catch (_: IOException) {
        null
    }
}
