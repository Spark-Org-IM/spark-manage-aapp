package org.sparkorg.sparkmanage.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection

/**
 * Client for `GET /api/v2/status.json` (the JSON twin of the web panel's
 * dashboard page).
 *
 * Any signed-in account may call it. `checks`, `health` and `log` additionally
 * need `status.view`; when that grant is missing the server answers
 * `restricted: true` and omits those keys, so the screen shows only the counts.
 * `pendingReviews` is non-zero only for accounts with `reviews.view`.
 *
 * The response is intentionally read defensively: the page is a health view,
 * and one missing section must not hide the rest. Every method blocks and must
 * run off the main thread.
 */
internal object AdminStatusApi {

    /** One Doctor/self-check line. [fix] is empty when no action is needed. */
    data class Check(val level: String, val msg: String, val fix: String)

    /** Entry counts shown on the dashboard. */
    data class Counts(
        val news: Int,
        val contact: Int,
        val platform: Int,
        val users: Int,
        val ops: Int
    )

    /** One line of the application log tail. */
    data class LogEntry(
        val time: String,
        val level: String,
        val channel: String,
        val message: String
    )

    /** The log file metadata plus its recent lines. */
    data class Log(
        val file: String,
        val writable: Boolean,
        val error: Int,
        val warn: Int,
        val info: Int,
        val debug: Int,
        val tail: List<LogEntry>
    )

    /** Aggregate health badge (`Health::report(7)`). */
    data class Health(
        val status: String,
        val checkedAt: String,
        val database: Boolean,
        val schema: Boolean,
        val directories: Boolean,
        val doctorFails: Int,
        val doctorWarns: Int,
        val logDays: Int,
        val logFiles: Int,
        val logError: Int,
        val logWarn: Int
    )

    /** A parsed status document. [log] is null when the server omitted it. */
    data class Status(
        val counts: Counts,
        val pendingReviews: Int,
        val restricted: Boolean,
        val health: Health?,
        val checks: List<Check>,
        val log: Log?
    )

    sealed class Result {
        data class Ok(val value: Status) : Result()
        object Unauthorized : Result()
        object Forbidden : Result()
        data class Failed(val status: Int, val message: String?) : Result()
    }

    fun load(context: Context): Result {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        val response = AdminApi.get(
            AdminApi.baseUrl(context),
            "/api/v2/status.json",
            credential
        )
        if (response.status == HttpURLConnection.HTTP_UNAUTHORIZED) return Result.Unauthorized
        if (response.status == HttpURLConnection.HTTP_FORBIDDEN) return Result.Forbidden
        if (response.status !in 200..299) {
            return Result.Failed(response.status, errorMessage(response.body))
        }
        val body = response.body ?: return Result.Failed(response.status, null)

        val countsObject = body.optJSONObject("counts")
        val counts = Counts(
            news = countsObject?.optInt("news", 0) ?: 0,
            contact = countsObject?.optInt("contact", 0) ?: 0,
            platform = countsObject?.optInt("platform", 0) ?: 0,
            users = countsObject?.optInt("users", 0) ?: 0,
            ops = countsObject?.optInt("ops", 0) ?: 0
        )
        return Result.Ok(
            Status(
                counts = counts,
                pendingReviews = body.optInt("pendingReviews", 0),
                restricted = body.optBoolean("restricted", false),
                health = parseHealth(body.optJSONObject("health")),
                checks = parseChecks(body.optJSONArray("checks")),
                log = parseLog(body.optJSONObject("log"))
            )
        )
    }

    private fun parseHealth(obj: JSONObject?): Health? {
        if (obj == null) return null
        val checks = obj.optJSONObject("checks")
        val doctor = obj.optJSONObject("doctor")
        val logs = obj.optJSONObject("logs")
        return Health(
            status = obj.optString("status").ifBlank { "ok" },
            checkedAt = obj.optString("checked_at"),
            database = checks?.optBoolean("database", false) ?: false,
            schema = checks?.optBoolean("schema", false) ?: false,
            directories = checks?.optBoolean("directories", false) ?: false,
            doctorFails = doctor?.optInt("fails", 0) ?: 0,
            doctorWarns = doctor?.optInt("warns", 0) ?: 0,
            logDays = logs?.optInt("days", 0) ?: 0,
            logFiles = logs?.optInt("files", 0) ?: 0,
            logError = logs?.optInt("error", 0) ?: 0,
            logWarn = logs?.optInt("warn", 0) ?: 0
        )
    }

    private fun parseChecks(array: JSONArray?): List<Check> {
        if (array == null) return emptyList()
        val out = ArrayList<Check>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            out.add(
                Check(
                    level = item.optString("level").ifBlank { "info" },
                    msg = item.optString("msg"),
                    fix = item.optString("fix")
                )
            )
        }
        return out
    }

    private fun parseLog(objectValue: JSONObject?): Log? {
        if (objectValue == null) return null
        val counts = objectValue.optJSONObject("counts")
        return Log(
            file = objectValue.optString("file"),
            writable = objectValue.optBoolean("writable", false),
            error = counts?.optInt("error", 0) ?: 0,
            warn = counts?.optInt("warn", 0) ?: 0,
            info = counts?.optInt("info", 0) ?: 0,
            debug = counts?.optInt("debug", 0) ?: 0,
            tail = parseTail(objectValue.optJSONArray("tail"))
        )
    }

    private fun parseTail(array: JSONArray?): List<LogEntry> {
        if (array == null) return emptyList()
        val out = ArrayList<LogEntry>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            out.add(
                LogEntry(
                    time = item.optString("time"),
                    level = item.optString("level"),
                    channel = item.optString("channel"),
                    message = item.optString("message")
                )
            )
        }
        return out
    }

    private fun errorMessage(body: JSONObject?): String? {
        if (body == null) return null
        val nested = body.optJSONObject("error")?.optString("message")
        if (!nested.isNullOrBlank()) return nested
        return body.optString("message").takeIf { it.isNotBlank() }
    }
}
