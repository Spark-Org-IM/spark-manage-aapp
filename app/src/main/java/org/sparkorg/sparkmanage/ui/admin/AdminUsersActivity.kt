package org.sparkorg.sparkmanage.ui.admin

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.AdminUserApi
import org.sparkorg.sparkmanage.data.AppLanguageManager
import org.sparkorg.sparkmanage.data.AppLog
import org.sparkorg.sparkmanage.data.AppThemeManager
import org.sparkorg.sparkmanage.databinding.ActivityAdminUsersBinding
import org.sparkorg.sparkmanage.databinding.DialogAdminUserCreateBinding
import org.sparkorg.sparkmanage.util.applyEdgeToEdge
import java.util.concurrent.Executors

/**
 * Lists site accounts and creates new ones (the machine twin of the web
 * panel's `/admin/users`).
 *
 * Reading needs `users.manage`; creating an `admin` account additionally needs
 * an admin session, enforced by the server. Role and grant editing, password
 * reset and deletion live in [AdminUserDetailActivity], matching the web flow.
 */
class AdminUsersActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAdminUsersBinding
    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var adapter: AdminUserAdapter

    private var loading = false
    private var loadingMore = false
    private var hasMore = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        binding = ActivityAdminUsersBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        binding.toolbarUsers.setNavigationOnClickListener {
            onBackPressedDispatcher.onBackPressed()
        }

        adapter = AdminUserAdapter { user -> openDetail(user) }
        val layoutManager = LinearLayoutManager(this)
        binding.listUsers.layoutManager = layoutManager
        binding.listUsers.adapter = adapter
        binding.listUsers.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy <= 0 || loading || loadingMore || !hasMore) return
                if (layoutManager.findLastVisibleItemPosition() >= adapter.itemCount - 5) {
                    loadMore(adapter.itemCount)
                }
            }
        })
        binding.fabUserAdd.setOnClickListener { showCreateDialog() }
    }

    override fun onResume() {
        super.onResume()
        // A save/delete in the detail screen returns here; refresh unconditionally.
        load()
    }

    private fun openDetail(user: AdminUserApi.UserSummary) {
        startActivity(AdminUserDetailActivity.intent(this, user.username))
    }

    private fun load() {
        if (loading) return
        loading = true
        binding.progressUsers.visibility = View.VISIBLE
        binding.progressUsersMore.visibility = View.GONE
        binding.textUsersEmpty.visibility = View.GONE
        executor.execute {
            val result = AdminUserApi.list(applicationContext, AdminUserApi.PAGE_SIZE, 0)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                loading = false
                binding.progressUsers.visibility = View.GONE
                when (result) {
                    is AdminUserApi.Result.Ok -> {
                        adapter.submit(result.value.users)
                        hasMore = result.value.hasMore
                        binding.textUsersEmpty.visibility =
                            if (result.value.users.isEmpty()) View.VISIBLE else View.GONE
                    }

                    is AdminUserApi.Result.Unauthorized -> {
                        toast(R.string.admin_sign_in_required)
                        finish()
                    }

                    is AdminUserApi.Result.Forbidden -> {
                        toast(R.string.admin_user_admin_only)
                        finish()
                    }

                    is AdminUserApi.Result.Failed -> toastFailed(result)
                }
            }
        }
    }

    private fun loadMore(offset: Int) {
        if (loadingMore || !hasMore) return
        loadingMore = true
        binding.progressUsersMore.visibility = View.VISIBLE
        executor.execute {
            val result = AdminUserApi.list(applicationContext, AdminUserApi.PAGE_SIZE, offset)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                loadingMore = false
                binding.progressUsersMore.visibility = View.GONE
                when (result) {
                    is AdminUserApi.Result.Ok -> {
                        adapter.append(result.value.users)
                        hasMore = result.value.hasMore
                        if (!adapter.hasItems()) {
                            binding.textUsersEmpty.visibility = View.VISIBLE
                        }
                    }

                    is AdminUserApi.Result.Unauthorized ->
                        toast(R.string.admin_sign_in_required)

                    is AdminUserApi.Result.Forbidden ->
                        toast(R.string.admin_user_admin_only)

                    is AdminUserApi.Result.Failed -> toastFailed(result)
                }
            }
        }
    }

    /* ── create ───────────────────────────────────────────────────────── */

    private fun showCreateDialog() {
        val view = DialogAdminUserCreateBinding.inflate(layoutInflater)
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.admin_users_add)
            .setView(view.root)
            .setPositiveButton(R.string.admin_create, null)
            .setNegativeButton(R.string.admin_cancel, null)
            .create()

        // The positive button is installed by hand so a validation failure
        // keeps the dialog open instead of dismissing it.
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).apply {
                setText(R.string.admin_create)
                setOnClickListener { submitCreate(dialog, view) }
            }
        }
        dialog.show()
    }

    private fun submitCreate(
        dialog: AlertDialog,
        view: DialogAdminUserCreateBinding
    ) {
        val username = view.editUserUsername.text.toString().trim()
        val display = view.editUserDisplay.text.toString().trim()
        val password = view.editUserPassword.text.toString()
        if (username.isBlank()) {
            view.editUserUsername.error = getString(R.string.admin_user_error_username)
            return
        }
        if (password.length < 8) {
            view.editUserPassword.error = getString(R.string.admin_user_error_password)
            return
        }
        val role = when {
            view.radioUserRoleAdmin.isChecked -> "admin"
            view.radioUserRoleGuest.isChecked -> "guest"
            else -> "user"
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
        executor.execute {
            val result = AdminUserApi.create(
                applicationContext, username, password, display, role
            )
            handler.post {
                if (isFinishing || isDestroyed) return@post
                when (result) {
                    is AdminUserApi.Result.Ok -> {
                        toast(R.string.admin_user_created)
                        dialog.dismiss()
                        load()
                    }

                    is AdminUserApi.Result.Unauthorized -> {
                        toast(R.string.admin_sign_in_required)
                        dialog.dismiss()
                    }

                    is AdminUserApi.Result.Forbidden -> {
                        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = true
                        toast(R.string.admin_user_admin_only)
                    }

                    is AdminUserApi.Result.Failed -> {
                        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = true
                        toastFailed(result)
                    }
                }
            }
        }
    }

    /* ── plumbing ─────────────────────────────────────────────────────── */

    private fun toastFailed(result: AdminUserApi.Result.Failed) {
        val message = result.message?.takeIf { it.isNotBlank() }
            ?: getString(R.string.admin_user_network_error)
        Toast.makeText(
            this, getString(R.string.admin_user_failed, message), Toast.LENGTH_LONG
        ).show()
    }

    private fun toast(stringRes: Int) {
        Toast.makeText(this, stringRes, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        super.onDestroy()
        executor.shutdownNow()
    }
}
