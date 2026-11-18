package org.sparkorg.sparkmanage.data

import android.content.Context

/**
 * Keeps a rolling window of metric samples per node, in memory and on disk.
 *
 * Why this exists: the Komari `/api/records` history endpoint is not exposed by
 * this deployment (the path falls through to the SPA, see KomariApi docs), so
 * the server only offers a ~1 minute window via `/api/recent/{uuid}`. Long-term
 * curves therefore have to be accumulated on the client: every poll appends the
 * newest samples and duplicates are dropped by timestamp.
 *
 * The store is bounded by [MAX_SAMPLES] so memory and file size stay flat, and
 * it is intentionally shared (singleton) between the detail screens of
 * different nodes — each node's series is kept separately under its UUID.
 */
internal object MetricsHistoryStore {

    private const val TAG = "MetricsHistoryStore"

    /** Upper bound of retained samples per node (~40 min at 3.3 s sampling). */
    private const val MAX_SAMPLES = 720

    /** In-memory series, keyed by node UUID; disk is only touched on save/load. */
    private val series = HashMap<String, MutableList<KomariModels.MetricsSample>>()

    /**
     * Merges [samples] into the series of [uuid] and returns the full series.
     *
     * Samples already present (same timestamp) are ignored, so repeated polls
     * that overlap the previous minute do not produce duplicate points.
     */
    fun merge(uuid: String, samples: List<KomariModels.MetricsSample>): List<KomariModels.MetricsSample> {
        val current = series.getOrPut(uuid) { ArrayList() }
        val known = current.mapTo(HashSet(current.size)) { it.timestampMillis }
        var appended = 0
        for (sample in samples) {
            if (sample.timestampMillis <= 0L) continue
            if (known.add(sample.timestampMillis)) {
                current.add(sample)
                appended++
            }
        }
        // The server sends ascending timestamps, but a merge of two windows can
        // still interleave; sort to keep the chart monotonic.
        current.sortBy { it.timestampMillis }
        if (current.size > MAX_SAMPLES) {
            current.subList(0, current.size - MAX_SAMPLES).clear()
        }
        AppLog.d(TAG, "History for $uuid: +$appended, total ${current.size}")
        return current
    }

    /** Returns the retained series for [uuid], or an empty list. */
    fun historyFor(uuid: String): List<KomariModels.MetricsSample> =
        series[uuid]?.toList() ?: emptyList()

    /**
     * Persists the series of [uuid] to the app cache directory.
     *
     * The chart is a convenience feature; a failed write only costs history on
     * the next cold start, hence failures are logged and swallowed.
     */
    fun persist(context: Context, uuid: String) {
        val samples = series[uuid] ?: return
        try {
            val json = org.json.JSONArray()
            for (sample in samples) {
                json.put(
                    org.json.JSONObject().apply {
                        put("t", sample.timestampMillis)
                        put("cpu", sample.cpuUsage)
                        put("ramTotal", sample.ramTotal)
                        put("ramUsed", sample.ramUsed)
                        put("swapTotal", sample.swapTotal)
                        put("swapUsed", sample.swapUsed)
                        put("load1", sample.load1)
                        put("load5", sample.load5)
                        put("load15", sample.load15)
                        put("diskTotal", sample.diskTotal)
                        put("diskUsed", sample.diskUsed)
                        put("netUp", sample.networkUpRate)
                        put("netDown", sample.networkDownRate)
                        put("totalUp", sample.totalUp)
                        put("totalDown", sample.totalDown)
                        put("tcp", sample.tcpConnections)
                        put("udp", sample.udpConnections)
                        put("uptime", sample.uptimeSeconds)
                        put("process", sample.processCount)
                    }
                )
            }
            fileFor(context, uuid).writeText(json.toString())
        } catch (e: Exception) {
            AppLog.w(TAG, "Failed to persist history for $uuid", e)
        }
    }

    /**
     * Loads the persisted series of [uuid] into memory. Safe to call repeatedly;
     * a malformed file is discarded and an empty series is left behind.
     */
    fun restore(context: Context, uuid: String) {
        if (series.containsKey(uuid)) return
        val file = fileFor(context, uuid)
        if (!file.exists()) return
        try {
            val array = org.json.JSONArray(file.readText())
            val restored = ArrayList<KomariModels.MetricsSample>(array.length())
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                restored.add(
                    KomariModels.MetricsSample(
                        cpuUsage = item.optDouble("cpu"),
                        ramTotal = item.optLong("ramTotal"),
                        ramUsed = item.optLong("ramUsed"),
                        swapTotal = item.optLong("swapTotal"),
                        swapUsed = item.optLong("swapUsed"),
                        load1 = item.optDouble("load1"),
                        load5 = item.optDouble("load5"),
                        load15 = item.optDouble("load15"),
                        diskTotal = item.optLong("diskTotal"),
                        diskUsed = item.optLong("diskUsed"),
                        networkUpRate = item.optDouble("netUp"),
                        networkDownRate = item.optDouble("netDown"),
                        totalUp = item.optLong("totalUp"),
                        totalDown = item.optLong("totalDown"),
                        tcpConnections = item.optLong("tcp"),
                        udpConnections = item.optLong("udp"),
                        uptimeSeconds = item.optLong("uptime"),
                        processCount = item.optLong("process"),
                        timestampMillis = item.optLong("t")
                    )
                )
            }
            series[uuid] = restored
            AppLog.d(TAG, "Restored ${restored.size} samples for $uuid")
        } catch (e: Exception) {
            AppLog.w(TAG, "Failed to restore history for $uuid", e)
            file.delete()
        }
    }

    /** Resolves the cache file backing [uuid]'s series. */
    private fun fileFor(context: Context, uuid: String): java.io.File {
        val dir = java.io.File(context.applicationContext.cacheDir, "status_history")
        if (!dir.exists()) dir.mkdirs()
        return java.io.File(dir, "$uuid.json")
    }
}