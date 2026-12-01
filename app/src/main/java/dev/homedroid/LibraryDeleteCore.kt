package dev.homedroid

/**
 * The second confirmation for deleting an app's library (media, photos, mail). A library can
 * hold hundreds of gigabytes and is often shared by several apps, so ticking one checkbox is not
 * enough: the phone, the web dashboard and the API all require the word [PHRASE] as well.
 */
object LibraryDeleteCore {
    const val PHRASE = "delete"

    /** The JSON field carrying the typed word in `POST /api/modules/<id>/remove` and `/clear`. */
    const val FIELD = "confirmLibrary"

    const val REFUSED = "Type \"$PHRASE\" to confirm deleting everything in the library"

    /** Whether [typed] is the confirmation word, ignoring case and surrounding spaces. */
    fun confirmed(typed: String?): Boolean = typed?.trim()?.equals(PHRASE, ignoreCase = true) == true

    /** The explanation shown before the word is typed. */
    fun warning(label: String, dir: String?, sharing: List<String>): String {
        val what = label.lowercase()
        val others = when (sharing.size) {
            0 -> ""
            1 -> " ${sharing[0]} uses it too and will lose it as well."
            else -> " ${sharing.dropLast(1).joinToString(", ")} and ${sharing.last()} use it too and will lose it as well."
        }
        return "Every file in the $what is deleted: ${dir ?: "inside the app"}.$others This can't be undone."
    }
}
