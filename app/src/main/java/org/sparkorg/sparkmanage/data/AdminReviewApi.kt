package org.sparkorg.sparkmanage.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URLEncoder

/**
 * Client for the permission-review endpoints added in site 0.20.x.
 *
 *   mine:    GET  /api/v2/admin/reviews/mine.json      any signed-in account
 *   request: POST /api/v2/admin/reviews/request        any signed-in account
 *   queue:   GET  /api/v2/admin/reviews.json?status=   reviews.view
 *   approve: POST /api/v2/admin/reviews/{id}/approve   reviews.manage
 *   reject:  POST /api/v2/admin/reviews/{id}/reject    reviews.manage
 *
 * A permission whose effective state is 2 (needs review) is listed in
 * `eligible`; state 2 never authorizes, so the account submits a request with
 * an optional note and an operator with `reviews.manage` approves or rejects
 * it. Every method blocks; call it off the main thread.
 */
internal object AdminReviewApi {

    const val PAGE_SIZE = 20
    const val NOTE_MAX = 500

    /** One row of `permission_reviews`. */
    data class Review(
        val id: Long,
        val username: String,
        val permissionId: String,
        val status: String,
        val requestNote: String,
        val reviewer: String?,
        val reviewNote: String,
        val reviewedAt: String?,
        val createdAt: String,
        val updatedAt: String
    ) {
        val isPending: Boolean get() = status == "pending"
    }

    /** The caller's own view: their requests plus requestable permissions. */
    data class Mine(
        val reviews: List<Review>,
        val eligible: List<String>,
        /** Permission id → human label (the server's Auth::PERMS vocabulary). */
        val permissions: Map<String, String>
    )

    /** One page of the review queue. */
    data class Queue(
        val reviews: List<Review>,
        val status: String,
        val statuses: List<String>,
        val total: Int,
        val hasMore: Boolean
    )

    sealed class Result<out T> {
        data class Ok<T>(val value: T) : Result<T>()
        object Unauthorized : Result<Nothing>()
        object Forbidden : Result<Nothing>()
        data class Failed(
            val status: Int,
            val code: String?,
            val message: String?
        ) : Result<Nothing>()
    }

    fun mine(context: Context): Result<Mine> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        val response = AdminApi.get(
            AdminApi.baseUrl(context),
            "/api/v2/admin/reviews/mine.json",
            credential
        )
        if (!response.isSuccess) return failure(response)
        val body = response.body ?: return Result.Failed(response.status, null, null)
        return Result.Ok(
            Mine(
                reviews = parseReviews(body.optJSONArray("reviews")),
                eligible = parseIds(body.optJSONArray("eligible")),
                permissions = parseCatalog(body.optJSONObject("permissions"))
            )
        )
    }

    fun request(
        context: Context,
        permissionId: String,
        note: String
    ): Result<Review> {
        val payload = JSONObject().apply {
            put("permissionId", permissionId)
            if (note.isNotBlank()) put("note", note.trim())
        }
        return decision("/api/v2/admin/reviews/request", payload, context)
    }

    fun queue(
        context: Context,
        status: String,
        limit: Int = PAGE_SIZE,
        offset: Int = 0
    ): Result<Queue> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        val query = status.ifBlank { "all" }
        val path = "/api/v2/admin/reviews.json?status=${encode(query)}" +
            "&limit=$limit&offset=$offset"
        val response = AdminApi.get(AdminApi.baseUrl(context), path, credential)
        if (!response.isSuccess) return failure(response)
        val body = response.body ?: return Result.Failed(response.status, null, null)
        return Result.Ok(
            Queue(
                reviews = parseReviews(body.optJSONArray("reviews")),
                status = body.optString("status").ifBlank { query },
                statuses = parseIds(body.optJSONArray("statuses")),
                total = body.optInt("total", 0),
                hasMore = body.optBoolean("hasMore", false)
            )
        )
    }

    fun approve(context: Context, id: Long, note: String): Result<Review> =
        decisionOn("/api/v2/admin/reviews/$id/approve", note, context)

    fun reject(context: Context, id: Long, note: String): Result<Review> =
        decisionOn("/api/v2/admin/reviews/$id/reject", note, context)

    private fun decisionOn(
        path: String,
        note: String,
        context: Context
    ): Result<Review> {
        val payload = JSONObject().apply {
            if (note.isNotBlank()) put("note", note.trim())
        }
        return decision(path, payload, context)
    }

    private fun decision(
        path: String,
        payload: JSONObject,
        context: Context
    ): Result<Review> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        val response = AdminApi.post(AdminApi.baseUrl(context), path, payload, credential)
        if (!response.isSuccess) return failure(response)
        val body = response.body ?: return Result.Failed(response.status, null, null)
        val review = body.optJSONObject("review")?.let { parseReview(it) }
            ?: return Result.Failed(response.status, null, null)
        return Result.Ok(review)
    }

    /* ── parsing ──────────────────────────────────────────────────────── */

    private fun parseReviews(array: JSONArray?): List<Review> {
        if (array == null) return emptyList()
        val out = ArrayList<Review>(array.length())
        for (i in 0 until array.length()) {
            array.optJSONObject(i)?.let { out.add(parseReview(it)) }
        }
        return out
    }

    private fun parseReview(item: JSONObject): Review = Review(
        id = item.optLong("id", 0L),
        username = text(item, "username"),
        permissionId = text(item, "permissionId"),
        status = text(item, "status").ifBlank { "pending" },
        requestNote = text(item, "requestNote"),
        reviewer = nullableText(item, "reviewer"),
        reviewNote = text(item, "reviewNote"),
        reviewedAt = nullableText(item, "reviewedAt"),
        createdAt = text(item, "createdAt"),
        updatedAt = text(item, "updatedAt")
    )

    private fun parseIds(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        val out = ArrayList<String>(array.length())
        for (i in 0 until array.length()) {
            val value = array.optString(i)
            if (value.isNotBlank()) out.add(value)
        }
        return out
    }

    private fun parseCatalog(obj: JSONObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        val out = LinkedHashMap<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            out[key] = obj.optString(key).ifBlank { key }
        }
        return out
    }

    private fun text(obj: JSONObject, key: String): String =
        if (obj.isNull(key)) "" else obj.optString(key)

    private fun nullableText(obj: JSONObject, key: String): String? =
        if (obj.isNull(key)) null else obj.optString(key).takeIf { it.isNotBlank() }

    /* ── plumbing ─────────────────────────────────────────────────────── */

    private fun failure(response: AdminApi.HttpResult): Result<Nothing> = when (response.status) {
        HttpURLConnection.HTTP_UNAUTHORIZED -> Result.Unauthorized
        HttpURLConnection.HTTP_FORBIDDEN -> Result.Forbidden
        else -> {
            val error = response.body?.optJSONObject("error")
            Result.Failed(
                status = response.status,
                code = error?.optString("code")?.takeIf { it.isNotBlank() },
                message = error?.optString("message")?.takeIf { it.isNotBlank() }
            )
        }
    }

    private fun encode(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private val AdminApi.HttpResult.isSuccess: Boolean
        get() = status in 200..299
}
