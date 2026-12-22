package org.sparkorg.sparkmanage.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection

/**
 * Client for the site's OAuth-client registry (0.10.2).
 *
 *   list:   GET  /api/v2/oauth/clients.json
 *   create: POST /api/v2/oauth/clients/create
 *   delete: POST /api/v2/oauth/clients/{id}/delete
 *
 * Reading and writing need `tokens.manage`. `client_type` is either
 * `confidential` or `public`; a public client gets no secret and must use
 * PKCE S256. The secret is returned exactly once by [create]. Every method
 * blocks and must run off the main thread.
 */
internal object AdminOauthApi {

    const val PAGE_SIZE = 50

    /** One registered client. [notes] is optional. */
    data class Client(
        val id: Long,
        val clientId: String,
        val clientType: String,
        val redirectUri: String,
        val scope: String,
        val notes: String?,
        val createdAt: String
    )

    /** The one-time answer of a successful create. */
    data class Created(
        val clientId: String,
        val clientType: String,
        val clientSecret: String?,
        val redirectUri: String,
        val scope: String,
        val warning: String?
    )

    sealed class Result<out T> {
        data class Ok<T>(val value: T) : Result<T>()
        object Unauthorized : Result<Nothing>()
        object Forbidden : Result<Nothing>()
        data class Failed(val status: Int, val message: String?) : Result<Nothing>()
    }

    fun list(context: Context): Result<List<Client>> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        val response = AdminApi.get(
            AdminApi.baseUrl(context),
            "/api/v2/oauth/clients.json?limit=$PAGE_SIZE&offset=0",
            credential
        )
        if (!response.isSuccess) return failure(response)
        val body = response.body ?: return Result.Failed(response.status, null)
        val array = body.optJSONArray("clients") ?: JSONArray()
        val clients = ArrayList<Client>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            clients.add(parseClient(item))
        }
        return Result.Ok(clients)
    }

    fun create(
        context: Context,
        clientId: String,
        redirectUri: String,
        scope: String,
        clientType: String,
        notes: String
    ): Result<Created> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        val payload = JSONObject().apply {
            put("client_id", clientId)
            put("redirect_uri", redirectUri)
            put("scope", scope)
            put("client_type", clientType)
            if (notes.isNotBlank()) put("notes", notes)
        }
        val response = AdminApi.post(
            AdminApi.baseUrl(context),
            "/api/v2/oauth/clients/create",
            payload,
            credential
        )
        // A successful create answers 201, so accept the whole 2xx range.
        if (!response.isSuccess) return failure(response)
        val body = response.body ?: return Result.Failed(response.status, null)
        val returnedId = body.optString("client_id").ifBlank { clientId }
        return Result.Ok(
            Created(
                clientId = returnedId,
                clientType = body.optString("client_type").ifBlank { clientType },
                clientSecret = body.optNullableString("client_secret"),
                redirectUri = body.optString("redirect_uri").ifBlank { redirectUri },
                scope = body.optString("scope"),
                warning = body.optNullableString("warning")
            )
        )
    }

    fun delete(context: Context, id: Long): Result<Unit> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        return unit(
            AdminApi.post(
                AdminApi.baseUrl(context),
                "/api/v2/oauth/clients/$id/delete",
                JSONObject(),
                credential
            )
        )
    }

    /* ── parsing ──────────────────────────────────────────────────────── */

    private fun parseClient(obj: JSONObject): Client = Client(
        id = obj.optLong("id", 0L),
        clientId = obj.optString("client_id"),
        clientType = obj.optString("client_type").ifBlank { "confidential" },
        redirectUri = obj.optString("redirect_uri"),
        scope = obj.optString("scope"),
        notes = obj.optNullableString("notes"),
        createdAt = obj.optString("created_at")
    )

    /* ── plumbing ─────────────────────────────────────────────────────── */

    /** `optString` renders JSON null as "null"; UI fields want a real null. */
    private fun JSONObject.optNullableString(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() }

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

    private val AdminApi.HttpResult.isSuccess: Boolean
        get() = status in 200..299
}
