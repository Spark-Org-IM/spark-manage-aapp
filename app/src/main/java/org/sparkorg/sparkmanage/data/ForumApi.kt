package org.sparkorg.sparkmanage.data

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Blocking client for the Flarum JSON:API used by the configured forum.
 *
 * Public endpoints (`/api`, discussions, posts, tags) work without a token.
 * When a forum token is present it is sent as `Authorization: Token …`, which
 * lets Flarum evaluate permissions (`canReply`, `canStartDiscussion`, …) for
 * the signed-in user.
 *
 * Pagination follows the absolute `links.next` URL returned by Flarum, but
 * only when it belongs to the same forum base: the token must never be sent to
 * a different host, even if a response is malformed or malicious.
 *
 * Call from a background thread. Passwords and tokens are never logged.
 */
internal object ForumApi {

    private const val TAG = "ForumApi"

    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 15_000
    private const val PAGE_LIMIT = 20

    data class LoginResult(val token: String, val userId: String?)

    // ── public reads ──────────────────────────────────────────────────────

    fun discussions(
        base: String,
        token: String?,
        query: String,
        tagSlug: String?
    ): ForumPage<ForumDiscussion> {
        val params = ArrayList<Pair<String, String>>()
        params.add("sort" to "-lastPostedAt")
        params.add("page[limit]" to PAGE_LIMIT.toString())
        params.add("page[offset]" to "0")
        if (query.isNotBlank()) params.add("filter[q]" to query.trim())
        if (!tagSlug.isNullOrBlank()) params.add("filter[tag]" to tagSlug)
        val json = requestJson(
            "GET",
            buildUrl(base, "/api/discussions", params),
            token,
            null
        )
        return parseDiscussionPage(base, json)
    }

    fun discussionsPage(
        base: String,
        token: String?,
        url: String
    ): ForumPage<ForumDiscussion> {
        val json = requestJson("GET", url, token, null)
        return parseDiscussionPage(base, json)
    }

    fun discussion(base: String, token: String?, id: String): ForumDiscussion {
        val json = requestJson(
            "GET",
            apiUrl(base, "/discussions/${Uri.encode(id)}"),
            token,
            null
        )
        val data = json.optJSONObject("data") ?: throw ForumException(0, null)
        return parseDiscussion(data, ResourceIndex(json.optJSONArray("included")))
    }

    fun posts(
        base: String,
        token: String?,
        discussionId: String
    ): ForumPage<ForumPost> {
        val params = ArrayList<Pair<String, String>>()
        params.add("filter[discussion]" to discussionId)
        params.add("sort" to "number")
        params.add("page[limit]" to PAGE_LIMIT.toString())
        params.add("page[offset]" to "0")
        val json = requestJson(
            "GET",
            buildUrl(base, "/api/posts", params),
            token,
            null
        )
        return parsePostPage(base, json)
    }

    fun postsPage(base: String, token: String?, url: String): ForumPage<ForumPost> {
        val json = requestJson("GET", url, token, null)
        return parsePostPage(base, json)
    }

    fun tags(base: String, token: String?): List<ForumTag> {
        val json = requestJson("GET", apiUrl(base, "/tags"), token, null)
        val data = json.optJSONArray("data") ?: return emptyList()
        val result = ArrayList<ForumTag>()
        for (i in 0 until data.length()) {
            val obj = data.optJSONObject(i) ?: continue
            result.add(parseTag(obj))
        }
        return result
    }

    // ── authentication / user ─────────────────────────────────────────────

    fun login(base: String, identification: String, password: String): LoginResult {
        val payload = JSONObject()
            .put("identification", identification)
            .put("password", password)
            .put("remember", true)
        val json = requestJson(
            "POST",
            apiUrl(base, "/token"),
            null,
            payload.toString()
        )
        val token = str(json, "token")
        if (token.isBlank()) throw ForumException(401, null)
        val userId = json.optInt("userId", 0).takeIf { it > 0 }?.toString()
        return LoginResult(token, userId)
    }

    /** Returns the signed-in user, or null when the endpoint is not readable. */
    fun user(base: String, token: String, userId: String): ForumUser? {
        return try {
            val json = requestJson(
                "GET",
                apiUrl(base, "/users/${Uri.encode(userId)}"),
                token,
                null
            )
            val data = json.optJSONObject("data") ?: return null
            parseUser(data)
        } catch (e: ForumException) {
            if (e.status in 400..499) null else throw e
        }
    }

    // ── writes ────────────────────────────────────────────────────────────

    fun createDiscussion(
        base: String,
        token: String,
        title: String,
        content: String,
        tagIds: List<String>
    ): String {
        val attributes = JSONObject()
            .put("title", title)
            .put("content", content)
        val data = JSONObject()
            .put("type", "discussions")
            .put("attributes", attributes)
        if (tagIds.isNotEmpty()) {
            val tags = JSONArray()
            tagIds.forEach { id ->
                tags.put(JSONObject().put("type", "tags").put("id", id))
            }
            data.put(
                "relationships",
                JSONObject().put("tags", JSONObject().put("data", tags))
            )
        }
        val body = JSONObject().put("data", data).toString()
        val json = requestJson("POST", apiUrl(base, "/discussions"), token, body)
        val id = str(json.optJSONObject("data"), "id")
        if (id.isBlank()) throw ForumException(0, null)
        return id
    }

    fun createPost(
        base: String,
        token: String,
        discussionId: String,
        content: String
    ): String {
        val data = JSONObject()
            .put("type", "posts")
            .put("attributes", JSONObject().put("content", content))
            .put(
                "relationships",
                JSONObject().put(
                    "discussion",
                    JSONObject().put(
                        "data",
                        JSONObject().put("type", "discussions").put("id", discussionId)
                    )
                )
            )
        val body = JSONObject().put("data", data).toString()
        val json = requestJson("POST", apiUrl(base, "/posts"), token, body)
        val id = str(json.optJSONObject("data"), "id")
        if (id.isBlank()) throw ForumException(0, null)
        return id
    }

    // ── moderation ────────────────────────────────────────────────────────

    /**
     * Updates discussion attributes the signed-in user may change.
     *
     * Flarum evaluates `canSticky` / `canLock` / `canHide` server-side; the App
     * only offers the actions those flags advertise. Returns the updated row
     * when the response includes it, otherwise null.
     */
    fun updateDiscussion(
        base: String,
        token: String,
        id: String,
        attributes: JSONObject
    ): ForumDiscussion? {
        val data = JSONObject()
            .put("type", "discussions")
            .put("id", id)
            .put("attributes", attributes)
        val body = JSONObject().put("data", data).toString()
        val json = requestJson(
            "PATCH",
            apiUrl(base, "/discussions/${Uri.encode(id)}"),
            token,
            body
        )
        val obj = json.optJSONObject("data") ?: return null
        return parseDiscussion(obj, ResourceIndex(json.optJSONArray("included")))
    }

    fun setSticky(base: String, token: String, id: String, value: Boolean) {
        updateDiscussion(base, token, id, JSONObject().put("isSticky", value))
    }

    fun setLocked(base: String, token: String, id: String, value: Boolean) {
        updateDiscussion(base, token, id, JSONObject().put("isLocked", value))
    }

    fun setHidden(base: String, token: String, id: String, value: Boolean) {
        updateDiscussion(base, token, id, JSONObject().put("isHidden", value))
    }

    /** Deletes a discussion. Flarum may answer 204 with an empty body. */
    fun deleteDiscussion(base: String, token: String, id: String) {
        requestJson(
            "DELETE",
            apiUrl(base, "/discussions/${Uri.encode(id)}"),
            token,
            null
        )
    }

    // ── page parsing ──────────────────────────────────────────────────────

    private fun parseDiscussionPage(
        base: String,
        json: JSONObject
    ): ForumPage<ForumDiscussion> {
        val index = ResourceIndex(json.optJSONArray("included"))
        val data = json.optJSONArray("data")
        val items = ArrayList<ForumDiscussion>()
        if (data != null) {
            for (i in 0 until data.length()) {
                val obj = data.optJSONObject(i) ?: continue
                items.add(parseDiscussion(obj, index))
            }
        }
        val links = json.optJSONObject("links")
        return ForumPage(items, safeNext(base, str(links, "next")))
    }

    private fun parsePostPage(base: String, json: JSONObject): ForumPage<ForumPost> {
        val index = ResourceIndex(json.optJSONArray("included"))
        val data = json.optJSONArray("data")
        val items = ArrayList<ForumPost>()
        if (data != null) {
            for (i in 0 until data.length()) {
                val obj = data.optJSONObject(i) ?: continue
                items.add(parsePost(obj, index))
            }
        }
        val links = json.optJSONObject("links")
        return ForumPage(items, safeNext(base, str(links, "next")))
    }

    private fun parseDiscussion(obj: JSONObject, index: ResourceIndex): ForumDiscussion {
        val attrs = obj.optJSONObject("attributes") ?: JSONObject()
        val author = index.get("users", relationshipId(obj, "user"))
            ?: index.get("users", relationshipId(obj, "lastPostedUser"))
        val authorAttrs = author?.optJSONObject("attributes")
        val firstPost = index.get("posts", relationshipId(obj, "firstPost"))
        val firstPostAttrs = firstPost?.optJSONObject("attributes")

        val tags = relationshipIds(obj, "tags").mapNotNull { tagId ->
            index.get("tags", tagId)?.let { parseTag(it) }
        }

        val id = str(obj, "id")
        val createdAt = str(attrs, "createdAt")
        return ForumDiscussion(
            id = id,
            title = str(attrs, "title").ifBlank { "#$id" },
            authorName = userName(authorAttrs),
            authorAvatar = str(authorAttrs, "avatarUrl").takeIf { it.isNotBlank() },
            createdAt = createdAt,
            lastPostedAt = str(attrs, "lastPostedAt").ifBlank { createdAt },
            commentCount = attrs.optInt("commentCount", 1),
            tags = tags,
            excerpt = forumPlainText(str(firstPostAttrs, "contentHtml")),
            canReply = attrs.optBoolean("canReply", false),
            isSticky = attrs.optBoolean("isSticky", false),
            isLocked = attrs.optBoolean("isLocked", false),
            canSticky = attrs.optBoolean("canSticky", false),
            canLock = attrs.optBoolean("canLock", false),
            canHide = attrs.optBoolean("canHide", false),
            canDelete = attrs.optBoolean("canDelete", false),
            isHidden = attrs.optBoolean("isHidden", false)
        )
    }

    private fun parsePost(obj: JSONObject, index: ResourceIndex): ForumPost {
        val attrs = obj.optJSONObject("attributes") ?: JSONObject()
        val author = index.get("users", relationshipId(obj, "user"))
        val authorAttrs = author?.optJSONObject("attributes")
        val event = attrs.optJSONObject("content")
        val editedAt = str(attrs, "editedAt")
        return ForumPost(
            id = str(obj, "id"),
            number = attrs.optInt("number", 0),
            authorName = userName(authorAttrs),
            authorAvatar = str(authorAttrs, "avatarUrl").takeIf { it.isNotBlank() },
            createdAt = str(attrs, "createdAt"),
            editedAt = editedAt.takeIf { it.isNotBlank() },
            contentType = str(attrs, "contentType").ifBlank { "comment" },
            contentHtml = str(attrs, "contentHtml"),
            eventTitle = str(event, "title").takeIf { it.isNotBlank() }
        )
    }

    private fun parseTag(obj: JSONObject): ForumTag {
        val attrs = obj.optJSONObject("attributes") ?: JSONObject()
        return ForumTag(
            id = str(obj, "id"),
            name = str(attrs, "name").ifBlank { str(attrs, "slug") },
            slug = str(attrs, "slug"),
            description = str(attrs, "description"),
            color = str(attrs, "color"),
            discussionCount = attrs.optInt("discussionCount", 0),
            position = if (attrs.isNull("position")) null else attrs.optInt("position", 0)
        )
    }

    private fun parseUser(obj: JSONObject): ForumUser {
        val attrs = obj.optJSONObject("attributes") ?: JSONObject()
        return ForumUser(
            id = str(obj, "id"),
            username = str(attrs, "username"),
            displayName = str(attrs, "displayName"),
            avatarUrl = str(attrs, "avatarUrl").takeIf { it.isNotBlank() }
        )
    }

    private fun userName(attrs: JSONObject?): String {
        val display = str(attrs, "displayName")
        return display.ifBlank { str(attrs, "username") }
    }

    // ── JSON:API helpers ──────────────────────────────────────────────────

    /** Merges the `included` array into a `type:id` lookup table. */
    private class ResourceIndex(included: JSONArray?) {
        private val resources = HashMap<String, JSONObject>()

        init {
            if (included != null) {
                for (i in 0 until included.length()) {
                    val obj = included.optJSONObject(i) ?: continue
                    resources["${str(obj, "type")}:${str(obj, "id")}"] = obj
                }
            }
        }

        fun get(type: String, id: String?): JSONObject? {
            if (id.isNullOrBlank()) return null
            return resources["$type:$id"]
        }
    }

    private fun relationshipId(obj: JSONObject, name: String): String? {
        val relationship = obj.optJSONObject("relationships")
            ?.optJSONObject(name)
            ?: return null
        val data = relationship.optJSONObject("data") ?: return null
        return str(data, "id").takeIf { it.isNotBlank() }
    }

    private fun relationshipIds(obj: JSONObject, name: String): List<String> {
        val relationship = obj.optJSONObject("relationships")
            ?.optJSONObject(name)
            ?: return emptyList()
        val data = relationship.optJSONArray("data") ?: return emptyList()
        val ids = ArrayList<String>()
        for (i in 0 until data.length()) {
            val item = data.optJSONObject(i) ?: continue
            str(item, "id").takeIf { it.isNotBlank() }?.let { ids.add(it) }
        }
        return ids
    }

    private fun str(obj: JSONObject?, key: String): String {
        if (obj == null || obj.isNull(key)) return ""
        return obj.optString(key, "")
    }

    // ── HTTP ──────────────────────────────────────────────────────────────

    private fun apiUrl(base: String, path: String): String {
        val root = InstanceConfigRepository.normalizeForumUrl(base) ?: base.trimEnd('/')
        return root + "/api" + path
    }

    private fun buildUrl(
        base: String,
        path: String,
        params: List<Pair<String, String>>
    ): String {
        val root = InstanceConfigRepository.normalizeForumUrl(base) ?: base.trimEnd('/')
        val builder = Uri.parse(root + path).buildUpon()
        params.forEach { builder.appendQueryParameter(it.first, it.second) }
        return builder.build().toString()
    }

    /**
     * Accepts `links.next` only when it points inside the configured forum.
     * This keeps the token from leaking if the API returns a foreign URL.
     */
    private fun safeNext(base: String, next: String): String? {
        if (next.isBlank()) return null
        val root = (InstanceConfigRepository.normalizeForumUrl(base) ?: base.trimEnd('/')) + "/"
        return next.takeIf { it.startsWith(root) }
    }

    private fun requestJson(
        method: String,
        url: String,
        token: String?,
        body: String?
    ): JSONObject {
        val text = request(method, url, token, body)
        if (text.isBlank()) return JSONObject()
        return try {
            JSONObject(text)
        } catch (e: Exception) {
            AppLog.w(TAG, "Forum $method response was not valid JSON", e)
            throw ForumException(0, null)
        }
    }

    private fun request(
        method: String,
        url: String,
        token: String?,
        body: String?
    ): String {
        var connection: HttpURLConnection? = null
        return try {
            // Android's HttpURLConnection rejects the PATCH method. Flarum
            // (Symfony Request) honours X-HTTP-Method-Override, so send PATCH
            // as POST with the override header instead.
            val isPatch = method.equals("PATCH", ignoreCase = true)
            val http = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = if (isPatch) "POST" else method
                if (isPatch) setRequestProperty("X-HTTP-Method-Override", method)
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/vnd.api+json, application/json")
                if (!token.isNullOrBlank()) {
                    setRequestProperty("Authorization", "Token $token")
                }
                if (body != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
            }
            connection = http

            if (body != null) {
                http.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }

            val status = http.responseCode
            val stream = if (status in 200..299) http.inputStream else http.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (status !in 200..299) {
                throw ForumException(status, errorDetail(text))
            }
            text
        } catch (e: ForumException) {
            throw e
        } catch (e: Exception) {
            // Never include the request body (it may contain a password or a
            // post draft) in the log.
            AppLog.w(TAG, "Forum $method request failed", e)
            throw ForumException(0, null)
        } finally {
            connection?.disconnect()
        }
    }

    private fun errorDetail(body: String): String? {
        return try {
            val errors = JSONObject(body).optJSONArray("errors") ?: return null
            val first = errors.optJSONObject(0) ?: return null
            val detail = str(first, "detail").ifBlank { str(first, "code") }
            detail.take(300).ifBlank { null }
        } catch (e: Exception) {
            null
        }
    }
}
