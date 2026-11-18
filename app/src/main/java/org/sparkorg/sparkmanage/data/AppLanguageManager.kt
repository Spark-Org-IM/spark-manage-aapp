package org.sparkorg.sparkmanage.data

import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat

/**
 * Applies and switches the app language.
 *
 * Delegates to [AppCompatDelegate.setApplicationLocales] so the choice is
 * persisted by the framework and applied consistently across activities.
 */
object AppLanguageManager {

    /** Language entries shown in Settings, in display order. */
    val SELECTABLE_LANGUAGES = listOf(
        SettingsRepository.LANGUAGE_SYSTEM,
        SettingsRepository.LANGUAGE_EN,
        SettingsRepository.LANGUAGE_ZH
    )

    /** Maps a dropdown index to the corresponding language preference value. */
    fun languageForIndex(index: Int): String =
        SELECTABLE_LANGUAGES.getOrElse(index) { SettingsRepository.LANGUAGE_SYSTEM }

    /** Maps a language preference value back to its dropdown index. */
    fun indexForLanguage(language: String): Int =
        SELECTABLE_LANGUAGES.indexOf(language).takeIf { it >= 0 } ?: 0

    /**
     * Applies the stored language preference.
     * Call this before inflating the UI to avoid a visible language flash.
     */
    fun applyStoredLanguage(context: android.content.Context) {
        applyLanguage(SettingsRepository.getAppLanguage(context))
    }

    /** Applies the given language preference value immediately. */
    fun applyLanguage(language: String) {
        val locales = if (language == SettingsRepository.LANGUAGE_SYSTEM) {
            // Empty list means "follow the system locale".
            LocaleListCompat.getEmptyLocaleList()
        } else {
            LocaleListCompat.forLanguageTags(language)
        }
        AppCompatDelegate.setApplicationLocales(locales)
    }
}