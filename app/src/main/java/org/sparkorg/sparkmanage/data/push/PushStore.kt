package org.sparkorg.sparkmanage.data.push

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.sparkorg.sparkmanage.data.AppLog

/**
 * Local state of the UnifiedPush registration.
 *
 * The endpoint is a capability URL: whoever holds it can deliver messages, so
 * it is kept in an encrypted preference file together with the webhook secret
 * the site hands out once. Nothing here is ever written to the log.
 */
internal object PushStore {

    private const val TAG = "PushStore"

    private const val PREFS_NAME = "spark_push"

    private const val KEY_ENABLED = "enabled"
    private const val KEY_ENDPOINT = "endpoint"
    private const val KEY_ENDPOINT_TEMPORARY = "endpoint_temporary"
    private const val KEY_HOOK_ID = "hook_id"
    private const val KEY_HOOK_SECRET = "hook_secret"
    private const val KEY_LAST_ERROR = "last_error"
    private const val KEY_LAST_MESSAGE_AT = "last_message_at"
    private const val KEY_SEEN_IDS = "seen_ids"

    /** How many message ids are kept for de-duplication. */
    private const val SEEN_LIMIT = 100

    /**
     * Encrypted preference file, backed by the Android Keystore.
     *
     * Returns null when the keystore is unavailable (broken backup, locked
     * device): callers then behave as if nothing was registered instead of
     * crashing.
     */
    private fun prefs(context: Context) = try {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context.applicationContext,
            PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    } catch (e: Exception) {
        AppLog.w(TAG, "Encrypted push storage unavailable", e)
        null
    }

    fun isEnabled(context: Context): Boolean =
        prefs(context)?.getBoolean(KEY_ENABLED, false) == true

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context)?.edit()?.putBoolean(KEY_ENABLED, enabled)?.apply()
    }

    fun endpoint(context: Context): String? =
        prefs(context)?.getString(KEY_ENDPOINT, null)
            ?.takeIf { it.isNotBlank() }

    fun setEndpoint(context: Context, endpoint: String, temporary: Boolean) {
        prefs(context)?.edit()
            ?.putString(KEY_ENDPOINT, endpoint)
            ?.putBoolean(KEY_ENDPOINT_TEMPORARY, temporary)
            ?.apply()
    }

    fun isTemporaryEndpoint(context: Context): Boolean =
        prefs(context)?.getBoolean(KEY_ENDPOINT_TEMPORARY, false) == true

    fun clearEndpoint(context: Context) {
        prefs(context)?.edit()
            ?.remove(KEY_ENDPOINT)
            ?.remove(KEY_ENDPOINT_TEMPORARY)
            ?.apply()
    }

    fun hookId(context: Context): Long =
        prefs(context)?.getLong(KEY_HOOK_ID, 0L) ?: 0L

    /** [hookId] 0 means "the server side is not registered". */
    fun setHook(context: Context, hookId: Long, secret: String?) {
        val editor = prefs(context)?.edit()
            ?.putLong(KEY_HOOK_ID, hookId)
        if (secret.isNullOrBlank()) {
            editor?.remove(KEY_HOOK_SECRET)
        } else {
            editor?.putString(KEY_HOOK_SECRET, secret)
        }
        editor?.apply()
    }

    fun hookSecret(context: Context): String? =
        prefs(context)?.getString(KEY_HOOK_SECRET, null)
            ?.takeIf { it.isNotBlank() }

    /** Last registration error, shown in the settings summary. */
    fun lastError(context: Context): String? =
        prefs(context)?.getString(KEY_LAST_ERROR, null)
            ?.takeIf { it.isNotBlank() }

    fun setLastError(context: Context, message: String?) {
        val editor = prefs(context)?.edit()
        if (message.isNullOrBlank()) {
            editor?.remove(KEY_LAST_ERROR)
        } else {
            editor?.putString(KEY_LAST_ERROR, message)
        }
        editor?.apply()
    }

    fun lastMessageAt(context: Context): Long =
        prefs(context)?.getLong(KEY_LAST_MESSAGE_AT, 0L) ?: 0L

    fun markMessageReceived(context: Context) {
        prefs(context)?.edit()
            ?.putLong(KEY_LAST_MESSAGE_AT, System.currentTimeMillis())
            ?.apply()
    }

    /** True when [messageId] was already handled; remembering is a separate call. */
    fun isSeen(context: Context, messageId: String): Boolean =
        prefs(context)?.getStringSet(KEY_SEEN_IDS, emptySet())?.contains(messageId) == true

    /** Records [messageId], keeping only the most recent [SEEN_LIMIT] ids. */
    fun remember(context: Context, messageId: String) {
        val stored = prefs(context)?.getStringSet(KEY_SEEN_IDS, emptySet()).orEmpty()
        val next = LinkedHashSet<String>(stored.size + 1).apply {
            addAll(stored)
            add(messageId)
        }
        val trimmed = next.toList().takeLast(SEEN_LIMIT)
        prefs(context)?.edit()
            ?.putStringSet(KEY_SEEN_IDS, LinkedHashSet(trimmed))
            ?.apply()
    }
}
