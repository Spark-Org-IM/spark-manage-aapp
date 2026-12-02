package org.sparkorg.sparkmanage

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import org.sparkorg.sparkmanage.data.AccountRepository
import org.sparkorg.sparkmanage.data.AppLanguageManager
import org.sparkorg.sparkmanage.data.AppLog
import org.sparkorg.sparkmanage.data.AppThemeManager
import org.sparkorg.sparkmanage.data.ForumRepository
import org.sparkorg.sparkmanage.databinding.ActivityMainBinding
import org.sparkorg.sparkmanage.ui.admin.AdminActivity
import org.sparkorg.sparkmanage.ui.admin.AdminForumActivity
import org.sparkorg.sparkmanage.ui.admin.AdminGroupsActivity
import org.sparkorg.sparkmanage.util.applyEdgeToEdge

/**
 * Management hub.
 *
 * One row per managed service: home-site content, forum moderation and the
 * server status viewer, plus the account and settings screens. Each target
 * enforces its own permissions; this screen only routes.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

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
        binding.rowManageForum.setOnClickListener {
            startActivity(Intent(this, AdminForumActivity::class.java))
        }
        binding.rowManageStatus.setOnClickListener {
            startActivity(Intent(this, StatusActivity::class.java))
        }
        binding.rowManageGroups.setOnClickListener {
            startActivity(Intent(this, AdminGroupsActivity::class.java))
        }
        binding.rowManageAccount.setOnClickListener {
            startActivity(Intent(this, AccountActivity::class.java))
        }
        binding.rowManageSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        renderAccountState()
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
    }

    private fun signedInLabel(signedIn: Boolean): String = getString(
        if (signedIn) R.string.manage_signed_in else R.string.manage_signed_out
    )
}
