package org.sparkorg.sparkmanage.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * The three content kinds exposed by the v2 management API.
 *
 * [permission] is the account grant that allows this kind to be edited. An
 * administrator (`role == "admin"`) implicitly holds every grant.
 */
internal enum class ContentKind(
    val apiName: String,
    val permission: String,
    val viewPermission: String,
    val createPermission: String,
    val updatePermission: String,
    val deletePermission: String
) {
    NEWS("news", "news.edit", "news.view", "news.create", "news.update", "news.delete"),
    CONTACT(
        "contact", "contact.edit",
        "contact.view", "contact.create", "contact.update", "contact.delete"
    ),
    PLATFORM(
        "platform", "platform.edit",
        "platform.view", "platform.create", "platform.update", "platform.delete"
    );

    companion object {
        fun fromApiName(value: String?): ContentKind? =
            values().firstOrNull { it.apiName == value }
    }
}

/** Languages advertised by `/api/v2/site.json`. */
internal data class AdminSiteConfig(
    val languages: List<String>,
    val defaultLanguage: String
) {
    /**
     * Language used for the management list.
     *
     * The app currently speaks en/zh, but the site may advertise more (or
     * different) languages. Prefer the app language when the site has it,
     * otherwise fall back to the site's declared default. Never hardcode a
     * language pair here.
     */
    fun displayLanguage(appLanguage: String): String =
        if (languages.contains(appLanguage)) appLanguage else defaultLanguage
}

/** One row of a management list. `active` is only defined for news. */
internal data class AdminSummary(
    val slug: String,
    val title: String,
    val priority: Int,
    val active: Boolean?,
    val updatedAt: String = "",
    val updatedBy: String = "",
    val userLink: String = ""
)

/** One page of the admin content list (`/api/v2/admin/content/{kind}.json`). */
internal data class AdminContentPage(
    val entries: List<AdminSummary>,
    val total: Int,
    val hasMore: Boolean,
    val homePicks: List<String> = emptyList()
)

/** Result of loading the raw editable payload of one entry. */
internal sealed class AdminRawResult {

    /**
     * The raw payload to edit. [complete] is false when history was not
     * available and the payload was merged from the public per-language
     * details; that merge can lose fields the public API does not expose.
     */
    data class Ok(val data: JSONObject, val complete: Boolean) : AdminRawResult()

    /** The session/token is no longer accepted. */
    object Unauthorized : AdminRawResult()

    /** The payload could not be obtained; [status] is 0 for network failures. */
    data class Failed(val status: Int, val message: String?) : AdminRawResult()
}

/** Outcome of a content save/delete call. */
internal data class AdminOpResult(
    val ok: Boolean,
    val status: Int,
    val message: String? = null,
    val op: String? = null
)

/** Raw JSON response used by the reserved user-management endpoints. */
internal data class AdminResponse(val status: Int, val body: JSONObject?) {
    val isSuccess: Boolean get() = status in 200..299
    val errorMessage: String? get() = body?.optJSONObject("error")?.optString("message")
}

/**
 * Blocking client for the v2 management API.
 *
 * Reads (site languages, content index) are public. Mutations and the raw
 * payload come from `/api/v2/history.json`; they authenticate with the stored
 * `home` session, which is either a `spark_...` personal token (Bearer) or a
 * legacy session cookie. All methods block and must run off the main thread.
 *
 * The user-management calls at the bottom are intentionally unused by the UI
 * for now (the MVP postpones that tab), but the transport is kept here so the
 * feature can be added without touching the API layer.
 */
internal object AdminApi {

    private const val TAG = "AdminApi"

    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 15_000

    /** Cookie name set by `Auth::start()` on the PHP side. */
    private const val SESSION_COOKIE = "spark_admin"

    /* ── public reads ─────────────────────────────────────────────────── */

    /** Loads the site language configuration. Returns null on failure. */
    fun loadSite(context: Context): AdminSiteConfig? {
        // Shared with the content layer so admin and news agree on languages.
        // Forced so a language added on the server shows up without a restart;
        // a failed refresh falls back to the cached copy.
        return SiteConfigRepository.load(context, force = true)
    }

    /**
     * Loads the index rows of [kind] in [language].
     *
     * Uses the public paginated collection endpoint through [SiteApi], so the
     * list shows exactly what the site serves, including inactive news (the v2
     * index includes them). Returns null when any page fails.
     */
    fun loadIndex(context: Context, kind: ContentKind, language: String): List<AdminSummary>? {
        val path = "/api/v2/$language/${kind.apiName}.json"
        val json = SiteApi.getCollection(context, path) ?: return null
        val items = json.optJSONArray("items") ?: return emptyList()
        val result = ArrayList<AdminSummary>(items.length())
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val slug = item.optString("slug")
            if (slug.isBlank()) continue
            val title = when (kind) {
                ContentKind.NEWS -> item.optString("title")
                else -> item.optString("name").ifBlank { item.optString("title") }
            }
            result.add(
                AdminSummary(
                    slug = slug,
                    title = title,
                    priority = item.optInt("priority", 999),
                    active = if (kind == ContentKind.NEWS && item.has("active")) {
                        item.optBoolean("active", true)
                    } else {
                        null
                    }
                )
            )
        }
        return result
    }

    /**
     * Loads one page from the admin content list (`GET
     * /api/v2/admin/content/{kind}.json`, needs `{kind}.view`). Returns null
     * when the endpoint is unavailable (older server or no view grant) so the
     * caller can fall back to [loadIndex].
     */
    fun loadContentPage(
        context: Context,
        kind: ContentKind,
        query: String = "",
        active: String = "",
        limit: Int = PAGE_SIZE,
        offset: Int = 0
    ): AdminContentPage? {
        val credential = credential(context) ?: return null
        val params = buildString {
            append("limit=").append(limit).append("&offset=").append(offset)
            if (query.isNotBlank()) append("&q=").append(encode(query))
            if (active.isNotBlank()) append("&active=").append(encode(active))
        }
        val response = get(
            baseUrl(context),
            "/api/v2/admin/content/${kind.apiName}.json?$params",
            credential
        )
        if (response.status !in 200..299) return null
        val body = response.body ?: return null
        val array = body.optJSONArray("entries") ?: return null
        val entries = ArrayList<AdminSummary>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val slug = item.optString("slug")
            if (slug.isBlank()) continue
            entries.add(
                AdminSummary(
                    slug = slug,
                    title = item.optString("label").ifBlank { slug },
                    priority = item.optInt("priority", 999),
                    active = if (kind == ContentKind.NEWS && item.has("active")) {
                        item.optBoolean("active", true)
                    } else {
                        null
                    },
                    updatedAt = item.optString("updated_at"),
                    updatedBy = item.optString("updated_by"),
                    userLink = item.optString("userLink")
                )
            )
        }
        val picks = ArrayList<String>()
        body.optJSONArray("homePicks")?.let { picksArray ->
            for (i in 0 until picksArray.length()) {
                when (val value = picksArray.opt(i)) {
                    is JSONObject -> {
                        val slug = value.optString("slug")
                        if (slug.isNotBlank()) picks.add(slug)
                    }
                    is String -> if (value.isNotBlank()) picks.add(value)
                }
            }
        }
        return AdminContentPage(
            entries = entries,
            total = body.optInt("total", entries.size),
            hasMore = body.optBoolean("hasMore", false),
            homePicks = picks
        )
    }

    const val PAGE_SIZE = 20

    /* ── raw editable payload ─────────────────────────────────────────── */

    /**
     * Loads the raw data used to edit [slug].
     *
     * The v2 detail is flattened per language, so it is NOT safe to rebuild a
     * payload from it: contact.userId, unknown extra fields and language keys
     * outside the current site list would be lost. The authoritative source is
     * the newest history op with a payload.
     *
     * When history is unavailable (for example an editor without
     * `history.revert`), the public details of every configured language are
     * merged and [AdminRawResult.Ok.complete] is false so the UI can warn.
     */
    fun loadRaw(
        context: Context,
        kind: ContentKind,
        slug: String,
        languages: List<String>
    ): AdminRawResult {
        val credential = credential(context) ?: return AdminRawResult.Unauthorized
        val base = baseUrl(context)

        val historyPath = "/api/v2/history.json?entity=${encode(kind.apiName)}&slug=${encode(slug)}"
        val history = get(base, historyPath, credential)
        if (history.status == HttpURLConnection.HTTP_UNAUTHORIZED) {
            return AdminRawResult.Unauthorized
        }
        if (history.status == HttpURLConnection.HTTP_OK) {
            val ops = history.body?.optJSONArray("ops")
            if (ops != null) {
                for (i in 0 until ops.length()) {
                    val op = ops.optJSONObject(i) ?: continue
                    val payload = op.optJSONObject("payload") ?: continue
                    AppLog.d(TAG, "Loaded raw payload from history for ${kind.apiName}/$slug")
                    return AdminRawResult.Ok(JSONObject(payload.toString()), complete = true)
                }
            }
        }

        AppLog.w(TAG, "History unavailable for ${kind.apiName}/$slug; merging public details")
        return mergePublicDetails(context, kind, slug, languages, credential)
    }

    /**
     * Fallback used when history cannot provide the raw payload.
     *
     * Every language is fetched separately; i18n fields become a map and
     * scalar/array fields are taken from the first successful response. This is
     * lossy by design and the caller must warn the user.
     */
    private fun mergePublicDetails(
        context: Context,
        kind: ContentKind,
        slug: String,
        languages: List<String>,
        credential: Credential
    ): AdminRawResult {
        val base = baseUrl(context)
        val perLanguage = LinkedHashMap<String, JSONObject>()
        var lastStatus = 0
        var lastMessage: String? = null
        for (language in languages) {
            val path = "/api/v2/$language/${kind.apiName}/${encode(slug)}.json"
            val response = get(base, path, credential)
            lastStatus = response.status
            lastMessage = errorMessage(response.body)
            val body = response.body
            if (response.status == HttpURLConnection.HTTP_OK && body != null) {
                perLanguage[language] = body
            }
        }
        val first = perLanguage.values.firstOrNull()
            ?: return AdminRawResult.Failed(lastStatus, lastMessage)

        val merged = when (kind) {
            ContentKind.NEWS -> mergeNews(first, perLanguage)
            ContentKind.CONTACT -> mergeContact(first, perLanguage)
            ContentKind.PLATFORM -> mergePlatform(first, perLanguage)
        }
        return AdminRawResult.Ok(merged, complete = false)
    }

    private fun mergeNews(
        first: JSONObject,
        perLanguage: Map<String, JSONObject>
    ): JSONObject {
        val merged = JSONObject()
        merged.put("title", languageMap(perLanguage, "title"))
        merged.put("desc", languageMap(perLanguage, "desc"))
        merged.put("priority", first.optInt("priority", 999))
        merged.put("active", first.optBoolean("active", true))
        first.optJSONObject("date")?.let {
            merged.put("date", JSONObject(it.toString()))
        }
        val placeDesc = JSONObject()
        for ((language, item) in perLanguage) {
            val desc = item.optJSONObject("place")?.optString("desc").orEmpty()
            if (desc.isNotBlank()) placeDesc.put(language, desc)
        }
        val geo = first.optJSONObject("place")?.optString("geo").orEmpty()
        if (placeDesc.length() > 0 || geo.isNotBlank()) {
            merged.put(
                "place",
                JSONObject().apply {
                    if (placeDesc.length() > 0) put("desc", placeDesc)
                    if (geo.isNotBlank()) put("geo", geo)
                }
            )
        }
        merged.put("images", copyArray(first.optJSONArray("images")))
        return merged
    }

    private fun mergeContact(
        first: JSONObject,
        perLanguage: Map<String, JSONObject>
    ): JSONObject {
        val merged = JSONObject()
        merged.put("name", first.optString("name"))
        merged.put("title", languageMap(perLanguage, "title"))
        merged.put("priority", first.optInt("priority", 999))
        for (key in listOf(
            "tel", "email", "homepage", "telExtra", "emailExtra", "social", "homepageExtra"
        )) {
            merged.put(key, copyArray(first.optJSONArray(key)))
        }
        merged.put("pgpFingerprint", first.optString("pgpFingerprint"))
        merged.put("pgpKey", first.optString("pgpKey"))
        return merged
    }

    private fun mergePlatform(
        first: JSONObject,
        perLanguage: Map<String, JSONObject>
    ): JSONObject {
        val merged = JSONObject()
        merged.put("name", languageMap(perLanguage, "name"))
        merged.put("desc", languageMap(perLanguage, "desc"))
        merged.put("button", languageMap(perLanguage, "button"))
        merged.put("url", first.optString("url"))
        merged.put("priority", first.optInt("priority", 999))
        return merged
    }

    private fun languageMap(
        perLanguage: Map<String, JSONObject>,
        key: String
    ): JSONObject {
        val map = JSONObject()
        for ((language, item) in perLanguage) {
            val value = item.optString(key)
            if (value.isNotBlank()) map.put(language, value)
        }
        return map
    }

    private fun copyArray(array: JSONArray?): JSONArray =
        if (array == null) JSONArray() else JSONArray(array.toString())

    /* ── mutations ────────────────────────────────────────────────────── */

    /**
     * Creates or updates [slug] with the complete [data] payload.
     *
     * `data` must be the raw payload including every field the editor does not
     * display; the server stores it as-is.
     */
    fun save(
        context: Context,
        kind: ContentKind,
        slug: String,
        data: JSONObject
    ): AdminOpResult {
        val credential = credential(context) ?: return AdminOpResult(
            ok = false,
            status = HttpURLConnection.HTTP_UNAUTHORIZED,
            message = null
        )
        val body = JSONObject().apply {
            put("slug", slug)
            put("data", data)
        }
        val response = post(
            baseUrl(context),
            "/api/v2/${kind.apiName}/save",
            body,
            credential
        )
        return AdminOpResult(
            ok = response.status in 200..299,
            status = response.status,
            message = errorMessage(response.body),
            op = if (response.status in 200..299) response.body?.optString("op") else null
        )
    }

    /** Deletes [slug]; history is kept by the server. */
    fun delete(context: Context, kind: ContentKind, slug: String): AdminOpResult {
        val credential = credential(context) ?: return AdminOpResult(
            ok = false,
            status = HttpURLConnection.HTTP_UNAUTHORIZED,
            message = null
        )
        val response = post(
            baseUrl(context),
            "/api/v2/${kind.apiName}/${encode(slug)}/delete",
            JSONObject(),
            credential
        )
        return AdminOpResult(
            ok = response.status in 200..299,
            status = response.status,
            message = errorMessage(response.body),
            op = if (response.status in 200..299) response.body?.optString("op") else null
        )
    }

    /* ── home-page picks ─────────────────────────────────────────────── */

    /**
     * Loads `/api/v2/home-news.json` with the stored credential.
     *
     * A signed-in editor gets `candidates` in addition to the public picks, so
     * the picker can offer the remaining entries. [query] filters candidates on
     * the server (ignored for anonymous callers).
     */
    fun loadHomeNews(context: Context, query: String? = null): AdminResponse {
        val credential = credential(context)
            ?: return AdminResponse(HttpURLConnection.HTTP_UNAUTHORIZED, null)
        val suffix = if (query.isNullOrBlank()) "" else "?q=${encode(query)}"
        val response = get(baseUrl(context), "/api/v2/home-news.json$suffix", credential)
        return AdminResponse(response.status, response.body)
    }

    /**
     * Slugs in home-pick order, or an empty list when the picks cannot be
     * loaded. Used to group the news management list into pinned / enabled /
     * disabled; a failure must not break the list itself.
     */
    fun loadHomePicks(context: Context): List<String> {
        val response = loadHomeNews(context)
        if (!response.isSuccess) return emptyList()
        val body = response.body ?: return emptyList()
        return NewsRepository.parseHomeNews(body).picks
    }

    /** Adds [slug] to the home picks. 409 when already present or full. */
    fun addHomeNews(context: Context, slug: String): AdminResponse =
        postAuth(
            "/api/v2/home-news/add",
            JSONObject().put("slug", slug),
            context
        )

    /** Removes [slug] from the home picks; idempotent (`changed: false`). */
    fun removeHomeNews(context: Context, slug: String): AdminResponse =
        postAuth(
            "/api/v2/home-news/remove",
            JSONObject().put("slug", slug),
            context
        )

    /**
     * Submits the complete pick order. The server rejects (409) an array that
     * is not a permutation of the current picks, so the caller must refresh
     * and retry when that happens.
     */
    fun reorderHomeNews(context: Context, picks: List<String>): AdminResponse =
        postAuth(
            "/api/v2/home-news/reorder",
            JSONObject().put("picks", JSONArray(picks)),
            context
        )

    /* ── HTTP plumbing ────────────────────────────────────────────────── */

    /**
     * Credentials derived from the stored `home` session.
     *
     * A personal token goes through Bearer authentication so its live
     * permissions apply; anything else is the legacy session cookie.
     */
    internal data class Credential(val bearer: String?, val cookie: String?)

    internal data class HttpResult(val status: Int, val body: JSONObject?)

    internal fun credential(context: Context): Credential? {
        val stored = SessionStore.getToken(context, "home") ?: return null
        if (stored.isBlank()) return null
        val personal = SiteWebLogin.PersonalToken.decode(stored)
        return if (personal != null) {
            Credential(bearer = personal.token, cookie = null)
        } else {
            Credential(bearer = null, cookie = stored)
        }
    }

    private fun getAuth(path: String, context: Context): AdminResponse {
        val credential = credential(context)
            ?: return AdminResponse(HttpURLConnection.HTTP_UNAUTHORIZED, null)
        val response = get(baseUrl(context), path, credential)
        return AdminResponse(response.status, response.body)
    }

    private fun postAuth(path: String, payload: JSONObject, context: Context): AdminResponse {
        val credential = credential(context)
            ?: return AdminResponse(HttpURLConnection.HTTP_UNAUTHORIZED, null)
        val response = post(baseUrl(context), path, payload, credential)
        return AdminResponse(response.status, response.body)
    }

    internal fun get(base: String, path: String, credential: Credential): HttpResult {
        var connection: HttpURLConnection? = null
        return try {
            val active = (URL(base + path).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
                applyCredential(credential)
            }
            connection = active
            read(active)
        } catch (e: Exception) {
            AppLog.w(TAG, "GET failed: $path", e)
            HttpResult(0, null)
        } finally {
            connection?.disconnect()
        }
    }

    internal fun post(
        base: String,
        path: String,
        payload: JSONObject,
        credential: Credential
    ): HttpResult {
        var connection: HttpURLConnection? = null
        return try {
            val active = (URL(base + path).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                doOutput = true
                // A redirect is not a successful API answer; surface the status.
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                applyCredential(credential)
            }
            connection = active
            active.outputStream.use {
                it.write(payload.toString().toByteArray(Charsets.UTF_8))
            }
            read(active)
        } catch (e: Exception) {
            AppLog.w(TAG, "POST failed: $path", e)
            HttpResult(0, null)
        } finally {
            connection?.disconnect()
        }
    }

    private fun HttpURLConnection.applyCredential(credential: Credential) {
        if (!credential.cookie.isNullOrBlank()) {
            setRequestProperty("Cookie", "$SESSION_COOKIE=${credential.cookie}")
        }
        if (!credential.bearer.isNullOrBlank()) {
            setRequestProperty("Authorization", "Bearer ${credential.bearer}")
        }
    }

    private fun read(connection: HttpURLConnection): HttpResult {
        val status = connection.responseCode
        val stream = if (status in 200..299) connection.inputStream else connection.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        val body = try {
            if (text.isBlank()) null else JSONObject(text)
        } catch (e: Exception) {
            // Delete / revoke endpoints may answer an empty body.
            null
        }
        return HttpResult(status, body)
    }

    private fun errorMessage(body: JSONObject?): String? {
        val error = body?.optJSONObject("error") ?: return null
        val message = error.optString("message")
        return message.takeIf { it.isNotBlank() }
    }

    /** The site may be reached through a custom or auto-synced home address. */
    internal fun baseUrl(context: Context): String =
        HomeUrlRepository.getHomeUrl(context).trimEnd('/')

    private fun encode(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}
