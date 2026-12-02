package org.sparkorg.sparkmanage.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Client for the user-group (permission bundle) API added in site 0.7.0.
 *
 *   list:   GET  /api/v2/groups.json            → {groups, permissions}
 *   one:    GET  /api/v2/groups/{id}.json       → {group, permissions}
 *   create: POST /api/v2/groups/create
 *   save:   POST /api/v2/groups/{id}/save       (label/description/permissions)
 *   delete: POST /api/v2/groups/{id}/delete
 *   member: POST /api/v2/groups/{id}/members/add|remove  {username}
 *
 * Reading needs `users.manage`; writes are admin-only. Every call carries the
 * stored home-site credential (personal token as Bearer, or a legacy cookie),
 * and every method blocks, so call it off the main thread.
 */
internal object GroupApi {

    private const val TAG = "GroupApi"

    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 15_000
    private const val SESSION_COOKIE = "spark_admin"
    private const val ACCOUNT_HOME = "home"

    /** A member of a group, as returned inside one group's details. */
    data class Member(
        val username: String,
        val displayName: String,
        val role: String
    )

    /** One permission bundle. [members] is null in the list endpoint. */
    data class Group(
        val id: Long,
        val name: String,
        val label: String,
        val description: String,
        val permissions: List<String>,
        val memberCount: Int,
        val members: List<Member>?
    ) {
        /** Label when set, otherwise the technical name. */
        val displayName: String get() = label.ifBlank { name }
    }

    /** The whole list plus the grant vocabulary used by the checkboxes. */
    data class Page(
        val groups: List<Group>,
        /** grant id → human label, e.g. `news.edit` → `新闻 增/改/删`. */
        val permissions: Map<String, String>
    )

    /** One group plus the grant vocabulary, from the per-group endpoint. */
    data class Detail(
        val group: Group,
        val permissions: Map<String, String>
    )

    sealed class Result<out T> {
        data class Ok<T>(val value: T) : Result<T>()
        object Unauthorized : Result<Nothing>()
        object Forbidden : Result<Nothing>()
        data class Failed(val status: Int, val message: String?) : Result<Nothing>()
    }

    fun list(context: Context): Result<Page> {
        val credential = credential(context) ?: return Result.Unauthorized
        val response = request(context, "GET", "/api/v2/groups.json", null, credential)
        if (!response.isSuccess) return failure(response)
        val body = response.body ?: return Result.Failed(response.status, null)
        val array = body.optJSONArray("groups") ?: JSONArray()
        val groups = ArrayList<Group>(array.length())
        for (i in 0 until array.length()) {
            array.optJSONObject(i)?.let { groups.add(parseGroup(it)) }
        }
        return Result.Ok(Page(groups, parsePermissions(body.optJSONObject("permissions"))))
    }

    fun get(context: Context, id: Long): Result<Detail> {
        val credential = credential(context) ?: return Result.Unauthorized
        val response = request(context, "GET", "/api/v2/groups/$id.json", null, credential)
        if (!response.isSuccess) return failure(response)
        val body = response.body ?: return Result.Failed(response.status, null)
        val group = body.optJSONObject("group")
            ?: return Result.Failed(response.status, null)
        return Result.Ok(
            Detail(parseGroup(group), parsePermissions(body.optJSONObject("permissions")))
        )
    }

    fun create(
        context: Context,
        name: String,
        label: String,
        description: String,
        permissions: List<String>
    ): Result<Group> {
        val credential = credential(context) ?: return Result.Unauthorized
        val payload = JSONObject().apply {
            put("name", name)
            put("label", label)
            put("description", description)
            put("permissions", JSONArray(permissions))
        }
        return groupResponse(
            request(context, "POST", "/api/v2/groups/create", payload, credential)
        )
    }

    fun save(
        context: Context,
        id: Long,
        label: String,
        description: String,
        permissions: List<String>
    ): Result<Group> {
        val credential = credential(context) ?: return Result.Unauthorized
        val payload = JSONObject().apply {
            put("label", label)
            put("description", description)
            put("permissions", JSONArray(permissions))
        }
        return groupResponse(
            request(context, "POST", "/api/v2/groups/$id/save", payload, credential)
        )
    }

    fun delete(context: Context, id: Long): Result<Unit> {
        val credential = credential(context) ?: return Result.Unauthorized
        val response = request(
            context, "POST", "/api/v2/groups/$id/delete", JSONObject(), credential
        )
        return if (response.isSuccess) Result.Ok(Unit) else failure(response)
    }

    fun addMember(context: Context, id: Long, username: String): Result<Group> =
        memberCall(context, id, "add", username)

    fun removeMember(context: Context, id: Long, username: String): Result<Group> =
        memberCall(context, id, "remove", username)

    /* ── plumbing ─────────────────────────────────────────────────────── */

    private fun memberCall(
        context: Context,
        id: Long,
        action: String,
        username: String
    ): Result<Group> {
        val credential = credential(context) ?: return Result.Unauthorized
        val payload = JSONObject().put("username", username)
        return groupResponse(
            request(
                context, "POST", "/api/v2/groups/$id/members/$action", payload, credential
            )
        )
    }

    private fun groupResponse(response: HttpResponse): Result<Group> {
        if (!response.isSuccess) return failure(response)
        val group = response.body?.optJSONObject("group")
            ?: return Result.Failed(response.status, null)
        return Result.Ok(parseGroup(group))
    }

    private fun parseGroup(json: JSONObject): Group {
        val permissionArray = json.optJSONArray("permissions")
        val permissions = ArrayList<String>()
        if (permissionArray != null) {
            for (i in 0 until permissionArray.length()) {
                permissionArray.optString(i).takeIf { it.isNotBlank() }?.let {
                    permissions.add(it)
                }
            }
        }
        val memberArray = json.optJSONArray("members")
        val members = memberArray?.let { array ->
            val list = ArrayList<Member>(array.length())
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                list.add(
                    Member(
                        username = item.optString("username"),
                        displayName = item.optString("display_name")
                            .ifBlank { item.optString("username") },
                        role = item.optString("role")
                    )
                )
            }
            list
        }
        return Group(
            id = json.optLong("id", 0L),
            name = json.optString("name"),
            label = json.optString("label"),
            description = json.optString("description"),
            permissions = permissions,
            memberCount = json.optInt("memberCount", members?.size ?: 0),
            members = members
        )
    }

    /** The grant map is `{id: label}`; missing/odd values are skipped. */
    private fun parsePermissions(json: JSONObject?): Map<String, String> {
        if (json == null) return emptyMap()
        val result = LinkedHashMap<String, String>()
        val keys = json.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val label = json.optString(key)
            result[key] = label.ifBlank { key }
        }
        return result
    }

    private data class Credential(val bearer: String?, val cookie: String?)

    private data class HttpResponse(val status: Int, val body: JSONObject?) {
        val isSuccess: Boolean get() = status in 200..299
        val errorMessage: String?
            get() = body?.optJSONObject("error")?.optString("message")
                ?.takeIf { it.isNotBlank() }
    }

    private fun credential(context: Context): Credential? {
        val stored = SessionStore.getToken(context, ACCOUNT_HOME) ?: return null
        if (stored.isBlank()) return null
        val personal = SiteWebLogin.PersonalToken.decode(stored)
        return if (personal != null) {
            Credential(bearer = personal.token, cookie = null)
        } else {
            Credential(bearer = null, cookie = stored)
        }
    }

    private fun failure(response: HttpResponse): Result<Nothing> = when {
        response.status == HttpURLConnection.HTTP_UNAUTHORIZED -> Result.Unauthorized
        response.status == HttpURLConnection.HTTP_FORBIDDEN -> Result.Forbidden
        else -> Result.Failed(response.status, response.errorMessage)
    }

    private fun request(
        context: Context,
        method: String,
        path: String,
        payload: JSONObject?,
        credential: Credential
    ): HttpResponse {
        val base = HomeUrlRepository.getHomeUrl(context).trimEnd('/')
        var connection: HttpURLConnection? = null
        return try {
            val active = (URL(base + path).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
                credential.cookie?.takeIf { it.isNotBlank() }?.let {
                    setRequestProperty("Cookie", "$SESSION_COOKIE=$it")
                }
                credential.bearer?.takeIf { it.isNotBlank() }?.let {
                    setRequestProperty("Authorization", "Bearer $it")
                }
                if (payload != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
            }
            connection = active
            if (payload != null) {
                active.outputStream.use {
                    it.write(payload.toString().toByteArray(Charsets.UTF_8))
                }
            }
            val status = active.responseCode
            val stream = if (status in 200..299) active.inputStream else active.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val body = try {
                if (text.isBlank()) null else JSONObject(text)
            } catch (e: Exception) {
                null
            }
            HttpResponse(status, body)
        } catch (e: Exception) {
            AppLog.w(TAG, "$method $path failed", e)
            HttpResponse(0, null)
        } finally {
            connection?.disconnect()
        }
    }
}
