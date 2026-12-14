package com.thapp.gamebooster.ui.settings

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.ConfigurationCompat
import androidx.core.os.LocaleListCompat
import java.util.Locale

data class AppLanguage(val tag: String, val displayName: String)

object AppLanguages {
    const val FALLBACK_TAG = "en"

    private val ALL_TAGS = listOf(
        "en", "es", "pt", "fr", "de", "it", "ru", "ar", "hi", "in", "ja", "ko", "zh-CN", "zh-TW", "tr", "vi", "th",
        "pl",
    )
    private val COMPLETE_TAGS = ALL_TAGS.toSet()

    val selectable: List<AppLanguage> = ALL_TAGS.filter { it in COMPLETE_TAGS }.map { tag ->
        val locale = Locale.forLanguageTag(tag)
        AppLanguage(tag, locale.getDisplayName(locale).replaceFirstChar { it.titlecase(locale) })
    }

    fun displayName(tag: String): String = selectable.firstOrNull { it.tag == tag }?.displayName ?: tag

    fun activeTag(context: Context): String {
        val locale = AppCompatDelegate.getApplicationLocales()[0]
            ?: ConfigurationCompat.getLocales(context.resources.configuration)[0]
            ?: Locale.getDefault()
        return selectable.firstOrNull { matches(it.tag, locale) }?.tag ?: FALLBACK_TAG
    }

    fun applyAppLanguage(tag: String) {
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag))
    }

    private fun matches(tag: String, locale: Locale): Boolean {
        val candidate = Locale.forLanguageTag(tag)
        return candidate.language == locale.language &&
            (candidate.country.isEmpty() || candidate.country == locale.country)
    }
}
