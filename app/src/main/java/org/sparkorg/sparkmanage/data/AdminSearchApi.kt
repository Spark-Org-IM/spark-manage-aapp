package org.sparkorg.sparkmanage.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URLEncoder

/**
 * Client for `GET /api/v2/search.json` (the JSON twin of the web panel's
 * global search).
 *
 * A request without `target` returns the searchable map only; the UI uses it to
 * fill the target spinner. With a target the response carries `results` in a
 * shape that depends on the target:
 *
 *   news / contact / platform: {slug, summary, updated_at, updated_by, url}
 *   users:                     {username, display_name, role, permissions, …}
 *   history:                   {id, entity, slug, op, revert_of, actor, …}
 *
 * Targets are fixed server-side (`history|users|news|contact|platform`); a
 * target the account cannot read answers 403. Every method blocks and must run
 * off the main thread.
 */
internal object AdminSearchApi {

    /** The `searchable` map of the first (target-less) request, in site order. */
    data class Overview(val searchable: LinkedHashMap<String, String>)

    /** Base type of one result row; the concrete type depends on the target. */
    sealed class Hit {
        abstract val target: String
        abstract val url: String
    }

    /** One content hit (news/contact/platform); [summary] acts as the title. */
    data class ContentHit(
        override val target: String,
        val slug: String,
        val summary: String,
        val updatedAt: String,
        val updatedBy: String,
        override val url: String
    ) : Hit()

    /** One account hit. */
    data class UserHit(
        override val target: String,
        val username: String,
        val displayName: String,
        val role: String,
        val permissions: List<String>,
        val email: String,
        val createdAt: String,
        val lastLoginAt: String,
        override val url: String
    ) : Hit()

    /** One history hit. [revertOf] is null for a normal operation. */
    data class HistoryHit(
        override val target: String,
        val id: Long,
        val entity: String,
        val slug: String,
        val op: String,
        val revertOf: Long?,
        val actor: String,
        val note: String,
        val createdAt: String,
        val summary: String,
        override val url: String
    ) : Hit()

    data class Results(val target: String, val query: String, val items: List<Hit>)

    sealed class Result<out T> {
        data class Ok<T>(val value: T) : Result<T>()
        object Unauthorized : Result<Nothing>()
        object Forbidden : Result<Nothing>()
        data class Failed(val status: Int, val message: String?) : Result<Nothing>()
    }

    /** Loads the target list. When [Overview.searchable] is empty the server
     *  offers nothing searchable to this account. */
    fun overview(context: Context): Result<Overview> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        val response = AdminApi.get(
            AdminApi.baseUrl(context),
            "/api/v2/search.json",
            credential
        )
        if (!response.isSuccess) return failure(response)
        val body = response.body ?: return Result.Failed(response.status, null)
        return Result.Ok(Overview(parseSearchable(body.optJSONObject("searchable"))))
    }

    fun search(context: Context, target: String, query: String): Result<Results> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        val path = "/api/v2/search.json?target=${encode(target)}&q=${encode(query)}"
        val response = AdminApi.get(AdminApi.baseUrl(context), path, credential)
        if (!response.isSuccess) return failure(response)
        val body = response.body ?: return Result.Failed(response.status, null)

        val array = body.optJSONArray("results") ?: JSONArray()
        val items = ArrayList<Hit>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val hit = when (target) {
                "news", "contact", "platform" -> parseContent(target, item)
                "users" -> parseUser(item)
                "history" -> parseHistory(item)
                else -> null
            }
            if (hit != null) items.add(hit)
        }
        return Result.Ok(Results(target = target, query = query, items = items))
    }

    /* ── parsing ──────────────────────────────────────────────────────── */

    private fun parseSearchable(objectValue: JSONObject?): LinkedHashMap<String, String> {
        val out = LinkedHashMap<String, String>()
        if (objectValue == null) return out
        val keys = objectValue.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key.isBlank()) continue
            // Keep site order and the server-provided label; fall back to the
            // key so a blank label still yields a usable spinner row.
            out[key] = text(objectValue, key).ifBlank { key }
        }
        return out
    }

    private fun parseContent(target: String, item: JSONObject): ContentHit = ContentHit(
        target = target,
        slug = text(item, "slug"),
        summary = text(item, "summary"),
        updatedAt = text(item, "updated_at"),
        updatedBy = text(item, "updated_by"),
        url = text(item, "url")
    )

    private fun parseUser(item: JSONObject): UserHit = UserHit(
        target = "users",
        username = text(item, "username"),
        displayName = text(item, "display_name"),
        role = text(item, "role"),
        permissions = stringList(item.optJSONArray("permissions")),
        email = text(item, "email"),
        createdAt = text(item, "created_at"),
        lastLoginAt = text(item, "last_login_at"),
        url = text(item, "url")
    )

    private fun parseHistory(item: JSONObject): HistoryHit {
        val id = item.optLong("id", 0L)
        val revert = if (item.isNull("revert_of")) {
            null
        } else {
            item.optLong("revert_of", 0L).takeIf { it > 0L }
        }
        return HistoryHit(
            target = "history",
            id = id,
            entity = text(item, "entity"),
            slug = text(item, "slug"),
            op = text(item, "op"),
            revertOf = revert,
            actor = text(item, "actor"),
            note = text(item, "note"),
            createdAt = text(item, "created_at"),
            summary = text(item, "summary"),
            url = text(item, "url")
        )
    }

    private fun stringList(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        val out = ArrayList<String>(array.length())
        for (i in 0 until array.length()) {
            if (array.isNull(i)) continue
            val value = array.optString(i)
            if (value.isNotBlank()) out.add(value)
        }
        return out
    }

    /**
     * `optString` renders an explicit JSON null as "null" on some Android
     * versions, so check `isNull` before reading free-text fields.
     */
    private fun text(objectValue: JSONObject, key: String): String =
        if (objectValue.isNull(key)) "" else objectValue.optString(key)

    /* ── plumbing ─────────────────────────────────────────────────────── */

    private fun failure(response: AdminApi.HttpResult): Result<Nothing> = when {
        response.status == HttpURLConnection.HTTP_UNAUTHORIZED -> Result.Unauthorized
        response.status == HttpURLConnection.HTTP_FORBIDDEN -> Result.Forbidden
        else -> Result.Failed(response.status, errorMessage(response.body))
    }

    private fun errorMessage(body: JSONObject?): String? {
        if (body == null) return null
        val nested = body.optJSONObject("error")?.optString("message")
        if (!nested.isNullOrBlank()) return nested
        return body.optString("message").takeIf { it.isNotBlank() }
    }

    private fun encode(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private val AdminApi.HttpResult.isSuccess: Boolean
        get() = status in 200..299
}
