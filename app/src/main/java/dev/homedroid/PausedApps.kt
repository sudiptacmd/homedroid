package dev.homedroid

import java.util.concurrent.ConcurrentHashMap

/**
 * Installed apps whose services are held stopped while a job (update, clear data) replaces their
 * files. They stay installed throughout: the install marker is never removed, so the module keeps
 * its card, and an app killed by Android half way still comes back as installed. The supervisor
 * skips these ids when it starts.
 */
object PausedApps {
    private val ids: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun snapshot(): Set<String> = ids.toSet()

    fun contains(id: String) = id in ids

    /** Holds [appIds] stopped while [block] runs, and releases them however it ends. */
    fun <T> during(appIds: Collection<String>, block: () -> T): T {
        val added = appIds.filter(ids::add)
        try {
            return block()
        } finally {
            ids.removeAll(added.toSet())
        }
    }
}
