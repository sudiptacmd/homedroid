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
        assertEquals(LocaleCore.PORTUGUESE_BRAZIL, LocaleCore.normalize("pt_br"))
        assertEquals(LocaleCore.PORTUGUESE_BRAZIL, LocaleCore.normalize("pt-PT"))
        assertEquals(LocaleCore.ENGLISH, LocaleCore.normalize("en-US"))
        assertEquals(LocaleCore.PORTUGUESE_BRAZIL, LocaleCore.normalize("pt-BR"))
        assertEquals(LocaleCore.PORTUGUESE_BRAZIL, LocaleCore.normalize(" Português "))
    }

    @Test fun systemFollowsThePhone() {
        assertNull(LocaleCore.tag(LocaleCore.SYSTEM))
        assertFalse(LocaleCore.pinned(LocaleCore.SYSTEM))
        assertEquals(LocaleCore.ENGLISH, LocaleCore.effective(LocaleCore.SYSTEM, Locale.ENGLISH))
        assertEquals(LocaleCore.ENGLISH, LocaleCore.effective(LocaleCore.SYSTEM, Locale.GERMAN))
        assertEquals(LocaleCore.PORTUGUESE_BRAZIL, LocaleCore.effective(LocaleCore.SYSTEM, Locale.forLanguageTag("pt-PT")))
    }

    @Test fun pinnedLanguagesWin() {
        assertEquals("en", LocaleCore.tag(LocaleCore.ENGLISH))
        assertEquals("pt-BR", LocaleCore.tag(LocaleCore.PORTUGUESE_BRAZIL))
        assertTrue(LocaleCore.pinned(LocaleCore.PORTUGUESE_BRAZIL))
        assertEquals(LocaleCore.PORTUGUESE_BRAZIL, LocaleCore.effective(LocaleCore.PORTUGUESE_BRAZIL, Locale.ENGLISH))
        val pt = LocaleCore.locale(LocaleCore.tag(LocaleCore.PORTUGUESE_BRAZIL))!!
        assertEquals("pt", pt.language)
        assertEquals("BR", pt.country)
        assertNull(LocaleCore.locale(null))
    }

    @Test fun onlyShippedCataloguesAreSupported() {
        assertTrue(LocaleCore.supported("en"))
        assertTrue(LocaleCore.supported("en-GB"))
        assertTrue(LocaleCore.supported("pt"))
        assertTrue(LocaleCore.supported("pt-BR"))
        assertFalse(LocaleCore.supported("fr"))
        assertFalse(LocaleCore.supported(null))
    }

    @Test fun offeredKeepsAStableOrder() {
        assertEquals(listOf(LocaleCore.SYSTEM, LocaleCore.ENGLISH, LocaleCore.PORTUGUESE_BRAZIL), LocaleCore.offered)
    }

    @Test fun englishIsTheDefaultAndPortugueseBrazilRemainsSelectable() {
        assertEquals(LocaleCore.PORTUGUESE_BRAZIL, LocaleCore.DEFAULT)
        assertEquals("pt-BR", LocaleCore.tag(LocaleCore.DEFAULT))
        assertTrue(LocaleCore.offered.contains(LocaleCore.PORTUGUESE_BRAZIL))
        assertTrue(LocaleCore.offered.contains(LocaleCore.SYSTEM))
    }
}
