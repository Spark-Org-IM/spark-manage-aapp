package org.sparkorg.sparkmanage.ui.admin

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import org.sparkorg.sparkmanage.MainActivity
import org.sparkorg.sparkmanage.data.AdminInboxStore
import org.sparkorg.sparkmanage.data.AppLanguageManager
import org.sparkorg.sparkmanage.data.AppLog
import org.sparkorg.sparkmanage.data.AppThemeManager
import org.sparkorg.sparkmanage.databinding.ActivityAdminInboxBinding
import org.sparkorg.sparkmanage.util.applyEdgeToEdge

/**
 * Local inbox for management events.
 *
 * The list is read from disk; no network is required. Opening a row marks it
 * read and routes reports to the flag queue, notices to the notice centre and
 * everything else to the hub.
 */
class AdminInboxActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAdminInboxBinding
    private lateinit var adapter: AdminInboxAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        binding = ActivityAdminInboxBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        binding.toolbarInbox.setNavigationOnClickListener { finish() }
        adapter = AdminInboxAdapter { item -> open(item) }
        binding.listInbox.layoutManager = LinearLayoutManager(this)
        binding.listInbox.adapter = adapter
        binding.buttonInboxReadAll.setOnClickListener { markAllRead() }
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        val items = AdminInboxStore.items(applicationContext)
        adapter.submit(items)
        binding.textInboxEmpty.visibility =
            if (items.isEmpty()) View.VISIBLE else View.GONE
        binding.buttonInboxReadAll.visibility =
            if (items.any { !it.read }) View.VISIBLE else View.GONE
    }

    private fun markAllRead() {
        AdminInboxStore.markAllRead(applicationContext)
        render()
    }

    private fun open(item: AdminInboxStore.Item) {
        AdminInboxStore.markRead(applicationContext, item.id)
        if (item.target == AdminInboxStore.Target.FLAGS) {
            startActivity(
                AdminForumFlagsActivity.intent(this, discussionIdFromLink(item.link))
            )
            return
        }
        val target = when (item.target) {
            AdminInboxStore.Target.NOTICES -> AdminNoticesActivity::class.java
            else -> MainActivity::class.java
        }
        startActivity(
            Intent(this, target).apply {
                if (item.target == AdminInboxStore.Target.HOME) {
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
            }
        )
    }

    /** Extracts the discussion id from a Flarum `/d/{id}` or `/discussion/{id}` link. */
    private fun discussionIdFromLink(link: String): String? =
        Regex("/(?:d|discussion)/(\\d+)").find(link)?.groupValues?.getOrNull(1)
}
