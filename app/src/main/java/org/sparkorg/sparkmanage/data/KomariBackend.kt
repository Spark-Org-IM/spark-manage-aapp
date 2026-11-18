package org.sparkorg.sparkmanage.data

import android.content.Context
import java.net.HttpURLConnection

/**
 * [AccountBackend] implementation for the Komari status service.
 *
 * The network work stays in [KomariApi]; this class only translates between the
 * generic sign-in contract and Komari's response shapes, so a future backend can
 * follow the same pattern without touching the UI.
 *
 * All methods block: callers must run them off the main thread.
 */
internal object KomariBackend : AccountBackend {

    private const val TAG = "KomariBackend"

    /**
     * Id of the matching account in [AccountRepository].
     *
     * Kept in sync manually because the account list is still hard-coded there.
     */
    override val accountId: String = "status"

    override fun signIn(context: Context, username: String, password: String): SignInResult {
        val response = KomariApi.loginResponse(context, username, password)
            ?: return SignInResult.Failure(SignInResult.FailureKind.UNREACHABLE)
        val token = response.body
            ?.optJSONObject("data")
            ?.optJSONObject("set-cookie")
            ?.optString("session_token")
            ?.takeUnless { it.isBlank() }
        if (response.status != HttpURLConnection.HTTP_OK || token == null) {
            AppLog.w(TAG, "Sign-in rejected with HTTP ${response.status}")
            return SignInResult.Failure(failureKind(response.status))
        }
        AppLog.d(TAG, "Sign-in succeeded for account=$accountId")
        return SignInResult.Success(sessionToken = token, username = username)
    }

    override fun signOut(context: Context, sessionToken: String) {
        // Best effort: the local session is cleared by the caller even when the
        // server call fails, so a failure here must not surface as an error.
        if (!KomariApi.logout(context, sessionToken)) {
            AppLog.w(TAG, "Server-side logout failed for account=$accountId")
        }
    }

    override fun isSessionValid(context: Context, sessionToken: String): Boolean =
        KomariApi.getMe(context, sessionToken) != null

    override fun loadProfile(context: Context, sessionToken: String): AccountProfile? {
        val me = KomariApi.getMe(context, sessionToken) ?: return null
        val username = me.optString("username").ifBlank { "guest" }
        val role = when {
            me.optBoolean("is_admin", false) -> "admin"
            else -> "user"
        }
        return AccountProfile(
            username = username,
            displayName = me.optString("display_name").ifBlank { username },
            role = role
        )
    }

    /** Komari's web UI is served from the same origin. */
    override fun webLoginUrl(context: Context): String =
        InstanceConfigRepository.effectiveStatus(context)

    /** Maps the HTTP status of a rejected login to a user-facing failure kind. */
    private fun failureKind(status: Int): SignInResult.FailureKind = when (status) {
        // 403: the administrator turned password sign-in off.
        HttpURLConnection.HTTP_FORBIDDEN -> SignInResult.FailureKind.PASSWORD_LOGIN_DISABLED
        // 401: bad credentials, or a missing/invalid 2FA code.
        HttpURLConnection.HTTP_UNAUTHORIZED -> SignInResult.FailureKind.INVALID_CREDENTIALS
        else -> SignInResult.FailureKind.UNREACHABLE
    }
}
