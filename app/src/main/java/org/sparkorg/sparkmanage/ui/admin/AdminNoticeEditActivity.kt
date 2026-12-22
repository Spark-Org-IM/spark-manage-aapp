package org.sparkorg.sparkmanage.ui.admin

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.AccountRepository
import org.sparkorg.sparkmanage.data.AppLanguageManager
import org.sparkorg.sparkmanage.data.AppLog
import org.sparkorg.sparkmanage.data.AppThemeManager
import org.sparkorg.sparkmanage.data.NoticeAdminApi
import org.sparkorg.sparkmanage.databinding.ActivityAdminNoticeEditBinding
import org.sparkorg.sparkmanage.util.applyEdgeToEdge
import java.util.concurrent.Executors

/**
 * Create or edit one notice.
 *
 * Both languages are editable; at least one title and one body are required
 * so the notice always has something to render. A broadcast is an empty
 * target, a single account uses `target`, several use `target_users`.
 */
class AdminNoticeEditActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAdminNoticeEditBinding
    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    private var noticeId: Long = 0L
    private var saving = false
    private var canManage = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        binding = ActivityAdminNoticeEditBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        binding.toolbarNoticeEdit.setNavigationOnClickListener {
            onBackPressedDispatcher.onBackPressed()
        }
        noticeId = intent.getLongExtra(EXTRA_NOTICE_ID, 0L)
        binding.toolbarNoticeEdit.setTitle(
            if (noticeId > 0L) R.string.admin_notice_edit_title
            else R.string.admin_notice_create_title
        )
        binding.buttonNoticeDelete.visibility =
            if (noticeId > 0L) View.VISIBLE else View.GONE

        binding.groupNoticeTarget.setOnCheckedChangeListener { _, _ -> renderTargetFields() }
        binding.toolbarNoticeBodyZh.attach(binding.editNoticeBodyZh)
        binding.toolbarNoticeBodyEn.attach(binding.editNoticeBodyEn)
        binding.buttonNoticeSave.setOnClickListener { save() }
        binding.buttonNoticeDelete.setOnClickListener { confirmDelete() }
        binding.buttonNoticeSave.visibility = View.GONE
        executor.execute {
            val profile = AccountRepository.loadProfile(applicationContext, "home")
            val allowed = profile?.hasPermission("notices.manage") == true
            handler.post {
                if (isFinishing || isDestroyed) return@post
                canManage = allowed
                binding.buttonNoticeSave.visibility =
                    if (allowed) View.VISIBLE else View.GONE
                if (!allowed) finish()
            }
        }

        if (noticeId > 0L) {
            // A multi-target notice is stored as one row per account; the
            // server only accepts `target_users` on create. Hide the option
            // here instead of letting a save fail with 400.
            binding.radioTargetMulti.visibility = View.GONE
            load()
        } else {
            renderTargetFields()
        }
    }

    /* ── loading ───────────────────────────────────────────────────────── */

    private fun load() {
        binding.progressNoticeEdit.visibility = View.VISIBLE
        executor.execute {
            val result = NoticeAdminApi.detail(applicationContext, noticeId)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                binding.progressNoticeEdit.visibility = View.GONE
                when (result) {
                    is NoticeAdminApi.Result.Ok -> bind(result.value)
                    is NoticeAdminApi.Result.Unauthorized -> {
                        toast(R.string.admin_sign_in_required)
                        finish()
                    }

                    is NoticeAdminApi.Result.Forbidden -> {
                        toast(R.string.admin_no_permission)
                        finish()
                    }

                    is NoticeAdminApi.Result.Failed -> {
                        toastFailed(result)
                        finish()
                    }
                }
            }
        }
    }

    private fun bind(notice: NoticeAdminApi.Notice) {
        binding.editNoticeTitleZh.setText(notice.titleZh)
        binding.editNoticeTitleEn.setText(notice.titleEn)
        binding.editNoticeBodyZh.setText(notice.bodyZh)
        binding.editNoticeBodyEn.setText(notice.bodyEn)
        binding.editNoticeLink.setText(notice.link)
        binding.switchNoticeEnabled.isChecked = notice.enabled
        binding.editNoticeStarts.setText(notice.startsAt.take(16))
        binding.editNoticeEnds.setText(notice.endsAt.take(16))

        when (notice.level) {
            "success" -> binding.radioNoticeSuccess.isChecked = true
            "warn" -> binding.radioNoticeWarn.isChecked = true
            "danger" -> binding.radioNoticeDanger.isChecked = true
            else -> binding.radioNoticeInfo.isChecked = true
        }

        val users = notice.targetUsers
        when {
            users.size > 1 -> {
                binding.radioTargetMulti.isChecked = true
                binding.editNoticeTargetUsers.setText(users.joinToString(", "))
            }

            notice.targetUsername.isNotBlank() -> {
                binding.radioTargetSingle.isChecked = true
                binding.editNoticeTargetUser.setText(notice.targetUsername)
            }

            else -> binding.radioTargetAll.isChecked = true
        }
        renderTargetFields()
    }

    /* ── target fields ─────────────────────────────────────────────────── */

    private fun renderTargetFields() {
        val all = binding.radioTargetAll.isChecked
        val multi = binding.radioTargetMulti.isChecked
        binding.editNoticeTargetUser.visibility =
            if (!all && !multi) View.VISIBLE else View.GONE
        binding.editNoticeTargetUsers.visibility =
            if (multi) View.VISIBLE else View.GONE
    }

    /* ── save / delete ─────────────────────────────────────────────────── */

    private fun save() {
        if (saving || !canManage) return
        val titleZh = binding.editNoticeTitleZh.text.toString().trim()
        val titleEn = binding.editNoticeTitleEn.text.toString().trim()
        // Keep body whitespace/newlines exactly as typed; only validate on blank.
        val bodyZh = binding.editNoticeBodyZh.text.toString()
        val bodyEn = binding.editNoticeBodyEn.text.toString()

        if (titleZh.isBlank() && titleEn.isBlank()) {
            binding.editNoticeTitleZh.error = getString(R.string.admin_notice_error_title)
            toast(R.string.admin_notice_error_title)
            return
        }
        if (bodyZh.isBlank() && bodyEn.isBlank()) {
            binding.editNoticeBodyZh.error = getString(R.string.admin_notice_error_body)
            toast(R.string.admin_notice_error_body)
            return
        }

        val startsAt = binding.editNoticeStarts.text.toString().trim()
        val endsAt = binding.editNoticeEnds.text.toString().trim()
        if (!isValidSchedule(startsAt)) {
            binding.editNoticeStarts.error = getString(R.string.admin_notice_error_time)
            return
        }
        if (!isValidSchedule(endsAt)) {
            binding.editNoticeEnds.error = getString(R.string.admin_notice_error_time)
            return
        }

        var target = ""
        var targetUsers = emptyList<String>()
        when {
            binding.radioTargetSingle.isChecked -> {
                target = binding.editNoticeTargetUser.text.toString().trim()
                if (target.isBlank()) {
                    binding.editNoticeTargetUser.error =
                        getString(R.string.admin_notice_error_target)
                    return
                }
            }

            binding.radioTargetMulti.isChecked -> {
                targetUsers = binding.editNoticeTargetUsers.text.toString()
                    .split(Regex("[,，\\s]+"))
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                    .distinct()
                if (targetUsers.isEmpty()) {
                    binding.editNoticeTargetUsers.error =
                        getString(R.string.admin_notice_error_target)
                    return
                }
            }
        }

        val level = when {
            binding.radioNoticeSuccess.isChecked -> "success"
            binding.radioNoticeWarn.isChecked -> "warn"
            binding.radioNoticeDanger.isChecked -> "danger"
            else -> "info"
        }

        busy(true)
        executor.execute {
            val result = NoticeAdminApi.save(
                context = applicationContext,
                id = noticeId,
                titleZh = titleZh,
                titleEn = titleEn,
                bodyZh = bodyZh,
                bodyEn = bodyEn,
                level = level,
                link = binding.editNoticeLink.text.toString().trim(),
                enabled = binding.switchNoticeEnabled.isChecked,
                startsAt = startsAt,
                endsAt = endsAt,
                target = target,
                targetUsers = targetUsers
            )
            handler.post {
                if (isFinishing || isDestroyed) return@post
                busy(false)
                when (result) {
                    is NoticeAdminApi.Result.Ok -> {
                        toast(R.string.admin_saved)
                        finish()
                    }

                    is NoticeAdminApi.Result.Unauthorized -> toast(R.string.admin_sign_in_required)
                    is NoticeAdminApi.Result.Forbidden -> toast(R.string.admin_no_permission)
                    is NoticeAdminApi.Result.Failed -> toastFailed(result)
                }
            }
        }
    }

    private fun confirmDelete() {
        if (!canManage) return
        AlertDialog.Builder(this)
            .setMessage(R.string.admin_notice_delete_message)
            .setPositiveButton(R.string.admin_delete) { _, _ -> delete() }
            .setNegativeButton(R.string.admin_cancel, null)
            .show()
    }

    private fun delete() {
        busy(true)
        executor.execute {
            val result = NoticeAdminApi.delete(applicationContext, noticeId)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                busy(false)
                when (result) {
                    is NoticeAdminApi.Result.Ok -> {
                        toast(R.string.admin_deleted)
                        finish()
                    }

                    is NoticeAdminApi.Result.Unauthorized -> toast(R.string.admin_sign_in_required)
                    is NoticeAdminApi.Result.Forbidden -> toast(R.string.admin_no_permission)
                    is NoticeAdminApi.Result.Failed -> toastFailed(result)
                }
            }
        }
    }

    /* ── plumbing ──────────────────────────────────────────────────────── */

    private fun isValidSchedule(value: String): Boolean =
        value.isBlank() || SCHEDULE_PATTERN.matches(value)

    private fun busy(value: Boolean) {
        saving = value
        binding.buttonNoticeSave.isEnabled = !value
        binding.buttonNoticeDelete.isEnabled = !value
        binding.progressNoticeEdit.visibility = if (value) View.VISIBLE else View.GONE
    }

    private fun toastFailed(result: NoticeAdminApi.Result.Failed) {
        val message = result.message?.takeIf { it.isNotBlank() }
            ?: getString(R.string.admin_group_network_error)
        Toast.makeText(
            this, getString(R.string.admin_group_failed, message), Toast.LENGTH_LONG
        ).show()
    }

    private fun toast(stringRes: Int) {
        Toast.makeText(this, stringRes, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        super.onDestroy()
        executor.shutdownNow()
    }

    companion object {
        const val EXTRA_NOTICE_ID = "notice_id"

        private val SCHEDULE_PATTERN =
            Regex("^\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}(:\\d{2})?$")

        fun intent(context: Context, noticeId: Long): Intent =
            Intent(context, AdminNoticeEditActivity::class.java)
                .putExtra(EXTRA_NOTICE_ID, noticeId)
    }
}
