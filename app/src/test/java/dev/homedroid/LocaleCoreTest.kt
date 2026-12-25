package dev.homedroid

import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class LocaleCoreTest {
    @Test fun preferencesNormalize() {
        assertEquals(LocaleCore.SYSTEM, LocaleCore.normalize(null))
        assertEquals(LocaleCore.SYSTEM, LocaleCore.normalize(""))
        assertEquals(LocaleCore.SYSTEM, LocaleCore.normalize("auto"))
        assertEquals(LocaleCore.SYSTEM, LocaleCore.normalize("fr-FR"))
        assertEquals(LocaleCore.ENGLISH, LocaleCore.normalize("EN"))
        assertEquals(LocaleCore.GERMAN, LocaleCore.normalize("de"))
        assertEquals(LocaleCore.GERMAN, LocaleCore.normalize("de-DE"))
        assertEquals(LocaleCore.GERMAN, LocaleCore.normalize("de_AT"))
        assertEquals(LocaleCore.GERMAN, LocaleCore.normalize("Deutsch"))
        assertEquals(LocaleCore.PORTUGUESE_BRAZIL, LocaleCore.normalize("pt_br"))
        assertEquals(LocaleCore.PORTUGUESE_BRAZIL, LocaleCore.normalize("pt-PT"))
        assertEquals(LocaleCore.ENGLISH, LocaleCore.normalize("en-US"))
        assertEquals(LocaleCore.PORTUGUESE_BRAZIL, LocaleCore.normalize("pt-BR"))
        assertEquals(LocaleCore.PORTUGUESE_BRAZIL, LocaleCore.normalize(" Português "))
        assertEquals(LocaleCore.ARABIC, LocaleCore.normalize("ar"))
        assertEquals(LocaleCore.ARABIC, LocaleCore.normalize("ar_SA"))
        assertEquals(LocaleCore.ARABIC, LocaleCore.normalize("AR-eg"))
        assertEquals(LocaleCore.ARABIC, LocaleCore.normalize(" العربية "))
        assertEquals(LocaleCore.TRADITIONAL_CHINESE, LocaleCore.normalize("zh-TW"))
        assertEquals(LocaleCore.TRADITIONAL_CHINESE, LocaleCore.normalize("zh-Hant-HK"))
        assertEquals(LocaleCore.TRADITIONAL_CHINESE, LocaleCore.normalize("繁體中文（台灣）"))
        assertEquals(LocaleCore.SPANISH, LocaleCore.normalize("es-MX"))
        assertEquals(LocaleCore.SPANISH, LocaleCore.normalize(" Español "))
        assertEquals(LocaleCore.RUSSIAN, LocaleCore.normalize("ru"))
        assertEquals(LocaleCore.RUSSIAN, LocaleCore.normalize("ru-RU"))
        assertEquals(LocaleCore.RUSSIAN, LocaleCore.normalize("ru_RU"))
        assertEquals(LocaleCore.RUSSIAN, LocaleCore.normalize(" Русский "))
        assertEquals(LocaleCore.UKRAINIAN, LocaleCore.normalize("uk"))
        assertEquals(LocaleCore.UKRAINIAN, LocaleCore.normalize("uk-UA"))
        assertEquals(LocaleCore.UKRAINIAN, LocaleCore.normalize(" Українська "))
        for (value in listOf("ko", "ko-KR", "ko_KR", " 한국어 ")) assertEquals(LocaleCore.KOREAN, LocaleCore.normalize(value))
        assertEquals(LocaleCore.SYSTEM, LocaleCore.normalize("kok"))
        assertEquals(LocaleCore.SYSTEM, LocaleCore.normalize("arm"))
    }

    @Test fun systemFollowsThePhone() {
        assertNull(LocaleCore.tag(LocaleCore.SYSTEM))
        assertFalse(LocaleCore.pinned(LocaleCore.SYSTEM))
        assertEquals(LocaleCore.ENGLISH, LocaleCore.effective(LocaleCore.SYSTEM, Locale.ENGLISH))
        assertEquals(LocaleCore.GERMAN, LocaleCore.effective(LocaleCore.SYSTEM, Locale.GERMAN))
        assertEquals(LocaleCore.GERMAN, LocaleCore.effective(LocaleCore.SYSTEM, Locale.forLanguageTag("de-AT")))
        assertEquals(LocaleCore.PORTUGUESE_BRAZIL, LocaleCore.effective(LocaleCore.SYSTEM, Locale.forLanguageTag("pt-PT")))
        assertEquals(LocaleCore.ARABIC, LocaleCore.effective(LocaleCore.SYSTEM, Locale.forLanguageTag("ar-SA")))
        assertEquals(LocaleCore.TRADITIONAL_CHINESE, LocaleCore.effective(LocaleCore.SYSTEM, Locale.forLanguageTag("zh-TW")))
        assertEquals(LocaleCore.TRADITIONAL_CHINESE, LocaleCore.effective(LocaleCore.SYSTEM, Locale.forLanguageTag("zh-Hant-HK")))
        assertEquals(LocaleCore.ENGLISH, LocaleCore.effective(LocaleCore.SYSTEM, Locale.forLanguageTag("zh-CN")))
        assertEquals(LocaleCore.SPANISH, LocaleCore.effective(LocaleCore.SYSTEM, Locale.forLanguageTag("es-AR")))
        assertEquals(LocaleCore.RUSSIAN, LocaleCore.effective(LocaleCore.SYSTEM, Locale.forLanguageTag("ru-RU")))
        assertEquals(LocaleCore.UKRAINIAN, LocaleCore.effective(LocaleCore.SYSTEM, Locale.forLanguageTag("uk-UA")))
        assertEquals(LocaleCore.KOREAN, LocaleCore.effective(LocaleCore.SYSTEM, Locale.KOREA))
    }

    @Test fun pinnedLanguagesWin() {
        assertEquals("en", LocaleCore.tag(LocaleCore.ENGLISH))
        assertEquals("de", LocaleCore.tag(LocaleCore.GERMAN))
        assertTrue(LocaleCore.pinned(LocaleCore.GERMAN))
        assertEquals(LocaleCore.GERMAN, LocaleCore.effective(LocaleCore.GERMAN, Locale.ENGLISH))
        assertEquals("pt-BR", LocaleCore.tag(LocaleCore.PORTUGUESE_BRAZIL))
        assertTrue(LocaleCore.pinned(LocaleCore.PORTUGUESE_BRAZIL))
        assertEquals(LocaleCore.PORTUGUESE_BRAZIL, LocaleCore.effective(LocaleCore.PORTUGUESE_BRAZIL, Locale.ENGLISH))
        val pt = LocaleCore.locale(LocaleCore.tag(LocaleCore.PORTUGUESE_BRAZIL))!!
        assertEquals("pt", pt.language)
        assertEquals("BR", pt.country)
        assertEquals("ar-u-nu-latn", LocaleCore.tag(LocaleCore.ARABIC))
        assertTrue(LocaleCore.pinned(LocaleCore.ARABIC))
        assertEquals(LocaleCore.ARABIC, LocaleCore.effective(LocaleCore.ARABIC, Locale.ENGLISH))
        assertEquals("ar", LocaleCore.locale(LocaleCore.tag(LocaleCore.ARABIC))!!.language)
        assertEquals("zh-TW", LocaleCore.tag(LocaleCore.TRADITIONAL_CHINESE))
        assertTrue(LocaleCore.pinned(LocaleCore.TRADITIONAL_CHINESE))
        assertEquals(LocaleCore.TRADITIONAL_CHINESE, LocaleCore.effective(LocaleCore.TRADITIONAL_CHINESE, Locale.ENGLISH))
        assertEquals("TW", LocaleCore.locale(LocaleCore.tag(LocaleCore.TRADITIONAL_CHINESE))!!.country)
        assertEquals("es", LocaleCore.tag(LocaleCore.SPANISH))
        assertEquals(LocaleCore.SPANISH, LocaleCore.effective(LocaleCore.SPANISH, Locale.ENGLISH))
        assertEquals("ru", LocaleCore.tag(LocaleCore.RUSSIAN))
        assertEquals("uk", LocaleCore.tag(LocaleCore.UKRAINIAN))
        assertTrue(LocaleCore.pinned(LocaleCore.UKRAINIAN))
        assertEquals(LocaleCore.UKRAINIAN, LocaleCore.effective(LocaleCore.UKRAINIAN, Locale.ENGLISH))
        assertTrue(LocaleCore.pinned(LocaleCore.RUSSIAN))
        assertEquals(LocaleCore.RUSSIAN, LocaleCore.effective(LocaleCore.RUSSIAN, Locale.ENGLISH))
        assertEquals("ko", LocaleCore.tag(LocaleCore.KOREAN))
        assertTrue(LocaleCore.pinned(LocaleCore.KOREAN))
        assertEquals(LocaleCore.KOREAN, LocaleCore.effective(LocaleCore.KOREAN, Locale.ENGLISH))
        assertNull(LocaleCore.locale(null))
    }

    @Test fun onlyShippedCataloguesAreSupported() {
        assertTrue(LocaleCore.supported("en"))
        assertTrue(LocaleCore.supported("en-GB"))
        assertTrue(LocaleCore.supported("de"))
        assertTrue(LocaleCore.supported("de-DE"))
        assertTrue(LocaleCore.supported("de-AT"))
        assertTrue(LocaleCore.supported("pt"))
        assertTrue(LocaleCore.supported("pt-BR"))
        assertTrue(LocaleCore.supported("ar"))
        assertTrue(LocaleCore.supported("ar-SA"))
        assertTrue(LocaleCore.supported("zh-TW"))
        assertTrue(LocaleCore.supported("zh-Hant-HK"))
        assertFalse(LocaleCore.supported("zh-CN"))
        assertTrue(LocaleCore.supported("es-419"))
        assertTrue(LocaleCore.supported("ru"))
        assertTrue(LocaleCore.supported("ru-RU"))
        assertTrue(LocaleCore.supported("uk"))
        assertTrue(LocaleCore.supported("uk-UA"))
        assertTrue(LocaleCore.supported("ko-KR"))
        assertFalse(LocaleCore.supported("fr"))
        assertFalse(LocaleCore.supported(null))
    }

    @Test fun arabicKeepsWesternDigits() {
        val pinned = LocaleCore.locale(LocaleCore.tag(LocaleCore.ARABIC))!!
        assertEquals("http://192.168.1.5:8800/mcp", String.format(pinned, "http://%1\$s:%2\$d/mcp", "192.168.1.5", 8800))
        assertNull(LocaleCore.followed(Locale.ENGLISH))
        assertNull(LocaleCore.followed(Locale.GERMAN))
        assertNull(LocaleCore.followed(Locale.forLanguageTag("pt-BR")))
        assertEquals("zh-TW", LocaleCore.followed(Locale.forLanguageTag("zh-Hant-HK")))
        assertEquals("zh-TW", LocaleCore.followed(Locale.forLanguageTag("zh-TW")))
        assertEquals("en", LocaleCore.followed(Locale.forLanguageTag("zh-CN")))
        val followed = Locale.forLanguageTag(LocaleCore.followed(Locale.forLanguageTag("ar-SA"))!!)
        assertEquals("ar", followed.language)
        assertEquals("SA", followed.country)
        assertEquals("8022", String.format(followed, "%1\$d", 8022))
    }

    @Test fun offeredKeepsAStableOrder() {
        assertEquals(listOf(LocaleCore.SYSTEM, LocaleCore.ENGLISH, LocaleCore.GERMAN, LocaleCore.PORTUGUESE_BRAZIL, LocaleCore.ARABIC, LocaleCore.TRADITIONAL_CHINESE, LocaleCore.SPANISH, LocaleCore.RUSSIAN, LocaleCore.UKRAINIAN, LocaleCore.KOREAN), LocaleCore.offered)
    }

    @Test fun englishIsTheDefaultAndAllShippedLanguagesRemainSelectable() {
        assertEquals(LocaleCore.ENGLISH, LocaleCore.DEFAULT)
        assertEquals("en", LocaleCore.tag(LocaleCore.DEFAULT))
        assertTrue(LocaleCore.offered.contains(LocaleCore.GERMAN))
        assertTrue(LocaleCore.offered.contains(LocaleCore.PORTUGUESE_BRAZIL))
        assertTrue(LocaleCore.offered.contains(LocaleCore.ARABIC))
        assertTrue(LocaleCore.offered.contains(LocaleCore.TRADITIONAL_CHINESE))
        assertTrue(LocaleCore.offered.contains(LocaleCore.SPANISH))
        assertTrue(LocaleCore.offered.contains(LocaleCore.RUSSIAN))
        assertTrue(LocaleCore.offered.contains(LocaleCore.UKRAINIAN))
        assertTrue(LocaleCore.offered.contains(LocaleCore.SYSTEM))
    }
}
