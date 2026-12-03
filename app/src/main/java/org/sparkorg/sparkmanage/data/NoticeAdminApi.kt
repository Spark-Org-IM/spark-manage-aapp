package org.sparkorg.sparkmanage.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection

/**
 * Client for the administrator notice endpoints.
 *
 *   list:   GET  /api/v2/admin/notices.json
 *   one:    GET  /api/v2/admin/notices/{id}.json
 *   save:   POST /api/v2/admin/notices/save
 *   delete: POST /api/v2/admin/notices/{id}/delete
 *
 * Authentication reuses [AdminApi]'s home-site credential: a `spark_...`
 * personal token is sent as Bearer, a legacy session as the `spark_admin`
 * cookie. Every call blocks, so run it off the main thread.
 *
 * The server contract for notices is still being extended (multi-target
 * `target_users`). The client sends the documented fields and tolerates
 * responses that omit them; a missing `targetUsers` simply renders as a
 * broadcast.
 */
internal object NoticeAdminApi {

    /** One administrator notice row. */
    data class Notice(
        val id: Long,
        val titleZh: String,
        val titleEn: String,
        val bodyZh: String,
        val bodyEn: String,
        val level: String,
        val link: String,
        val enabled: Boolean,
        val startsAt: String,
        val endsAt: String,
        val target: String,
        val targetUsers: List<String>,
        val createdAt: String,
        val updatedAt: String
    ) {
        val title: String get() = titleZh.ifBlank { titleEn }
        val body: String get() = bodyZh.ifBlank { bodyEn }

        /**
         * Username this row is addressed to; empty for a broadcast.
         *
         * The 0.10.0 server keeps the audience *category* in `target`
         * (`all` / `user`) and the actual name in `targetUsers`; older builds
         * put the name directly in `target`. Both shapes are accepted, but
         * `all` / `user` are never treated as usernames.
         */
        val targetUsername: String
            get() = targetUsers.firstOrNull()
                ?: target.takeIf { it.isNotBlank() && it != "all" && it != "user" }
                    .orEmpty()

        /** True when this notice is not directed at a single account. */
        val isBroadcast: Boolean
            get() = targetUsername.isEmpty()
    }

    sealed class Result<out T> {
        data class Ok<T>(val value: T) : Result<T>()
        object Unauthorized : Result<Nothing>()
        object Forbidden : Result<Nothing>()
        data class Failed(val status: Int, val message: String?) : Result<Nothing>()
    }

    fun list(context: Context): Result<List<Notice>> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        val response = AdminApi.get(
            AdminApi.baseUrl(context),
            "/api/v2/admin/notices.json",
            credential
        )
        if (!response.isSuccess()) return failure(response)
        val body = response.body ?: return Result.Failed(response.status, null)
        val array = body.optJSONArray("notices")
            ?: body.optJSONArray("items")
            ?: body.optJSONArray("data")
            ?: JSONArray()
        val notices = ArrayList<Notice>(array.length())
        for (i in 0 until array.length()) {
            array.optJSONObject(i)?.let { notices.add(parseNotice(it)) }
        }
        return Result.Ok(notices)
    }

    fun detail(context: Context, id: Long): Result<Notice> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        val response = AdminApi.get(
            AdminApi.baseUrl(context),
            "/api/v2/admin/notices/$id.json",
            credential
        )
        if (!response.isSuccess()) return failure(response)
        val body = response.body ?: return Result.Failed(response.status, null)
        val notice = body.optJSONObject("notice")
            ?: body.optJSONObject("data")
            ?: body
        return Result.Ok(parseNotice(notice))
    }

    /**
     * Creates ([id] == 0) or updates one notice.
     *
     * An empty [target] with an empty [targetUsers] is a broadcast. A single
     * username goes through `target`; several go through `target_users`, which
     * the server expands to one notice per account.
     */
    fun save(
        context: Context,
        id: Long,
        titleZh: String,
        titleEn: String,
        bodyZh: String,
        bodyEn: String,
        level: String,
        link: String,
        enabled: Boolean,
        startsAt: String,
        endsAt: String,
        target: String,
        targetUsers: List<String>
    ): Result<Long> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        val payload = JSONObject().apply {
            if (id > 0L) put("id", id)
            put("title", languageMap(titleZh, titleEn))
            put("body", languageMap(bodyZh, bodyEn))
            put("level", level)
            put("link", link)
            // The API names the publish flag `active` (the admin panel sends
            // the same key). Sending `enabled` is silently ignored and makes
            // every new notice a draft, so never send it on writes; parsing
            // still accepts `enabled` from older/other payloads.
            put("active", enabled)
            put("starts_at", startsAt)
            put("ends_at", endsAt)
            put("target", target)
            if (targetUsers.isNotEmpty()) put("target_users", JSONArray(targetUsers))
        }
        val response = AdminApi.post(
            AdminApi.baseUrl(context),
            "/api/v2/admin/notices/save",
            payload,
            credential
        )
        if (!response.isSuccess()) return failure(response)
        val body = response.body
        val saved = body?.optJSONObject("notice")
            ?: body?.optJSONObject("data")
        val newId = saved?.optLong("id", 0L)
            ?: body?.optLong("id", 0L)
            ?: id
        return Result.Ok(newId)
    }

    fun delete(context: Context, id: Long): Result<Unit> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        val response = AdminApi.post(
            AdminApi.baseUrl(context),
            "/api/v2/admin/notices/$id/delete",
            JSONObject(),
            credential
        )
        return if (response.isSuccess()) Result.Ok(Unit) else failure(response)
    }

    /* ── parsing ──────────────────────────────────────────────────────── */

    private fun parseNotice(obj: JSONObject): Notice {
        val attrs = obj.optJSONObject("attributes")
        val source = attrs ?: obj
        val title = source.opt("title")
        val body = source.opt("body")
        val targetUsers = ArrayList<String>()
        val users = source.optJSONArray("targetUsers")
            ?: source.optJSONArray("target_users")
        if (users != null) {
            for (i in 0 until users.length()) {
                users.optString(i).takeIf { it.isNotBlank() }?.let { targetUsers.add(it) }
            }
        }
        return Notice(
            id = source.optLong("id", obj.optLong("id", 0L)),
            titleZh = localized(title, listOf("zh-cn", "zh", "zh-hans")),
            titleEn = localized(title, listOf("en-us", "en")),
            bodyZh = localized(body, listOf("zh-cn", "zh", "zh-hans")),
            bodyEn = localized(body, listOf("en-us", "en")),
            level = source.optString("level").ifBlank { "info" },
            link = source.optString("link"),
            enabled = when {
                source.has("enabled") -> source.optBoolean("enabled", true)
                source.has("active") -> source.optBoolean("active", true)
                else -> true
            },
            startsAt = firstNonBlank(
                source.optString("startsAt"),
                source.optString("starts_at")
            ),
            endsAt = firstNonBlank(
                source.optString("endsAt"),
                source.optString("ends_at")
            ),
            target = source.optString("target"),
            targetUsers = targetUsers,
            createdAt = firstNonBlank(
                source.optString("createdAt"),
                source.optString("created_at")
            ),
            updatedAt = firstNonBlank(
                source.optString("updatedAt"),
                source.optString("updated_at")
            )
        )
    }

    private fun localized(value: Any?, keys: List<String>): String = when (value) {
        is String -> value
        is JSONObject -> keys.firstNotNullOfOrNull { key ->
            value.optString(key).takeIf { it.isNotBlank() }
        }.orEmpty()
        else -> ""
    }

    private fun languageMap(zh: String, en: String): JSONObject = JSONObject().apply {
        if (zh.isNotBlank()) put("zh-cn", zh)
        if (en.isNotBlank()) put("en-us", en)
    }

    private fun firstNonBlank(vararg values: String): String =
        values.firstOrNull { it.isNotBlank() }.orEmpty()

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
