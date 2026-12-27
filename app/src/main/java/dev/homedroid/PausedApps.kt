package dev.homedroid

/**
 * Installed apps whose services are held stopped while a job (update, clear data, backup, move) reads
 * or replaces their files. They stay installed throughout: the install marker is never removed, so the module keeps
 * its card, and an app killed by Android half way still comes back as installed. The supervisor
 * skips these ids when it starts. Holds are counted, because a cluster export can overlap a job.
 */
object PausedApps {
    private val holds = HashMap<String, Int>()

    fun snapshot(): Set<String> = synchronized(holds) { holds.keys.toSet() }

    fun contains(id: String): Boolean = synchronized(holds) { id in holds }

    /** Holds [appIds] stopped while [block] runs; each is released once every overlapping hold has ended. */
    fun <T> during(appIds: Collection<String>, block: () -> T): T {
        val held = appIds.toSet()
        synchronized(holds) { held.forEach { holds[it] = (holds[it] ?: 0) + 1 } }
        try {
            return block()
        } finally {
            synchronized(holds) { held.forEach { id -> holds[id]?.let { if (it > 1) holds[id] = it - 1 else holds.remove(id) } } }
        }
    }
}
