package org.sparkorg.sparkmanage.data

import android.content.Context

/**
 * Data layer behind the Account screen.
 *
 * The screen hosts one tab per account so several accounts can be inspected
 * and signed in. Accounts that have a registered [AccountBackend] authenticate
 * against their real service; the others fall back to a local-only stub until
 * their contract is defined.
 *
 * Internal because [signIn] returns the module-private [SignInResult]: the
 * repository is only consumed by the account screens in this module.
 */
internal object AccountRepository {

    private const val TAG = "AccountRepository"

    private const val PREFS_NAME = "spark_accounts"
    private const val KEY_SIGNED_IN_IDS = "signed_in_ids"

    /** Kind of account: each one maps to a different backend concern. */
    enum class Kind {
        /** The main site / home account. */
        HOME,

        /** The Komari status service account. */
        STATUS,

        /** The separate Flarum forum account. */
        FORUM
    }

    /**
     * One account shown as a single tab.
     *
     * @param id stable identifier, used to persist the signed-in state.
     * @param displayName label shown in the tab and the account card.
     * @param kind which backend the account belongs to.
     * @param endpoint base URL of the service backing this account.
     */
    data class Account(
        val id: String,
        val displayName: String,
        val kind: Kind,
        val endpoint: String
    )

    /**
     * Accounts available on this build.
     *
     * The list is intentionally hard-coded for now: it is the placeholder until
     * accounts can be added at runtime. Every entry gets its own tab. The home
     * endpoint follows the configured home address, so the same custom address
     * used by the home button also drives site sign-in.
     *
     * The forum entry is special: [AccountFragment] signs it in through
     * ForumRepository so the Flarum token stays in its own encrypted store
     * instead of the main-site session.
     */
    fun getAccounts(context: Context): List<Account> = listOf(
        Account(
            id = "home",
            displayName = "Home",
            kind = Kind.HOME,
            endpoint = HomeUrlRepository.getHomeUrl(context)
        ),
        Account(
            id = "status",
            displayName = "Status",
            kind = Kind.STATUS,
            endpoint = InstanceConfigRepository.effectiveStatus(context)
        ),
        // The forum is a separate Flarum instance with its own token. It gets
        // its own tab so all sign-ins live in one place, but its token is
        // stored by ForumSessionStore, never in the main-site session.
        Account(
            id = "forum",
            displayName = "Forum",
            kind = Kind.FORUM,
            endpoint = InstanceConfigRepository.effectiveForum(context)
        )
    )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Returns whether the given account is currently signed in. */
    fun isSignedIn(context: Context, accountId: String): Boolean =
        signedInIds(context).contains(accountId)

    /**
     * Signs in an account with the given credentials.
     *
     * The work is delegated to the backend registered for [accountId]; on success
     * the session token is stored encrypted and the local signed-in flag flips.
     * Accounts with no backend keep the legacy stub behaviour so the screen
     * still works while their contract is unknown.
     *
     * Blocking: must be called off the main thread.
     */
    fun signIn(context: Context, accountId: String, username: String, password: String): SignInResult {
        val backend = AccountBackends.byAccountId(accountId)
        if (backend == null) {
            // No backend yet: keep the stub so the UI can still be exercised.
            AppLog.d(TAG, "Stub sign-in for account=$accountId")
            markSignedIn(context, accountId)
            return SignInResult.Success(sessionToken = "", username = username)
        }

        val result = backend.signIn(context, username, password)
        if (result is SignInResult.Success) {
            persistSession(context, accountId, result.sessionToken)
        }
        return result
    }

    /**
     * Completes a two-factor sign-in started by [signIn].
     *
     * Blocking: must be called off the main thread.
     */
    fun signInTwoFactor(
        context: Context,
        accountId: String,
        pendingToken: String,
        code: String
    ): SignInResult {
        val backend = AccountBackends.byAccountId(accountId)
            ?: return SignInResult.Failure(SignInResult.FailureKind.TWO_FACTOR_UNAVAILABLE)
        val result = backend.signInTwoFactor(context, pendingToken, code)
        if (result is SignInResult.Success) {
            persistSession(context, accountId, result.sessionToken)
        }
        return result
    }

    /**
     * Loads the non-private profile for a signed-in account.
     *
     * Blocking: must be called off the main thread. Returns null when the
     * account is signed out or the profile cannot be fetched.
     */
    fun loadProfile(context: Context, accountId: String): AccountProfile? {
        val token = SessionStore.getToken(context, accountId) ?: return null
        if (token.isBlank()) return null
        return AccountBackends.byAccountId(accountId)?.loadProfile(context, token)
    }

    /** Returns the backend's web sign-in URL, or null when it has none. */
    fun webLoginUrl(context: Context, accountId: String): String? =
        AccountBackends.byAccountId(accountId)?.webLoginUrl(context)

    /**
     * Starts the Device Code sign-in flow in the system browser.
     *
     * Returns null when the backend has no browser flow (the UI then falls
     * back to [webLoginUrl]) or when the request could not be started.
     * Blocking: must be called off the main thread.
     */
    fun beginWebLogin(context: Context, accountId: String): WebLoginRequest? =
        AccountBackends.byAccountId(accountId)?.beginWebLogin(context)

    /** Returns a still-valid pending Device Code request, if any. */
    fun pendingWebLogin(context: Context, accountId: String): WebLoginRequest? =
        AccountBackends.byAccountId(accountId)?.pendingWebLogin(context)

    /**
     * Polls the device-code endpoint once and stores the token on approval.
     *
     * Blocking: must be called off the main thread.
     */
    fun pollWebLogin(context: Context, accountId: String): WebLoginPollResult {
        val backend = AccountBackends.byAccountId(accountId)
            ?: return WebLoginPollResult.NoPending
        val result = backend.pollWebLogin(context)
        if (result is WebLoginPollResult.Approved) {
            // Save the token BEFORE dropping the device code: if the process
            // dies in between, the pending state is still there for recovery.
            persistSession(context, accountId, result.sessionToken)
            SessionStore.clearWebLoginPending(context, accountId)
        }
        return result
    }

    /** Drops the pending browser sign-in so a late poll is ignored. */
    fun cancelWebLogin(context: Context, accountId: String) {
        SessionStore.clearWebLoginPending(context, accountId)
    }

    /**
     * Signs the account out and clears its local signed-in flag.
     *
     * The stored token is invalidated on the server first (best effort), then
     * removed locally so it cannot be replayed.
     */
    fun signOut(context: Context, accountId: String) {
        AppLog.d(TAG, "Sign-out for account=$accountId")
        val token = SessionStore.getToken(context, accountId)
        if (!token.isNullOrBlank()) {
            AccountBackends.byAccountId(accountId)?.signOut(context, token)
        }
        clearSession(context, accountId)
    }

    /**
     * Clears only the LOCAL session (token, signed-in flag, status cache).
     *
     * Used after an explicit sign-out and by the address sync when the old
     * credential is rejected by a new server. Callers that want the server
     * session revoked must do that first.
     */
    internal fun clearSession(context: Context, accountId: String) {
        SessionStore.clearToken(context, accountId)
        // Signed-out callers no longer see the administrator-only ("hidden")
        // nodes the previous session had returned, so the cached rows must go.
        KomariRepository.invalidateCache()
        val ids = signedInIds(context).toMutableSet()
        ids.remove(accountId)
        prefs(context).edit().putStringSet(KEY_SIGNED_IN_IDS, ids).apply()
    }

    /** Stores the encrypted token and flips the signed-in flag. */
    private fun persistSession(context: Context, accountId: String, token: String) {
        SessionStore.saveToken(context, accountId, token)
        markSignedIn(context, accountId)
        // The status page caches node rows per identity: an administrator-only
        // ("hidden") node is absent from the anonymous list, so the cache must
        // be dropped for the next poll to include it.
        KomariRepository.invalidateCache()
    }

    /** Flips the local signed-in flag for [accountId]. */
    private fun markSignedIn(context: Context, accountId: String) {
        val ids = signedInIds(context).toMutableSet()
        ids.add(accountId)
        prefs(context).edit().putStringSet(KEY_SIGNED_IN_IDS, ids).apply()
    }

    private fun signedInIds(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_SIGNED_IN_IDS, emptySet()) ?: emptySet()
}
