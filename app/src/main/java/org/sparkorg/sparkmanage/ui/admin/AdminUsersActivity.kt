package org.sparkorg.sparkmanage.ui.admin

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.AccountRepository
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
 * Reading needs `users.view`; the FAB needs `users.create` (creating an
 * `admin` account still needs an admin session, enforced by the server). Role
 * and grant editing, password reset and deletion live in
 * [AdminUserDetailActivity], matching the web flow.
 */
class AdminUsersActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAdminUsersBinding
    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var adapter: AdminUserAdapter

    private var loading = false
    private var loadingMore = false
    private var hasMore = false
    private var generation = 0
    private var selectedRole = ""
    private var canCreate = false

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

        val roles = listOf(
            getString(R.string.admin_users_filter_all),
            getString(R.string.admin_users_filter_user),
            getString(R.string.admin_users_filter_guest),
            getString(R.string.admin_users_filter_admin)
        )
        binding.spinnerUsersRole.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            roles
        ).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        binding.spinnerUsersRole.setSelection(0)
        binding.spinnerUsersRole.onItemSelectedListener =
            object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: AdapterView<*>?,
                    view: View?,
                    position: Int,
                    id: Long
                ) {
                    val role = ROLE_VALUES.getOrElse(position) { "" }
                    if (role == selectedRole) return
                    selectedRole = role
                    load()
                }

                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
        binding.editUsersSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                load()
                true
            } else {
                false
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // A save/delete in the detail screen returns here; refresh unconditionally.
        refreshProfile()
        load()
    }

    /** `users.create` controls whether the create FAB is shown. */
    private fun refreshProfile() {
        executor.execute {
            val profile = AccountRepository.loadProfile(applicationContext, "home")
            val allowed = profile?.hasPermission("users.create") == true
            handler.post {
                if (isFinishing || isDestroyed) return@post
                canCreate = allowed
                binding.fabUserAdd.visibility = if (allowed) View.VISIBLE else View.GONE
            }
        }
    }

    private fun openDetail(user: AdminUserApi.UserSummary) {
        startActivity(AdminUserDetailActivity.intent(this, user.username))
    }

    private fun load() {
        val gen = ++generation
        loading = true
        val query = binding.editUsersSearch.text?.toString()?.trim().orEmpty()
        val role = selectedRole
        binding.progressUsers.visibility = View.VISIBLE
        binding.progressUsersMore.visibility = View.GONE
        binding.textUsersEmpty.visibility = View.GONE
        executor.execute {
            val result = AdminUserApi.list(
                applicationContext,
                AdminUserApi.PAGE_SIZE,
                0,
                query,
                role
            )
            handler.post {
                if (isFinishing || isDestroyed || gen != generation) return@post
                loading = false
                binding.progressUsers.visibility = View.GONE
                when (result) {
                    is AdminUserApi.Result.Ok -> {
                        adapter.submit(result.value.users)
                        hasMore = result.value.hasMore
                        val emptyRes = if (query.isNotBlank() || role.isNotBlank()) {
                            R.string.admin_users_search_empty
                        } else {
                            R.string.admin_users_empty
                        }
                        binding.textUsersEmpty.setText(emptyRes)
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
        val gen = generation
        val query = binding.editUsersSearch.text?.toString()?.trim().orEmpty()
        val role = selectedRole
        binding.progressUsersMore.visibility = View.VISIBLE
        executor.execute {
            val result = AdminUserApi.list(
                applicationContext,
                AdminUserApi.PAGE_SIZE,
                offset,
                query,
                role
            )
            handler.post {
                if (isFinishing || isDestroyed || gen != generation) return@post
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
        if (!canCreate) return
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

    private companion object {
        val ROLE_VALUES = listOf("", "user", "guest", "admin")
    }
}
