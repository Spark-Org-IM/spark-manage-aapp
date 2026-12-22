package org.sparkorg.sparkmanage.data

import android.content.Context

/**
 * Contract every sign-in backend must satisfy.
 *
 * The Account screen never talks to a specific service directly; it goes
 * through this interface. Adding a new platform therefore means writing one
 * implementation and registering it in [AccountBackends.byAccountId] — no UI
 * change is required. The Flarum forum is the one exception: its tab is handled
 * by [org.sparkorg.sparkmanage.AccountFragment] through ForumRepository so the
 * forum token never enters the main-site session store.
 *
 * Implementations must be safe to call from a background thread: all methods
 * perform blocking network I/O and must not touch the UI.
 */
internal interface AccountBackend {

    /** Stable identifier, matching the account id in [AccountRepository]. */
    val accountId: String

    /**
     * Signs in with the given credentials.
     *
     * @return [SignInResult.Success] carrying the session token to persist,
     *   [SignInResult.TwoFactorRequired] when the password was accepted but a
     *   second factor is still needed, or a failure describing why the attempt
     *   was rejected.
     */
    fun signIn(context: Context, username: String, password: String): SignInResult

    /**
     * Completes a sign-in that returned [SignInResult.TwoFactorRequired].
     *
     * [pendingToken] is the short-lived token from that result; [code] is a
     * TOTP or one-time recovery code. Backends without a second step keep the
     * default "not supported" answer.
     */
    fun signInTwoFactor(
        context: Context,
        pendingToken: String,
        code: String
    ): SignInResult = SignInResult.Failure(SignInResult.FailureKind.TWO_FACTOR_UNAVAILABLE)

    /**
     * Invalidates the session on the server.
     *
     * Called on sign-out so the token cannot be replayed. Failures are logged
     * and ignored: the local session is cleared regardless.
     */
    fun signOut(context: Context, sessionToken: String)

    /**
     * Checks whether the given token is still accepted by the server.
     *
     * Used on app start to drop a session the server has already revoked.
     * Returns false when the check cannot be performed.
     */
    fun isSessionValid(context: Context, sessionToken: String): Boolean

    /**
     * Loads the non-private profile shown after sign-in.
     *
     * Implementations must never expose private fields (account e-mail,
     * tokens, preferences, PGP private material, ...). Returns null when the
     * profile cannot be loaded or when the backend has no profile concept.
     */
    fun loadProfile(context: Context, sessionToken: String): AccountProfile? = null

    /**
     * URL of the service's web sign-in page, if it has one.
     *
     * The UI opens this in the system browser (never an embedded WebView), so
     * passkeys and the browser's password manager work with the current
     * browser, not the app's WebView engine.
     */
    fun webLoginUrl(context: Context): String? = null

    /**
     * Starts a full browser sign-in and returns the URL to open in the
     * system browser.
     *
     * The site uses Device Code login: the returned [WebLoginRequest] carries
     * the approval URL, the short code shown to the user, the expiry and the
     * polling interval. Backends without this flow return null; the UI then
     * falls back to [webLoginUrl], which only opens the browser and does not
     * sign the app in.
     *
     * Blocking: must be called off the main thread.
     */
    fun beginWebLogin(context: Context): WebLoginRequest? = null

    /**
     * Returns the still-valid pending browser sign-in, if one was started and
     * has not expired. Used to resume polling after the app is recreated.
     */
    fun pendingWebLogin(context: Context): WebLoginRequest? = null

    /**
     * Polls the device-code endpoint once.
     *
     * Called after [beginWebLogin] at the request's interval. A successful
     * [WebLoginPollResult.Approved] carries the token bundle to persist.
     * Blocking: must be called off the main thread.
     */
    fun pollWebLogin(context: Context): WebLoginPollResult =
        WebLoginPollResult.NoPending
}

/**
 * The browser approval step for a Device Code login.
 *
 * @param url the approval page, opened with [android.content.Intent.ACTION_VIEW]
 * @param userCode the short code shown in the app as a fallback
 * @param expiresAtMs when the device code stops being accepted
 * @param intervalMs how long to wait between polls
 */
internal data class WebLoginRequest(
    val url: String,
    val userCode: String,
    val expiresAtMs: Long,
    val intervalMs: Long
)

/** One poll result of a Device Code login. */
internal sealed class WebLoginPollResult {

    /** Not approved yet; poll again after [intervalMs]. */
    data class Pending(val intervalMs: Long) : WebLoginPollResult()

    /** The server asked us to back off; poll again after [intervalMs]. */
    data class SlowDown(val intervalMs: Long) : WebLoginPollResult()

    /** Approved; [sessionToken] is the personal-token bundle to persist. */
    data class Approved(val sessionToken: String) : WebLoginPollResult()

    /** The user denied the request in the browser. */
    object Denied : WebLoginPollResult()

    /** The device code expired; start again. */
    object Expired : WebLoginPollResult()

    /**
     * The poll failed. A retryable failure (network / 5xx) keeps the pending
     * request and can be retried; a non-retryable one stops the flow.
     */
    data class Failed(val retryable: Boolean) : WebLoginPollResult()

    /** There is no pending device request (never started or already cleared). */
    object NoPending : WebLoginPollResult()
}

/** Non-private account details rendered after a successful sign-in. */
internal data class AccountProfile(
    val username: String,
    val displayName: String,
    val role: String,
    val createdAt: String? = null,
    val lastLoginAt: String? = null,
    val pgpFingerprint: String? = null,
    /** Absolute avatar URL, or null when the account has no avatar. */
    val avatarUrl: String? = null,
    /**
     * Effective granted permission ids (state 1 only). Internal only: the
     * account screen never displays them, but the management screens use them
     * to decide which entry points and write actions to show. Administrators
     * implicitly hold every grant, so this list may be empty for an admin.
     */
    val permissions: List<String> = emptyList(),
    /**
     * Permission ids whose effective state is 2 ("needs review"). A member may
     * submit a permission review request for these ids; they never authorize.
     */
    val eligiblePermissions: List<String> = emptyList()
) {

    /** Grants plus legacy parent expansion and capability implications. */
    private val effectiveGrants: Set<String> by lazy {
        expandGrants(permissions)
    }

    /**
     * True when this account may use [permission].
     *
     * An administrator implicitly holds every grant on the site. Everyone else
     * is checked against the effective grants, expanding legacy parent ids
     * (`news.edit`, `settings.manage`, …) and capability implications (a write
     * grant implies the matching view grant) exactly like the server's
     * `Auth::expandScopes()` / `capabilityMap()`.
     */
    fun hasPermission(permission: String): Boolean =
        role.equals("admin", ignoreCase = true) || effectiveGrants.contains(permission)

    /** True when any of [candidates] is granted (or the account is admin). */
    fun hasAny(vararg candidates: String): Boolean =
        candidates.any { hasPermission(it) }

    /** True when the account may request a review for [permission]. */
    fun isEligibleForReview(permission: String): Boolean =
        eligiblePermissions.contains(permission)
}

/** Legacy parent permission → child permissions (`Auth::PARENT_CHILDREN`). */
private val PARENT_CHILDREN: Map<String, List<String>> = mapOf(
    "news.edit" to listOf(
        "news.view", "news.create", "news.update", "news.delete", "history.view"
    ),
    "contact.edit" to listOf(
        "contact.view", "contact.create", "contact.update", "contact.delete", "history.view"
    ),
    "platform.edit" to listOf(
        "platform.view", "platform.create", "platform.update", "platform.delete", "history.view"
    ),
    "history.revert" to listOf("history.view"),
    "tokens.manage" to listOf(
        "tokens.view", "oauth.clients.view", "oauth.clients.manage"
    ),
    "settings.manage" to listOf(
        "settings.site.view", "settings.site.manage",
        "settings.sudo.view", "settings.sudo.manage",
        "settings.links.view", "settings.links.manage",
        "settings.errors.view", "settings.errors.manage",
        "settings.smtp.view", "settings.smtp.manage",
        "settings.ntfy.view", "settings.ntfy.manage",
        "settings.oauth.view", "settings.oauth.manage",
        "settings.registration.view", "settings.registration.manage",
        "settings.webhooks.view", "settings.webhooks.manage",
        "settings.experimental.view", "settings.experimental.manage",
        "settings.legacy.view", "settings.legacy.manage",
        "notices.view", "notices.manage",
        "webhooks.view", "webhooks.manage",
        "cache.view", "cache.manage",
        "scheduler.view"
    ),
    "users.manage" to listOf(
        "users.view", "users.create", "users.write", "users.delete", "users.avatar",
        "groups.view", "logs.view", "logs.ack", "status.view", "history.view"
    )
)

/**
 * Expands granted ids through parent → child rules and capability
 * implications, mirroring the server's live authorization.
 */
private fun expandGrants(granted: List<String>): Set<String> {
    val set = HashSet<String>(granted)
    var changed = true
    while (changed) {
        changed = false
        for ((parent, children) in PARENT_CHILDREN) {
            if (!set.contains(parent)) continue
            for (child in children) {
                if (set.add(child)) changed = true
            }
        }
        // Capability implications: a write/manage grant implies its read/view.
        for (source in set.toList()) {
            val targets = ArrayList<String>()
            for (kind in listOf("news", "contact", "platform")) {
                if (source == "$kind.create" || source == "$kind.update" || source == "$kind.delete") {
                    targets.add("$kind.view")
                }
            }
            if (source.endsWith(".manage")) {
                val view = source.substring(0, source.length - ".manage".length) + ".view"
                targets.add(view)
            }
            if (source == "logs.ack") targets.add("logs.view")
            if (source == "users.create" || source == "users.write" || source == "users.delete" ||
                source == "users.avatar" || source == "users.role" || source == "users.grants"
            ) {
                targets.add("users.view")
            }
            for (target in targets) {
                if (set.add(target)) changed = true
            }
        }
    }
    return set
}

/** Outcome of an [AccountBackend.signIn] attempt. */
internal sealed class SignInResult {

    /** Credentials accepted; [sessionToken] is the value to persist. */
    data class Success(val sessionToken: String, val username: String) : SignInResult()

    /**
     * The password was accepted, but the account needs a TOTP or recovery code.
     *
     * [pendingToken] must be passed back to [AccountBackend.signInTwoFactor];
     * it is a short-lived server-side session, not the final session token.
     * [methods] lists the accepted factors, so the UI can tell a TOTP user
     * from a passkey-only account that has to use the web flow.
     */
    data class TwoFactorRequired(
        val pendingToken: String,
        val methods: List<String>
    ) : SignInResult()

    /** The reason a sign-in attempt failed, mapped to a user-facing message. */
    enum class FailureKind {
        /** Username or password rejected by the server. */
        INVALID_CREDENTIALS,

        /** The server has password sign-in disabled. */
        PASSWORD_LOGIN_DISABLED,

        /** The server requires a two-factor method the app cannot complete. */
        TWO_FACTOR_UNAVAILABLE,

        /** The entered TOTP / recovery code was rejected. */
        INVALID_CODE,

        /** The pending two-factor session expired; start over with the password. */
        TWO_FACTOR_EXPIRED,

        /** Too many wrong codes; start over with the password. */
        TOO_MANY_ATTEMPTS,

        /** Too many wrong passwords; the account is temporarily locked. */
        LOGIN_LOCKED,

        /** Network error, timeout or malformed response. */
        UNREACHABLE,

        /** The encrypted local store could not persist the new session. */
        STORAGE_UNAVAILABLE
    }

    /** Credentials rejected; see [kind] for the reason. */
    data class Failure(val kind: FailureKind) : SignInResult()
}

/**
 * Registry mapping an account id to its backend implementation.
 *
 * This is the single place to touch when a new platform is added: implement
 * [AccountBackend], then add one entry below.
 */
internal object AccountBackends {

    private val BACKENDS: Map<String, AccountBackend> = listOf<AccountBackend>(
        SiteBackend,
        KomariBackend
    ).associateBy { it.accountId }

    /**
     * Returns the backend handling [accountId], or null when the account has no
     * sign-in support yet (the UI then keeps the stub behaviour).
     */
    fun byAccountId(accountId: String): AccountBackend? = BACKENDS[accountId]
}
