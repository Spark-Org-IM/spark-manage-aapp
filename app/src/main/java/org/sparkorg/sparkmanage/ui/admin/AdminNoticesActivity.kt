package org.sparkorg.sparkmanage.ui.admin

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.AccountRepository
import org.sparkorg.sparkmanage.data.AppLanguageManager
import org.sparkorg.sparkmanage.data.AppLog
import org.sparkorg.sparkmanage.data.AppThemeManager
import org.sparkorg.sparkmanage.data.NoticeAdminApi
import org.sparkorg.sparkmanage.databinding.ActivityAdminNoticesBinding
import org.sparkorg.sparkmanage.util.applyEdgeToEdge
import java.net.HttpURLConnection
import java.util.concurrent.Executors

/**
 * Notice centre: list, create, edit and delete administrator notices.
 *
 * Reading needs `notices.view`, writing needs `notices.manage` (legacy
 * `settings.manage` expands to both). The entry point on the hub is hidden
 * for accounts without the view grant.
 */
class AdminNoticesActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAdminNoticesBinding
    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var adapter: AdminNoticeAdapter
    private var canManage = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        binding = ActivityAdminNoticesBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        binding.toolbarNotices.setNavigationOnClickListener { finish() }
        adapter = AdminNoticeAdapter(
            onEdit = { notice -> openEditor(notice.id) },
            onDelete = { notice -> confirmDelete(notice) }
        )
        binding.listNotices.layoutManager = LinearLayoutManager(this)
        binding.listNotices.adapter = adapter
        binding.swipeNotices.setOnRefreshListener { load(fromSwipe = true) }
        binding.fabNoticeAdd.setOnClickListener { openEditor(0L) }
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    private fun openEditor(id: Long) {
        if (!canManage) return
        startActivity(AdminNoticeEditActivity.intent(this, id))
    }

    private fun load(fromSwipe: Boolean = false) {
        if (!fromSwipe) binding.progressNotices.visibility = View.VISIBLE
        binding.textNoticesEmpty.visibility = View.GONE
        executor.execute {
            val profile = AccountRepository.loadProfile(applicationContext, "home")
            val result = NoticeAdminApi.list(applicationContext)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                binding.progressNotices.visibility = View.GONE
                binding.swipeNotices.isRefreshing = false
                canManage = profile?.hasPermission("notices.manage") == true
                binding.fabNoticeAdd.visibility = if (canManage) View.VISIBLE else View.GONE
                when (result) {
                    is NoticeAdminApi.Result.Ok -> {
                        val notices = result.value
                        adapter.submit(notices, canManage)
                        binding.textNoticesEmpty.visibility =
                            if (notices.isEmpty()) View.VISIBLE else View.GONE
                    }

                    is NoticeAdminApi.Result.Unauthorized -> {
                        toast(R.string.admin_sign_in_required)
                        finish()
                    }

                    is NoticeAdminApi.Result.Forbidden -> {
                        toast(R.string.admin_no_permission)
                        finish()
                    }

                    is NoticeAdminApi.Result.Failed -> toastFailed(result)
                }
            }
        }
    }

    private fun confirmDelete(notice: NoticeAdminApi.Notice) {
        if (!canManage) return
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.admin_notice_delete_title, notice.title))
            .setMessage(R.string.admin_notice_delete_message)
            .setPositiveButton(R.string.admin_delete) { _, _ -> delete(notice) }
            .setNegativeButton(R.string.admin_cancel, null)
            .show()
    }

    private fun delete(notice: NoticeAdminApi.Notice) {
        binding.progressNotices.visibility = View.VISIBLE
        executor.execute {
            val result = NoticeAdminApi.delete(applicationContext, notice.id)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                binding.progressNotices.visibility = View.GONE
                when (result) {
                    is NoticeAdminApi.Result.Ok -> {
                        toast(R.string.admin_deleted)
                        load()
                    }

                    is NoticeAdminApi.Result.Unauthorized -> toast(R.string.admin_sign_in_required)
                    is NoticeAdminApi.Result.Forbidden -> toast(R.string.admin_no_permission)
                    is NoticeAdminApi.Result.Failed -> toastFailed(result)
                }
            }
        }
    }

    private fun toastFailed(result: NoticeAdminApi.Result.Failed) {
        val message = result.message?.takeIf { it.isNotBlank() }
            ?: getString(R.string.admin_group_network_error)
        val text = if (result.status == HttpURLConnection.HTTP_NOT_FOUND) {
            getString(R.string.admin_error_not_found)
        } else {
            getString(R.string.admin_group_failed, message)
        }
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }

    private fun toast(stringRes: Int) {
        Toast.makeText(this, stringRes, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        super.onDestroy()
        executor.shutdownNow()
    }
}
