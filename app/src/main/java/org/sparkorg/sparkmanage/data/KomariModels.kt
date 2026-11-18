package org.sparkorg.sparkmanage.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.TimeZone

/**
 * Data models for the Komari status page API.
 *
 * All values mirror the JSON contract of the public REST endpoints served by
 * Komari (https://status.sparkorg.dpdns.org). Byte-based totals are kept as
 * raw longs; formatting into human-readable strings happens in the UI layer so
 * the models stay presentation-agnostic.
 *
 * The companion [parseNodes] / [parseMetrics] helpers keep JSON knowledge in
 * one place: the API layer returns raw [JSONArray]s and the repository never
 * has to know the wire format.
 */
object KomariModels {

    /** One node in the /api/nodes list; static hardware / software info. */
    data class NodeInfo(
        val uuid: String,
        val name: String,
        val cpuName: String,
        val virtualization: String,
        val arch: String,
        val cpuCores: Int,
        val cpuPhysicalCores: Int,
        val os: String,
        val kernelVersion: String,
        val gpuName: String,
        val region: String,
        val publicRemark: String,
        val memTotal: Long,
        val swapTotal: Long,
        val diskTotal: Long,
        val tags: String,
        val hidden: Boolean,
        /**
         * Epoch millis when the node last reported its *metadata* (the row in
         * /api/nodes). This is a slow, lazily refreshed value and must NOT be
         * used for online detection: a healthy node may leave it untouched for
         * tens of minutes while its heartbeat keeps ticking.
         */
        val updatedAtMillis: Long?,
        /**
         * Epoch millis of the newest live sample, taken from the tail of
         * /api/recent/{uuid}. This is the value the web UI uses to draw the
         * online dot. Null when the sample list is unavailable, which is
         * reported as "offline" without guessing from [updatedAtMillis].
         */
        val heartbeatMillis: Long?
    ) {
        /** A node is considered online when its heartbeat is younger than the timeout. */
        fun isOnline(nowMillis: Long, timeoutMillis: Long): Boolean {
            // Only the live heartbeat counts. [updatedAtMillis] is a lazily
            // refreshed metadata stamp (see its doc) and using it as a fallback
            // made a healthy node whose /api/recent call failed look offline.
            // No heartbeat therefore means "unknown", which is drawn as offline
            // but is never inferred from stale metadata.
            val heartbeat = heartbeatMillis ?: return false
            return nowMillis - heartbeat in 0..timeoutMillis
        }
    }

    /**
     * A single metric sample from /api/recent/{uuid}.
     *
     * Note that the wire format nests every group (cpu / ram / load / disk /
     * network / connections); this class flattens it for easy charting.
     */
    data class MetricsSample(
        /** CPU usage in percent (0..100, may exceed 100 on multi-core spikes). */
        val cpuUsage: Double,
        val ramTotal: Long,
        val ramUsed: Long,
        val swapTotal: Long,
        val swapUsed: Long,
        val load1: Double,
        val load5: Double,
        val load15: Double,
        val diskTotal: Long,
        val diskUsed: Long,
        /** Instantaneous upload rate, bytes per second. */
        val networkUpRate: Double,
        /** Instantaneous download rate, bytes per second. */
        val networkDownRate: Double,
        val totalUp: Long,
        val totalDown: Long,
        val tcpConnections: Long,
        val udpConnections: Long,
        val uptimeSeconds: Long,
        val processCount: Long,
        /** Epoch millis of this sample (parsed from updated_at). */
        val timestampMillis: Long
    )

    /** Parses the "data" array of /api/nodes into models, skipping malformed rows. */
    fun parseNodes(array: JSONArray?): List<NodeInfo> {
        if (array == null) return emptyList()
        val nodes = ArrayList<NodeInfo>(array.length())
        for (i in 0 until array.length()) {
            val json = array.optJSONObject(i) ?: continue
            nodes += NodeInfo(
                uuid = json.optString("uuid"),
                name = json.optString("name"),
                cpuName = json.optString("cpu_name"),
                virtualization = json.optString("virtualization"),
                arch = json.optString("arch"),
                cpuCores = json.optInt("cpu_cores"),
                cpuPhysicalCores = json.optInt("cpu_physical_cores"),
                os = json.optString("os"),
                kernelVersion = json.optString("kernel_version"),
                gpuName = json.optString("gpu_name"),
                region = json.optString("region"),
                publicRemark = json.optString("public_remark"),
                memTotal = json.optLong("mem_total"),
                swapTotal = json.optLong("swap_total"),
                diskTotal = json.optLong("disk_total"),
                tags = json.optString("tags"),
                hidden = json.optBoolean("hidden"),
                updatedAtMillis = parseIsoMillis(json.optString("updated_at")),
                heartbeatMillis = null
            )
        }
        return nodes
    }

    /**
     * Parses the "data" array of /api/recent/{uuid} into samples.
     *
     * The endpoint returns samples in ascending time order; callers relying on
     * ordering (the history store) can trust the incoming order.
     */
    fun parseMetrics(array: JSONArray?): List<MetricsSample> {
        if (array == null) return emptyList()
        val samples = ArrayList<MetricsSample>(array.length())
        for (i in 0 until array.length()) {
            val json = array.optJSONObject(i) ?: continue
            val cpu = json.optJSONObject("cpu")
            val ram = json.optJSONObject("ram")
            val swap = json.optJSONObject("swap")
            val load = json.optJSONObject("load")
            val disk = json.optJSONObject("disk")
            val network = json.optJSONObject("network")
            val connections = json.optJSONObject("connections")
            samples += MetricsSample(
                cpuUsage = cpu?.optDouble("usage") ?: 0.0,
                ramTotal = ram?.optLong("total") ?: 0L,
                ramUsed = ram?.optLong("used") ?: 0L,
                swapTotal = swap?.optLong("total") ?: 0L,
                swapUsed = swap?.optLong("used") ?: 0L,
                load1 = load?.optDouble("load1") ?: 0.0,
                load5 = load?.optDouble("load5") ?: 0.0,
                load15 = load?.optDouble("load15") ?: 0.0,
                diskTotal = disk?.optLong("total") ?: 0L,
                diskUsed = disk?.optLong("used") ?: 0L,
                networkUpRate = network?.optDouble("up") ?: 0.0,
                networkDownRate = network?.optDouble("down") ?: 0.0,
                totalUp = network?.optLong("totalUp") ?: 0L,
                totalDown = network?.optLong("totalDown") ?: 0L,
                tcpConnections = connections?.optLong("tcp") ?: 0L,
                udpConnections = connections?.optLong("udp") ?: 0L,
                uptimeSeconds = json.optLong("uptime"),
                processCount = json.optLong("process"),
                timestampMillis = parseIsoMillis(json.optString("updated_at")) ?: 0L
            )
        }
        return samples
    }

    /**
     * Parses an ISO-8601 UTC timestamp such as "2026-10-01T18:41:40.345846975Z"
     * into epoch millis.
     *
     * The timestamp is parsed by hand instead of with SimpleDateFormat: the
     * payload always carries a trailing "Z" (UTC) and a nanosecond fraction,
     * and the literal-quote trick ("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'") is easy to
     * get wrong because the zone marker becomes a literal that no longer
     * forces UTC — a device running in a non-UTC zone would then interpret the
     * wall clock as local time and every heartbeat would look hours old (i.e.
     * every node would show offline). Building the epoch from a UTC Calendar
     * removes that entire class of bug and keeps minSdk 21 safe (no java.time).
     *
     * Accepts an optional fractional second of any length and an optional "Z".
     * Returns null when the input does not match the expected shape.
     */
    internal fun parseIsoMillis(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        return try {
            // Expected shape: yyyy-MM-ddTHH:mm:ss[.fraction][Z]
            val year = raw.substring(0, 4).toInt()
            val month = raw.substring(5, 7).toInt()
            val day = raw.substring(8, 10).toInt()
            val hour = raw.substring(11, 13).toInt()
            val minute = raw.substring(14, 16).toInt()
            val second = raw.substring(17, 19).toInt()
            val millis = parseFractionMillis(raw)

            val calendar = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
            calendar.clear()
            calendar.set(year, month - 1, day, hour, minute, second)
            calendar.set(Calendar.MILLISECOND, millis)
            calendar.timeInMillis
        } catch (e: Exception) {
            AppLog.w("KomariModels", "Failed to parse timestamp: $raw", e)
            null
        }
    }

    /**
     * Extracts the millisecond part of the fractional seconds, if present.
     * The fraction is truncated (not rounded) to three digits, which is the
     * precision the VM keeps anyway.
     */
    private fun parseFractionMillis(raw: String): Int {
        val dot = raw.indexOf('.')
        if (dot < 0) return 0
        var end = dot + 1
        while (end < raw.length && raw[end].isDigit()) end++
        if (end == dot + 1) return 0
        val digits = raw.substring(dot + 1, end)
        val padded = digits.padEnd(3, '0').substring(0, 3)
        return padded.toInt()
    }
}