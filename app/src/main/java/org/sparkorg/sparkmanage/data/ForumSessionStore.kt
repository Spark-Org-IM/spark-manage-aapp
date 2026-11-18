package org.sparkorg.sparkmanage.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * Encrypted storage for the **forum** login only.
 *
 * The forum is a separate Flarum instance with its own token endpoint. Its
 * token is never mixed with the main site's `spark_...` personal token or the
 * `spark_admin` cookie: this file has its own name and its own keys, so a
 * site sign-out cannot affect the forum and vice versa.
 *
 * Only the Flarum token, the numeric user id and the public display name are
 * stored. The password is used in memory for the token request and is never
 * written here (or logged).
 *
 * The token belongs to one forum server. [token] compares the stored base URL
 * with [InstanceConfigRepository.effectiveForum] and discards the token when
 * the address changed, so a token is never sent to a different host.
 */
internal object ForumSessionStore {

    private const val TAG = "ForumSession"

    private const val PREFS_NAME = "spark_forum_session"
    private const val KEY_TOKEN = "forum_token"
    private const val KEY_USER_ID = "forum_user_id"
    private const val KEY_DISPLAY_NAME = "forum_display_name"
    private const val KEY_BASE = "forum_base"

    private fun prefs(context: Context): SharedPreferences? = try {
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
        AppLog.w(TAG, "Encrypted forum storage unavailable", e)
        null
    }

    /**
     * Persists a successful forum login. [displayName] may be blank.
     *
     * Returns false when the encrypted store is unavailable: callers must not
     * pretend the user is signed in, because the token would be lost as soon
     * as the dialog closes.
     */
    fun save(
        context: Context,
        token: String,
        userId: String?,
        displayName: String?,
        base: String
    ): Boolean {
        val editor = prefs(context)?.edit()
        if (editor == null) {
            AppLog.w(TAG, "Cannot persist forum token")
            return false
        }
        editor.putString(KEY_TOKEN, token)
        editor.putString(KEY_USER_ID, userId.orEmpty())
        editor.putString(KEY_DISPLAY_NAME, displayName.orEmpty())
        editor.putString(KEY_BASE, InstanceConfigRepository.normalizeForumUrl(base) ?: base)
        editor.apply()
        return true
    }

    /**
     * Returns the forum token, or null when signed out.
     *
     * A token issued by a different forum base is removed before returning so
     * it can never leak to the newly configured server.
     */
    fun token(context: Context): String? {
        val preferences = prefs(context) ?: return null
        val effective = InstanceConfigRepository.effectiveForum(context)
        val storedBase = InstanceConfigRepository.normalizeForumUrl(
            preferences.getString(KEY_BASE, null)
        )
        if (storedBase != null && storedBase != effective) {
            AppLog.d(TAG, "Forum base changed; clearing the old forum token")
            clear(context)
            return null
        }
        return preferences.getString(KEY_TOKEN, null)?.takeIf { it.isNotBlank() }
    }

    /** Public forum display name saved at login time, or blank. */
    fun displayName(context: Context): String {
        if (token(context) == null) return ""
        return prefs(context)?.getString(KEY_DISPLAY_NAME, null).orEmpty()
    }

    /** Removes every stored forum credential/identity value. */
    fun clear(context: Context) {
        val editor = prefs(context)?.edit() ?: return
        editor.remove(KEY_TOKEN)
        editor.remove(KEY_USER_ID)
        editor.remove(KEY_DISPLAY_NAME)
        editor.remove(KEY_BASE)
        editor.apply()
    }
}
