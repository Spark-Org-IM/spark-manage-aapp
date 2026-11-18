package org.sparkorg.sparkmanage.data

import android.content.Context

/**
 * Resolves the language used for content requests.
 *
 * The authoritative list comes from `/api/v2/site.json`; nothing here assumes
 * that the site only speaks `zh-cn` and `en-us`. The response is cached in
 * memory and on disk, because the app hits it before the news, contact and
 * platform lists.
 *
 * A failed lookup is remembered for a short while: when the configured main
 * address does not expose the v2 API (for example while the new site is being
 * rolled out), every content request would otherwise pay for the same failing
 * site.json round trip.
 */
internal object SiteConfigRepository {

    private const val TAG = "SiteConfigRepository"

    /** How long a failed site.json lookup suppresses further attempts. */
    private const val FAILURE_BACKOFF_MS = 10L * 60L * 1000L

    @Volatile
    private var memory: AdminSiteConfig? = null

    @Volatile
    private var lastFailureAt: Long = 0L

    /**
     * Loads the site configuration, preferring the in-memory copy, then the
     * disk cache, then the network.
     *
     * [force] bypasses both caches; a failed forced request still falls back to
     * the cached copy so the UI keeps working with known languages.
     */
    fun load(context: Context, force: Boolean = false): AdminSiteConfig? {
        val app = context.applicationContext

        if (!force) {
            memory?.let { return it }
            val cached = ContentCache.load(app, ContentCache.KEY_SITE_CONFIG)
            if (cached != null) {
                val parsed = parse(cached) ?: return null
                memory = parsed
                return parsed
            }
            if (isInFailureBackoff()) return null
        }

        val json = SiteApi.getJson(SiteApi.buildUrl(app, "/api/v2/site.json"))
        if (json == null) {
            lastFailureAt = System.currentTimeMillis()
            AppLog.d(TAG, "site.json unavailable; keeping cached languages")
            val cached = memory ?: ContentCache.load(app, ContentCache.KEY_SITE_CONFIG)
                ?.let { parse(it) }
            if (cached != null) memory = cached
            return cached
        }

        lastFailureAt = 0L
        val parsed = parse(json) ?: return memory
        memory = parsed
        ContentCache.put(app, ContentCache.KEY_SITE_CONFIG, json, ContentCache.TTL_SITE_CONFIG_MS)
        return parsed
    }

    /**
     * Returns the language segment to use for content requests.
     *
     * Order: the app language when the site advertises it, then the site's
     * declared default, then the first advertised language. When site.json is
     * unreachable the legacy app-language mapping is kept, so a configured
     * server that does not expose the API still behaves as before.
     */
    fun contentLanguage(context: Context): String {
        val preferred = SiteApi.apiLanguage(context)
        val site = load(context) ?: return preferred
        return when {
            site.languages.contains(preferred) -> preferred
            site.languages.contains(site.defaultLanguage) -> site.defaultLanguage
            else -> site.languages.firstOrNull() ?: preferred
        }
    }

    /** Parses the language fields of a site.json payload. */
    private fun parse(json: org.json.JSONObject): AdminSiteConfig? {
        val array = json.optJSONArray("languages") ?: return null
        val languages = ArrayList<String>(array.length())
        for (i in 0 until array.length()) {
            val code = array.optString(i)
            if (code.isNotBlank()) languages.add(code)
        }
        if (languages.isEmpty()) return null
        val declared = json.optString("defaultLanguage")
        val default = if (languages.contains(declared)) declared else languages.first()
        return AdminSiteConfig(languages, default)
    }

    private fun isInFailureBackoff(): Boolean {
        val last = lastFailureAt
        if (last == 0L) return false
        if (System.currentTimeMillis() - last < FAILURE_BACKOFF_MS) {
            AppLog.d(TAG, "site.json failure backoff active")
            return true
        }
        lastFailureAt = 0L
        return false
    }
}
