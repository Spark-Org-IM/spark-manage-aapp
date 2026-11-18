package org.sparkorg.sparkmanage.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * HTTP client for the Komari status page API.
 *
 * The status service address comes from [InstanceConfigRepository] (manual
 * override, last synced STATUS value, or the built-in default), so a
 * self-hosted deployment does not need a separate build. The blocking GET
 * pattern (timeouts, JSON parsing, logging) mirrors [SiteApi.getJson] so the
 * two clients behave identically. Every method here must run off the main
 * thread.
 */
internal object KomariApi {

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 10_000

    /** Current status base URL. */
    private fun baseUrl(context: Context): String =
        InstanceConfigRepository.effectiveStatus(context)

    /** Fetches the site-wide public settings (sitename, description, ...). */
    fun getPublicInfo(context: Context): JSONObject? =
        getJson("${baseUrl(context)}/api/public")

    /** Fetches the Komari server version. */
    fun getVersion(context: Context): String? {
        val json = getJson("${baseUrl(context)}/api/version") ?: return null
        // The payload shape varies by version; read defensively.
        return json.optString("version")
            .ifBlank { json.optString("data").takeUnless { it.isBlank() } }
    }

    /**
     * Fetches the full node list.
     *
     * [sessionToken] is optional: the endpoint answers 200 to guests too, but a
     * private site hides every node from an anonymous caller, so the stored
     * administrator session is attached whenever one is available.
     */
    fun getNodes(context: Context, sessionToken: String? = null): JSONArray? {
        val json = getJson("${baseUrl(context)}/api/nodes", sessionToken) ?: return null
        return json.optJSONArray("data")
    }

    /**
     * Fetches the most recent metric samples for one node.
     *
     * The server keeps roughly one minute of history (sampled every 3-4 s), so
     * a single call returns a handful of points. Returns the raw array under
     * the "data" key, or null on failure.
     *
     * [sessionToken] is attached for the same reason as in [getNodes].
     */
    fun getRecentMetrics(
        context: Context,
        uuid: String,
        sessionToken: String? = null
    ): JSONArray? {
        val json = getJson("${baseUrl(context)}/api/recent/$uuid", sessionToken) ?: return null
        return json.optJSONArray("data")
    }

    /**
     * Fetches only the newest sample timestamp for one node.
     *
     * The online dot needs a single value, not the whole minute of history, so
     * this returns the raw `updated_at` string of the last array element. The
     * caller parses it with the shared UTC parser; keeping the parse out of the
     * API layer matches [getNodes], which also returns wire-format data.
     *
     * Returns null when the request fails or the sample list is empty.
     */
    fun getLatestSampleTimestamp(
        context: Context,
        uuid: String,
        sessionToken: String? = null
    ): String? {
        val samples = getRecentMetrics(context, uuid, sessionToken) ?: return null
        if (samples.length() == 0) return null
        val last = samples.optJSONObject(samples.length() - 1) ?: return null
        return last.optString("updated_at").takeUnless { it.isBlank() }
    }

    /**
     * Signs in an administrator and returns the issued session token.
     *
     * Mirrors `POST /api/login`: the credentials travel in a JSON body and the
     * token comes back both as a `set-cookie` field and as a real Cookie. The
     * body value is preferred because it is easier to parse than raw headers.
     *
     * The HTTP status disambiguates the failure modes documented by Komari:
     * 403 means password login is disabled, 401 means the credentials or the
     * 2FA code were rejected.
     *
     * @return the session token, or null when sign-in did not succeed.
     */
    fun login(
        context: Context,
        username: String,
        password: String,
        twoFactorCode: String? = null
    ): String? {
        val response = loginResponse(context, username, password, twoFactorCode) ?: return null
        if (response.status != HttpURLConnection.HTTP_OK) {
            // 403: password login turned off by the administrator.
            // 401: bad credentials, or a missing/invalid 2FA code.
            AppLog.w("KomariApi", "Login rejected with HTTP ${response.status}")
            return null
        }
        val body = response.body ?: return null
        return body.optJSONObject("data")
            ?.optJSONObject("set-cookie")
            ?.optString("session_token")
            ?.takeUnless { it.isBlank() }
    }

    /**
     * Issues the login request and returns the raw outcome.
     *
     * Exposed so [KomariBackend] can map the HTTP status to a failure reason
     * without duplicating the request-building logic. Returns null only when the
     * request never completed.
     */
    fun loginResponse(
        context: Context,
        username: String,
        password: String,
        twoFactorCode: String? = null
    ): LoginResponse? {
        val payload = JSONObject().apply {
            put("username", username)
            put("password", password)
            if (!twoFactorCode.isNullOrBlank()) put("2fa_code", twoFactorCode)
        }
        val result = postJson("${baseUrl(context)}/api/login", payload) ?: return null
        return LoginResponse(result.status, result.body)
    }

    /**
     * Returns the identity behind [sessionToken] via `GET /api/me`.
     *
     * The endpoint answers 200 for guests too, so the `logged_in` flag decides
     * whether the session is actually usable. Returns null when the request
     * fails, which callers treat as "cannot verify" rather than "signed out".
     */
    fun getMe(context: Context, sessionToken: String): JSONObject? {
        val json = getJson("${baseUrl(context)}/api/me", sessionToken) ?: return null
        // /api/me is a raw response: the identity fields sit at the top level,
        // not under a "data" envelope.
        val loggedIn = json.optBoolean("logged_in", false)
        return if (loggedIn) json else null
    }

    /**
     * Probes a status session against an explicit base URL.
     *
     * Used by the address sync before it switches the configured status
     * server. Returns true (valid), false (rejected) or null (unreachable, so
     * the caller must keep the old address and retry later).
     */
    fun checkMeAt(base: String, sessionToken: String): Boolean? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL("$base/api/me").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Cookie", "session_token=$sessionToken")
            }
            when (val code = connection.responseCode) {
                HttpURLConnection.HTTP_OK -> {
                    val body = connection.inputStream.bufferedReader().use { it.readText() }
                    val json = runCatching { JSONObject(body) }.getOrNull() ?: return false
                    json.optBoolean("logged_in", false)
                }
                HttpURLConnection.HTTP_UNAUTHORIZED, HttpURLConnection.HTTP_FORBIDDEN -> false
                in 500..599 -> null
                else -> false
            }
        } catch (e: Exception) {
            AppLog.w("KomariApi", "Failed to probe status session", e)
            null
        } finally {
            connection?.disconnect()
        }
    }

    /**
     * Invalidates [sessionToken] via `GET /api/logout`.
     *
     * The server answers with a 302 that clears the cookie, so a redirect is a
     * successful outcome. Returns true when the token is no longer usable.
     */
    fun logout(context: Context, sessionToken: String): Boolean =
        logoutAt(baseUrl(context), sessionToken)

    /** Logout against an explicit base (used when the address is changing). */
    fun logoutAt(base: String, sessionToken: String): Boolean {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL("$base/api/logout").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                // Do not follow the redirect: the 302 itself is the success signal.
                instanceFollowRedirects = false
                setRequestProperty("Cookie", "session_token=$sessionToken")
            }
            val code = connection.responseCode
            val ok = code == HttpURLConnection.HTTP_OK ||
                code == HttpURLConnection.HTTP_MOVED_TEMP ||
                code == HttpURLConnection.HTTP_MOVED_PERM
            if (!ok) AppLog.w("KomariApi", "Logout returned HTTP $code")
            ok
        } catch (e: Exception) {
            AppLog.w("KomariApi", "Failed to log out", e)
            false
        } finally {
            connection?.disconnect()
        }
    }

    /** Blocking GET returning the parsed JSON object, or null on failure. */
    private fun getJson(url: String): JSONObject? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/json")
            }
            val responseCode = connection.responseCode
            if (responseCode != HttpURLConnection.HTTP_OK) {
                AppLog.w("KomariApi", "Unexpected HTTP $responseCode from $url")
                return null
            }
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            JSONObject(body)
        } catch (e: Exception) {
            AppLog.w("KomariApi", "Failed to fetch $url", e)
            null
        } finally {
            connection?.disconnect()
        }
    }

    /**
     * Blocking GET that optionally authenticates with the session cookie.
     *
     * Used for endpoints whose answer depends on the caller's identity. A null
     * or blank [sessionToken] sends no Cookie header, which is the correct
     * request for a public endpoint and for a signed-out user.
     *
     * Returns the parsed JSON object, or null on any failure.
     */
    private fun getJson(url: String, sessionToken: String?): JSONObject? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/json")
                if (!sessionToken.isNullOrBlank()) {
                    setRequestProperty("Cookie", "session_token=$sessionToken")
                }
            }
            val responseCode = connection.responseCode
            if (responseCode != HttpURLConnection.HTTP_OK) {
                AppLog.w("KomariApi", "Unexpected HTTP $responseCode from $url")
                return null
            }
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            JSONObject(body)
        } catch (e: Exception) {
            AppLog.w("KomariApi", "Failed to fetch $url", e)
            null
        } finally {
            connection?.disconnect()
        }
    }

    /**
     * Blocking POST of a JSON body, without following redirects.
     *
     * The raw status and parsed body are returned together because callers need
     * to distinguish failure modes by status code (e.g. 403 vs 401 on login).
     * Returns null only when the request never completed.
     */
    private fun postJson(url: String, payload: JSONObject): HttpResult? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                doOutput = true
                instanceFollowRedirects = false
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
            }
            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }

            val status = connection.responseCode
            // Error responses carry their explanation on the error stream, so
            // both streams are read to keep the body available to the caller.
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }
            val json = body?.takeIf { it.isNotBlank() }?.let {
                runCatching { JSONObject(it) }.getOrNull()
            }
            HttpResult(status, json)
        } catch (e: Exception) {
            AppLog.w("KomariApi", "Failed to POST $url", e)
            null
        } finally {
            connection?.disconnect()
        }
    }

    /** Raw HTTP outcome kept together so callers can inspect the status code. */
    private data class HttpResult(val status: Int, val body: JSONObject?)

    /**
     * Outcome of a login request, with the status code left to the caller.
     *
     * Public so [KomariBackend] can translate [status] into a failure reason.
     */
    data class LoginResponse(val status: Int, val body: JSONObject?)
}