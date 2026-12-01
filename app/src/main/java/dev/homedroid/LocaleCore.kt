package dev.homedroid

import java.util.Locale

/**
 * The language preference, kept free of Android so it can be unit tested.
 *
 * "system" follows the phone (any Portuguese phone gets Brazilian Portuguese until a
 * pt-PT catalogue exists); "en" and "pt-BR" pin the app language. [tag] returns the
 * BCP-47 tag to apply, or null when the phone's own locale should be used.
 */
object LocaleCore {
    const val SYSTEM = "system"
    const val ENGLISH = "en"
    const val PORTUGUESE_BRAZIL = "pt-BR"
    const val DEFAULT = PORTUGUESE_BRAZIL

    /** Values stored in [Config.language], in the order the Settings sheet shows them. */
    val offered = listOf(SYSTEM, ENGLISH, PORTUGUESE_BRAZIL)

    /** Maps stored or hand-typed values to one of [offered]; anything unknown follows the phone. */
    fun normalize(pref: String?): String {
        val value = pref?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return when {
            value.isEmpty() || value == "system" || value == "auto" || value == "default" -> SYSTEM
            value == "en" || value.startsWith("en-") || value.startsWith("en_") -> ENGLISH
            value == "pt" || value.startsWith("pt-") || value.startsWith("pt_") ||
                value == "portugues" || value == "português" -> PORTUGUESE_BRAZIL
            else -> SYSTEM
        }
    }

    /** The language tag to apply over the phone's own locale, or null to follow the phone. */
    fun tag(pref: String?): String? = when (normalize(pref)) {
        ENGLISH -> "en"
        PORTUGUESE_BRAZIL -> "pt-BR"
        else -> null
    }

    /** True when [pref] pins a language, false when it follows the phone. */
    fun pinned(pref: String?): Boolean = normalize(pref) != SYSTEM

    /** Whether [tag] is a language this app ships a catalogue for. */
    fun supported(tag: String?): Boolean {
        val language = tag?.substringBefore('-')?.lowercase(Locale.ROOT) ?: return false
        return language == "en" || language == "pt"
    }

    /**
     * The catalogue Android will end up using for [pref] on a phone set to [system].
     * Used by settings and tests to explain what "System" means on this phone.
     */
    fun effective(pref: String?, system: Locale): String {
        val normalized = normalize(pref)
        if (normalized != SYSTEM) return normalized
        return if (system.language.equals("pt", ignoreCase = true)) PORTUGUESE_BRAZIL else ENGLISH
    }

    /** A Locale for [tag], or null when following the phone. */
    fun locale(tag: String?): Locale? = tag?.let(Locale::forLanguageTag)
}
