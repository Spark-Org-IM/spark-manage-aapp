package org.sparkorg.sparkmanage.data.push

import android.content.Context
import org.json.JSONObject
import org.sparkorg.sparkmanage.data.AppLog
import org.sparkorg.sparkmanage.data.HomeUrlRepository
import org.sparkorg.sparkmanage.data.SessionStore
import org.sparkorg.sparkmanage.data.SiteWebLogin
import java.net.HttpURLConnection
import java.net.URL

/**
 * Client for the site's outbound webhook endpoints (`/api/v2/me/hooks*`).
 *
 * A UnifiedPush endpoint is just an https URL, so the registration is stored
 * on the site as an ordinary outbound hook with `format=json`: every notice
 * for this account (or a broadcast) is POSTed to the distributor, which hands
 * the raw body to [SparkPushService].
 *
 * The site's own account id is always `home` (see [SessionStore]); a personal
 * token is sent as Bearer, a legacy session cookie as `spark_admin`. Every
 * method blocks and must run off the main thread.
 */
internal object PushApi {

    private const val TAG = "PushApi"

    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 15_000

    /** Cookie name set by `Auth::start()` on the PHP side. */
    private const val SESSION_COOKIE = "spark_admin"

    /** Account id of the home site in [SessionStore]. */
    private const val ACCOUNT_HOME = "home"

    /** Name that marks the hooks this app owns, so stale ones can be cleaned. */
    const val HOOK_NAME = "UnifiedPush (Android)"

    /** One hook row as returned by `GET /api/v2/me/hooks.json`. */
    data class Hook(
        val id: Long,
        val name: String,
        val targetUrl: String,
        val format: String,
        val enabled: Boolean
    )

    /** Outcome of `POST /api/v2/me/hooks`; [secret] is only returned once. */
    data class CreatedHook(val id: Long, val secret: String)

    /** Result of an API call, so callers can tell "signed out" from "failed". */
    sealed class Result<out T> {
        data class Ok<T>(val value: T) : Result<T>()
        object Unauthorized : Result<Nothing>()
        data class Failed(val status: Int, val message: String?) : Result<Nothing>()
    }

    /**
     * Lists the caller's own hooks. [Result.Ok] with an empty list is a valid
     * answer; null-like failures are reported through [Result.Failed].
     */
    fun listHooks(context: Context): Result<List<Hook>> {
        val credential = credential(context) ?: return Result.Unauthorized
        val response = request(context, "GET", "/api/v2/me/hooks.json", null, credential)
        if (!response.isSuccess) {
            return failure(response)
        }
        val array = response.body?.optJSONArray("hooks") ?: return Result.Ok(emptyList())
        val hooks = ArrayList<Hook>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val id = item.optLong("id", 0L)
            if (id <= 0L) continue
            hooks.add(
                Hook(
                    id = id,
                    name = item.optString("name"),
                    targetUrl = item.optString("target_url"),
                    format = item.optString("format", "json"),
                    enabled = item.optBoolean("enabled", true)
                )
            )
        }
        return Result.Ok(hooks)
    }

    /** Creates the outbound hook for [endpoint]; returns its id + secret. */
    fun createOutbound(context: Context, endpoint: String): Result<CreatedHook> {
        val credential = credential(context) ?: return Result.Unauthorized
        val payload = JSONObject().apply {
            put("direction", "out")
            put("name", HOOK_NAME)
            put("target_url", endpoint)
            put("format", "json")
        }
        val response = request(context, "POST", "/api/v2/me/hooks", payload, credential)
        if (!response.isSuccess) {
            return failure(response)
        }
        val body = response.body ?: return Result.Failed(response.status, null)
        val id = body.optJSONObject("hook")?.optLong("id", 0L)
            ?: body.optLong("id", 0L)
        if (id <= 0L) return Result.Failed(response.status, null)
        return Result.Ok(CreatedHook(id, body.optString("secret")))
    }

    /** Deletes one of the caller's hooks. Missing/foreign ids answer 404. */
    fun deleteHook(context: Context, id: Long): Boolean {
        val credential = credential(context) ?: return false
        val response = request(
            context, "POST", "/api/v2/me/hooks/$id/delete", JSONObject(), credential
        )
        return response.isSuccess
    }

    /* ── plumbing ─────────────────────────────────────────────────────── */

    private data class Credential(val bearer: String?, val cookie: String?)

    private data class HttpResponse(val status: Int, val body: JSONObject?) {
        val isSuccess: Boolean get() = status in 200..299
        val errorMessage: String?
            get() = body?.optJSONObject("error")?.optString("message")
                ?.takeIf { it.isNotBlank() }
    }

    /**
     * Same credential resolution as [org.sparkorg.sparkmanage.data.AdminApi]:
     * a personal token goes through Bearer so the server can scope it, an old
     * session cookie through `spark_admin`.
     */
    private fun credential(context: Context): Credential? {
        val stored = SessionStore.getToken(context, ACCOUNT_HOME) ?: return null
        if (stored.isBlank()) return null
        val personal = SiteWebLogin.PersonalToken.decode(stored)
        return if (personal != null) {
            Credential(bearer = personal.token, cookie = null)
        } else {
            Credential(bearer = null, cookie = stored)
        }
    }

    private fun failure(response: HttpResponse): Result<Nothing> =
        if (response.status == HttpURLConnection.HTTP_UNAUTHORIZED) {
            Result.Unauthorized
        } else {
            Result.Failed(response.status, response.errorMessage)
        }

    private fun request(
        context: Context,
        method: String,
        path: String,
        payload: JSONObject?,
        credential: Credential
    ): HttpResponse {
        val base = HomeUrlRepository.getHomeUrl(context).trimEnd('/')
        var connection: HttpURLConnection? = null
        return try {
            val active = (URL(base + path).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
                credential.cookie?.takeIf { it.isNotBlank() }?.let {
                    setRequestProperty("Cookie", "$SESSION_COOKIE=$it")
                }
                credential.bearer?.takeIf { it.isNotBlank() }?.let {
                    setRequestProperty("Authorization", "Bearer $it")
                }
                if (payload != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
            }
            connection = active
            if (payload != null) {
                active.outputStream.use {
                    it.write(payload.toString().toByteArray(Charsets.UTF_8))
                }
            }
            val status = active.responseCode
            val stream = if (status in 200..299) active.inputStream else active.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val body = try {
                if (text.isBlank()) null else JSONObject(text)
            } catch (e: Exception) {
                null
            }
            HttpResponse(status, body)
        } catch (e: Exception) {
            AppLog.w(TAG, "$method $path failed", e)
            HttpResponse(0, null)
        } finally {
            connection?.disconnect()
        }
    }
}
