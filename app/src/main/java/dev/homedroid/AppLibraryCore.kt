package dev.homedroid

object AppLibraryCore {
    fun matches(name: String, id: String, query: String, installed: Boolean, filter: Int): Boolean {
        val inGroup = when (filter) {
            1 -> installed
            2 -> !installed
            else -> true
        }
        return inGroup && (name.contains(query, ignoreCase = true) || id.contains(query, ignoreCase = true))
    }
}
