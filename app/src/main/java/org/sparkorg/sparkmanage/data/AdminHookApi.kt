package org.sparkorg.sparkmanage.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection

/**
 * Client for the site's webhook registry (0.10.2 twin of the web panel's
 * `/admin/webhooks` page).
 *
 *   list:   GET  /api/v2/admin/hooks.json?limit=&offset=
 *   save:   POST /api/v2/admin/hooks/save
 *   test:   POST /api/v2/admin/hooks/{id}/test
 *   delete: POST /api/v2/admin/hooks/{id}/delete
 *
 * Everything needs `settings.manage`. Inbound hooks expose `endpoint` plus a
 * token hint; the full token is returned only by [save]. Outbound hooks forward
 * to a public http(s) URL and get a signing secret, likewise only once.
 *
 * Every method blocks; call it off the main thread.
 */
internal object AdminHookApi {

    const val PAGE_SIZE = 50

    /** One registry row. */
    data class Hook(
        val id: Long,
        val name: String,
        val direction: String,
        val format: String,
        val tokenHint: String?,
        val targetUrl: String?,
        val hasSecret: Boolean,
        val hasAuth: Boolean,
        val enabled: Boolean,
        val endpoint: String?,
        val lastStatus: Int?,
        val lastAt: String?,
        val targetUser: String?,
        val createdBy: String?,
        val createdAt: String?
    ) {
        val isInbound: Boolean get() = direction == "in"
    }

    /** One page of hooks plus the server's own cap and total. */
    data class Page(
        val hooks: List<Hook>,
        val hasMore: Boolean,
        val total: Int,
        val maxHooks: Int
    )

    /**
     * Result of [save]. [token] is only set for inbound hooks and [secret] only
     * for outbound ones; both must be shown once and never stored.
     */
    data class Created(
        val hook: Hook?,
        val token: String?,
        val secret: String?,
        val warning: String?
    )

    /** Result of a test delivery (outbound hooks only). */
    data class TestResult(val statusCode: Int, val message: String?)

    sealed class Result<out T> {
        data class Ok<T>(val value: T) : Result<T>()
        object Unauthorized : Result<Nothing>()
        object Forbidden : Result<Nothing>()
        data class Failed(val status: Int, val message: String?) : Result<Nothing>()
    }

    fun list(
        context: Context,
        limit: Int = PAGE_SIZE,
        offset: Int = 0
    ): Result<Page> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        val response = AdminApi.get(
            AdminApi.baseUrl(context),
            "/api/v2/admin/hooks.json?limit=$limit&offset=$offset",
            credential
        )
        if (!response.isSuccess) return failure(response)
        val body = response.body ?: return Result.Failed(response.status, null)
        val array = body.optJSONArray("hooks") ?: JSONArray()
        val hooks = ArrayList<Hook>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            hooks.add(parseHook(item))
        }
        return Result.Ok(
            Page(
                hooks = hooks,
                hasMore = body.optBoolean("hasMore", false),
                total = body.optInt("total", hooks.size),
                maxHooks = body.optInt("maxHooks", 0)
            )
        )
    }

    /**
     * Creates a hook. Fields that do not belong to [direction] are omitted so
     * stale values from a hidden form section can never be sent.
     */
    fun save(
        context: Context,
        direction: String,
        name: String,
        target: String,
        targetUrl: String,
        format: String,
        secret: String,
        headerAuth: String,
        enabled: Boolean
    ): Result<Created> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        val payload = JSONObject().apply {
            put("direction", direction)
            put("name", name)
            put("enabled", enabled)
            if (direction == "out") {
                put("target_url", targetUrl)
                put("format", format)
                if (secret.isNotBlank()) put("secret", secret)
                if (headerAuth.isNotBlank()) put("header_auth", headerAuth)
            } else {
                put("target", target)
            }
        }
        val response = AdminApi.post(
            AdminApi.baseUrl(context),
            "/api/v2/admin/hooks/save",
            payload,
            credential
        )
        if (!response.isSuccess) return failure(response)
        val body = response.body ?: return Result.Failed(response.status, null)
        return Result.Ok(
            Created(
                hook = body.optJSONObject("hook")?.let { parseHook(it) },
                token = text(body, "token"),
                secret = text(body, "secret"),
                warning = text(body, "warning")
            )
        )
    }

    /** Sends a test delivery through an outbound hook. */
    fun test(context: Context, id: Long): Result<TestResult> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        val response = AdminApi.post(
            AdminApi.baseUrl(context),
            "/api/v2/admin/hooks/$id/test",
            JSONObject(),
            credential
        )
        if (!response.isSuccess) return failure(response)
        val body = response.body ?: return Result.Failed(response.status, null)
        return Result.Ok(
            TestResult(
                statusCode = body.optInt("status_code", 0),
                message = text(body, "message")
            )
        )
    }

    fun delete(context: Context, id: Long): Result<Unit> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        val response = AdminApi.post(
            AdminApi.baseUrl(context),
            "/api/v2/admin/hooks/$id/delete",
            JSONObject(),
            credential
        )
        return if (response.isSuccess) Result.Ok(Unit) else failure(response)
    }

    /* ── parsing ──────────────────────────────────────────────────────── */

    private fun parseHook(obj: JSONObject): Hook = Hook(
        id = obj.optLong("id", 0L),
        name = obj.optString("name"),
        direction = obj.optString("direction").ifBlank { "in" },
        format = obj.optString("format").ifBlank { "json" },
        tokenHint = text(obj, "token_hint"),
        targetUrl = text(obj, "target_url"),
        hasSecret = obj.optBoolean("has_secret", false),
        hasAuth = obj.optBoolean("has_auth", false),
        enabled = obj.optBoolean("enabled", true),
        endpoint = text(obj, "endpoint"),
        lastStatus = if (obj.isNull("last_status")) {
            null
        } else {
            obj.optInt("last_status", 0)
        },
        lastAt = text(obj, "last_at"),
        targetUser = text(obj, "target_user"),
        createdBy = text(obj, "created_by"),
        createdAt = text(obj, "created_at")
    )

    private fun text(obj: JSONObject, key: String): String? =
        if (obj.isNull(key)) null else obj.optString(key).takeIf { it.isNotBlank() }

    /* ── plumbing ─────────────────────────────────────────────────────── */

    private fun failure(response: AdminApi.HttpResult): Result<Nothing> = when {
        response.status == HttpURLConnection.HTTP_UNAUTHORIZED -> Result.Unauthorized
        response.status == HttpURLConnection.HTTP_FORBIDDEN -> Result.Forbidden
        else -> Result.Failed(response.status, errorMessage(response.body))
    }

    private fun errorMessage(body: JSONObject?): String? =
        body?.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
            ?: body?.optString("error")?.takeIf { it.isNotBlank() }

    private val AdminApi.HttpResult.isSuccess: Boolean
        get() = status in 200..299
}
