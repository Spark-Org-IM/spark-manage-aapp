package org.sparkorg.sparkmanage.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection

/**
 * Client for the site's operational-settings API (the machine twin of
 * `/admin/settings`).
 *
 *   GET  /api/v2/settings.json          every key, secrets masked
 *   POST /api/v2/settings/save          {s_key, f_<field>…}
 *   POST /api/v2/settings/forget        {s_key} → back to config.local.php
 *   POST /api/v2/settings/smtp/test     {to?}
 *   POST /api/v2/settings/ntfy/test     {entry?}
 *
 * Every call needs `settings.manage`. Secret values come back as `********`;
 * submitting that placeholder (or an empty string) keeps the stored secret.
 * All methods block, so call them off the main thread.
 */
internal object AdminSettingsApi {

    /** One key as `Settings::forPanel()` reports it. */
    data class Entry(
        val value: JSONObject?,
        val configured: Boolean,
        val source: String
    )

    /** The whole panel: key → entry, the server's key order and outage flag. */
    data class Snapshot(
        val settings: Map<String, Entry>,
        val keys: List<String>,
        val degraded: Boolean
    )

    sealed class Result<out T> {
        data class Ok<T>(val value: T) : Result<T>()
        object Unauthorized : Result<Nothing>()
        object Forbidden : Result<Nothing>()
        data class Failed(val status: Int, val message: String?) : Result<Nothing>()
    }

    fun load(context: Context): Result<Snapshot> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        val response = AdminApi.get(
            AdminApi.baseUrl(context),
            "/api/v2/settings.json",
            credential
        )
        if (!response.isSuccess()) return failure(response)
        val body = response.body ?: return Result.Failed(response.status, null)
        val settingsObject = body.optJSONObject("settings")
            ?: return Result.Failed(response.status, null)

        val settings = LinkedHashMap<String, Entry>()
        val iterator = settingsObject.keys()
        while (iterator.hasNext()) {
            val key = iterator.next()
            val item = settingsObject.optJSONObject(key) ?: continue
            settings[key] = Entry(
                value = item.optJSONObject("value"),
                configured = item.optBoolean("configured", false),
                source = item.optString("source")
            )
        }

        val keysArray = body.optJSONArray("keys") ?: JSONArray()
        val keys = ArrayList<String>(keysArray.length())
        for (i in 0 until keysArray.length()) {
            val key = keysArray.optString(i)
            if (key.isNotBlank()) keys.add(key)
        }

        return Result.Ok(
            Snapshot(
                settings = settings,
                keys = keys.ifEmpty { settings.keys.toList() },
                degraded = body.optBoolean("degraded", false)
            )
        )
    }

    /**
     * Saves one key. [fields] already carries the `f_` prefix; booleans must be
     * real JSON booleans because the server distinguishes "unchecked" from
     * "absent".
     */
    fun save(context: Context, key: String, fields: Map<String, Any>): Result<Unit> {
        val payload = JSONObject().apply {
            put("s_key", key)
            for ((name, value) in fields) put(name, value)
        }
        return unit("/api/v2/settings/save", payload, context)
    }

    fun forget(context: Context, key: String): Result<Unit> =
        unit("/api/v2/settings/forget", JSONObject().put("s_key", key), context)

    fun smtpTest(context: Context, to: String): Result<String> =
        message("/api/v2/settings/smtp/test", JSONObject().apply {
            if (to.isNotBlank()) put("to", to)
        }, context)

    fun ntfyTest(context: Context): Result<String> =
        message("/api/v2/settings/ntfy/test", JSONObject(), context)

    private fun unit(path: String, payload: JSONObject, context: Context): Result<Unit> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        val response = AdminApi.post(AdminApi.baseUrl(context), path, payload, credential)
        return if (response.isSuccess()) Result.Ok(Unit) else failure(response)
    }

    /** For the two test buttons: a green answer carries a human message. */
    private fun message(path: String, payload: JSONObject, context: Context): Result<String> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        val response = AdminApi.post(AdminApi.baseUrl(context), path, payload, credential)
        if (!response.isSuccess()) return failure(response)
        return Result.Ok(response.body?.optString("message").orEmpty())
    }

    private fun AdminApi.HttpResult.isSuccess(): Boolean = status in 200..299

    private fun failure(response: AdminApi.HttpResult): Result<Nothing> = when (response.status) {
        HttpURLConnection.HTTP_UNAUTHORIZED -> Result.Unauthorized
        HttpURLConnection.HTTP_FORBIDDEN -> Result.Forbidden
        else -> Result.Failed(
            response.status,
            response.body?.optJSONObject("error")?.optString("message")
        )
    }
}
