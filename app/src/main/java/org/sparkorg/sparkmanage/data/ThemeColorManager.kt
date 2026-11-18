package org.sparkorg.sparkmanage.data

import android.app.Application
import android.content.Context
import android.os.Build
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.DynamicColorsOptions

/**
 * Applies the optional wallpaper-derived color palette.
 *
 * Material's dynamic color is provided by the system on Android 12 (API 31)
 * and newer: the platform extracts a palette from the wallpaper and the app
 * receives matching color roles. Below API 31 the call is a no-op and the
 * built-in palette is used, so [minSdk] stays at 23.
 *
 * The preference is checked lazily by a precondition, which means switching
 * it only needs an activity recreate, not a process restart.
 */
object ThemeColorManager {

    /** Theme color entries shown in Settings, in display order. */
    val SELECTABLE_THEME_COLORS = listOf(
        SettingsRepository.THEME_COLOR_DEFAULT,
        SettingsRepository.THEME_COLOR_WALLPAPER
    )

    /** Maps a dropdown index to the corresponding theme color value. */
    fun themeColorForIndex(index: Int): String =
        SELECTABLE_THEME_COLORS.getOrElse(index) { SettingsRepository.THEME_COLOR_DEFAULT }

    /** Maps a theme color value back to its dropdown index. */
    fun indexForThemeColor(value: String): Int =
        SELECTABLE_THEME_COLORS.indexOf(value).takeIf { it >= 0 } ?: 0

    /**
     * Whether the platform can supply a wallpaper palette.
     *
     * This is a runtime capability check, not a manifest requirement: the
     * setting is hidden on older releases and the app keeps working normally.
     */
    fun isWallpaperColorSupported(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    /** True when the user picked the wallpaper palette on a supported device. */
    fun isWallpaperColorEnabled(context: Context): Boolean =
        isWallpaperColorSupported() &&
            SettingsRepository.getThemeColor(context) == SettingsRepository.THEME_COLOR_WALLPAPER

    /**
     * Registers dynamic color for every activity in the process.
     *
     * Safe on all supported API levels: Material checks the platform version
     * again before applying anything, so this call changes nothing below
     * Android 12.
     */
    fun install(application: Application) {
        val options = DynamicColorsOptions.Builder()
            .setPrecondition { _, _ -> isWallpaperColorEnabled(application) }
            .build()
        DynamicColors.applyToActivitiesIfAvailable(application, options)
    }
}
