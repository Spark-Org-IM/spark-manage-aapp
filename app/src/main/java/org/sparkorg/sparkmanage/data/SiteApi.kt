package org.sparkorg.sparkmanage.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Shared helpers for the site's **v2** JSON API (news / contact).
 *
 * Endpoints are rooted at the configured home URL (custom, auto-synced or the
 * built-in default) and use the language segment mandated by the API contract
 * (zh-cn / en-us):
 *
 *   list: /api/v2/{lang}/{kind}.json
 *   item: /api/v2/{lang}/{kind}/{slug}.json
 *
 * v2 paginates by default (20 rows), so [getCollection] requests the largest
 * page and follows `hasMore` to return the whole collection.
 */
internal object SiteApi {

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 10_000

    /** Maximum rows the v2 API allows in one page. */
    private const val PAGE_SIZE = 100

    /** Safety caps: a broken `hasMore` must never loop forever. */
    private const val MAX_PAGES = 50
    private const val MAX_ITEMS = 5_000

    const val LANG_ZH = "zh-cn"
    const val LANG_EN = "en-us"

    /** Maps the stored app language to an API language segment. */
    fun apiLanguage(context: Context): String {
        return when (SettingsRepository.getAppLanguage(context)) {
            SettingsRepository.LANGUAGE_EN -> LANG_EN
            SettingsRepository.LANGUAGE_ZH -> LANG_ZH
            else -> if (isSystemChinese()) LANG_ZH else LANG_EN
        }
    }

    /**
     * Language segment used for content requests, validated against the site's
     * own language list (see [SiteConfigRepository]). Never hardcodes the pair
     * as the only possibility.
     */
    fun contentLanguage(context: Context): String =
        SiteConfigRepository.contentLanguage(context)

    private fun isSystemChinese(): Boolean {
        val locale = java.util.Locale.getDefault()
        return locale.language.equals("zh", ignoreCase = true)
    }

    /** Builds an absolute API URL for the given path, e.g. "/api/v2/zh-cn/news.json". */
    fun buildUrl(context: Context, path: String): String =
        HomeUrlRepository.getHomeUrl(context).trimEnd('/') + path

    /**
     * Fetches every page of a v2 collection and returns one object with a
     * merged `items` array.
     *
     * Returns null when any page fails, so callers keep their previous cache
     * instead of caching a silently truncated list.
     */
    fun getCollection(context: Context, path: String): JSONObject? {
        val url = buildUrl(context, path)
        val merged = JSONObject()
        val all = JSONArray()
        var offset = 0
        var pages = 0

        while (pages < MAX_PAGES && all.length() < MAX_ITEMS) {
            val separator = if (url.contains('?')) '&' else '?'
            val page = getJson("$url${separator}limit=$PAGE_SIZE&offset=$offset")
                ?: return null
            val items = page.optJSONArray("items") ?: break
            for (i in 0 until items.length()) {
                all.put(items.get(i))
            }
            if (!page.optBoolean("hasMore", false) || items.length() == 0) {
                break
            }
            offset += items.length()
            pages++
        }

        merged.put("items", all)
        return merged
    }

    /**
     * Resolves a site-relative path (e.g. "/zh-cn/page/news.html#news-x") against
     * the configured home URL. Absolute URLs are returned unchanged.
     */
    fun toAbsoluteUrl(context: Context, pathOrUrl: String): String {
        if (pathOrUrl.startsWith("http://") || pathOrUrl.startsWith("https://")) {
            return pathOrUrl
        }
        val base = HomeUrlRepository.getHomeUrl(context).trimEnd('/')
        return if (pathOrUrl.startsWith("/")) base + pathOrUrl else "$base/$pathOrUrl"
    }

    /**
     * Performs a blocking GET request and returns the parsed JSON object,
     * or null when the request fails or the response is not valid JSON.
     *
     * Must run off the main thread.
     */
    fun getJson(url: String): JSONObject? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/json")
            }

            val responseCode = connection.responseCode
            if (responseCode != HttpURLConnection.HTTP_OK) {
                AppLog.w("SiteApi", "Unexpected HTTP $responseCode from $url")
                return null
            }

            val body = connection.inputStream.bufferedReader().use { it.readText() }
            JSONObject(body)
        } catch (e: Exception) {
            AppLog.w("SiteApi", "Failed to fetch $url", e)
            null
        } finally {
            connection?.disconnect()
        }
    }
}
