package org.sparkorg.sparkmanage.ui.admin

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.AdminStatusApi
import org.sparkorg.sparkmanage.data.AppLanguageManager
import org.sparkorg.sparkmanage.data.AppLog
import org.sparkorg.sparkmanage.data.AppThemeManager
import org.sparkorg.sparkmanage.databinding.ActivityAdminStatusBinding
import org.sparkorg.sparkmanage.ui.SparkUi
import org.sparkorg.sparkmanage.util.applyEdgeToEdge
import java.util.concurrent.Executors

/**
 * Dashboard and self-check: content counts, Doctor checks and the log tail
 * from `/api/v2/status.json`.
 *
 * Any signed-in account sees the counts (and pending review count with
 * reviews.view). `health`, `checks` and `log` need `status.view`; when the
 * server reports `restricted: true` those sections are hidden and an
 * explanation is shown instead.
 */
class AdminStatusActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAdminStatusBinding
    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    private var loading = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        binding = ActivityAdminStatusBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        binding.toolbarStatus.setNavigationOnClickListener { finish() }
        binding.buttonStatusRefresh.setOnClickListener { load() }
        binding.buttonStatusRetry.setOnClickListener { load() }

        // The detail sections stay out of the way until the first response
        // says the account may see them.
        binding.textStatusPendingReviews.visibility = View.GONE
        binding.textStatusHealthTitle.visibility = View.GONE
        binding.cardStatusHealth.visibility = View.GONE
        binding.textStatusChecksTitle.visibility = View.GONE
        binding.containerStatusChecks.visibility = View.GONE
        binding.textStatusLogTitle.visibility = View.GONE
        binding.textStatusLogFile.visibility = View.GONE
        binding.textStatusLogWritable.visibility = View.GONE
        binding.textStatusLogCounts.visibility = View.GONE
        binding.textStatusLogTailTitle.visibility = View.GONE
        binding.textStatusLogTail.visibility = View.GONE

        load()
    }

    /* ── loading ──────────────────────────────────────────────────────── */

    private fun load() {
        if (loading) return
        setLoading(true)
        hideError()
        executor.execute {
            val result = AdminStatusApi.load(applicationContext)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                setLoading(false)
                when (result) {
                    is AdminStatusApi.Result.Ok -> bind(result.value)
                    is AdminStatusApi.Result.Unauthorized ->
                        showError(getString(R.string.tools_status_unauthorized), retry = false)

                    is AdminStatusApi.Result.Forbidden ->
                        showError(getString(R.string.tools_status_forbidden), retry = false)

                    is AdminStatusApi.Result.Failed ->
                        showError(failureText(result), retry = true)
                }
            }
        }
    }

    private fun bind(status: AdminStatusApi.Status) {
        val counts = status.counts
        binding.textStatusCountNews.text = counts.news.toString()
        binding.textStatusCountContact.text = counts.contact.toString()
        binding.textStatusCountPlatform.text = counts.platform.toString()
        binding.textStatusCountUsers.text = counts.users.toString()
        binding.textStatusCountOps.text = counts.ops.toString()

        binding.textStatusPendingReviews.visibility =
            visible(status.pendingReviews > 0)
        binding.textStatusPendingReviews.text =
            getString(R.string.tools_status_pending_reviews, status.pendingReviews)

        binding.textStatusRestricted.visibility = visible(status.restricted)
        val showDetails = !status.restricted
        val detailsVisibility = visible(showDetails)
        binding.textStatusChecksTitle.visibility = detailsVisibility
        binding.containerStatusChecks.visibility = detailsVisibility
        renderHealth(if (showDetails) status.health else null)

        if (showDetails) renderChecks(status.checks)
        renderLog(if (showDetails) status.log else null)
    }

    private fun renderHealth(health: AdminStatusApi.Health?) {
        val shown = health != null
        binding.textStatusHealthTitle.visibility = visible(shown)
        binding.cardStatusHealth.visibility = visible(shown)
        if (health == null) return
        val status = getString(
            when (health.status.lowercase()) {
                "ok" -> R.string.tools_status_health_ok
                "degraded" -> R.string.tools_status_health_degraded
                "down" -> R.string.tools_status_health_down
                else -> R.string.tools_status_level_info
            }
        )
        val yesNo = { value: Boolean ->
            getString(if (value) R.string.tools_status_yes else R.string.tools_status_no)
        }
        val lines = listOf(
            getString(R.string.tools_status_health_status, status),
            getString(R.string.tools_status_health_checked, health.checkedAt),
            getString(
                R.string.tools_status_health_checks,
                yesNo(health.database),
                yesNo(health.schema),
                yesNo(health.directories)
            ),
            getString(
                R.string.tools_status_health_doctor,
                health.doctorFails,
                health.doctorWarns
            ),
            getString(
                R.string.tools_status_health_logs,
                health.logDays,
                health.logFiles,
                health.logError,
                health.logWarn
            )
        )
        binding.textStatusHealth.text = lines.joinToString("\n")
    }

    private fun renderChecks(checks: List<AdminStatusApi.Check>) {
        binding.containerStatusChecks.removeAllViews()
        if (checks.isEmpty()) {
            binding.containerStatusChecks.addView(
                SparkUi.meta(this, getString(R.string.tools_status_checks_empty)).apply {
                    setPadding(0, SparkUi.dp(context, 8), 0, SparkUi.dp(context, 8))
                }
            )
            return
        }
        for (check in checks) {
            val line = SpannableStringBuilder()
            val label = getString(levelLabel(check.level))
            val labelStart = line.length
            line.append(label)
            line.setSpan(
                ForegroundColorSpan(levelColor(check.level)),
                labelStart,
                line.length,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            line.setSpan(
                StyleSpan(Typeface.BOLD),
                labelStart,
                line.length,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            line.append("  ")
            line.append(check.msg)
            if (check.fix.isNotBlank()) {
                line.append("\n")
                line.append(getString(R.string.tools_status_check_fix, check.fix))
            }
            binding.containerStatusChecks.addView(
                SparkUi.body(this, line).apply {
                    setPadding(0, SparkUi.dp(context, 6), 0, SparkUi.dp(context, 6))
                }
            )
        }
    }

    private fun renderLog(log: AdminStatusApi.Log?) {
        val logVisibility = visible(log != null)
        binding.textStatusLogTitle.visibility = logVisibility
        binding.textStatusLogFile.visibility = logVisibility
        binding.textStatusLogWritable.visibility = logVisibility
        binding.textStatusLogCounts.visibility = logVisibility
        binding.textStatusLogTailTitle.visibility = logVisibility
        binding.textStatusLogTail.visibility = logVisibility
        if (log == null) return

        val file = log.file.ifBlank { getString(R.string.tools_status_value_empty) }
        binding.textStatusLogFile.text = getString(R.string.tools_status_log_file, file)
        binding.textStatusLogWritable.text = getString(
            if (log.writable) R.string.tools_status_log_writable
            else R.string.tools_status_log_readonly
        )
        binding.textStatusLogCounts.text = getString(
            R.string.tools_status_log_counts,
            log.error,
            log.warn,
            log.info,
            log.debug
        )

        if (log.tail.isEmpty()) {
            binding.textStatusLogTail.text = getString(R.string.tools_status_log_tail_empty)
            return
        }
        binding.textStatusLogTail.text = log.tail.take(MAX_TAIL_LINES).joinToString("\n") { entry ->
            getString(
                R.string.tools_status_log_tail_line,
                entry.time,
                entry.level,
                entry.channel,
                shortenLogMessage(entry.message)
            )
        }
    }

    /* ── presentation ─────────────────────────────────────────────────── */

    private fun levelLabel(level: String): Int = when (level.lowercase()) {
        "ok" -> R.string.tools_status_level_ok
        "warn", "warning" -> R.string.tools_status_level_warn
        "fail", "error" -> R.string.tools_status_level_fail
        else -> R.string.tools_status_level_info
    }

    /** Level colours that stay readable on both the light and dark surfaces. */
    private fun levelColor(level: String): Int = getColor(
        when (level.lowercase()) {
            "ok" -> R.color.notice_success
            "warn", "warning" -> R.color.notice_warn
            "fail", "error" -> R.color.notice_danger
            else -> R.color.notice_info
        }
    )

    private fun shortenLogMessage(message: String): String {
        val singleLine = message.replace('\n', ' ').replace('\r', ' ')
        return if (singleLine.length > MAX_LOG_MESSAGE_CHARS) {
            singleLine.take(MAX_LOG_MESSAGE_CHARS) + "…"
        } else {
            singleLine
        }
    }

    /* ── plumbing ─────────────────────────────────────────────────────── */

    private fun setLoading(value: Boolean) {
        loading = value
        binding.progressStatus.visibility = visible(value)
        binding.buttonStatusRefresh.isEnabled = !value
    }

    private fun showError(message: String, retry: Boolean) {
        binding.textStatusError.text = message
        binding.textStatusError.visibility = View.VISIBLE
        binding.buttonStatusRetry.visibility = visible(retry)
    }

    private fun hideError() {
        binding.textStatusError.visibility = View.GONE
        binding.buttonStatusRetry.visibility = View.GONE
    }

    private fun failureText(result: AdminStatusApi.Result.Failed): String {
        val message = result.message?.takeIf { it.isNotBlank() }
            ?: getString(R.string.tools_status_network_error)
        return getString(R.string.tools_status_failed, message)
    }

    private fun visible(shown: Boolean): Int =
        if (shown) View.VISIBLE else View.GONE

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
    }

    private companion object {
        const val MAX_TAIL_LINES = 100
        const val MAX_LOG_MESSAGE_CHARS = 240
    }
}
