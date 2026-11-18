package org.sparkorg.sparkmanage.data

import android.content.Context
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Reads the news list, single items and the home-page picks from the site's
 * **v2** JSON API.
 *
 * List endpoint:      /api/v2/{lang}/news.json
 * Item endpoint:      /api/v2/{lang}/news/{slug}.json
 * Home picks endpoint: /api/v2/home-news.json
 *
 * The list is paginated by the API; [SiteApi.getCollection] follows `hasMore`
 * and returns every entry. Every read is cached on disk through [ContentCache]:
 * callers can ask for a cached copy first (so the UI renders instantly) and
 * refresh in the background.
 *
 * Ordering is owned here, not by the server. The site renders the home-page
 * picks first (in pick order) and then every remaining item by date, newest
 * first; [buildFeed] reproduces that rule as a pure function.
 */
object NewsRepository {

    private const val TAG = "NewsRepository"

    private const val PATH_NEWS = "/api/v2/%s/news.json"
    private const val PATH_NEWS_ITEM = "/api/v2/%s/news/%s.json"
    private const val PATH_HOME_NEWS = "/api/v2/home-news.json"

    private const val DEFAULT_HOME_NEWS_MAX = 5
    private const val DEFAULT_PRIORITY = 999

    // `accuracy` values accepted by the API, matching the detail screen.
    private const val ACCURACY_HOUR = "hour"
    private const val ACCURACY_MINUTE = "minute"
    private const val ACCURACY_SECOND = "second"
    private const val ACCURACY_DAY = "day"
    private const val ACCURACY_MONTH = "month"
    private const val ACCURACY_YEAR = "year"

    // Prefix lengths of "YYYY-MM-DD HH:mm:ss" for each accuracy level.
    private const val DATE_LENGTH_YEAR = 4
    private const val DATE_LENGTH_MONTH = 7
    private const val DATE_LENGTH_DAY = 10
    private const val DATE_LENGTH_HOUR = 16
    private const val DATE_LENGTH_SECOND = 19

    /** A single entry in the news list. */
    data class NewsSummary(
        val slug: String,
        val title: String,
        /** Date trimmed to the declared accuracy, ready for display. */
        val date: String,
        /** Raw `date.start`, used for ordering; may be blank. */
        val start: String,
        val active: Boolean,
        val priority: Int,
        /** Site-relative deep link ("/news#news-{slug}"). */
        val url: String
    )

    /** A publication date together with how precise it is ("hour"/"day"/"month"/"year"). */
    data class NewsDate(
        val start: String,
        val accuracy: String,
        /** Optional end of a range; absent on most entries. */
        val end: String? = null
    )

    /** Where the event described by a news item takes place. */
    data class NewsPlace(
        val desc: String,
        val geo: String
    )

    /** One image with its alternative text. */
    data class NewsImage(
        val url: String,
        val alt: String
    )

    /** Full news detail as returned by the item endpoint. */
    data class NewsDetail(
        val slug: String,
        val title: String,
        /** Rich text; may contain a limited subset of HTML (br / a / strong / ...). */
        val desc: String,
        val date: NewsDate?,
        val place: NewsPlace?,
        /** Image URLs, already resolved to absolute URLs by the repository. */
        val images: List<NewsImage>,
        val priority: Int,
        val active: Boolean,
        /** Site-relative deep link ("/news#news-{slug}"). */
        val url: String
    )

    /** One entry of the home-page pinned list. */
    data class HomeNewsItem(
        val slug: String,
        val title: String
    )

    /** A news entry offered to editors when building the pinned list. */
    data class HomeNewsCandidate(
        val slug: String,
        val title: String,
        val used: Boolean
    )

    /**
     * The home-page pinned list. [picks] is the stored order; [items] only
     * contains picks that still resolve to a news row (dangling slugs are
     * skipped). An empty list is a deliberate state: the site does not fall
     * back to "all news".
     */
    data class HomeNews(
        val max: Int,
        val picks: List<String>,
        val items: List<HomeNewsItem>,
        val candidates: List<HomeNewsCandidate> = emptyList()
    )

    /**
     * The three sections the news screen renders.
     *
     * [pinned] follows the home-news pick order and is NOT filtered by
     * `active`: since the API moved the picks out of the news table, being
     * pinned is an explicit editorial decision. [latest] and [archived] are
     * the remaining entries, newest first.
     */
    data class NewsFeed(
        val pinned: List<NewsSummary>,
        val latest: List<NewsSummary>,
        val archived: List<NewsSummary>
    ) {
        val isEmpty: Boolean
            get() = pinned.isEmpty() && latest.isEmpty() && archived.isEmpty()
    }

    /* ── news list ────────────────────────────────────────────────────── */

    /**
     * Loads the news list from the network. Must run off the main thread.
     * On success the raw payload is written to the [ContentCache]. Returns an
     * empty list when the request fails.
     */
    fun loadNews(context: Context): List<NewsSummary> {
        return fetchNews(context)?.let { parseNewsList(it) } ?: emptyList()
    }

    /**
     * Returns the cached news list when it is still fresh, without any network
     * access. Must run off the main thread. Returns null when there is no cache.
     */
    fun loadNewsCached(context: Context): List<NewsSummary>? {
        val json = ContentCache.load(context, ContentCache.KEY_NEWS_LIST) ?: return null
        return parseNewsList(json)
    }

    /**
     * Fetches the news list from the API and refreshes the cache.
     * Returns null on failure so callers can keep showing cached data.
     */
    fun refreshNews(context: Context): List<NewsSummary>? {
        val json = fetchNews(context) ?: return null
        return parseNewsList(json)
    }

    /** Performs the list request and caches a successful payload. */
    private fun fetchNews(context: Context): JSONObject? {
        val lang = SiteApi.contentLanguage(context)
        val json = SiteApi.getCollection(context, String.format(PATH_NEWS, lang))
            ?: return null
        ContentCache.put(
            context,
            ContentCache.KEY_NEWS_LIST,
            json,
            ContentCache.TTL_NEWS_LIST_MS
        )
        return json
    }

    /** Maps a list payload to [NewsSummary] entries. */
    private fun parseNewsList(json: JSONObject): List<NewsSummary> {
        val items = json.optJSONArray("items") ?: return emptyList()
        val result = ArrayList<NewsSummary>(items.length())
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val slug = item.optString("slug")
            if (slug.isBlank()) continue
            val dateJson = item.optJSONObject("date")
            result.add(
                NewsSummary(
                    slug = slug,
                    title = item.optString("title"),
                    date = dateJson.toDisplayDate(),
                    start = dateJson?.optString("start").orEmpty(),
                    active = item.optBoolean("active", false),
                    priority = item.optInt("priority", DEFAULT_PRIORITY),
                    url = item.optString("url")
                )
            )
        }
        AppLog.d(TAG, "Parsed ${result.size} news entries")
        return result
    }

    /* ── home-page picks ──────────────────────────────────────────────── */

    /**
     * Loads the public home-news payload and refreshes the cache.
     * Returns null on failure.
     */
    fun refreshHomeNews(context: Context): HomeNews? {
        val json = SiteApi.getJson(SiteApi.buildUrl(context, PATH_HOME_NEWS)) ?: return null
        ContentCache.put(
            context,
            ContentCache.KEY_HOME_NEWS,
            json,
            ContentCache.TTL_HOME_NEWS_MS
        )
        return parseHomeNews(json)
    }

    /** Returns the cached home-news payload, or null when absent/stale. */
    fun loadHomeNewsCached(context: Context): HomeNews? {
        val json = ContentCache.load(context, ContentCache.KEY_HOME_NEWS) ?: return null
        return parseHomeNews(json)
    }

    /** Parses `/api/v2/home-news.json` (public or editor response). */
    fun parseHomeNews(json: JSONObject): HomeNews {
        val pickArray = json.optJSONArray("picks")
        val picks = ArrayList<String>(pickArray?.length() ?: 0)
        if (pickArray != null) {
            for (i in 0 until pickArray.length()) {
                val slug = pickArray.optString(i)
                if (slug.isNotBlank()) picks.add(slug)
            }
        }

        val items = ArrayList<HomeNewsItem>()
        val itemArray = json.optJSONArray("items")
        if (itemArray != null) {
            for (i in 0 until itemArray.length()) {
                val item = itemArray.optJSONObject(i) ?: continue
                val slug = item.optString("slug")
                if (slug.isBlank()) continue
                items.add(HomeNewsItem(slug, item.optString("title")))
            }
        }

        val candidates = ArrayList<HomeNewsCandidate>()
        val candidateArray = json.optJSONArray("candidates")
        if (candidateArray != null) {
            for (i in 0 until candidateArray.length()) {
                val item = candidateArray.optJSONObject(i) ?: continue
                val slug = item.optString("slug")
                if (slug.isBlank()) continue
                candidates.add(
                    HomeNewsCandidate(
                        slug = slug,
                        title = item.optString("title"),
                        used = item.optBoolean("used", false)
                    )
                )
            }
        }

        val max = json.optInt("max", DEFAULT_HOME_NEWS_MAX)
        return HomeNews(
            max = if (max > 0) max else DEFAULT_HOME_NEWS_MAX,
            picks = picks,
            items = items,
            candidates = candidates
        )
    }

    /* ── feed assembly (pure) ─────────────────────────────────────────── */

    /**
     * Combines a news list with the home picks.
     *
     * - pinned: pick order, de-duplicated, not filtered by `active`;
     * - latest: remaining active entries, newest first;
     * - archived: remaining inactive entries, newest first.
     *
     * Date ties fall back to priority (ascending) and then slug, so the order
     * is stable even when several entries share a timestamp.
     */
    fun buildFeed(list: List<NewsSummary>, home: HomeNews?): NewsFeed {
        val bySlug = LinkedHashMap<String, NewsSummary>(list.size)
        for (item in list) bySlug[item.slug] = item

        val fallbackTitles = HashMap<String, String>()
        home?.items?.forEach { fallbackTitles[it.slug] = it.title }

        val pinned = ArrayList<NewsSummary>()
        if (home != null) {
            val seen = HashSet<String>()
            for (slug in home.picks) {
                if (!seen.add(slug)) continue
                val resolved = bySlug[slug] ?: fallbackTitles[slug]?.let { title ->
                    NewsSummary(
                        slug = slug,
                        title = title,
                        date = "",
                        start = "",
                        active = true,
                        priority = DEFAULT_PRIORITY,
                        url = ""
                    )
                } ?: continue
                pinned.add(resolved)
            }
        }

        val pinnedSlugs = HashSet<String>(pinned.size)
        for (item in pinned) pinnedSlugs.add(item.slug)

        val rest = list.filter { it.slug !in pinnedSlugs }
        return NewsFeed(
            pinned = pinned,
            latest = rest.filter { it.active }.sortedWith(NEWS_DATE_DESC),
            archived = rest.filterNot { it.active }.sortedWith(NEWS_DATE_DESC)
        )
    }

    /* ── news detail ──────────────────────────────────────────────────── */

    /**
     * Loads a single news item from the network. Must run off the main thread.
     * The raw payload is cached, so the next open can render instantly.
     * Relative image paths are resolved against the configured home URL.
     * Returns null on failure.
     */
    fun loadNewsDetail(context: Context, slug: String): NewsDetail? {
        val lang = SiteApi.contentLanguage(context)
        val url = SiteApi.buildUrl(context, String.format(PATH_NEWS_ITEM, lang, slug))
        val json = SiteApi.getJson(url) ?: return null
        ContentCache.put(context, ContentCache.KEY_NEWS_ITEM + slug, json)
        return parseNewsDetail(context, slug, json)
    }

    /**
     * Returns the cached news item when it is still fresh, without any network
     * access. Must run off the main thread. Returns null when there is no cache.
     */
    fun loadNewsDetailCached(context: Context, slug: String): NewsDetail? {
        val json = ContentCache.load(context, ContentCache.KEY_NEWS_ITEM + slug) ?: return null
        return parseNewsDetail(context, slug, json)
    }

    /** Maps an item payload to a [NewsDetail]. */
    private fun parseNewsDetail(context: Context, slug: String, json: JSONObject): NewsDetail {
        val dateJson = json.optJSONObject("date")
        val placeJson = json.optJSONObject("place")

        return NewsDetail(
            slug = json.optString("slug", slug),
            title = json.optString("title"),
            desc = json.optString("desc"),
            date = dateJson?.let {
                NewsDate(
                    start = it.optString("start"),
                    accuracy = it.optString("accuracy"),
                    end = it.optString("end").takeIf { value -> value.isNotBlank() }
                )
            },
            place = placeJson?.let {
                NewsPlace(
                    desc = it.optString("desc"),
                    geo = it.optString("geo")
                )
            },
            images = json.optJSONArray("images").toImageList(context),
            priority = json.optInt("priority", 0),
            active = json.optBoolean("active", false),
            url = json.optString("url")
        )
    }

    /**
     * Converts a list-endpoint date object into the string shown in the list.
     *
     * The API always sends a full timestamp ("2026-09-25 00:00:00") plus an
     * `accuracy` field telling how precise that date really is. Rendering the
     * raw `start` would show meaningless trailing zeros, so the string is
     * trimmed to the declared granularity. Unknown accuracy keeps the full
     * value rather than guessing.
     */
    private fun org.json.JSONObject?.toDisplayDate(): String {
        if (this == null) return ""
        val start = optString("start")
        return start.take(dateLength(optString("accuracy")))
    }

    /** Number of characters of "YYYY-MM-DD HH:mm:ss" that are meaningful. */
    internal fun dateLength(accuracy: String): Int = when (accuracy.lowercase()) {
        ACCURACY_HOUR, ACCURACY_MINUTE -> DATE_LENGTH_HOUR
        ACCURACY_SECOND -> DATE_LENGTH_SECOND
        ACCURACY_DAY -> DATE_LENGTH_DAY
        ACCURACY_MONTH -> DATE_LENGTH_MONTH
        ACCURACY_YEAR -> DATE_LENGTH_YEAR
        else -> Int.MAX_VALUE
    }

    /**
     * Parses the v2 image array `[{ url, alt }]`, turning site-relative paths
     * into absolute URLs. Plain strings are still accepted for old cached
     * payloads.
     */
    private fun org.json.JSONArray?.toImageList(context: Context): List<NewsImage> {
        if (this == null) return emptyList()
        val result = ArrayList<NewsImage>(length())
        for (i in 0 until length()) {
            val entry = optJSONObject(i)
            val rawUrl = if (entry != null) entry.optString("url") else optString(i)
            if (rawUrl.isBlank()) continue
            result.add(
                NewsImage(
                    url = SiteApi.toAbsoluteUrl(context, rawUrl),
                    alt = entry?.optString("alt").orEmpty()
                )
            )
        }
        return result
    }

    /* ── ordering ─────────────────────────────────────────────────────── */

    /**
     * Newest `date.start` first; entries without a parseable date go last;
     * ties use priority (ascending) and then slug.
     */
    private val NEWS_DATE_DESC = Comparator<NewsSummary> { a, b ->
        val timeA = parseTimestamp(a.start)
        val timeB = parseTimestamp(b.start)
        val byTime = when {
            timeA != null && timeB != null -> timeB.compareTo(timeA)
            timeA != null -> -1
            timeB != null -> 1
            else -> 0
        }
        if (byTime != 0) {
            byTime
        } else {
            val byPriority = a.priority.compareTo(b.priority)
            if (byPriority != 0) byPriority else a.slug.compareTo(b.slug)
        }
    }

    /** "yyyy-MM-dd HH:mm:ss" → epoch millis, or null when it does not parse. */
    private fun parseTimestamp(value: String): Long? {
        if (value.isBlank()) return null
        return try {
            TIMESTAMP_FORMAT.get()?.parse(value)?.time
        } catch (e: Exception) {
            null
        }
    }

    /** SimpleDateFormat is not thread-safe, so each thread gets its own copy. */
    private val TIMESTAMP_FORMAT = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat =
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply { isLenient = false }
    }
}
