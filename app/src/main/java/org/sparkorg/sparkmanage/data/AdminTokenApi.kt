package org.sparkorg.sparkmanage.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URLEncoder

/**
 * Client for the site's API-token endpoints (0.10.2).
 *
 *   list:   GET  /api/v2/tokens.json?kind=service&revoked=0|1&q=&limit=&offset=
 *   create: POST /api/v2/tokens/create
 *   revoke: POST /api/v2/tokens/{id}/revoke
 *
 * The list is always restricted to `kind=service`: the endpoint rejects
 * personal/all kinds unless a creator is also sent. Reading and creating need
 * `tokens.manage`. The plaintext token is returned exactly once by [create];
 * every method blocks and must run off the main thread.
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
        val active: Boolean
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
        offset: Int = 0
    ): Result<Page> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        val path = "/api/v2/tokens.json?kind=service" +
            "&revoked=${if (includeRevoked) 1 else 0}" +
            "&q=${encode(query)}&limit=$limit&offset=$offset"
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
        active = obj.optBoolean("active", obj.isNull("revoked_at"))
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
