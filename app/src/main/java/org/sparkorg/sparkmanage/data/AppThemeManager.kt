package org.sparkorg.sparkmanage.data

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate

/**
 * Applies and switches the app theme (light / dark / follow system).
 *
 * Delegates to [AppCompatDelegate.setDefaultNightMode] so the choice is applied
 * to every activity, including the ones already on the back stack.
 */
object AppThemeManager {

    /** Theme entries shown in Settings, in display order. */
    val SELECTABLE_THEMES = listOf(
        SettingsRepository.THEME_SYSTEM,
        SettingsRepository.THEME_LIGHT,
        SettingsRepository.THEME_DARK
    )

    /** Maps a dropdown index to the corresponding theme preference value. */
    fun themeForIndex(index: Int): String =
        SELECTABLE_THEMES.getOrElse(index) { SettingsRepository.THEME_SYSTEM }

    /** Maps a theme preference value back to its dropdown index. */
    fun indexForTheme(mode: String): Int =
        SELECTABLE_THEMES.indexOf(mode).takeIf { it >= 0 } ?: 0

    /**
     * Applies the stored theme preference.
     * Call this before inflating the UI to avoid a visible theme flash.
     */
    fun applyStoredTheme(context: Context) {
        applyTheme(SettingsRepository.getThemeMode(context))
    }

    /** Applies the given theme preference value immediately. */
    fun applyTheme(mode: String) {
        val nightMode = when (mode) {
            SettingsRepository.THEME_LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
            SettingsRepository.THEME_DARK -> AppCompatDelegate.MODE_NIGHT_YES
            else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        AppCompatDelegate.setDefaultNightMode(nightMode)
    }
}
