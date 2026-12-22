package org.sparkorg.sparkmanage.ui.admin

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.AccountRepository
import org.sparkorg.sparkmanage.data.AdminUserApi
import org.sparkorg.sparkmanage.data.AppLanguageManager
import org.sparkorg.sparkmanage.data.AppLog
import org.sparkorg.sparkmanage.data.AppThemeManager
import org.sparkorg.sparkmanage.databinding.ActivityAdminUserDetailBinding
import org.sparkorg.sparkmanage.ui.SparkUi
import org.sparkorg.sparkmanage.util.applyEdgeToEdge
import java.util.concurrent.Executors

/**
 * One site account: role, direct four-state grants, group memberships, the
 * effective union, password reset and delete — the app twin of the web
 * panel's `/admin/users/{username}`.
 *
 * Role and grant writes are admin-only on the server; the same guards apply
 * here (no self-demotion, last admin protected, admins own all permissions).
 * When the role is not `user`, the direct-grant selectors are disabled because
 * the server resets them.
 */
class AdminUserDetailActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAdminUserDetailBinding
    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    private var username: String = ""
    private var catalog: Map<String, String> = emptyMap()
    private val stateGroups = LinkedHashMap<String, RadioGroup>()
    private var loading = false
    private var saving = false
    private var canRole = false
    private var canGrants = false
    private var canWrite = false
    private var canDelete = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        binding = ActivityAdminUserDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        binding.toolbarUserDetail.setNavigationOnClickListener {
            onBackPressedDispatcher.onBackPressed()
        }
        username = intent.getStringExtra(EXTRA_USERNAME).orEmpty()
        if (username.isBlank()) {
            finish()
            return
        }

        binding.groupUserRole.setOnCheckedChangeListener { _, _ -> applyRoleState() }
        binding.buttonUserSave.setOnClickListener { save() }
        binding.buttonUserPassword.setOnClickListener { showPasswordDialog() }
        binding.buttonUserDelete.setOnClickListener { confirmDelete() }

        load()
    }

    /* ── loading ──────────────────────────────────────────────────────── */

    private fun load() {
        if (loading) return
        loading = true
        binding.progressUserDetail.visibility = View.VISIBLE
        executor.execute {
            val profile = AccountRepository.loadProfile(applicationContext, "home")
            val result = AdminUserApi.detail(applicationContext, username)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                loading = false
                binding.progressUserDetail.visibility = View.GONE
                canRole = profile?.hasPermission("users.role") == true
                canGrants = profile?.hasPermission("users.grants") == true
                canWrite = profile?.hasPermission("users.write") == true
                canDelete = profile?.hasPermission("users.delete") == true
                when (result) {
                    is AdminUserApi.Result.Ok -> bind(result.value)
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

    private fun bind(detail: AdminUserApi.Detail) {
        val user = detail.user
        catalog = detail.catalog
        binding.textUserName.text = user.displayName
        binding.textUserHandle.text = getString(R.string.admin_user_handle, user.username)

        val meta = ArrayList<String>()
        user.email?.let {
            meta.add(getString(R.string.admin_user_meta_email, it))
        }
        meta.add(getString(R.string.admin_user_meta_created, user.createdAt))
        user.lastLoginAt?.let {
            meta.add(getString(R.string.admin_user_meta_login, it))
        }
        user.lastSeenAt?.let {
            meta.add(getString(R.string.admin_user_meta_seen, it))
        }
        binding.textUserMeta.text = meta.joinToString("\n")

        when (user.role) {
            "admin" -> binding.radioUserRoleAdmin.isChecked = true
            "guest" -> binding.radioUserRoleGuest.isChecked = true
            else -> binding.radioUserRoleUser.isChecked = true
        }
        renderPermissions(user.permissionStates)
        renderGroups(user.groups)
        renderEffective(user)
        applyGates()
        applyRoleState()
    }

    /** Shows only the write actions the signed-in account may perform. */
    private fun applyGates() {
        binding.buttonUserSave.visibility =
            if (canRole || canGrants) View.VISIBLE else View.GONE
        binding.buttonUserPassword.visibility =
            if (canWrite) View.VISIBLE else View.GONE
        binding.buttonUserDelete.visibility =
            if (canDelete) View.VISIBLE else View.GONE
        val roleGroup = binding.groupUserRole
        for (i in 0 until roleGroup.childCount) {
            roleGroup.getChildAt(i).isEnabled = canRole
        }
    }

    /**
     * Renders one four-state selector per permission. A missing state defaults
     * to "not granted" (3), matching the server's normalisation.
     */
    private fun renderPermissions(states: Map<String, Int>) {
        binding.containerPermissions.removeAllViews()
        stateGroups.clear()
        for ((grant, label) in catalog) {
            val block = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                setPadding(0, SparkUi.dp(context, 8), 0, SparkUi.dp(context, 8))
            }
            block.addView(SparkUi.formLabel(this, label))
            val group = RadioGroup(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            val current = states[grant] ?: 3
            val ids = ArrayList<Int>(4)
            for (state in 1..4) {
                val button = RadioButton(this).apply {
                    id = View.generateViewId()
                    tag = state
                    text = getString(stateLabel(state))
                    setTextAppearance(R.style.TextAppearance_Spark_Meta)
                }
                ids.add(button.id)
                group.addView(button)
            }
            group.check(ids[current - 1])
            block.addView(group)
            stateGroups[grant] = group
            binding.containerPermissions.addView(block)
        }
    }

    private fun renderGroups(groups: List<AdminUserApi.GroupRef>) {
        binding.containerGroups.removeAllViews()
        binding.textUserGroups.text = getString(R.string.admin_user_groups, groups.size)
        if (groups.isEmpty()) {
            binding.containerGroups.addView(
                SparkUi.body(this, getString(R.string.admin_user_no_groups))
            )
            return
        }
        for (group in groups) {
            val granted = group.permissionStates.values.count { it == 1 || it == 2 }
            val denied = group.permissionStates.values.count { it == 4 }
            binding.containerGroups.addView(
                SparkUi.body(
                    this,
                    getString(
                        R.string.admin_user_group_row,
                        group.displayName,
                        group.name,
                        getString(R.string.admin_user_group_meta, granted, denied)
                    )
                ).apply {
                    setPadding(0, SparkUi.dp(context, 4), 0, SparkUi.dp(context, 4))
                }
            )
        }
    }

    private fun renderEffective(user: AdminUserApi.UserDetail) {
        val text = when (user.role) {
            "admin" -> getString(R.string.admin_user_effective_admin)
            "guest" -> getString(R.string.admin_user_effective_guest)
            else -> {
                val lines = ArrayList<String>()
                for ((grant, state) in user.effectiveStates) {
                    if (state != 1 && state != 2) continue
                    lines.add(
                        getString(
                            R.string.admin_user_effective_line,
                            catalog[grant] ?: grant,
                            getString(stateLabel(state))
                        )
                    )
                }
                if (lines.isEmpty()) getString(R.string.admin_user_effective_none)
                else lines.joinToString("\n")
            }
        }
        binding.textUserEffective.text = text
    }

    /**
     * Direct grants only apply to `user` (the server resets them otherwise)
     * and require `users.grants`.
     */
    private fun applyRoleState() {
        val enabled = canGrants && binding.radioUserRoleUser.isChecked
        binding.containerPermissions.alpha = if (enabled) 1f else 0.4f
        for (group in stateGroups.values) {
            for (i in 0 until group.childCount) {
                group.getChildAt(i).isEnabled = enabled
            }
        }
    }

    private fun stateLabel(state: Int): Int = when (state) {
        1 -> R.string.admin_perm_allow
        2 -> R.string.admin_perm_review
        4 -> R.string.admin_perm_deny
        else -> R.string.admin_perm_none
    }

    private fun currentStates(): Map<String, Int> {
        val states = LinkedHashMap<String, Int>()
        for ((grant, group) in stateGroups) {
            val checked = group.findViewById<RadioButton>(group.checkedRadioButtonId)
            states[grant] = (checked?.tag as? Int) ?: 3
        }
        return states
    }

    private fun currentRole(): String = when {
        binding.radioUserRoleAdmin.isChecked -> "admin"
        binding.radioUserRoleGuest.isChecked -> "guest"
        else -> "user"
    }

    /* ── actions ──────────────────────────────────────────────────────── */

    private fun save() {
        if (saving || (!canRole && !canGrants)) return
        saving = true
        busy(true)
        executor.execute {
            val result = AdminUserApi.setRole(
                applicationContext, username, currentRole(), currentStates()
            )
            handler.post {
                if (isFinishing || isDestroyed) return@post
                saving = false
                busy(false)
                when (result) {
                    is AdminUserApi.Result.Ok -> {
                        toast(R.string.admin_saved)
                        load()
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

    private fun showPasswordDialog() {
        val input = SparkUi.input(this).apply {
            hint = getString(R.string.admin_user_password_hint)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                SparkUi.dp(context, 24),
                SparkUi.dp(context, 8),
                SparkUi.dp(context, 24),
                0
            )
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.admin_user_reset_password)
            .setView(container)
            .setPositiveButton(R.string.admin_save, null)
            .setNegativeButton(R.string.admin_cancel, null)
            .create()
            .apply {
                setOnShowListener {
                    getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val password = input.text.toString()
                        if (password.length < 8) {
                            input.error = getString(R.string.admin_user_error_password)
                            return@setOnClickListener
                        }
                        dismiss()
                        changePassword(password)
                    }
                }
                show()
            }
    }

    private fun changePassword(password: String) {
        busy(true)
        executor.execute {
            val result = AdminUserApi.setPassword(applicationContext, username, password)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                busy(false)
                when (result) {
                    is AdminUserApi.Result.Ok -> toast(R.string.admin_user_password_saved)
                    is AdminUserApi.Result.Unauthorized ->
                        toast(R.string.admin_sign_in_required)

                    is AdminUserApi.Result.Forbidden ->
                        toast(R.string.admin_user_admin_only)

                    is AdminUserApi.Result.Failed -> toastFailed(result)
                }
            }
        }
    }

    private fun confirmDelete() {
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.admin_user_delete_confirm, username))
            .setPositiveButton(R.string.admin_delete) { _, _ -> delete() }
            .setNegativeButton(R.string.admin_cancel, null)
            .show()
    }

    private fun delete() {
        busy(true)
        executor.execute {
            val result = AdminUserApi.delete(applicationContext, username)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                busy(false)
                when (result) {
                    is AdminUserApi.Result.Ok -> {
                        toast(R.string.admin_user_deleted)
                        finish()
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

    /* ── plumbing ─────────────────────────────────────────────────────── */

    private fun busy(value: Boolean) {
        binding.buttonUserSave.isEnabled = !value
        binding.buttonUserPassword.isEnabled = !value
        binding.buttonUserDelete.isEnabled = !value
        binding.progressUserDetail.visibility = if (value) View.VISIBLE else View.GONE
    }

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

    companion object {
        private const val EXTRA_USERNAME = "username"

        fun intent(context: Context, username: String): Intent =
            Intent(context, AdminUserDetailActivity::class.java)
                .putExtra(EXTRA_USERNAME, username)
    }
}
