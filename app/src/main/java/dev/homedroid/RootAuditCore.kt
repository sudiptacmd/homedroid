package dev.homedroid

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.time.Instant

/**
 * A short log of root steps that survives a phone that resets in the middle of one: every line reaches storage
 * before [add] returns, so the last line tells which step was running. Never holds more than [maxBytes].
 */
class RootAuditCore(
    private val file: File,
    private val maxBytes: Int = 16 * 1024,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** Best effort: a log that can't be written must not stop the step it describes. */
    fun add(what: String) {
        val line = "${Instant.ofEpochMilli(now())} ${what.replace(Regex("\\s+"), " ").take(300)}\n"
        synchronized(LOCK) {
            try {
                file.parentFile?.mkdirs()
                if (file.length() + line.length > maxBytes) {
                    val kept = file.readText().takeLast(maxBytes / 2).substringAfter('\n')
                    writeDurably(file, kept.toByteArray())
                }
                FileOutputStream(file, true).use { it.write(line.toByteArray()); it.fd.sync() }
            } catch (_: IOException) {
            }
        }
    }

    fun lines(): List<String> = synchronized(LOCK) {
        try { if (file.isFile) file.readLines().filter { it.isNotBlank() } else emptyList() } catch (_: IOException) { emptyList() }
    }

    private companion object { val LOCK = Any() }
}
