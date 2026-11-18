package org.sparkorg.sparkmanage.data

import android.content.Context
import org.json.JSONObject

/**
 * Reads status information from the Komari monitoring service.
 *
 * Unlike [NewsRepository] this data is *live*: the hardware metadata barely
 * changes but the online state does, and the metrics window (about one minute)
 * is replaced on every poll. Caching is therefore done in memory only.
 *
 * Online state needs two endpoints: /api/nodes carries the node rows (with a
 * slowly refreshed metadata timestamp) and /api/recent/{uuid} carries the live
 * heartbeat. [fetchNodes] joins them so the online dot matches the web UI.
 *
 * All methods perform blocking network I/O and must run off the main thread.
 */
object KomariRepository {

    private const val TAG = "KomariRepository"

    /**
     * Cache lifetime actually used by [loadNodes].
     *
     * Each row now carries a live heartbeat joined from /api/recent/{uuid},
     * and the status screen polls every 15 / 30 / 60 s, so any non-zero cache
     * would freeze every row on its first-seen state. Both endpoints are cheap
     * (a few kB), so the list is refetched on every poll instead.
     */
    private const val LIVE_CACHE_AGE_MS = 0L

    /**
     * Account id whose stored session authenticates the status requests.
     *
     * Matches [KomariBackend]'s id, so the token saved by the login screen is the
     * exact one read back here. Kept as a constant instead of crossing into the
     * backend object to avoid a needless dependency between the two.
     */
    private const val STATUS_ACCOUNT_ID = "status"

    /**
     * Multiplier applied to the poll interval to derive the offline threshold.
     *
     * Doubling the interval keeps a node online across one missed poll (a slow
     * response or a dropped sample) without letting a truly dead node linger
     * more than one extra cycle. The agent itself samples every 3-4 s, so the
     * resulting window is always far wider than the heartbeat cadence.
     */
    private const val ONLINE_TIMEOUT_POLL_FACTOR = 2L

    /**
     * A node is treated as offline once its heartbeat is older than
     * [ONLINE_TIMEOUT_POLL_FACTOR] poll intervals.
     *
     * The threshold tracks the user-selected refresh rate (15 / 30 / 60 s) so
     * the online dot never flips between two polls: a fixed window would either
     * mark a healthy node offline on the slow setting or react sluggishly on
     * the fast one.
     */
    fun onlineTimeoutMillis(pollIntervalMillis: Long): Long =
        pollIntervalMillis * ONLINE_TIMEOUT_POLL_FACTOR

    /** Snapshot of the node list together with its fetch time. */
    private data class NodeCache(
        val nodes: List<KomariModels.NodeInfo>,
        val fetchedAtMillis: Long
    )

    @Volatile
    private var nodeCache: NodeCache? = null

    /**
     * Drops the cached node list.
     *
     * The cached rows were fetched under a specific session: an anonymous caller
     * never sees administrator-only ("hidden") nodes, and a signed-out user must
     * not keep seeing the ones a signed-in session had returned. Clearing on
     * every auth change makes the next poll re-request with the new identity
     * instead of serving rows that belong to the previous one.
     */
    fun invalidateCache() {
        nodeCache = null
    }

    /**
     * Returns the node list, refreshing from the network when the cache is
     * missing or older than [LIVE_CACHE_AGE_MS]. Must run off the main thread.
     *
     * Because the list carries the live heartbeat the cache is effectively
     * bypassed, so each poll re-reads the current online state. On network
     * failure the stale cache is returned when available, so the screen keeps
     * working offline; an empty list is the last resort.
     */
    fun loadNodes(context: Context): List<KomariModels.NodeInfo> {
        val cached = nodeCache
        val now = System.currentTimeMillis()
        if (cached != null && now - cached.fetchedAtMillis < LIVE_CACHE_AGE_MS) {
            return cached.nodes
        }
        val fetched = fetchNodes(context)
        return if (fetched != null) {
            fetched
        } else {
            // Keep showing the previous list rather than an empty screen.
            cached?.nodes ?: emptyList()
        }
    }

    /**
     * Loads the recent metric samples for [uuid]. Must run off the main thread.
     * Returns an empty list on failure; the detail screen keeps its own history
     * so a failed poll only means the chart does not grow this round.
     */
    fun loadRecentMetrics(context: Context, uuid: String): List<KomariModels.MetricsSample> {
        return KomariModels.parseMetrics(openStatusToken(context).let {
            KomariApi.getRecentMetrics(context, uuid, it)
        })
    }

    /**
     * Returns the stored status-session token, or null when nobody is signed in.
     *
     * Read on every fetch (not cached) so signing in or out takes effect on the
     * very next poll without restarting the screen. A null token keeps the
     * request anonymous, which is exactly right for a public site.
     */
    private fun openStatusToken(context: Context): String? =
        SessionStore.getToken(context, STATUS_ACCOUNT_ID)

    /**
     * Fetches and caches the node list; returns null on failure.
     *
     * Every request carries the stored session token so a private site still
     * lists its nodes for the signed-in administrator; on a public site the
     * token is simply ignored by the server.
     */
    private fun fetchNodes(context: Context): List<KomariModels.NodeInfo>? {
        val token = openStatusToken(context)
        val base = KomariModels.parseNodes(KomariApi.getNodes(context, token))
        if (base.isEmpty()) return null
        val nodes = base.map { node ->
            val heartbeat = KomariApi.getLatestSampleTimestamp(context, node.uuid, token)
            node.copy(heartbeatMillis = KomariModels.parseIsoMillis(heartbeat))
        }
        nodeCache = NodeCache(nodes, System.currentTimeMillis())
        AppLog.d(TAG, "Loaded ${nodes.size} nodes")
        return nodes
    }

    /** Fetches the site-wide title / description shown in the status header. */
    fun loadSiteName(context: Context): String? {
        val json = KomariApi.getPublicInfo(context) ?: return null
        val data: JSONObject = json.optJSONObject("data") ?: return null
        return data.optString("sitename").takeUnless { it.isBlank() }
    }
}