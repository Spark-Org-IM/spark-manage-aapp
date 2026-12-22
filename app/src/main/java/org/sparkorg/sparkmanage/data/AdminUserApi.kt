package org.sparkorg.sparkmanage.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URLEncoder

/**
 * Client for the site's user-management API (0.8.0+/0.9.0+ twins of the
 * `/admin/users` panel page).
 *
 *   list:     GET  /api/v2/users.json?q=&role=&limit=&offset=
 *   one:      GET  /api/v2/users/{username}.json
 *   create:   POST /api/v2/users/create
 *   password: POST /api/v2/users/{username}/password
 *   role:     POST /api/v2/users/{username}/role
 *   delete:   POST /api/v2/users/{username}/delete
 *
 * Reads need `users.view`; create/write/delete/role/grants are separate
 * grants (`users.create`, `users.write`, `users.delete`, `users.role`,
 * `users.grants`) and role/role-grant changes remain admin-only; and the
 * server enforces the same guards as the web panel (no self-demotion, last
 * admin protected, non-admins cannot touch admins). Permissions use the
 * four-state model introduced in 0.9.0:
 *
 *   1 allow / 2 needs review / 3 not granted / 4 deny
 *
 * The detail response also carries the group states and the effective union,
 * so the screen can explain *why* a permission is active without a second
 * request. Every method blocks; call it off the main thread.
 */
internal object AdminUserApi {

    const val PAGE_SIZE = 50

    /** One row of the user list. [permissionStates] is the direct grant map. */
    data class UserSummary(
        /** Database id; the contact form's account picker needs it. */
        val id: Long,
        val username: String,
        val displayName: String,
        val role: String,
        val permissionStates: Map<String, Int>,
        val avatar: String?,
        val email: String?,
        val createdAt: String,
        val lastLoginAt: String?,
        val lastSeenAt: String? = null,
        val groupNames: List<String> = emptyList()
    )

    /** One group membership as shown on the user detail. */
    data class GroupRef(
        val id: Long,
        val name: String,
        val label: String,
        val permissionStates: Map<String, Int>
    ) {
        val displayName: String get() = label.ifBlank { name }
    }

    /** One user with direct grants, group grants and the effective union. */
    data class UserDetail(
        val username: String,
        val displayName: String,
        val role: String,
        val permissionStates: Map<String, Int>,
        val groupStates: Map<String, Int>,
        val effectiveStates: Map<String, Int>,
        val groups: List<GroupRef>,
        val avatar: String?,
        val email: String?,
        val createdAt: String,
        val lastLoginAt: String?,
        val lastSeenAt: String?
    )

    /** One row of the login-only user search (no `users.manage` needed). */
    data class UserSearchHit(
        val id: Long,
        val username: String,
        val displayName: String
    ) {
        val label: String get() = "$id · $displayName (@$username)"
    }

    /** One page of users plus the flag the list uses to load the next page. */
    data class Page(val users: List<UserSummary>, val hasMore: Boolean, val total: Int)

    /** Detail plus the server's grant vocabulary (id → human label). */
    data class Detail(val user: UserDetail, val catalog: Map<String, String>)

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
        query: String = "",
        role: String = ""
    ): Result<Page> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        val params = buildString {
            append("limit=").append(limit)
            append("&offset=").append(offset)
            if (query.isNotBlank()) append("&q=").append(encode(query))
            if (role.isNotBlank()) append("&role=").append(encode(role))
        }
        val response = AdminApi.get(
            AdminApi.baseUrl(context),
            "/api/v2/users.json?$params",
            credential
        )
        if (!response.isSuccess) return failure(response)
        val body = response.body ?: return Result.Failed(response.status, null)
        val array = body.optJSONArray("users") ?: JSONArray()
        val users = ArrayList<UserSummary>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            users.add(parseSummary(item))
        }
        return Result.Ok(
            Page(
                users = users,
                hasMore = body.optBoolean("hasMore", false),
                total = body.optInt("total", users.size)
            )
        )
    }

    /**
     * GET /api/v2/{lang}/user-search.json?q=
     *
     * Login-only (session or personal token) unlike [list]: content editors
     * may hold `contact.edit` without `users.manage`, and the contact form's
     * account picker must still work for them. Rows are visibility-gated by
     * the site (`visibility.searchable`) and carry the numeric id since
     * 0.10.2.
     */
    fun search(context: Context, language: String, query: String): Result<List<UserSearchHit>> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        val path = "/api/v2/${encode(language)}/user-search.json" +
            "?q=${encode(query)}&limit=$PAGE_SIZE&offset=0"
        val response = AdminApi.get(AdminApi.baseUrl(context), path, credential)
        if (!response.isSuccess) return failure(response)
        val body = response.body ?: return Result.Failed(response.status, null)
        val array = body.optJSONArray("users") ?: JSONArray()
        val hits = ArrayList<UserSearchHit>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val id = item.optLong("id", 0L)
            if (id <= 0L) continue
            hits.add(
                UserSearchHit(
                    id = id,
                    username = item.optString("username"),
                    displayName = item.optString("fullName").ifBlank {
                        item.optString("username")
                    }
                )
            )
        }
        return Result.Ok(hits)
    }

    fun detail(context: Context, username: String): Result<Detail> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        val response = AdminApi.get(
            AdminApi.baseUrl(context),
            "/api/v2/users/${encode(username)}.json",
            credential
        )
        if (!response.isSuccess) return failure(response)
        val body = response.body ?: return Result.Failed(response.status, null)
        val user = body.optJSONObject("user") ?: return Result.Failed(response.status, null)
        return Result.Ok(
            Detail(
                user = parseDetail(user),
                catalog = parseCatalog(body.optJSONObject("permissions"))
            )
        )
    }

    fun create(
        context: Context,
        username: String,
        password: String,
        displayName: String,
        role: String
    ): Result<Unit> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        val payload = JSONObject().apply {
            put("username", username)
            put("password", password)
            if (displayName.isNotBlank()) put("display_name", displayName)
            put("role", role)
        }
        return unit(
            AdminApi.post(
                AdminApi.baseUrl(context),
                "/api/v2/users/create",
                payload,
                credential
            )
        )
    }

    fun setPassword(context: Context, username: String, password: String): Result<Unit> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        return unit(
            AdminApi.post(
                AdminApi.baseUrl(context),
                "/api/v2/users/${encode(username)}/password",
                JSONObject().put("password", password),
                credential
            )
        )
    }

    /**
     * Changes the role and the direct grants in one call.
     *
     * The server resets grants for non-`user` roles; sending the map anyway is
     * harmless and keeps this method usable for any role.
     */
    fun setRole(
        context: Context,
        username: String,
        role: String,
        states: Map<String, Int>
    ): Result<Unit> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        val payload = JSONObject().apply {
            put("role", role)
            put("permissionStates", statesJson(states))
        }
        return unit(
            AdminApi.post(
                AdminApi.baseUrl(context),
                "/api/v2/users/${encode(username)}/role",
                payload,
                credential
            )
        )
    }

    fun delete(context: Context, username: String): Result<Unit> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        return unit(
            AdminApi.post(
                AdminApi.baseUrl(context),
                "/api/v2/users/${encode(username)}/delete",
                JSONObject(),
                credential
            )
        )
    }

    /* ── parsing ──────────────────────────────────────────────────────── */

    private fun parseSummary(obj: JSONObject): UserSummary = UserSummary(
        id = obj.optLong("id", 0L),
        username = obj.optString("username"),
        displayName = obj.optString("display_name").ifBlank { obj.optString("username") },
        role = obj.optString("role").ifBlank { "user" },
        permissionStates = statesOf(obj),
        avatar = obj.optString("avatar").takeIf { it.isNotBlank() },
        email = obj.optString("email").takeIf { it.isNotBlank() },
        createdAt = obj.optString("created_at"),
        lastLoginAt = obj.optString("last_login_at").takeIf { it.isNotBlank() },
        lastSeenAt = obj.optString("last_seen_at").takeIf { it.isNotBlank() },
        groupNames = parseGroupNames(obj)
    )

    /** `group_names` is a comma-separated string (or array on newer twins). */
    private fun parseGroupNames(obj: JSONObject): List<String> {
        val out = ArrayList<String>()
        val array = obj.optJSONArray("group_names")
        if (array != null) {
            for (i in 0 until array.length()) {
                val name = array.optString(i).trim()
                if (name.isNotBlank()) out.add(name)
            }
            return out
        }
        val raw = obj.optString("group_names")
        if (raw.isBlank() || raw == "null") return emptyList()
        for (part in raw.split(',')) {
            val name = part.trim()
            if (name.isNotBlank()) out.add(name)
        }
        return out
    }

    private fun parseDetail(obj: JSONObject): UserDetail = UserDetail(
        username = obj.optString("username"),
        displayName = obj.optString("display_name").ifBlank { obj.optString("username") },
        role = obj.optString("role").ifBlank { "user" },
        permissionStates = statesOf(obj, "permissionStates"),
        groupStates = statesOf(obj, "group_permission_states"),
        effectiveStates = statesOf(obj, "effective_permission_states"),
        groups = parseGroups(obj.optJSONArray("groups")),
        avatar = obj.optString("avatar").takeIf { it.isNotBlank() },
        email = obj.optString("email").takeIf { it.isNotBlank() },
        createdAt = obj.optString("created_at"),
        lastLoginAt = obj.optString("last_login_at").takeIf { it.isNotBlank() },
        lastSeenAt = obj.optString("last_seen_at").takeIf { it.isNotBlank() }
    )

    private fun parseGroups(array: JSONArray?): List<GroupRef> {
        if (array == null) return emptyList()
        val out = ArrayList<GroupRef>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            out.add(
                GroupRef(
                    id = item.optLong("id", 0L),
                    name = item.optString("name"),
                    label = item.optString("label"),
                    permissionStates = statesOf(item)
                )
            )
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

    /**
     * Four-state map. The legacy flat `permissions` list is only consulted for
     * the direct `permissionStates` map ("listed = allow"); group and effective
     * maps must not inherit the direct list when the server omits a key.
     */
    private fun statesOf(
        obj: JSONObject,
        key: String = "permissionStates"
    ): Map<String, Int> {
        val out = LinkedHashMap<String, Int>()
        val states = obj.optJSONObject(key)
        if (states != null) {
            val keys = states.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                val value = states.optInt(id, 3)
                out[id] = if (value in 1..4) value else 3
            }
        }
        if (key == "permissionStates") {
            val legacy = obj.optJSONArray("permissions")
            if (legacy != null) {
                for (i in 0 until legacy.length()) {
                    val id = legacy.optString(i)
                    if (id.isNotBlank() && !out.containsKey(id)) out[id] = 1
                }
            }
        }
        return out
    }

    private fun statesJson(states: Map<String, Int>): JSONObject =
        JSONObject().apply {
            states.forEach { (id, state) -> if (state in 1..4) put(id, state) }
        }

    /* ── plumbing ─────────────────────────────────────────────────────── */

    private fun unit(response: AdminApi.HttpResult): Result<Unit> =
        if (response.isSuccess) Result.Ok(Unit) else failure(response)

    private fun failure(response: AdminApi.HttpResult): Result<Nothing> = when {
        response.status == HttpURLConnection.HTTP_UNAUTHORIZED -> Result.Unauthorized
        response.status == HttpURLConnection.HTTP_FORBIDDEN -> Result.Forbidden
        else -> Result.Failed(
            response.status,
            response.body?.optJSONObject("error")?.optString("message")
                ?.takeIf { it.isNotBlank() }
                ?: response.body?.optString("error")?.takeIf { it.isNotBlank() }
        )
    }

    private fun encode(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private val AdminApi.HttpResult.isSuccess: Boolean
        get() = status in 200..299
}
