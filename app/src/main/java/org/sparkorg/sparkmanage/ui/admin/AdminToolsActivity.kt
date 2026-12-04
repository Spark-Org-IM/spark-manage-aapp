package org.sparkorg.sparkmanage.ui.admin

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.AccountRepository
import org.sparkorg.sparkmanage.data.AppLanguageManager
import org.sparkorg.sparkmanage.data.AppLog
import org.sparkorg.sparkmanage.data.AppThemeManager
import org.sparkorg.sparkmanage.databinding.ActivityAdminToolsBinding
import org.sparkorg.sparkmanage.databinding.ItemAdminToolBinding
import org.sparkorg.sparkmanage.util.applyEdgeToEdge
import java.util.concurrent.Executors

/**
 * Site-tools hub: the JSON twins the web panel has beyond content/user
 * management. Each row hides itself when the signed-in profile lacks the
 * grant the target page needs; every target page re-checks server-side.
 */
class AdminToolsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAdminToolsBinding
    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        binding = ActivityAdminToolsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        binding.toolbarTools.setNavigationOnClickListener { finish() }

        bind(binding.rowToolStatus, R.string.tools_status_title, R.string.tools_status_summary) {
            startActivity(Intent(this, AdminStatusActivity::class.java))
        }
        bind(binding.rowToolSearch, R.string.tools_search_title, R.string.tools_search_summary) {
            startActivity(Intent(this, AdminSearchActivity::class.java))
        }
        bind(binding.rowToolHistory, R.string.tools_history_title, R.string.tools_history_summary) {
            startActivity(Intent(this, AdminHistoryActivity::class.java))
        }
        bind(binding.rowToolTokens, R.string.tools_tokens_title, R.string.tools_tokens_summary) {
            startActivity(Intent(this, AdminTokensActivity::class.java))
        }
        bind(binding.rowToolOauth, R.string.tools_oauth_title, R.string.tools_oauth_summary) {
            startActivity(Intent(this, AdminOauthActivity::class.java))
        }
        bind(binding.rowToolWebhooks, R.string.tools_webhooks_title, R.string.tools_webhooks_summary) {
            startActivity(Intent(this, AdminWebhooksActivity::class.java))
        }
        bind(binding.rowToolSettings, R.string.tools_settings_title, R.string.tools_settings_summary) {
            startActivity(Intent(this, AdminSettingsActivity::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissions()
    }

    private fun bind(
        row: ItemAdminToolBinding,
        titleRes: Int,
        summaryRes: Int,
        onClick: () -> Unit
    ) {
        row.textAdminToolTitle.setText(titleRes)
        row.textAdminToolSummary.setText(summaryRes)
        row.root.setOnClickListener { onClick() }
    }

    /**
     * `history.revert` gates history, `tokens.manage` tokens/OAuth and
     * `settings.manage` the site settings plus webhook registry.
     */
    private fun refreshPermissions() {
        executor.execute {
            val profile = AccountRepository.loadProfile(applicationContext, "home")
            val canHistory = profile?.hasPermission("history.revert") == true
            val canTokens = profile?.hasPermission("tokens.manage") == true
            val canSettings = profile?.hasPermission("settings.manage") == true
            handler.post {
                if (isFinishing || isDestroyed) return@post
                binding.rowToolHistory.root.visibility = visible(canHistory)
                binding.rowToolTokens.root.visibility = visible(canTokens)
                binding.rowToolOauth.root.visibility = visible(canTokens)
                binding.rowToolWebhooks.root.visibility = visible(canSettings)
                binding.rowToolSettings.root.visibility = visible(canSettings)
            }
        }
    }

    private fun visible(shown: Boolean): Int =
        if (shown) View.VISIBLE else View.GONE

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
    }
}
