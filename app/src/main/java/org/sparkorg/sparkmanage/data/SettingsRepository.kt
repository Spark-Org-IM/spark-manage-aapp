package org.sparkorg.sparkmanage.data

import android.content.Context

/**
 * Stores app-wide preferences backed by SharedPreferences.
 *
 * The following options are supported:
 *  - app language (follow system / English / Simplified Chinese);
 *  - theme mode (follow system / light / dark);
 *  - theme color (default palette / colors derived from the wallpaper);
 *  - debug logging on/off;
 *  - the status page poll interval;
 *  - the home target URL, which lives in [HomeUrlRepository].
 */
object SettingsRepository {

    private const val PREFS_NAME = "spark_settings"
    private const val KEY_APP_LANGUAGE = "app_language"
    private const val KEY_THEME_MODE = "theme_mode"
    private const val KEY_THEME_COLOR = "theme_color"
    private const val KEY_LOGGING_ENABLED = "logging_enabled"
    private const val KEY_STATUS_POLL_INTERVAL = "status_poll_interval"

    /** Default home URL shipped with this app version. */
    const val DEFAULT_HOME_URL = "https://sparkorg.dpdns.org"

    /** Language preference values; [LANGUAGE_SYSTEM] follows the device locale. */
    const val LANGUAGE_SYSTEM = "system"
    const val LANGUAGE_EN = "en"
    const val LANGUAGE_ZH = "zh"

    /** Theme preference values; [THEME_SYSTEM] follows the system dark mode. */
    const val THEME_SYSTEM = "system"
    const val THEME_LIGHT = "light"
    const val THEME_DARK = "dark"

    /** Theme color values; [THEME_COLOR_DEFAULT] uses the built-in palette. */
    const val THEME_COLOR_DEFAULT = "default"
    const val THEME_COLOR_WALLPAPER = "wallpaper"

    /** Status page refresh intervals, in seconds. */
    const val STATUS_POLL_15S = 15
    const val STATUS_POLL_30S = 30
    const val STATUS_POLL_60S = 60

    /** Default status poll interval, used when nothing has been stored yet. */
    const val STATUS_POLL_DEFAULT = STATUS_POLL_30S

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Returns the stored language preference; defaults to [LANGUAGE_SYSTEM]. */
    fun getAppLanguage(context: Context): String =
        prefs(context).getString(KEY_APP_LANGUAGE, LANGUAGE_SYSTEM) ?: LANGUAGE_SYSTEM

    /** Persists the language preference (one of the LANGUAGE_* constants). */
    fun setAppLanguage(context: Context, language: String) {
        prefs(context).edit().putString(KEY_APP_LANGUAGE, language).apply()
    }

    /** Returns whether debug logging is enabled; defaults to false. */
    fun isLoggingEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_LOGGING_ENABLED, false)

    /** Persists the debug logging preference. */
    fun setLoggingEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_LOGGING_ENABLED, enabled).apply()
    }

    /** Returns the stored theme preference; defaults to [THEME_SYSTEM]. */
    fun getThemeMode(context: Context): String =
        prefs(context).getString(KEY_THEME_MODE, THEME_SYSTEM) ?: THEME_SYSTEM

    /** Persists the theme preference (one of the THEME_* constants). */
    fun setThemeMode(context: Context, mode: String) {
        prefs(context).edit().putString(KEY_THEME_MODE, mode).apply()
    }

    /** Returns the stored theme color; defaults to [THEME_COLOR_DEFAULT]. */
    fun getThemeColor(context: Context): String =
        prefs(context).getString(KEY_THEME_COLOR, THEME_COLOR_DEFAULT) ?: THEME_COLOR_DEFAULT

    /** Persists the theme color (one of the THEME_COLOR_* constants). */
    fun setThemeColor(context: Context, value: String) {
        prefs(context).edit().putString(KEY_THEME_COLOR, value).apply()
    }

    /** Returns the status poll interval in seconds; defaults to [STATUS_POLL_DEFAULT]. */
    fun getStatusPollIntervalSeconds(context: Context): Int =
        prefs(context).getInt(KEY_STATUS_POLL_INTERVAL, STATUS_POLL_DEFAULT)

    /** Persists the status poll interval in seconds (one of the STATUS_POLL_* values). */
    fun setStatusPollIntervalSeconds(context: Context, seconds: Int) {
        prefs(context).edit().putInt(KEY_STATUS_POLL_INTERVAL, seconds).apply()
    }
}