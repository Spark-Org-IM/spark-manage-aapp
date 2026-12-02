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
import org.sparkorg.sparkmanage.data.AppLanguageManager
import org.sparkorg.sparkmanage.data.AppLog
import org.sparkorg.sparkmanage.data.AppThemeManager
import org.sparkorg.sparkmanage.data.GroupApi
import org.sparkorg.sparkmanage.databinding.ActivityAdminGroupsBinding
import org.sparkorg.sparkmanage.util.applyEdgeToEdge
import java.util.concurrent.Executors

/**
 * Lists the site's user groups (permission bundles).
 *
 * Reading and writing both need `users.manage`; the site additionally allows
 * only an admin account to write. Creation and editing happen in
 * [AdminGroupEditActivity]; deletion is confirmed here.
 */
class AdminGroupsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAdminGroupsBinding
    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var adapter: AdminGroupAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        binding = ActivityAdminGroupsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        binding.toolbarGroups.setNavigationOnClickListener {
            onBackPressedDispatcher.onBackPressed()
        }

        adapter = AdminGroupAdapter(
            onEdit = { group -> openEditor(group.id) },
            onDelete = { group -> confirmDelete(group) }
        )
        binding.listGroups.layoutManager = LinearLayoutManager(this)
        binding.listGroups.adapter = adapter
        binding.fabGroupAdd.setOnClickListener { openEditor(0L) }
    }

    override fun onResume() {
        super.onResume()
        // A save/create in the editor returns here; refresh unconditionally.
        load()
    }

    private fun openEditor(groupId: Long) {
        startActivity(AdminGroupEditActivity.intent(this, groupId))
    }

    private fun load() {
        binding.progressGroups.visibility = View.VISIBLE
        binding.textGroupsEmpty.visibility = View.GONE
        executor.execute {
            val result = GroupApi.list(this)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                binding.progressGroups.visibility = View.GONE
                when (result) {
                    is GroupApi.Result.Ok -> {
                        val groups = result.value.groups
                        adapter.submit(groups)
                        binding.textGroupsEmpty.visibility =
                            if (groups.isEmpty()) View.VISIBLE else View.GONE
                    }

                    is GroupApi.Result.Unauthorized -> {
                        toast(R.string.admin_group_sign_in)
                        finish()
                    }

                    is GroupApi.Result.Forbidden -> {
                        toast(R.string.admin_group_admin_only)
                        finish()
                    }

                    is GroupApi.Result.Failed -> toastFailed(result)
                }
            }
        }
    }

    private fun confirmDelete(group: GroupApi.Group) {
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.admin_group_delete_confirm, group.displayName))
            .setPositiveButton(R.string.admin_delete) { _, _ -> delete(group) }
            .setNegativeButton(R.string.admin_cancel, null)
            .show()
    }

    private fun delete(group: GroupApi.Group) {
        binding.progressGroups.visibility = View.VISIBLE
        executor.execute {
            val result = GroupApi.delete(this, group.id)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                binding.progressGroups.visibility = View.GONE
                when (result) {
                    is GroupApi.Result.Ok -> {
                        toast(R.string.admin_group_deleted)
                        load()
                    }

                    is GroupApi.Result.Unauthorized -> toast(R.string.admin_group_sign_in)
                    is GroupApi.Result.Forbidden -> toast(R.string.admin_group_admin_only)
                    is GroupApi.Result.Failed -> toastFailed(result)
                }
            }
        }
    }

    private fun toastFailed(result: GroupApi.Result.Failed) {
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
}
