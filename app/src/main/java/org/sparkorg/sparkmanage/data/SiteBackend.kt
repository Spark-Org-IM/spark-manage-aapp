package org.sparkorg.sparkmanage.data

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection

/**
 * [AccountBackend] implementation for the main Spark ORG site.
 *
 * Two sign-in paths store their credential in [SessionStore]:
 *
 *  - **in-app password** via `POST /api/v2/auth/token` (username+password in
 *    one request, no sudo). A TOTP account answers `403 login_requires_2fa`
 *    and is sent through `POST /api/v2/auth/login`, then
 *    `POST /api/v2/auth/login/2fa`. When minting a token is refused
 *    (`403 sudo_required` since 0.13.0) the `spark_admin` cookie session is
 *    stored instead.
 *  - **system browser** via Device Code login (RFC 8628). The app shows a
 *    short user code, opens the approval page in the browser, and polls
 *    `/api/v2/auth/device/token`; approval returns a **v2 personal token**
 *    (`spark_...`), so every later call goes through `/api/v2` with the
 *    account's live permissions. No OAuth client or redirect URI is needed.
 *
 * A successful second-factor call re-keys the cookie session, so its response
 * cookie (not the pending one) is the value persisted.
 *
 * All methods block: callers must run them off the main thread.
 */
internal object SiteBackend : AccountBackend {

    private const val TAG = "SiteBackend"

    /** Matches the "home" account id in [AccountRepository]. */
    override val accountId: String = "home"

    /* ── password + TOTP ──────────────────────────────────────────────── */

    override fun signIn(context: Context, username: String, password: String): SignInResult {
        val base = baseUrl(context)
        // The server's machine-client path: username+password in ONE request,
        // no browser session and no sudo step. Required since 0.13.0, where
        // minting a token from a fresh login session became a sudo-gated write.
        val label = TokenLabelRepository.effectiveLabel(context, accountId)
        val tokenResponse = SiteAuthApi.loginForToken(base, username, password, label)
        when {
            tokenResponse.status in 200..299 -> {
                val token = SiteWebLogin.PersonalToken.fromResponse(tokenResponse.body)
                if (token == null) {
                    AppLog.w(TAG, "Token login answered ${tokenResponse.status} without a token")
                    return SignInResult.Failure(SignInResult.FailureKind.UNREACHABLE)
                }
                AppLog.d(TAG, "Password token sign-in succeeded for account=$accountId")
                return SignInResult.Success(token.encode(), username)
            }
            tokenResponse.status == HttpURLConnection.HTTP_UNAUTHORIZED ->
                return SignInResult.Failure(SignInResult.FailureKind.INVALID_CREDENTIALS)
            tokenResponse.status == HTTP_TOO_MANY_REQUESTS ->
                return SignInResult.Failure(SignInResult.FailureKind.LOGIN_LOCKED)
            isTwoFactorRequired(tokenResponse) -> return startTwoFactor(context, username, password)
            // 404/405: a server older than /api/v2/auth/token. Fall back to the
            // cookie login + mint flow, which those versions support directly.
            tokenResponse.status == HttpURLConnection.HTTP_NOT_FOUND ||
                tokenResponse.status == HttpURLConnection.HTTP_BAD_METHOD ->
                return signInWithCookie(context, username, password)
            else -> {
                AppLog.w(TAG, "Token sign-in rejected with HTTP ${tokenResponse.status}")
                return SignInResult.Failure(SignInResult.FailureKind.UNREACHABLE)
            }
        }
    }

    /** True when the password is accepted but a second factor is required. */
    private fun isTwoFactorRequired(response: SiteAuthApi.Response): Boolean {
        if (response.status != HttpURLConnection.HTTP_FORBIDDEN) return false
        return response.body?.optJSONObject("error")?.optString("code") == "login_requires_2fa"
    }

    /** Starts the browser-session path for an account with a second factor. */
    private fun startTwoFactor(
        context: Context,
        username: String,
        password: String
    ): SignInResult {
        val response = SiteAuthApi.login(baseUrl(context), username, password)
        if (response.status == HttpURLConnection.HTTP_UNAUTHORIZED) {
            return SignInResult.Failure(SignInResult.FailureKind.INVALID_CREDENTIALS)
        }
        if (response.status == HTTP_TOO_MANY_REQUESTS) {
            return SignInResult.Failure(SignInResult.FailureKind.LOGIN_LOCKED)
        }
        if (response.status !in 200..299) {
            AppLog.w(TAG, "2FA start rejected with HTTP ${response.status}")
            return SignInResult.Failure(SignInResult.FailureKind.UNREACHABLE)
        }
        return finishPasswordLogin(context, response, username)
    }

    /**
     * Legacy path: cookie login followed by token minting.
     *
     * Only usable on servers that predate `POST /api/v2/auth/token`; kept so a
     * custom instance on an older release still signs in.
     */
    private fun signInWithCookie(
        context: Context,
        username: String,
        password: String
    ): SignInResult {
        val response = SiteAuthApi.login(baseUrl(context), username, password)
        if (response.status == HttpURLConnection.HTTP_UNAUTHORIZED) {
            return SignInResult.Failure(SignInResult.FailureKind.INVALID_CREDENTIALS)
        }
        if (response.status == HTTP_TOO_MANY_REQUESTS) {
            return SignInResult.Failure(SignInResult.FailureKind.LOGIN_LOCKED)
        }
        if (response.status !in 200..299) {
            AppLog.w(TAG, "Sign-in rejected with HTTP ${response.status}")
            return SignInResult.Failure(SignInResult.FailureKind.UNREACHABLE)
        }
        return finishPasswordLogin(context, response, username)
    }

    /** Shared tail of [startTwoFactor] and [signInWithCookie]. */
    private fun finishPasswordLogin(
        context: Context,
        response: SiteAuthApi.Response,
        username: String
    ): SignInResult {
        val body = response.body
            ?: return SignInResult.Failure(SignInResult.FailureKind.UNREACHABLE)
        val cookie = response.cookie

        if (body.optBoolean("twofaRequired", false)) {
            // The pending session is required for step 2; without the cookie
            // the password step cannot be completed.
            if (cookie.isNullOrBlank()) {
                return SignInResult.Failure(SignInResult.FailureKind.UNREACHABLE)
            }
            val methods = body.optJSONArray("methods")?.let { array ->
                (0 until array.length()).map { array.optString(it) }
            }.orEmpty()
            return SignInResult.TwoFactorRequired(cookie, methods)
        }

        // Current servers answer {user, redirect}; older ones add `ok`.
        val signedIn = body.optJSONObject("user") != null || body.optBoolean("ok", false)
        if (!signedIn || cookie.isNullOrBlank()) {
            return SignInResult.Failure(SignInResult.FailureKind.UNREACHABLE)
        }

        val signedInName = body.optJSONObject("user")?.optString("username").orEmpty()
            .ifBlank { username }
        AppLog.d(TAG, "Password sign-in succeeded for account=$accountId")
        return mintPersonalToken(context, cookie, signedInName)
    }

    override fun signInTwoFactor(
        context: Context,
        pendingToken: String,
        code: String
    ): SignInResult {
        val response = SiteAuthApi.loginTwoFactor(baseUrl(context), pendingToken, code)
        val body = response.body

        val signedIn = body?.optJSONObject("user") != null || body?.optBoolean("ok") == true
        if (response.status in 200..299 && signedIn) {
            // finishLogin() regenerates the session id, so the cookie in THIS
            // response replaces the pending one. Keeping the pending value
            // would persist a session the server already invalidated.
            val cookie = response.cookie ?: pendingToken
            val signedInName = body?.optJSONObject("user")?.optString("username").orEmpty()
            AppLog.d(TAG, "2FA sign-in succeeded for account=$accountId")
            return mintPersonalToken(context, cookie, signedInName)
        }

        val errorCode = body?.optJSONObject("error")?.optString("code")
        return when {
            response.status == HTTP_TOO_MANY_REQUESTS ->
                SignInResult.Failure(SignInResult.FailureKind.TOO_MANY_ATTEMPTS)
            response.status == HttpURLConnection.HTTP_UNAUTHORIZED && errorCode == "twofa_expired" ->
                SignInResult.Failure(SignInResult.FailureKind.TWO_FACTOR_EXPIRED)
            response.status == HttpURLConnection.HTTP_UNAUTHORIZED ->
                SignInResult.Failure(SignInResult.FailureKind.INVALID_CODE)
            else ->
                SignInResult.Failure(SignInResult.FailureKind.UNREACHABLE)
        }
    }

    /* ── Device Code sign-in (returns a v2 personal token) ────────────── */

    /**
     * Asks the server for a device code and persists it until the user
     * approves (or it expires).
     *
     * The server returns the URL to open in the system browser plus a short
     * user code. No OAuth client, redirect URI or custom scheme is involved.
     */
    override fun beginWebLogin(context: Context): WebLoginRequest? {
        val base = baseUrl(context)
        val label = TokenLabelRepository.effectiveLabel(context, accountId)
        val response = SiteAuthApi.deviceCode(base, label)
        val request = SiteWebLogin.DeviceRequest.fromResponse(response.body, base)
        if (response.status != HttpURLConnection.HTTP_OK || request == null) {
            AppLog.w(TAG, "Device code request failed with HTTP ${response.status}")
            return null
        }
        if (!SessionStore.saveWebLoginPending(context, accountId, request.encode())) {
            AppLog.w(TAG, "Cannot start web sign-in: pending state was not persisted")
            return null
        }
        AppLog.d(TAG, "Started device sign-in for account=$accountId")
        return request.toWebLoginRequest()
    }

    /** Returns the still-valid pending device request, if any. */
    override fun pendingWebLogin(context: Context): WebLoginRequest? {
        val pending = loadPending(context) ?: return null
        return pending.toWebLoginRequest()
    }

    /**
     * Polls once for approval.
     *
     * The pending bundle is kept for `authorization_pending`, network errors
     * and server errors; it is cleared on approval, denial and expiry.
     */
    override fun pollWebLogin(context: Context): WebLoginPollResult {
        val pending = SiteWebLogin.DeviceRequest.decode(
            SessionStore.getWebLoginPending(context, accountId)
        ) ?: return WebLoginPollResult.NoPending
        if (pending.baseUrl != baseUrl(context)) {
            SessionStore.clearWebLoginPending(context, accountId)
            return WebLoginPollResult.NoPending
        }
        if (pending.isExpired()) {
            SessionStore.clearWebLoginPending(context, accountId)
            return WebLoginPollResult.Expired
        }
        val response = SiteAuthApi.deviceToken(pending.baseUrl, pending.deviceCode)

        // Server 0.15.0+ answers 201 here (it MINTS a token); only 2xx means
        // approval. Checking for exactly 200 silently broke the web login.
        if (response.status in 200..299) {
            val token = SiteWebLogin.PersonalToken.fromResponse(response.body)
            if (token != null) {
                val labelled = applyTokenLabel(context, pending.baseUrl, response.body, token)
                AppLog.d(TAG, "Device sign-in approved for account=$accountId")
                return WebLoginPollResult.Approved(labelled.encode())
            }
            return WebLoginPollResult.Failed(retryable = false)
        }

        val error = response.body?.optJSONObject("error")
        val code = error?.optString("code").orEmpty()
        return when {
            code == "authorization_pending" -> {
                val seconds = error?.optLong("interval", 0L) ?: 0L
                WebLoginPollResult.Pending(
                    if (seconds > 0) seconds * 1000L else pending.intervalMs
                )
            }
            code == "access_denied" -> {
                SessionStore.clearWebLoginPending(context, accountId)
                WebLoginPollResult.Denied
            }
            code == "expired_token" -> {
                SessionStore.clearWebLoginPending(context, accountId)
                WebLoginPollResult.Expired
            }
            response.status == HTTP_TOO_MANY_REQUESTS || code == "rate_limited" -> {
                val retrySeconds = error?.optLong("retryAfter", 0L) ?: 0L
                val delayMs = if (retrySeconds > 0) {
                    retrySeconds * 1000L
                } else {
                    pending.intervalMs + 5_000L
                }
                WebLoginPollResult.SlowDown(delayMs)
            }
            response.status == 0 -> WebLoginPollResult.Failed(retryable = true)
            response.status >= 500 -> WebLoginPollResult.Failed(retryable = true)
            else -> WebLoginPollResult.Failed(retryable = false)
        }
    }

    /**
     * Loads the pending device request, discarding it when the configured
     * home URL changed or the code expired.
     */
    private fun loadPending(context: Context): SiteWebLogin.DeviceRequest? {
        val pending = SiteWebLogin.DeviceRequest.decode(
            SessionStore.getWebLoginPending(context, accountId)
        ) ?: return null
        val stale = pending.isExpired() || pending.baseUrl != baseUrl(context)
        if (stale) {
            SessionStore.clearWebLoginPending(context, accountId)
            return null
        }
        return pending
    }

    private fun SiteWebLogin.DeviceRequest.toWebLoginRequest() = WebLoginRequest(
        url = verificationUriComplete,
        userCode = userCode,
        expiresAtMs = expiresAtMs,
        intervalMs = intervalMs
    )

    /**
     * Turns a freshly authenticated cookie session into a v2 personal token.
     *
     * Since server 0.13.0 minting is a sudo-gated write, and since 0.15.0 it
     * answers 201, so:
     *  - any 2xx + `plaintext` → the personal token; the cookie is dropped;
     *  - `403 sudo_required` → a fresh login is not elevated (and a TOTP code
     *    is single-use), so the 2-week `spark_admin` session is kept instead;
     *  - anything else → also keep the cookie, so an older/custom instance can
     *    still sign in (the historical behaviour of this app).
     */
    private fun mintPersonalToken(
        context: Context,
        cookie: String,
        username: String
    ): SignInResult {
        val label = TokenLabelRepository.effectiveLabel(context, accountId)
        val response = SiteAuthApi.createPersonalToken(
            baseUrl(context),
            label,
            cookie = cookie,
            bearer = null
        )
        val token = SiteWebLogin.PersonalToken.fromResponse(response.body)
        if (response.status in 200..299 && token != null) {
            // The app does not need the cookie anymore; invalidate it.
            SiteAuthApi.logout(baseUrl(context), cookie)
            return SignInResult.Success(token.encode(), username)
        }
        AppLog.w(TAG, "Token creation failed with HTTP ${response.status}; keeping cookie")
        return SignInResult.Success(cookie, username)
    }

    /**
     * Applies the configured token label to a Device Code token.
     *
     * The server currently hardcodes the label, so a custom label needs a
     * re-mint through /api/v2/me/tokens; the default-labelled device token is
     * revoked afterwards. If the server already honoured the label (its
     * `token.label` matches), no extra token is created.
     */
    private fun applyTokenLabel(
        context: Context,
        base: String,
        body: JSONObject?,
        token: SiteWebLogin.PersonalToken
    ): SiteWebLogin.PersonalToken {
        val desired = TokenLabelRepository.effectiveLabel(context, accountId)
        if (desired == TokenLabelRepository.DEFAULT_LABEL) return token

        val returned = body?.optJSONObject("token")?.optString("label").orEmpty()
        if (returned == desired) return token

        val tokenId = token.tokenId ?: return token
        val response = SiteAuthApi.createPersonalToken(
            base,
            desired,
            cookie = null,
            bearer = token.token
        )
        val fresh = SiteWebLogin.PersonalToken.fromResponse(response.body)
        // 0.15.0+ answers 201 for a newly minted token; any 2xx is success.
        // A 403 sudo_required is expected (minting is a sudo write), so the
        // device token keeps the server's fixed label.
        if (response.status !in 200..299 || fresh == null) {
            AppLog.w(TAG, "Token relabel failed with HTTP ${response.status}; keeping default")
            return token
        }
        // Best effort: revoke the default-labelled device token.
        SiteAuthApi.revokePersonalToken(base, token.token, tokenId)
        return fresh
    }

    /* ── session lifecycle ────────────────────────────────────────────── */

    override fun signOut(context: Context, sessionToken: String) {
        val personalToken = SiteWebLogin.PersonalToken.decode(sessionToken)
        if (personalToken != null) {
            signOutPersonalToken(context, personalToken)
            return
        }
        // Best effort: the caller clears the local token even on failure.
        val response = SiteAuthApi.logout(baseUrl(context), sessionToken)
        if (response.status != HttpURLConnection.HTTP_OK) {
            AppLog.w(TAG, "Server-side logout failed with HTTP ${response.status}")
        }
    }

    /** Revokes the stored personal token; a missing id is cleared locally only. */
    private fun signOutPersonalToken(context: Context, token: SiteWebLogin.PersonalToken) {
        val tokenId = token.tokenId
        if (tokenId == null) {
            AppLog.w(TAG, "Personal token has no id; clearing it locally only")
            return
        }
        val response = SiteAuthApi.revokePersonalToken(
            baseUrl(context),
            token.token,
            tokenId
        )
        if (response.status != HttpURLConnection.HTTP_OK) {
            AppLog.w(TAG, "Token revocation failed with HTTP ${response.status}")
        }
    }

    override fun isSessionValid(context: Context, sessionToken: String): Boolean {
        if (SiteWebLogin.PersonalToken.decode(sessionToken) != null) {
            return loadV2User(context, sessionToken) != null
        }
        return SiteAuthApi.me(baseUrl(context), sessionToken).status == HttpURLConnection.HTTP_OK
    }

    override fun loadProfile(context: Context, sessionToken: String): AccountProfile? {
        val user = if (SiteWebLogin.PersonalToken.decode(sessionToken) != null) {
            loadV2User(context, sessionToken) ?: return null
        } else {
            val response = SiteAuthApi.me(baseUrl(context), sessionToken)
            if (response.status != HttpURLConnection.HTTP_OK) return null
            response.body?.optJSONObject("user") ?: return null
        }

        // Only public fields are read. `email` / `permissions` / `preferences`
        // are deliberately never displayed. Permissions are parsed internally
        // so the management screens can gate their entry points; they are not
        // part of the profile UI.
        val permissions = ArrayList<String>()
        user.optJSONArray("permissions")?.let { array ->
            for (i in 0 until array.length()) {
                val permission = array.optString(i)
                if (permission.isNotBlank()) permissions.add(permission)
            }
        }
        val avatarPath = user.optString("avatar").takeIf { it.isNotBlank() }
        return AccountProfile(
            username = user.optString("username"),
            displayName = user.optString("display_name").ifBlank {
                user.optString("username")
            },
            role = user.optString("role"),
            createdAt = user.optString("created_at").takeIf { it.isNotBlank() },
            lastLoginAt = user.optString("last_login_at").takeIf { it.isNotBlank() },
            pgpFingerprint = user.optString("pgp_fingerprint").takeIf { it.isNotBlank() },
            avatarUrl = avatarPath?.let { SiteApi.toAbsoluteUrl(context, it) },
            permissions = permissions
        )
    }

    /** The `user` object from `/api/v2/me.json` for a personal token. */
    private fun loadV2User(context: Context, sessionToken: String): JSONObject? {
        val personalToken = SiteWebLogin.PersonalToken.decode(sessionToken) ?: return null
        val response = SiteAuthApi.meBearer(baseUrl(context), personalToken.token)
        if (response.status != HttpURLConnection.HTTP_OK) return null
        return response.body?.optJSONObject("user")
    }

    /** Opens the site's login page; the browser handles passkeys / autofill. */
    override fun webLoginUrl(context: Context): String = "${baseUrl(context)}/login"

    /** The site may be reached through a custom or auto-synced home address. */
    private fun baseUrl(context: Context): String =
        HomeUrlRepository.getHomeUrl(context).trimEnd('/')

    /** Not exposed by [HttpURLConnection]. */
    private const val HTTP_TOO_MANY_REQUESTS = 429
}
