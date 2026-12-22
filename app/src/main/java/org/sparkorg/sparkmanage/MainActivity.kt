package org.sparkorg.sparkmanage

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import org.sparkorg.sparkmanage.data.AccountRepository
import org.sparkorg.sparkmanage.data.AdminInboxStore
import org.sparkorg.sparkmanage.data.AppLanguageManager
import org.sparkorg.sparkmanage.data.AppLog
import org.sparkorg.sparkmanage.data.AppThemeManager
import org.sparkorg.sparkmanage.data.ForumRepository
import org.sparkorg.sparkmanage.data.WorkStatusStore
import org.sparkorg.sparkmanage.databinding.ActivityMainBinding
import org.sparkorg.sparkmanage.ui.admin.AdminActivity
import org.sparkorg.sparkmanage.ui.admin.AdminForumActivity
import org.sparkorg.sparkmanage.ui.admin.AdminForumUsersActivity
import org.sparkorg.sparkmanage.ui.admin.AdminGroupsActivity
import org.sparkorg.sparkmanage.ui.admin.AdminInboxActivity
import org.sparkorg.sparkmanage.ui.admin.AdminNoticesActivity
import org.sparkorg.sparkmanage.ui.admin.AdminToolsActivity
import org.sparkorg.sparkmanage.ui.admin.AdminUsersActivity
import org.sparkorg.sparkmanage.util.applyEdgeToEdge
import java.util.concurrent.Executors

/**
 * Management hub.
 *
 * One row per managed service: home-site content, notices, inbox, forum
 * moderation and the server status viewer, plus the account and settings
 * screens. Each target enforces its own permissions; this screen only routes.
 * The notice row is hidden without the `settings.manage` grant.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private var syncingWorkStatus = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Keep language and theme consistent across every entry point.
        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)

        // The logging gate reads a preference, so bind it before any log call.
        AppLog.init(applicationContext)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        binding.rowManageHome.setOnClickListener {
            startActivity(Intent(this, AdminActivity::class.java))
        }
        binding.rowManageNotices.setOnClickListener {
            startActivity(Intent(this, AdminNoticesActivity::class.java))
        }
        binding.rowManageInbox.setOnClickListener {
            startActivity(Intent(this, AdminInboxActivity::class.java))
        }
        binding.rowManageForum.setOnClickListener {
            startActivity(Intent(this, AdminForumActivity::class.java))
        }
        binding.rowManageForumUsers.setOnClickListener {
            startActivity(Intent(this, AdminForumUsersActivity::class.java))
        }
        binding.rowManageStatus.setOnClickListener {
            startActivity(Intent(this, StatusActivity::class.java))
        }
        binding.rowManageGroups.setOnClickListener {
            startActivity(Intent(this, AdminGroupsActivity::class.java))
        }
        binding.rowManageUsers.setOnClickListener {
            startActivity(Intent(this, AdminUsersActivity::class.java))
        }
        binding.rowManageTools.setOnClickListener {
            startActivity(Intent(this, AdminToolsActivity::class.java))
        }
        binding.rowManageAccount.setOnClickListener {
            startActivity(Intent(this, AccountActivity::class.java))
        }
        binding.rowManageSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        binding.groupWorkStatus.setOnCheckedChangeListener { _, checkedId ->
            if (syncingWorkStatus) return@setOnCheckedChangeListener
            WorkStatusStore.set(applicationContext, statusFor(checkedId))
        }
    }

    override fun onResume() {
        super.onResume()
        renderAccountState()
        syncWorkStatus()
        renderInboxBadge()
        refreshPermissions()
    }

    /** Shows the sign-in state of both independent accounts. */
    private fun renderAccountState() {
        val homeSignedIn = AccountRepository.isSignedIn(applicationContext, "home")
        val forumSignedIn = ForumRepository.isSignedIn(applicationContext)
        binding.textManageAccountState.text = getString(
            R.string.manage_account_state,
            signedInLabel(homeSignedIn),
            signedInLabel(forumSignedIn)
        )
        binding.rowManageForumUsers.visibility =
            if (forumSignedIn) View.VISIBLE else View.GONE
    }

    /** Restores the persisted work status without writing it back. */
    private fun syncWorkStatus() {
        syncingWorkStatus = true
        val checkedId = when (WorkStatusStore.get(applicationContext)) {
            WorkStatusStore.Status.WORK -> R.id.radio_work
            WorkStatusStore.Status.BUSY -> R.id.radio_busy
            WorkStatusStore.Status.REST -> R.id.radio_rest
            WorkStatusStore.Status.DND -> R.id.radio_dnd
        }
        binding.groupWorkStatus.check(checkedId)
        syncingWorkStatus = false
    }

    private fun statusFor(checkedId: Int): WorkStatusStore.Status = when (checkedId) {
        R.id.radio_busy -> WorkStatusStore.Status.BUSY
        R.id.radio_rest -> WorkStatusStore.Status.REST
        R.id.radio_dnd -> WorkStatusStore.Status.DND
        else -> WorkStatusStore.Status.WORK
    }

    private fun renderInboxBadge() {
        val unread = AdminInboxStore.unreadCount(applicationContext)
        binding.textManageInboxBadge.visibility =
            if (unread > 0) View.VISIBLE else View.GONE
        binding.textManageInboxBadge.text = unread.toString()
    }

    /**
     * Fine-grained gates (legacy parents expand in [AccountProfile]): notices
     * need notices.view, users users.view and groups groups.view; the tools hub
     * is reachable by any signed-in account (its rows gate themselves and
     * search / permission-review requests only need a login).
     */
    private fun refreshPermissions() {
        executor.execute {
            val profile = AccountRepository.loadProfile(applicationContext, "home")
            val canNotices = profile?.hasPermission("notices.view") == true
            val canUsers = profile?.hasPermission("users.view") == true
            val canGroups = profile?.hasPermission("groups.view") == true
            val canTools = profile != null
            handler.post {
                if (isFinishing || isDestroyed) return@post
                binding.rowManageNotices.visibility =
                    if (canNotices) View.VISIBLE else View.GONE
                binding.rowManageUsers.visibility =
                    if (canUsers) View.VISIBLE else View.GONE
                binding.rowManageGroups.visibility =
                    if (canGroups) View.VISIBLE else View.GONE
                binding.rowManageTools.visibility =
                    if (canTools) View.VISIBLE else View.GONE
            }
        }
    }

    private fun signedInLabel(signedIn: Boolean): String = getString(
        if (signedIn) R.string.manage_signed_in else R.string.manage_signed_out
    )

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
    }
}
