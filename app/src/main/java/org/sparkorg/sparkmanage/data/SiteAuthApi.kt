package org.sparkorg.sparkmanage.data

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Blocking HTTP client for the site's authentication endpoints.
 *
 * Two families live here:
 *  - the v2 JSON API (`/api/v2/auth/...`, `/api/v2/me.json`), authenticated
 *    with either the `spark_admin` cookie or a `spark_...` personal token;
 *  - Device Code login (`/api/v2/auth/device/code` +
 *    `/api/v2/auth/device/token`), which needs no client registration and
 *    returns a v2 personal token on approval.
 *
 * Cookies and tokens are never logged. A body that cannot be parsed as a JSON
 * object (logout and revoke answer an empty body) is treated as absent rather
 * than as an error.
 */
internal object SiteAuthApi {

    private const val TAG = "SiteAuthApi"

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 10_000

    /** Session cookie name set by `Auth::start()` on the PHP side. */
    private const val SESSION_COOKIE = "spark_admin"

    /** Raw HTTP result; [cookie] is the value of a freshly issued session cookie. */
    data class Response(
        val status: Int,
        val body: JSONObject?,
        val cookie: String?
    )

    fun login(baseUrl: String, username: String, password: String): Response =
        postJson(
            "$baseUrl/api/v2/auth/login",
            JSONObject().apply {
                put("username", username)
                put("password", password)
            },
            cookie = null
        )

    /**
     * Exchanges username + password for a personal token in ONE request
     * (`POST /api/v2/auth/token`).
     *
     * Unlike login-then-mint this needs no browser session and no sudo
     * elevation, so it works for an account without a second factor. A TOTP
     * account is refused with `403 login_requires_2fa`; the caller then falls
     * back to [login] + [loginTwoFactor].
     */
    fun loginForToken(
        baseUrl: String,
        username: String,
        password: String,
        label: String
    ): Response =
        postJson(
            "$baseUrl/api/v2/auth/token",
            JSONObject().apply {
                put("username", username)
                put("password", password)
                if (label.isNotBlank()) put("label", label)
            },
            cookie = null
        )

    fun loginTwoFactor(baseUrl: String, cookie: String, code: String): Response =
        postJson(
            "$baseUrl/api/v2/auth/login/2fa",
            JSONObject().put("code", code),
            cookie
        )

    fun me(baseUrl: String, cookie: String): Response =
        getJson("$baseUrl/api/v2/me.json", cookie)

    fun logout(baseUrl: String, cookie: String): Response =
        postJson("$baseUrl/api/v2/auth/logout", JSONObject(), cookie)

    /* ── Device Code login (RFC 8628) ─────────────────────────────────── */

    /**
     * Asks the server for a device_code + user_code.
     *
     * This endpoint is public and needs no client registration; the device
     * code is the secret the app later polls with. `label` is the desired
     * personal-token name; servers that do not support it simply ignore it.
     */
    fun deviceCode(baseUrl: String, label: String): Response =
        postJson(
            "$baseUrl/api/v2/auth/device/code",
            JSONObject().apply {
                put("client", "spark-android")
                put("label", label)
            },
            cookie = null
        )

    /**
     * Polls the device-code endpoint.
     *
     * A pending request answers `authorization_pending`; approval answers the
     * v2 personal token; denial/expiry answer `access_denied`/`expired_token`.
     */
    fun deviceToken(baseUrl: String, deviceCode: String): Response =
        postJson(
            "$baseUrl/api/v2/auth/device/token",
            JSONObject().put("device_code", deviceCode),
            cookie = null
        )

    /**
     * Creates a personal token for the current session.
     *
     * Called after password/2FA login (with the session cookie) and after a
     * Device Code approval (with the device token as Bearer) when the server
     * did not honour the requested label. The response is the same
     * `{token, plaintext}` shape the device endpoint uses.
     */
    fun createPersonalToken(
        baseUrl: String,
        label: String,
        cookie: String?,
        bearer: String?
    ): Response =
        postJson(
            "$baseUrl/api/v2/me/tokens",
            JSONObject().put("label", label),
            cookie = cookie,
            bearer = bearer
        )

    /** Loads `/api/v2/me.json` with a v2 personal token. */
    fun meBearer(baseUrl: String, token: String): Response =
        getJson("$baseUrl/api/v2/me.json", cookie = null, bearer = token)

    /** Revokes one of the caller's own personal tokens. */
    fun revokePersonalToken(baseUrl: String, token: String, tokenId: Long): Response =
        postJson(
            "$baseUrl/api/v2/me/tokens/$tokenId/revoke",
            JSONObject(),
            cookie = null,
            bearer = token
        )

    private fun postJson(
        url: String,
        payload: JSONObject,
        cookie: String?,
        bearer: String? = null
    ): Response {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                doOutput = true
                // A redirect is not a successful API answer; surface the status.
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                if (!cookie.isNullOrBlank()) {
                    setRequestProperty("Cookie", "$SESSION_COOKIE=$cookie")
                }
                if (!bearer.isNullOrBlank()) {
                    setRequestProperty("Authorization", "Bearer $bearer")
                }
            }
            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            read(connection)
        } catch (e: Exception) {
            AppLog.w(TAG, "POST failed: $url", e)
            Response(0, null, null)
        } finally {
            connection?.disconnect()
        }
    }

    private fun getJson(url: String, cookie: String?, bearer: String? = null): Response {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
                if (!cookie.isNullOrBlank()) {
                    setRequestProperty("Cookie", "$SESSION_COOKIE=$cookie")
                }
                if (!bearer.isNullOrBlank()) {
                    setRequestProperty("Authorization", "Bearer $bearer")
                }
            }
            read(connection)
        } catch (e: Exception) {
            AppLog.w(TAG, "GET failed: $url", e)
            Response(0, null, null)
        } finally {
            connection?.disconnect()
        }
    }

    private fun read(connection: HttpURLConnection): Response {
        val status = connection.responseCode
        val stream = if (status in 200..299) connection.inputStream else connection.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        val body = try {
            if (text.isBlank()) null else JSONObject(text)
        } catch (e: Exception) {
            // Logout / revoke answer an empty body: success without an object.
            null
        }
        return Response(status, body, extractCookie(connection.headerFields))
    }

    /**
     * Pulls the `spark_admin` cookie value out of the response headers.
     *
     * A response can carry more than one cookie (for example an expired one
     * followed by the regenerated session), so the last usable value wins and
     * explicit deletions are skipped.
     */
    private fun extractCookie(headers: Map<String, List<String>>): String? {
        val values = headers.entries
            .filter { it.key.equals("Set-Cookie", ignoreCase = true) }
            .flatMap { it.value }
        var result: String? = null
        for (raw in values) {
            val pair = raw.substringBefore(';').trim()
            if (!pair.startsWith("$SESSION_COOKIE=")) continue
            val value = pair.substringAfter('=').trim()
            if (value.isEmpty() || value.equals("deleted", ignoreCase = true)) continue
            result = value
        }
        return result
    }
}
