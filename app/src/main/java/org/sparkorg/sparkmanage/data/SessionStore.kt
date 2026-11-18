package org.sparkorg.sparkmanage.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * Encrypted storage for per-account session tokens.
 *
 * A session is either a `spark_admin` cookie or a v2 personal token
 * (`spark_...`). The pending Device Code login (the
 * device code is a bearer secret) is stored here as well. Keeping these values
 * in plain `SharedPreferences` would expose them to any app with root or a
 * backup, so the file is backed by [EncryptedSharedPreferences], which derives
 * a key from the Android Keystore.
 *
 * The stored values are keyed by account id, so one account's token never
 * overwrites another's.
 */
internal object SessionStore {

    private const val TAG = "SessionStore"

    private const val PREFS_NAME = "spark_sessions"
    private const val KEY_TOKEN_PREFIX = "session_token_"
    private const val KEY_PENDING_PREFIX = "web_login_pending_"

    /**
     * Opens the encrypted preference file.
     *
     * The master key lives in the Android Keystore and is created on first use;
     * subsequent calls reuse it, so all token reads/writes share one file.
     *
     * Returns null when the keystore is unavailable (e.g. a broken device
     * backup): callers then treat the session as absent rather than crashing.
     */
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
        AppLog.w(TAG, "Encrypted storage unavailable", e)
        null
    }

    private fun tokenKey(accountId: String) = "$KEY_TOKEN_PREFIX$accountId"

    private fun pendingKey(accountId: String) = "$KEY_PENDING_PREFIX$accountId"

    /** Persists [token] for [accountId], replacing any previous value. */
    fun saveToken(context: Context, accountId: String, token: String) {
        val editor = prefs(context)?.edit()
        if (editor == null) {
            AppLog.w(TAG, "Cannot persist token for account=$accountId")
            return
        }
        editor.putString(tokenKey(accountId), token).apply()
    }

    /** Returns the stored token for [accountId], or null when absent. */
    fun getToken(context: Context, accountId: String): String? =
        prefs(context)?.getString(tokenKey(accountId), null)

    /** Removes the stored token for [accountId]. */
    fun clearToken(context: Context, accountId: String) {
        prefs(context)?.edit()?.remove(tokenKey(accountId))?.apply()
    }

    /**
     * Persists the in-flight Device Code request (device code, user code,
     * expiry).
     *
     * Uses `commit()` (not `apply()`): the app is about to leave for the
     * browser, and the device code must survive if the process is killed while
     * the browser is in the foreground.
     *
     * @return false when encrypted storage is unavailable, in which case the
     *   flow must not be started.
     */
    fun saveWebLoginPending(context: Context, accountId: String, pending: String): Boolean {
        val editor = prefs(context)?.edit()
        if (editor == null) {
            AppLog.w(TAG, "Cannot persist web-login state for account=$accountId")
            return false
        }
        return editor.putString(pendingKey(accountId), pending).commit()
    }

    /** Returns the saved Device Code request, or null when none is pending. */
    fun getWebLoginPending(context: Context, accountId: String): String? =
        prefs(context)?.getString(pendingKey(accountId), null)

    /** Forgets the pending browser sign-in. */
    fun clearWebLoginPending(context: Context, accountId: String) {
        prefs(context)?.edit()?.remove(pendingKey(accountId))?.apply()
    }
}
