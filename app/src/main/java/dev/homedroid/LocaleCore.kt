package dev.homedroid

import java.util.Locale

/**
 * The language preference, kept free of Android so it can be unit tested.
 *
 * "system" follows the phone (any Portuguese phone gets Brazilian Portuguese until a
 * pt-PT catalogue exists, Arabic phones get Arabic, Spanish phones of any region get Spanish,
 * and Chinese phones get zh-TW or zh-CN by script and region); the other values pin the
 * app language. [tag] returns the BCP-47 tag to apply, or null when the phone's own locale
 * should be used.
 */
object LocaleCore {
    const val SYSTEM = "system"
    const val ENGLISH = "en"
    const val PORTUGUESE_BRAZIL = "pt-BR"
    const val ARABIC = "ar"
    const val TRADITIONAL_CHINESE = "zh-TW"
    const val SIMPLIFIED_CHINESE = "zh-CN"
    const val SPANISH = "es"
    const val RUSSIAN = "ru"
    /**
     * Arabic with Western digits. Arabic locales format numbers as ٠١٢٣ by default, which
     * would turn ports, addresses and links shown by the app into text that can't be typed
     * or copied into another device.
     */
    const val ARABIC_TAG = "ar-u-nu-latn"
    const val DEFAULT = ENGLISH

    /** Values stored in [Config.language], in the order the Settings sheet shows them. */
    val offered = listOf(SYSTEM, ENGLISH, PORTUGUESE_BRAZIL, ARABIC, TRADITIONAL_CHINESE, SIMPLIFIED_CHINESE, SPANISH, RUSSIAN)

    /** Maps stored or hand-typed values to one of [offered]; anything unknown follows the phone. */
    fun normalize(pref: String?): String {
        val value = pref?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return when {
            value.isEmpty() || value == "system" || value == "auto" || value == "default" -> SYSTEM
            value == "en" || value.startsWith("en-") || value.startsWith("en_") -> ENGLISH
            value == "pt" || value.startsWith("pt-") || value.startsWith("pt_") ||
                value == "portugues" || value == "português" -> PORTUGUESE_BRAZIL
            value == "ar" || value.startsWith("ar-") || value.startsWith("ar_") ||
                value == "arabic" || value == "العربية" -> ARABIC
            value == "es" || value.startsWith("es-") || value.startsWith("es_") ||
                value == "spanish" || value == "español" || value == "espanol" -> SPANISH
            value == "ru" || value.startsWith("ru-") || value.startsWith("ru_") ||
                value == "русский" -> RUSSIAN
            // An explicit script wins over the region: zh-Hant-CN is Traditional,
            // zh-Hans-HK is Simplified.
            value == "zh-hant" || value.startsWith("zh-hant-") || value.startsWith("zh-hant_") -> TRADITIONAL_CHINESE
            value == "zh-hans" || value.startsWith("zh-hans-") || value.startsWith("zh-hans_") -> SIMPLIFIED_CHINESE
            value == "zh-tw" || value.startsWith("zh-tw-") ||
                value == "zh_tw" || value.startsWith("zh_tw_") ||
                value == "zh-hk" || value.startsWith("zh-hk-") ||
                value == "zh_hk" || value.startsWith("zh_hk_") ||
                value == "zh-mo" || value.startsWith("zh-mo-") ||
                value == "zh_mo" || value.startsWith("zh_mo_") ||
                value == "traditional chinese" || value == "traditional-chinese" ||
                value == "繁體中文" || value == "繁體中文（台灣）" || value == "繁體中文(台灣)" -> TRADITIONAL_CHINESE
            value == "zh" || value == "zh-cn" || value.startsWith("zh-cn-") ||
                value == "zh_cn" || value.startsWith("zh_cn_") ||
                value == "zh-sg" || value.startsWith("zh-sg-") ||
                value == "zh_sg" || value.startsWith("zh_sg_") ||
                value == "zh-my" || value.startsWith("zh-my-") ||
                value == "zh_my" || value.startsWith("zh_my_") ||
                value == "simplified chinese" || value == "simplified-chinese" ||
                value == "简体中文" || value == "简体中文（中国）" || value == "简体中文(中国)" -> SIMPLIFIED_CHINESE
            else -> SYSTEM
        }
    }

    /** The language tag to apply over the phone's own locale, or null to follow the phone. */
    fun tag(pref: String?): String? = when (normalize(pref)) {
        ENGLISH -> "en"
        PORTUGUESE_BRAZIL -> "pt-BR"
        ARABIC -> ARABIC_TAG
        TRADITIONAL_CHINESE -> TRADITIONAL_CHINESE
        SIMPLIFIED_CHINESE -> SIMPLIFIED_CHINESE
        SPANISH -> "es"
        RUSSIAN -> "ru"
        else -> null
    }

    /** True when [pref] pins a language, false when it follows the phone. */
    fun pinned(pref: String?): Boolean = normalize(pref) != SYSTEM

    /** Whether [tag] is a language this app ships a catalogue for. */
    fun supported(tag: String?): Boolean {
        val language = tag?.substringBefore('-')?.lowercase(Locale.ROOT) ?: return false
        if (language == "zh") {
            val locale = Locale.forLanguageTag(tag)
            return isTraditionalChinese(locale) || isSimplifiedChinese(locale)
        }
        return language == "en" || language == "pt" || language == "ar" || language == "es" ||
            language == "ru"
    }

    /**
     * The catalogue Android will end up using for [pref] on a phone set to [system].
     * Used by settings and tests to explain what "System" means on this phone.
     */
    fun effective(pref: String?, system: Locale): String {
        val normalized = normalize(pref)
        if (normalized != SYSTEM) return normalized
        return when (system.language.lowercase(Locale.ROOT)) {
            "pt" -> PORTUGUESE_BRAZIL
            "ar" -> ARABIC
            "es" -> SPANISH
            "ru" -> RUSSIAN
            "zh" -> if (isTraditionalChinese(system)) TRADITIONAL_CHINESE else SIMPLIFIED_CHINESE
            else -> ENGLISH
        }
    }

    /** Traditional Chinese: an explicit Hant script, or the TW, HK and MO regions. */
    private fun isTraditionalChinese(locale: Locale): Boolean {
        if (!locale.language.equals("zh", ignoreCase = true)) return false
        val script = locale.script
        if (script.isNotEmpty()) return script.equals("Hant", ignoreCase = true)
        return locale.country.uppercase(Locale.ROOT) in setOf("TW", "HK", "MO")
    }

    /** Simplified Chinese: an explicit Hans script, the CN, SG and MY regions, or bare zh. */
    private fun isSimplifiedChinese(locale: Locale): Boolean {
        if (!locale.language.equals("zh", ignoreCase = true)) return false
        val script = locale.script
        if (script.isNotEmpty()) return script.equals("Hans", ignoreCase = true)
        return locale.country.isEmpty() ||
            locale.country.uppercase(Locale.ROOT) in setOf("CN", "SG", "MY")
    }

    /**
     * The tag to apply when following a phone set to [system], or null to leave the phone's
     * locale alone. Arabic keeps its region but gets Western digits. Chinese phones use the
     * zh-TW catalogue for Hant/TW/HK/MO, and zh-CN for Simplified Chinese.
     */
    fun followed(system: Locale): String? {
        if (system.language.equals("ar", ignoreCase = true)) {
            return Locale.Builder().setLocale(system).setUnicodeLocaleKeyword("nu", "latn").build().toLanguageTag()
        }
        if (system.language.equals("zh", ignoreCase = true)) {
            // Pin Chinese phones explicitly so Android picks the catalogue matching the
            // phone's script instead of the other `zh` resource folder.
            return if (isTraditionalChinese(system)) TRADITIONAL_CHINESE else SIMPLIFIED_CHINESE
        }
        return null
    }

    /** A Locale for [tag], or null when following the phone. */
    fun locale(tag: String?): Locale? = tag?.let(Locale::forLanguageTag)
}
