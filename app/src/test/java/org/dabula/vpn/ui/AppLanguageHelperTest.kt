package org.dabula.vpn.ui

import org.dabula.vpn.vpn.LoopbackUrlValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLanguageHelperTest {

    @Test
    fun normalizeOptionTagMapsSupportedLocalesAndFallback() {
        assertEquals(AppLanguageHelper.TAG_SYSTEM, AppLanguageHelper.normalizeOptionTag(null))
        assertEquals(AppLanguageHelper.TAG_SYSTEM, AppLanguageHelper.normalizeOptionTag(""))
        assertEquals(AppLanguageHelper.TAG_ENGLISH, AppLanguageHelper.normalizeOptionTag("en"))
        assertEquals(AppLanguageHelper.TAG_ENGLISH, AppLanguageHelper.normalizeOptionTag("en-US"))
        assertEquals(AppLanguageHelper.TAG_RUSSIAN, AppLanguageHelper.normalizeOptionTag("ru"))
        assertEquals(AppLanguageHelper.TAG_RUSSIAN, AppLanguageHelper.normalizeOptionTag("ru_RU"))
        assertEquals(AppLanguageHelper.TAG_SYSTEM, AppLanguageHelper.normalizeOptionTag("de"))
    }

    @Test
    fun resolveWebLanguagePrefersAppLocaleAndFallsBackToSystemLocale() {
        assertEquals("ru", AppLanguageHelper.resolveWebLanguage("ru", "en-US"))
        assertEquals("ru", AppLanguageHelper.resolveWebLanguage("ru-RU", "en"))
        assertEquals("en", AppLanguageHelper.resolveWebLanguage("en", "ru-RU"))
        assertEquals("ru", AppLanguageHelper.resolveWebLanguage(null, "ru-RU"))
        assertEquals("ru", AppLanguageHelper.resolveWebLanguage("", "ru"))
        assertEquals("en", AppLanguageHelper.resolveWebLanguage(null, "en-GB"))
        assertEquals("en", AppLanguageHelper.resolveWebLanguage(null, "de-DE"))
        assertEquals("en", AppLanguageHelper.resolveWebLanguage(null, null))
    }

    @Test
    fun appendLangParamUpdatesMapAndPanelUrlsAndStaysLoopbackValid() {
        val mapWithLang = AppLanguageHelper.appendLangParam("http://127.0.0.1:4280/map", "ru")
        assertEquals("http://127.0.0.1:4280/map?lang=ru", mapWithLang)
        assertTrue(LoopbackUrlValidator.isAllowedUrl(mapWithLang))

        val panelWithLang = AppLanguageHelper.appendLangParam("http://127.0.0.1:4288", "en")
        assertEquals("http://127.0.0.1:4288?lang=en", panelWithLang)
        assertTrue(LoopbackUrlValidator.isAllowedUrl(panelWithLang))

        val dynamicWithLang = AppLanguageHelper.appendLangParam("http://127.0.0.1:51342/map", "ru")
        assertEquals("http://127.0.0.1:51342/map?lang=ru", dynamicWithLang)
        assertTrue(LoopbackUrlValidator.isAllowedUrl(dynamicWithLang, setOf(51342)))
    }

    @Test
    fun appendLangParamPreservesExistingQueryParamsFragmentsAndIsIdempotent() {
        val withQuery = AppLanguageHelper.appendLangParam(
            "http://127.0.0.1:4280/map?view=mesh&zoom=2",
            "ru"
        )
        assertEquals("http://127.0.0.1:4280/map?view=mesh&zoom=2&lang=ru", withQuery)
        assertTrue(LoopbackUrlValidator.isAllowedUrl(withQuery))

        val replaced = AppLanguageHelper.appendLangParam(
            "http://127.0.0.1:4280/map?view=mesh&lang=en&zoom=2",
            "ru"
        )
        assertEquals("http://127.0.0.1:4280/map?view=mesh&zoom=2&lang=ru", replaced)

        val idempotent = AppLanguageHelper.appendLangParam(replaced, "ru")
        assertEquals(replaced, idempotent)

        val withFragment = AppLanguageHelper.appendLangParam(
            "http://127.0.0.1:4288/?tab=exits#top",
            "en"
        )
        assertEquals("http://127.0.0.1:4288/?tab=exits&lang=en#top", withFragment)
        assertTrue(LoopbackUrlValidator.isAllowedUrl(withFragment))
    }

    @Test
    fun appendLangParamHandlesInvalidAndBlankUrlsSafely() {
        assertEquals("", AppLanguageHelper.appendLangParam("", "ru"))
        assertEquals("   ", AppLanguageHelper.appendLangParam("   ", "en"))
        assertEquals("not a valid uri", AppLanguageHelper.appendLangParam("not a valid uri", "ru"))
        assertEquals(
            "http://127.0.0.1:4280/map?lang=ru",
            AppLanguageHelper.appendLangParam("http://127.0.0.1:4280/map", "ru-RU")
        )
        assertEquals(
            "http://127.0.0.1:4280/map?lang=en",
            AppLanguageHelper.appendLangParam("http://127.0.0.1:4280/map", "fr")
        )
    }
}
