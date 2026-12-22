package org.sparkorg.sparkmanage.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URLEncoder

/**
 * Client for the site's API-token endpoints (0.10.2).
 *
 *   list:   GET  /api/v2/tokens.json?kind=service&revoked=0|1&q=&creator=&limit=&offset=
 *   create: POST /api/v2/tokens/create
 *   revoke: POST /api/v2/tokens/{id}/revoke
 *
 * Listing needs `tokens.view`, writes need `tokens.manage`. The default list
 * is restricted to `kind=service`; personal/all kinds require a creator.
 * The plaintext token is returned exactly once by [create]; every method
 * blocks and must run off the main thread.
 */
internal object AdminTokenApi {

    const val PAGE_SIZE = 50

    /** One row of the token list. [active] is the server's effective state. */
    data class Token(
        val id: Long,
        val label: String,
        val kind: String,
        val scopes: List<String>,
        val createdBy: String,
        val createdAt: String,
        val lastUsedAt: String?,
        val revokedAt: String?,
        val expiresAt: String?,
        val expired: Boolean,
        val active: Boolean,
        val usable: Boolean
    )

    /** One page of tokens plus the flag the list uses to load the next page. */
    data class Page(val tokens: List<Token>, val hasMore: Boolean, val total: Int)

    /** A freshly created token; [plaintext] is shown only once. */
    data class Created(val token: Token, val plaintext: String, val warning: String?)

    sealed class Result<out T> {
        data class Ok<T>(val value: T) : Result<T>()
        object Unauthorized : Result<Nothing>()
        object Forbidden : Result<Nothing>()
        data class Failed(val status: Int, val message: String?) : Result<Nothing>()
    }

    fun list(
        context: Context,
        query: String,
        includeRevoked: Boolean,
        limit: Int = PAGE_SIZE,
        offset: Int = 0,
        kind: String = "service",
        creator: String = ""
    ): Result<Page> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        val path = buildString {
            append("/api/v2/tokens.json?kind=").append(encode(kind))
            append("&revoked=").append(if (includeRevoked) 1 else 0)
            append("&q=").append(encode(query))
            if (creator.isNotBlank()) append("&creator=").append(encode(creator))
            append("&limit=").append(limit).append("&offset=").append(offset)
        }
        val response = AdminApi.get(AdminApi.baseUrl(context), path, credential)
        if (!response.isSuccess) return failure(response)
        val body = response.body ?: return Result.Failed(response.status, null)
        val array = body.optJSONArray("tokens") ?: JSONArray()
        val tokens = ArrayList<Token>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            tokens.add(parseToken(item))
        }
        return Result.Ok(
            Page(
                tokens = tokens,
                hasMore = body.optBoolean("hasMore", false),
                total = body.optInt("total", tokens.size)
            )
        )
    }

    fun create(context: Context, label: String, scopes: List<String>): Result<Created> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        val payload = JSONObject().apply {
            put("label", label)
            put("scopes", JSONArray(scopes))
        }
        val response = AdminApi.post(
            AdminApi.baseUrl(context),
            "/api/v2/tokens/create",
            payload,
            credential
        )
        if (!response.isSuccess) return failure(response)
        val body = response.body ?: return Result.Failed(response.status, null)
        val token = body.optJSONObject("token")?.let { parseToken(it) }
            ?: return Result.Failed(response.status, null)
        return Result.Ok(
            Created(
                token = token,
                plaintext = body.optString("plaintext"),
                warning = body.optNullableString("warning")
            )
        )
    }

    fun revoke(context: Context, id: Long): Result<Unit> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        return unit(
            AdminApi.post(
                AdminApi.baseUrl(context),
                "/api/v2/tokens/$id/revoke",
                JSONObject(),
                credential
            )
        )
    }

    /**
     * Token scopes offered by the create form, matching the server's
     * `Auth::API_SCOPES` minus the implicit read scope (`content.read` is
     * always present and must not be narrowed/checked on the panel). The UI
     * additionally filters this list by the caller's live permissions.
     */
    val SCOPE_CATALOG: List<String> = listOf(
        "news.view", "news.create", "news.update", "news.delete",
        "contact.view", "contact.create", "contact.update", "contact.delete",
        "platform.view", "platform.create", "platform.update", "platform.delete",
        "history.view", "history.revert",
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
        "oauth.clients.view", "oauth.clients.manage",
        "logs.view", "logs.ack", "cache.view", "cache.manage",
        "scheduler.view", "status.view", "backup.view", "backup.manage",
        "users.view", "users.create", "users.write", "users.delete",
        "users.avatar", "users.role", "users.grants",
        "groups.view", "groups.manage",
        "reviews.view", "reviews.manage",
        "tokens.view", "tokens.manage",
        "news.edit", "contact.edit", "platform.edit",
        "users.manage", "settings.manage"
    )

    /* ── parsing ──────────────────────────────────────────────────────── */

    private fun parseToken(obj: JSONObject): Token = Token(
        id = obj.optLong("id", 0L),
        label = obj.optString("label"),
        kind = obj.optString("kind"),
        scopes = parseScopes(obj.optJSONArray("scopes")),
        createdBy = obj.optString("created_by"),
        createdAt = obj.optString("created_at"),
        lastUsedAt = obj.optNullableString("last_used_at"),
        revokedAt = obj.optNullableString("revoked_at"),
        expiresAt = obj.optNullableString("expires_at"),
        expired = obj.optBoolean("expired", false),
        active = obj.optBoolean("active", obj.isNull("revoked_at")),
        usable = obj.optBoolean(
            "usable",
            obj.isNull("revoked_at") && !obj.optBoolean("expired", false)
        )
    )

    private fun parseScopes(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        val out = ArrayList<String>(array.length())
        for (i in 0 until array.length()) {
            val scope = array.optString(i)
            if (scope.isNotBlank()) out.add(scope)
        }
        return out
    }

    /* ── plumbing ─────────────────────────────────────────────────────── */

    private fun unit(response: AdminApi.HttpResult): Result<Unit> =
        if (response.isSuccess) Result.Ok(Unit) else failure(response)

    private fun failure(response: AdminApi.HttpResult): Result<Nothing> = when {
        response.status == HttpURLConnection.HTTP_UNAUTHORIZED -> Result.Unauthorized
        response.status == HttpURLConnection.HTTP_FORBIDDEN -> Result.Forbidden
        else -> Result.Failed(
            response.status,
            response.body?.optJSONObject("error")?.optString("message")
                ?.takeIf { it.isNotBlank() }
                ?: response.body?.optString("error")?.takeIf { it.isNotBlank() }
        )
    }

    /** `optString` renders JSON null as "null"; UI fields want a real null. */
    private fun JSONObject.optNullableString(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() }

    private fun encode(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private val AdminApi.HttpResult.isSuccess: Boolean
        get() = status in 200..299
}
