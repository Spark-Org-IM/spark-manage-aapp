package org.sparkorg.sparkmanage.data

import org.json.JSONObject

/**
 * Device Code login (RFC 8628) for the site.
 *
 * The app asks the site for a `device_code` + `user_code`, opens
 * `verification_uri_complete` in the system browser, and polls
 * `/api/v2/auth/device/token` until the user approves. Approval mints a **v2
 * personal token** (`spark_...`), so every call afterwards goes through
 * `/api/v2` with `Authorization: Bearer` and the account's live permissions.
 *
 * No per-deployment configuration is needed: no OAuth client, no redirect URI,
 * no custom scheme. The only input is the configured home URL.
 */
internal object SiteWebLogin {

    /** One pending device authorization, persisted until approval or expiry. */
    data class DeviceRequest(
        val baseUrl: String,
        val deviceCode: String,
        val userCode: String,
        val verificationUri: String,
        val verificationUriComplete: String,
        val expiresAtMs: Long,
        val intervalMs: Long
    ) {

        fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean =
            nowMs >= expiresAtMs

        fun encode(): String = JSONObject().apply {
            put("kind", "device")
            put("baseUrl", baseUrl)
            put("deviceCode", deviceCode)
            put("userCode", userCode)
            put("verificationUri", verificationUri)
            put("verificationUriComplete", verificationUriComplete)
            put("expiresAt", expiresAtMs)
            put("intervalMs", intervalMs)
        }.toString()

        companion object {
            fun decode(raw: String?): DeviceRequest? {
                if (raw.isNullOrBlank()) return null
                return try {
                    val json = JSONObject(raw)
                    if (json.optString("kind") != "device") return null
                    val baseUrl = json.optString("baseUrl")
                    val deviceCode = json.optString("deviceCode")
                    val userCode = json.optString("userCode")
                    val verificationUri = json.optString("verificationUri")
                    if (baseUrl.isBlank() || deviceCode.isBlank() ||
                        userCode.isBlank() || verificationUri.isBlank()
                    ) {
                        return null
                    }
                    DeviceRequest(
                        baseUrl = baseUrl,
                        deviceCode = deviceCode,
                        userCode = userCode,
                        verificationUri = verificationUri,
                        verificationUriComplete = json.optString("verificationUriComplete")
                            .ifBlank { verificationUri },
                        expiresAtMs = json.optLong("expiresAt", 0L),
                        intervalMs = json.optLong("intervalMs", 5_000L)
                            .coerceAtLeast(1_000L)
                    )
                } catch (e: Exception) {
                    null
                }
            }

            /** Parses `POST /api/v2/auth/device/code`. */
            fun fromResponse(body: JSONObject?, baseUrl: String): DeviceRequest? {
                if (body == null) return null
                val deviceCode = body.optString("device_code")
                val userCode = body.optString("user_code")
                val verificationUri = body.optString("verification_uri")
                val complete = body.optString("verification_uri_complete")
                    .ifBlank { verificationUri }
                if (deviceCode.isBlank() || userCode.isBlank() || verificationUri.isBlank()) {
                    return null
                }
                val expiresIn = body.optLong("expires_in", 600L).coerceAtLeast(30L)
                val interval = body.optLong("interval", 5L).coerceAtLeast(1L)
                return DeviceRequest(
                    baseUrl = baseUrl,
                    deviceCode = deviceCode,
                    userCode = userCode,
                    verificationUri = verificationUri,
                    verificationUriComplete = complete,
                    expiresAtMs = System.currentTimeMillis() + expiresIn * 1000L,
                    intervalMs = interval * 1000L
                )
            }
        }
    }

    /**
     * A v2 personal token persisted as the account's session.
     *
     * [token] is the `spark_...` plaintext; [tokenId] is the `api_tokens` row
     * id, needed to revoke it on sign-out. The value is encrypted at rest by
     * [SessionStore]. Personal tokens do not expire, so there is no refresh
     * step: authority follows the account's live permissions on every request.
     */
    data class PersonalToken(val token: String, val tokenId: Long?) {

        fun encode(): String = JSONObject().apply {
            put("kind", "personal")
            put("token", token)
            if (tokenId != null) put("tokenId", tokenId)
        }.toString()

        companion object {
            fun decode(raw: String?): PersonalToken? {
                if (raw.isNullOrBlank()) return null
                return try {
                    val json = JSONObject(raw)
                    if (json.optString("kind") != "personal") return null
                    val token = json.optString("token")
                    if (token.isBlank()) return null
                    PersonalToken(
                        token = token,
                        tokenId = json.optLong("tokenId", 0L).takeIf { it > 0 }
                    )
                } catch (e: Exception) {
                    null
                }
            }

            /**
             * Parses the successful device-token poll:
             * `{"token":{"id":...},"plaintext":"spark_..."}`.
             */
            fun fromResponse(body: JSONObject?): PersonalToken? {
                if (body == null) return null
                val token = body.optString("plaintext").takeIf { it.isNotBlank() }
                    ?: return null
                val tokenId = body.optJSONObject("token")
                    ?.optLong("id", 0L)
                    ?.takeIf { it > 0 }
                return PersonalToken(token, tokenId)
            }
        }
    }
}
