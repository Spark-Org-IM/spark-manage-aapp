package org.sparkorg.sparkmanage.data

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Persistent JSON cache for API responses, keyed by language and a logical name.
 *
 * Every entry is stored as `{"payload": "...", "expireAt": <epoch millis>}`.
 * The expiry follows the news date accuracy so a `day`-precise item lives for a
 * day, an `hour`-precise one for an hour, and so on.
 *
 * A cached entry is considered fresh only while `now < expireAt`; the TTL is
 * derived from the payload's own date accuracy (see [ttlFor]). Callers read the
 * cache first so the UI renders instantly, then refresh over the network and
 * overwrite the entry; [NewsRepository] and [ContactRepository] own that flow.
 */
internal object ContentCache {

    private const val TAG = "ContentCache"

    /** Directory name under the app cache dir. */
    private const val CACHE_DIR = "api"

    /** Fallback lifetime when the payload carries no usable date. */
    private const val DEFAULT_TTL_MS = 60L * 60L * 1000L

    private const val TTL_HOUR_MS = 60L * 60L * 1000L
    private const val TTL_MINUTE_MS = 60L * 1000L
    private const val TTL_DAY_MS = 24L * 60L * 60L * 1000L
    private const val TTL_MONTH_MS = 30L * TTL_DAY_MS
    private const val TTL_YEAR_MS = 365L * TTL_DAY_MS

    /** Parses "yyyy-MM-dd HH:mm:ss"; accepts a bare date as well. */
    private val DATE_FORMAT = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    /** Logical cache keys, one per API endpoint shape. */
    const val KEY_NEWS_LIST = "news_list"
    const val KEY_CONTACT_LIST = "contact_list"
    const val KEY_NEWS_ITEM = "news_item_"
    const val KEY_CONTACT_ITEM = "contact_item_"

    /** Home-page pinned news; changes more often than the list itself. */
    const val KEY_HOME_NEWS = "home_news"

    /** `/api/v2/site.json` (language list + default). */
    const val KEY_SITE_CONFIG = "site_config"

    /** List endpoints carry no date, so their TTL is passed explicitly. */
    const val TTL_NEWS_LIST_MS = 20L * 60L * 1000L
    const val TTL_HOME_NEWS_MS = 5L * 60L * 1000L
    const val TTL_SITE_CONFIG_MS = 24L * 60L * 60L * 1000L

    /**
     * Returns the cached JSON for [key] when it exists and has not expired,
     * or null when there is no cache or the entry is stale.
     */
    fun load(context: Context, key: String): JSONObject? {
        val file = fileFor(context, key)
        if (!file.exists()) return null
        return try {
            val wrapper = JSONObject(file.readText())
            val expireAt = wrapper.optLong("expireAt", 0L)
            if (System.currentTimeMillis() >= expireAt) {
                // The TTL is the freshness window: once it lapses the entry is
                // dropped (the requirement asks for deletion, not just ignoring).
                AppLog.d(TAG, "Cache expired for $key")
                remove(context, key)
                null
            } else {
                JSONObject(wrapper.optString("payload"))
            }
        } catch (e: Exception) {
            AppLog.w(TAG, "Failed to read cache for $key", e)
            null
        }
    }

    /**
     * Stores [payload] under [key], computing the lifetime from the payload's
     * own `date` object when present.
     *
     * [ttlMs] overrides that derivation for payloads without a date (lists,
     * home-news picks, site config).
     */
    fun put(context: Context, key: String, payload: JSONObject, ttlMs: Long? = null) {
        try {
            val wrapper = JSONObject().apply {
                put("payload", payload.toString())
                put("expireAt", System.currentTimeMillis() + (ttlMs ?: ttlFor(payload)))
            }
            fileFor(context, key).writeText(wrapper.toString())
            AppLog.d(TAG, "Cache stored for $key")
        } catch (e: Exception) {
            AppLog.w(TAG, "Failed to write cache for $key", e)
        }
    }

    /** Removes the cached entry for [key], if any. */
    fun remove(context: Context, key: String) {
        val file = fileFor(context, key)
        if (file.exists() && !file.delete()) {
            AppLog.w(TAG, "Failed to delete cache for $key")
        }
    }

    /**
     * Deletes the whole content cache.
     *
     * Called when the main business server changes: cached rows belong to the
     * old server and must never be shown for the new one.
     */
    fun clearAll(context: Context) {
        val dir = File(context.applicationContext.cacheDir, CACHE_DIR)
        if (dir.exists() && !dir.deleteRecursively()) {
            AppLog.w(TAG, "Failed to delete the content cache directory")
        }
    }

    /** Resolves the backing file of [key] inside the per-language cache dir. */
    private fun fileFor(context: Context, key: String): File {
        val dir = File(context.applicationContext.cacheDir, CACHE_DIR)
        if (!dir.exists()) dir.mkdirs()
        val lang = SiteApi.apiLanguage(context)
        return File(File(dir, lang), "$key.json").apply {
            parentFile?.mkdirs()
        }
    }

    /**
     * Derives the entry lifetime from the payload date.
     *
     * The news payloads carry `date: {accuracy, start}`; the accuracy tells how
     * long the value is considered current, which doubles as the cache TTL.
     */
    private fun ttlFor(payload: JSONObject): Long {
        val date = payload.optJSONObject("date") ?: return DEFAULT_TTL_MS
        val accuracy = date.optString("accuracy").lowercase()
        return when (accuracy) {
            ACCURACY_HOUR -> TTL_HOUR_MS
            ACCURACY_MINUTE -> TTL_MINUTE_MS
            ACCURACY_SECOND -> TTL_MINUTE_MS
            ACCURACY_DAY -> TTL_DAY_MS
            ACCURACY_MONTH -> TTL_MONTH_MS
            ACCURACY_YEAR -> TTL_YEAR_MS
            // List payloads carry no accuracy: fall back to the item's start.
            else -> ttlFromStart(date.optString("start"))
        }
    }

    /** Best-effort lifetime for a payload without an accuracy hint. */
    private fun ttlFromStart(start: String): Long {
        return try {
            val time = DATE_FORMAT.parse(start)?.time ?: return DEFAULT_TTL_MS
            val elapsed = System.currentTimeMillis() - time
            if (elapsed <= 0L) DEFAULT_TTL_MS else minOf(elapsed, TTL_DAY_MS).coerceAtLeast(1L)
        } catch (e: Exception) {
            DEFAULT_TTL_MS
        }
    }

    private const val ACCURACY_HOUR = "hour"
    private const val ACCURACY_MINUTE = "minute"
    private const val ACCURACY_SECOND = "second"
    private const val ACCURACY_DAY = "day"
    private const val ACCURACY_MONTH = "month"
    private const val ACCURACY_YEAR = "year"
}
