package org.dabula.vpn.ui

import android.content.res.Configuration
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import java.net.URI
import java.util.Locale

object AppLanguageHelper {
    const val TAG_SYSTEM = ""
    const val TAG_ENGLISH = "en"
    const val TAG_RUSSIAN = "ru"

    fun selectedTagFromAppLocales(
        appLocales: LocaleListCompat = AppCompatDelegate.getApplicationLocales()
    ): String {
        if (appLocales.isEmpty) return TAG_SYSTEM
        return normalizeOptionTag(appLocales[0]?.language ?: appLocales.toLanguageTags())
    }

    internal fun normalizeOptionTag(rawTag: String?): String {
        val normalized = rawTag?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return when {
            normalized.startsWith("ru") -> TAG_RUSSIAN
            normalized.startsWith("en") -> TAG_ENGLISH
            else -> TAG_SYSTEM
        }
    }

    fun applyLanguageTag(tag: String) {
        val locales = if (tag.isBlank()) {
            LocaleListCompat.getEmptyLocaleList()
        } else {
            LocaleListCompat.forLanguageTags(tag)
        }
        AppCompatDelegate.setApplicationLocales(locales)
    }

    fun resolveWebLanguage(configuration: Configuration): String {
        val appLocales = AppCompatDelegate.getApplicationLocales()
        val appTag = if (!appLocales.isEmpty) {
            appLocales[0]?.language ?: appLocales.toLanguageTags()
        } else {
            null
        }
        val sysTag = if (!configuration.locales.isEmpty) {
            configuration.locales[0]?.language ?: configuration.locales[0]?.toLanguageTag()
        } else {
            null
        }
        return resolveWebLanguage(appTag, sysTag)
    }

    internal fun resolveWebLanguage(appLocaleTag: String?, systemLocaleTag: String?): String {
        val active = appLocaleTag?.trim()?.takeIf { it.isNotEmpty() }
            ?: systemLocaleTag?.trim().orEmpty()
        return if (active.lowercase(Locale.ROOT).startsWith("ru")) TAG_RUSSIAN else TAG_ENGLISH
    }

    fun appendLangParam(url: String, lang: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return url
        val normalizedLang = if (lang.trim().lowercase(Locale.ROOT).startsWith("ru")) {
            TAG_RUSSIAN
        } else {
            TAG_ENGLISH
        }
        return try {
            URI(trimmed)
            val hashIndex = trimmed.indexOf('#')
            val beforeFragment = if (hashIndex >= 0) trimmed.substring(0, hashIndex) else trimmed
            val fragment = if (hashIndex >= 0) trimmed.substring(hashIndex) else ""

            val qIndex = beforeFragment.indexOf('?')
            val base = if (qIndex >= 0) beforeFragment.substring(0, qIndex) else beforeFragment
            val existingQuery = if (qIndex >= 0) beforeFragment.substring(qIndex + 1) else ""

            val filteredParams = existingQuery
                .split('&')
                .filter { part ->
                    part.isNotEmpty() &&
                        !part.startsWith("lang=", ignoreCase = true) &&
                        !part.equals("lang", ignoreCase = true)
                }
            val newQuery = (filteredParams + "lang=$normalizedLang").joinToString("&")
            val result = "$base?$newQuery$fragment"
            URI(result)
            result
        } catch (_: Exception) {
            url
        }
    }
}
