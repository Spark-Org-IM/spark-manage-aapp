package org.sparkorg.sparkmanage.data.push

import android.app.Activity
import android.content.Context
import org.sparkorg.sparkmanage.data.AppLog
import org.sparkorg.sparkmanage.data.SessionStore
import org.unifiedpush.android.connector.UnifiedPush
import java.util.concurrent.Executors

/**
 * Owns the UnifiedPush registration and its server-side hook.
 *
 * Flow:
 *  1. `UnifiedPush.register()` asks the user's distributor (ntfy / NextPush /
 *     …) for an endpoint;
 *  2. [SparkPushService.onNewEndpoint] stores it and calls [requestSync];
 *  3. [syncHook] creates (or reuses) an outbound hook on the site whose
 *     `target_url` is that endpoint and `format=json`.
 *
 * Only one instance ("spark") is used, so a reinstall or a changed endpoint
 * can always be reconciled by listing the account's hooks and keeping the one
 * that points at the current endpoint.
 */
internal object PushManager {

    private const val TAG = "PushManager"

    /** UnifiedPush registration instance; one account per install. */
    const val INSTANCE = "spark"

    /** Label shown by the distributor UI for this registration. */
    private const val LABEL = "Spark Manage"

    private const val ACCOUNT_HOME = "home"

    private val executor = Executors.newSingleThreadExecutor()

    enum class EnableOutcome {
        /** Registered (or already was); the endpoint may arrive later. */
        ENABLED,

        /** Several distributors are installed; the picker was shown. */
        PENDING_PICK,

        /** No distributor app installed. */
        NO_DISTRIBUTOR,

        /** Registered, but the site session is missing so no hook exists yet. */
        NOT_SIGNED_IN
    }

    /** Package names of the installed UnifiedPush distributors. */
    fun distributors(context: Context): List<String> =
        runCatching { UnifiedPush.getDistributors(context.applicationContext) }
            .getOrElse {
                AppLog.w(TAG, "Cannot list distributors", it)
                emptyList()
            }

    /**
     * Turns push on.
     *
     * With several distributors installed [activity] is used to show the
     * system picker; the actual registration runs from its callback, so the
     * endpoint arrives asynchronously through the service either way.
     */
    fun enable(context: Context, activity: Activity?): EnableOutcome {
        val ctx = context.applicationContext
        val available = distributors(ctx)
        if (available.isEmpty()) return EnableOutcome.NO_DISTRIBUTOR

        PushStore.setEnabled(ctx, true)
        PushStore.setLastError(ctx, null)

        when {
            available.size == 1 -> {
                saveAndRegister(ctx, available.first())
            }

            activity != null -> {
                UnifiedPush.tryPickDistributor(activity) { success ->
                    if (success && PushStore.isEnabled(ctx)) {
                        // tryPickDistributor saved the choice itself.
                        register(ctx)
                    }
                }
                return EnableOutcome.PENDING_PICK
            }

            else -> {
                // Cannot pick without an Activity; keep the preference but
                // report that registration did not start.
                return EnableOutcome.NO_DISTRIBUTOR
            }
        }

        return if (isSignedIn(ctx)) EnableOutcome.ENABLED else EnableOutcome.NOT_SIGNED_IN
    }

    /** Turns push off and removes the hook from the site. */
    fun disable(context: Context) {
        val ctx = context.applicationContext
        PushStore.setEnabled(ctx, false)
        PushStore.setLastError(ctx, null)

        runCatching { UnifiedPush.unregister(ctx, INSTANCE) }
            .onFailure { AppLog.w(TAG, "Unregister failed", it) }

        val hookId = PushStore.hookId(ctx)
        PushStore.setHook(ctx, 0, null)
        PushStore.clearEndpoint(ctx)

        if (hookId > 0L) {
            executor.execute { PushApi.deleteHook(ctx, hookId) }
        }
    }

    /** True when the home account has a stored token. */
    fun isSignedIn(context: Context): Boolean =
        SessionStore.getToken(context.applicationContext, ACCOUNT_HOME)
            ?.isNotBlank() == true

    /** Schedules [syncHook] on the shared background thread. */
    fun requestSync(context: Context) {
        val ctx = context.applicationContext
        executor.execute { syncHook(ctx) }
    }

    /** Schedules deleting [hookId] without touching the current registration. */
    fun requestHookDelete(context: Context, hookId: Long) {
        val ctx = context.applicationContext
        executor.execute { PushApi.deleteHook(ctx, hookId) }
    }

    /**
     * Reconciles the site hook with the current endpoint.
     *
     * Lists the account's hooks, reuses the one already pointing at the
     * endpoint, and otherwise deletes this app's stale hooks before creating a
     * fresh one. Runs on the shared background thread only.
     */
    fun syncHook(context: Context) {
        if (!PushStore.isEnabled(context)) return
        val endpoint = PushStore.endpoint(context) ?: return

        when (val listed = PushApi.listHooks(context)) {
            is PushApi.Result.Unauthorized -> {
                PushStore.setLastError(context, "not_signed_in")
                return
            }

            is PushApi.Result.Failed -> {
                PushStore.setLastError(context, errorText(listed.status, listed.message))
                return
            }

            is PushApi.Result.Ok -> {
                val mine = listed.value.filter { it.name == PushApi.HOOK_NAME }
                val matching = mine.firstOrNull { it.targetUrl == endpoint }
                if (matching != null) {
                    // Keep the id; the secret is only needed for signature
                    // checks, which UnifiedPush does not forward.
                    PushStore.setHook(context, matching.id, null)
                    PushStore.setLastError(context, null)
                    return
                }
                // An old endpoint for a replaced registration: remove it so
                // the account does not accumulate dead hooks (max 5).
                mine.forEach { PushApi.deleteHook(context, it.id) }

                when (val created = PushApi.createOutbound(context, endpoint)) {
                    is PushApi.Result.Ok -> {
                        PushStore.setHook(context, created.value.id, created.value.secret)
                        PushStore.setLastError(context, null)
                    }

                    is PushApi.Result.Unauthorized -> {
                        PushStore.setLastError(context, "not_signed_in")
                    }

                    is PushApi.Result.Failed -> {
                        PushStore.setLastError(
                            context, errorText(created.status, created.message)
                        )
                    }
                }
            }
        }
    }

    /* ── plumbing ─────────────────────────────────────────────────────── */

    private fun saveAndRegister(context: Context, distributor: String) {
        UnifiedPush.saveDistributor(context, distributor)
        register(context)
    }

    private fun register(context: Context) {
        runCatching { UnifiedPush.register(context, INSTANCE, LABEL) }
            .onFailure {
                PushStore.setLastError(context, it.message ?: it.javaClass.simpleName)
                AppLog.w(TAG, "Register failed", it)
            }
    }

    private fun errorText(status: Int, message: String?): String =
        message?.takeIf { it.isNotBlank() }
            ?: if (status == 0) "network_error" else "http_$status"
}
