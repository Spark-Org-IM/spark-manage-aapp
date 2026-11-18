package org.sparkorg.sparkmanage.data

import android.content.Context
import android.util.Log

/**
 * Central logging entry point gated by the "record logs" setting.
 *
 * Call [init] once with an application context before logging; every call is a
 * no-op while logging is disabled, so callers do not need their own checks.
 */
object AppLog {

    @Volatile
    private var context: Context? = null

    /** Binds the application context used to read the logging preference. */
    fun init(appContext: Context) {
        context = appContext.applicationContext
    }

    /** Returns true when debug logging is enabled in Settings. */
    fun isEnabled(): Boolean {
        val ctx = context ?: return false
        return SettingsRepository.isLoggingEnabled(ctx)
    }

    /** Logs a debug message; skipped when logging is disabled. */
    fun d(tag: String, message: String) {
        if (isEnabled()) Log.d(tag, message)
    }

    /** Logs a warning message; skipped when logging is disabled. */
    fun w(tag: String, message: String) {
        if (isEnabled()) Log.w(tag, message)
    }

    /** Logs a warning message with a stack trace; skipped when disabled. */
    fun w(tag: String, message: String, throwable: Throwable) {
        if (isEnabled()) Log.w(tag, message, throwable)
    }
}
