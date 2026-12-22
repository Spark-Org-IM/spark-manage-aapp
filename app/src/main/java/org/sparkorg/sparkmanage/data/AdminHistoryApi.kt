package org.sparkorg.sparkmanage.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URLEncoder

/**
 * Client for the site's history log and its two revert flavours (0.10.2 twin
 * of the web panel's `/admin/history` page).
 *
 *   list:        GET  /api/v2/history.json?limit=&offset=&entity=&q=
 *   revert all:  POST /api/v2/history/{id}/revert
 *   revert one:  POST /api/v2/history/{id}/revert-entry
 *
 * Everything needs the `history.revert` grant; the server enforces it as well.
 * `revert` resets the whole content set to the state at that operation and
 * discards every later change, while `revert-entry` restores only the row's
 * `entity/slug`. User operations cannot be reverted at all (409).
 *
 * Every method blocks; call it off the main thread.
 */
internal object AdminHistoryApi {

    const val PAGE_SIZE = 20

    /** One `data_ops` row. [payload] is null for payload-less operations. */
    data class Entry(
        val id: Long,
        val entity: String,
        val slug: String,
        val op: String,
        val payload: JSONObject?,
        val revertOf: Long?,
        val actor: String,
        val note: String?,
        val createdAt: String
    ) {
        /** User operations are rejected by the server with 409. */
        val isRevertable: Boolean get() = entity != "user"
    }

    /** One page of the log plus the flag the list uses to load the next page. */
    data class Page(val entries: List<Entry>, val hasMore: Boolean, val total: Int)

    /**
     * Outcome of a revert. `changed == false` means the current state already
     * matched the target and [message] carries the server's explanation.
     */
    data class RevertResult(
        val changed: Boolean,
        val message: String?,
        val affected: List<String>
    )

    sealed class Result<out T> {
        data class Ok<T>(val value: T) : Result<T>()
        object Unauthorized : Result<Nothing>()
        object Forbidden : Result<Nothing>()
        data class Failed(val status: Int, val message: String?) : Result<Nothing>()
    }

    fun list(
        context: Context,
        limit: Int = PAGE_SIZE,
        offset: Int = 0,
        entity: String = "",
        query: String = ""
    ): Result<Page> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        val params = buildString {
            append("limit=").append(limit)
            append("&offset=").append(offset)
            if (entity.isNotBlank()) append("&entity=").append(encode(entity))
            if (query.isNotBlank()) append("&q=").append(encode(query))
        }
        val response = AdminApi.get(
            AdminApi.baseUrl(context),
            "/api/v2/history.json?$params",
            credential
        )
        if (!response.isSuccess) return failure(response)
        val body = response.body ?: return Result.Failed(response.status, null)
        val array = body.optJSONArray("ops") ?: JSONArray()
        val entries = ArrayList<Entry>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            entries.add(parseEntry(item))
        }
        return Result.Ok(
            Page(
                entries = entries,
                hasMore = body.optBoolean("hasMore", false),
                total = body.optInt("total", entries.size)
            )
        )
    }

    /** Resets the whole content set to the state at operation [id]. */
    fun revert(context: Context, id: Long): Result<RevertResult> =
        mutate(context, "/api/v2/history/$id/revert")

    /** Restores only the `entity/slug` of operation [id]. */
    fun revertEntry(context: Context, id: Long): Result<RevertResult> =
        mutate(context, "/api/v2/history/$id/revert-entry")

    private fun mutate(context: Context, path: String): Result<RevertResult> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        val response = AdminApi.post(
            AdminApi.baseUrl(context),
            path,
            JSONObject(),
            credential
        )
        if (!response.isSuccess) return failure(response)
        val body = response.body ?: return Result.Failed(response.status, null)
        return Result.Ok(
            RevertResult(
                changed = body.optBoolean("changed", false),
                message = text(body, "message"),
                affected = parseAffected(body.optJSONArray("affected"))
            )
        )
    }

    /* ── parsing ──────────────────────────────────────────────────────── */

    private fun parseEntry(obj: JSONObject): Entry = Entry(
        id = obj.optLong("id", 0L),
        entity = obj.optString("entity"),
        slug = obj.optString("slug"),
        op = obj.optString("op"),
        payload = obj.optJSONObject("payload"),
        revertOf = if (obj.isNull("revertOf")) {
            null
        } else {
            obj.optLong("revertOf", 0L).takeIf { it > 0L }
        },
        actor = obj.optString("actor"),
        note = text(obj, "note"),
        createdAt = obj.optString("createdAt")
    )

    /** `affected` is a string list; tolerate detail objects as well. */
    private fun parseAffected(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        val out = ArrayList<String>(array.length())
        for (i in 0 until array.length()) {
            val detail = array.optJSONObject(i)
            if (detail != null) {
                val target = listOf(
                    detail.optString("entity"),
                    detail.optString("slug")
                ).filter { it.isNotBlank() }.joinToString("/")
                if (target.isNotBlank()) out.add(target)
            } else {
                val text = array.optString(i)
                if (text.isNotBlank() && text != "null") out.add(text)
            }
        }
        return out
    }

    private fun text(obj: JSONObject, key: String): String? =
        if (obj.isNull(key)) null else obj.optString(key).takeIf { it.isNotBlank() }

    /* ── plumbing ─────────────────────────────────────────────────────── */

    private fun failure(response: AdminApi.HttpResult): Result<Nothing> = when {
        response.status == HttpURLConnection.HTTP_UNAUTHORIZED -> Result.Unauthorized
        response.status == HttpURLConnection.HTTP_FORBIDDEN -> Result.Forbidden
        else -> Result.Failed(response.status, errorMessage(response.body))
    }

    private fun errorMessage(body: JSONObject?): String? =
        body?.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
            ?: body?.optString("message")?.takeIf { it.isNotBlank() }

    private fun encode(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private val AdminApi.HttpResult.isSuccess: Boolean
        get() = status in 200..299
}
