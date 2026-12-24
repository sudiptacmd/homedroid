package dev.homedroid

/** Search, filter and order of the app library. */
object AppLibraryCore {
    /** Which apps the library shows. [key] is what the choice is saved as. */
    enum class Filter(val key: String) {
        ALL("all"), RUNNING("running"), INSTALLED("installed");

        companion object {
            fun of(key: String?): Filter = values().firstOrNull { it.key == key } ?: ALL
        }
    }

    /** Where an app sorts: running first, then installed, then not installed. */
    enum class Stage { RUNNING, INSTALLED, AVAILABLE }

    /**
     * [state] is [SupervisorCore.aggregateAppState] of the app's processes. An app that is starting
     * or crash-looping counts as running: it is on, and it is one the user wants to find.
     */
    fun stage(installed: Boolean, off: Boolean, state: String): Stage = when {
        !installed -> Stage.AVAILABLE
        !off && state != "stopped" -> Stage.RUNNING
        else -> Stage.INSTALLED
    }

    fun inFilter(stage: Stage, filter: Filter): Boolean = when (filter) {
        Filter.ALL -> true
        Filter.RUNNING -> stage == Stage.RUNNING
        Filter.INSTALLED -> stage != Stage.AVAILABLE
    }

    fun matches(name: String, id: String, query: String): Boolean =
        name.contains(query, ignoreCase = true) || id.contains(query, ignoreCase = true)

    data class Entry(val id: String, val name: String, val stage: Stage)

    /**
     * The ids to show, in order. [held] is what is on screen: it keeps its order and membership,
     * so cards don't move or vanish while the status refreshes, and new matches go at the end.
     * An empty [held] builds the list afresh.
     */
    fun arrange(held: List<String>, entries: List<Entry>, filter: Filter): List<String> {
        val known = entries.mapTo(HashSet()) { it.id }
        val kept = held.filter { it in known }
        val fresh = entries.filter { inFilter(it.stage, filter) && it.id !in kept }
            .sortedWith(compareBy<Entry> { it.stage }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        return kept + fresh.map { it.id }
    }
}
