package org.sparkorg.sparkmanage.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Build

/**
 * Stores the label used for the personal token created at sign-in.
 *
 * The app never displays this label after login; it exists so the web
 * profile's token list can tell devices apart. The default stays
 * `Spark ORG Android`; a custom label must be prefixed with
 * `Spark Android Client - `.
 *
 * One setting per account (only the site account uses personal tokens).
 */
internal object TokenLabelRepository {

    private const val PREFS_NAME = "spark_token_labels"
    private const val KEY_CUSTOM_PREFIX = "custom_"
    private const val KEY_SUFFIX_PREFIX = "suffix_"

    /** Server-side default, kept identical to the previous hardcoded label. */
    const val DEFAULT_LABEL = "Spark ORG Android"

    /** Required prefix for a user-defined label. */
    const val CUSTOM_PREFIX = "Spark Android Client"

    private const val SEPARATOR = " - "

    /** `Auth::tokenCreate()` rejects labels longer than 64 characters. */
    private const val MAX_LABEL_LENGTH = 64

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun customKey(accountId: String) = "$KEY_CUSTOM_PREFIX$accountId"

    private fun suffixKey(accountId: String) = "$KEY_SUFFIX_PREFIX$accountId"

    /** Whether the account has enabled a custom token label. */
    fun isCustom(context: Context, accountId: String): Boolean =
        prefs(context).getBoolean(customKey(accountId), false)

    /** Enables or disables the custom token label for [accountId]. */
    fun setCustom(context: Context, accountId: String, custom: Boolean) {
        prefs(context).edit().putBoolean(customKey(accountId), custom).apply()
    }

    /** The user-entered suffix, without the fixed prefix. */
    fun getSuffix(context: Context, accountId: String): String =
        prefs(context).getString(suffixKey(accountId), "").orEmpty()

    /** Persists the user-entered suffix (without the fixed prefix). */
    fun setSuffix(context: Context, accountId: String, suffix: String) {
        prefs(context).edit().putString(suffixKey(accountId), suffix.trim()).apply()
    }

    /** Suggested suffix for a new custom label: the device model. */
    fun defaultSuffix(): String =
        Build.MODEL?.trim()?.takeIf { it.isNotBlank() } ?: "Android"

    /**
     * The full label sent to the server.
     *
     * It is always 1..64 characters and always carries the required prefix
     * when custom; an empty suffix falls back to the device model.
     */
    fun effectiveLabel(context: Context, accountId: String): String {
        if (!isCustom(context, accountId)) return DEFAULT_LABEL

        val suffix = getSuffix(context, accountId)
            .ifBlank { defaultSuffix() }
            .trim()
        val available = (MAX_LABEL_LENGTH - CUSTOM_PREFIX.length - SEPARATOR.length)
            .coerceAtLeast(1)
        return "$CUSTOM_PREFIX$SEPARATOR${suffix.take(available)}"
    }
}
