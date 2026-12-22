package org.sparkorg.sparkmanage.ui.admin

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkmanage.AccountActivity
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.AppLanguageManager
import org.sparkorg.sparkmanage.data.AppLog
import org.sparkorg.sparkmanage.data.AppThemeManager
import org.sparkorg.sparkmanage.data.ForumException
import org.sparkorg.sparkmanage.data.ForumFlag
import org.sparkorg.sparkmanage.data.ForumRepository
import org.sparkorg.sparkmanage.databinding.ActivityAdminForumFlagsBinding
import org.sparkorg.sparkmanage.util.applyEdgeToEdge
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Forum flag queue: ignore a report, hide or delete the post, or open the
 * discussion for context.
 *
 * Requires `discussion.viewFlags`. An optional discussion id filters the
 * loaded pages client-side, because Flarum's flag endpoint does not expose a
 * stable discussion filter.
 */
class AdminForumFlagsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAdminForumFlagsBinding

    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val adapter = AdminForumFlagAdapter { flag -> showActions(flag) }

    private var signedIn = false
    private var discussionFilter: String? = null
    private var nextPageUrl: String? = null
    private var loading = false
    private var loadingMore = false
    private var generation = 0

    private enum class Action { DISMISS, HIDE, DELETE, OPEN }

    private data class ActionItem(val action: Action, val labelRes: Int)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        binding = ActivityAdminForumFlagsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        binding.toolbarForumFlags.setNavigationOnClickListener { finish() }
        binding.listForumFlags.layoutManager = LinearLayoutManager(this)
        binding.listForumFlags.adapter = adapter
        binding.swipeForumFlags.setOnRefreshListener { reload(fromSwipe = true) }
        binding.listForumFlags.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val manager = recyclerView.layoutManager as? LinearLayoutManager ?: return
                if (manager.findLastVisibleItemPosition() >= adapter.itemCount - 3) {
                    loadMore()
                }
            }
        })
        binding.buttonForumFlagsSignIn.setOnClickListener { openForumAccount() }
        binding.buttonForumFlagsRetry.setOnClickListener { reload() }

        discussionFilter = intent.getStringExtra(EXTRA_DISCUSSION_ID)
            ?.takeIf { it.isNotBlank() }
        if (discussionFilter != null) {
            binding.textForumFlagsFilter.visibility = View.VISIBLE
            binding.textForumFlagsFilter.text = getString(
                R.string.admin_forum_flags_filter,
                discussionFilter
            )
        }

        signedIn = ForumRepository.isSignedIn(applicationContext)
        if (!signedIn) showSignInState()
    }

    override fun onResume() {
        super.onResume()
        val wasSignedIn = signedIn
        signedIn = ForumRepository.isSignedIn(applicationContext)
        if (!signedIn) {
            showSignInState()
            return
        }
        if (!wasSignedIn || adapter.itemCount == 0) reload()
    }

    private fun reload(fromSwipe: Boolean = false) {
        if (!signedIn) {
            showSignInState()
            return
        }
        val requestedGeneration = ++generation
        nextPageUrl = null
        loading = true
        loadingMore = false
        if (!fromSwipe) {
            adapter.submit(emptyList())
            showLoading()
        }

        executor.execute {
            val page = try {
                ForumRepository.flags(applicationContext)
            } catch (e: Exception) {
                null
            }
            mainHandler.post {
                if (isFinishing || isDestroyed || requestedGeneration != generation) return@post
                loading = false
                binding.swipeForumFlags.isRefreshing = false
                binding.progressForumFlags.visibility = View.GONE
                if (page == null) {
                    showMessage(getString(R.string.admin_forum_flags_load_failed), retry = true)
                    return@post
                }
                nextPageUrl = page.nextUrl
                val items = filter(page.items)
                adapter.submit(items)
                if (items.isEmpty()) {
                    showMessage(getString(R.string.admin_forum_flags_empty), retry = false)
                } else {
                    showList()
                }
            }
        }
    }

    private fun loadMore() {
        val url = nextPageUrl ?: return
        if (loading || loadingMore) return
        loadingMore = true
        val requestedGeneration = generation

        executor.execute {
            val page = try {
                ForumRepository.flagsPage(applicationContext, url)
            } catch (e: Exception) {
                null
            }
            mainHandler.post {
                if (isFinishing || isDestroyed || requestedGeneration != generation) return@post
                loadingMore = false
                if (page == null) {
                    Toast.makeText(
                        this, R.string.admin_forum_load_more_failed, Toast.LENGTH_SHORT
                    ).show()
                } else {
                    nextPageUrl = page.nextUrl
                    val items = filter(page.items)
                    if (items.isNotEmpty()) adapter.append(items)
                }
            }
        }
    }

    private fun filter(items: List<ForumFlag>): List<ForumFlag> {
        val discussion = discussionFilter ?: return items
        return items.filter { it.discussionId == discussion }
    }

    private fun showActions(flag: ForumFlag) {
        val actions = ArrayList<ActionItem>()
        if (flag.postId != null) {
            actions.add(ActionItem(Action.DISMISS, R.string.admin_forum_flag_dismiss))
            actions.add(ActionItem(Action.HIDE, R.string.admin_forum_flag_hide_post))
            actions.add(ActionItem(Action.DELETE, R.string.admin_forum_flag_delete_post))
        }
        if (flag.discussionId != null) {
            actions.add(ActionItem(Action.OPEN, R.string.admin_forum_flag_open_discussion))
        }
        if (actions.isEmpty()) {
            Toast.makeText(this, R.string.admin_forum_no_permission, Toast.LENGTH_LONG).show()
            return
        }
        val labels = actions.map { getString(it.labelRes) }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.admin_forum_flag_actions_title)
            .setItems(labels) { _, which ->
                when (val action = actions[which].action) {
                    Action.DELETE -> confirmDelete(flag, action)
                    else -> runAction(flag, action)
                }
            }
            .setNegativeButton(R.string.admin_cancel, null)
            .show()
    }

    private fun confirmDelete(flag: ForumFlag, action: Action) {
        AlertDialog.Builder(this)
            .setMessage(R.string.admin_forum_flag_delete_message)
            .setPositiveButton(R.string.admin_forum_delete) { _, _ ->
                runAction(flag, action)
            }
            .setNegativeButton(R.string.admin_cancel, null)
            .show()
    }

    private fun runAction(flag: ForumFlag, action: Action) {
        val postId = flag.postId
        if (action != Action.OPEN && postId == null) return
        if (action == Action.OPEN) {
            startActivity(AdminForumDiscussionActivity.intent(this, flag.discussionId.orEmpty()))
            return
        }
        binding.progressForumFlags.visibility = View.VISIBLE
        executor.execute {
            val error = try {
                when (action) {
                    Action.DISMISS -> ForumRepository.dismissFlag(applicationContext, postId!!)
                    Action.HIDE -> ForumRepository.hidePost(applicationContext, postId!!)
                    Action.DELETE -> ForumRepository.deletePost(applicationContext, postId!!)
                    Action.OPEN -> Unit
                }
                null
            } catch (e: ForumException) {
                e
            } catch (e: Exception) {
                ForumException(0, null)
            }
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                binding.progressForumFlags.visibility = View.GONE
                if (error != null) {
                    handleActionError(error)
                    return@post
                }
                Toast.makeText(
                    this,
                    if (action == Action.DISMISS) R.string.admin_forum_flag_dismissed
                    else R.string.admin_forum_updated,
                    Toast.LENGTH_SHORT
                ).show()
                reload()
            }
        }
    }

    private fun handleActionError(error: ForumException) {
        when {
            error.status == 401 -> {
                signedIn = false
                Toast.makeText(
                    this, R.string.admin_forum_session_expired, Toast.LENGTH_LONG
                ).show()
                showSignInState()
            }

            error.status == 403 ->
                Toast.makeText(this, R.string.admin_forum_forbidden, Toast.LENGTH_LONG).show()

            !error.detail.isNullOrBlank() ->
                Toast.makeText(this, error.detail.orEmpty(), Toast.LENGTH_LONG).show()

            else ->
                Toast.makeText(this, R.string.admin_forum_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun showLoading() {
        binding.listForumFlags.visibility = View.GONE
        binding.groupForumFlagsEmpty.visibility = View.GONE
        binding.progressForumFlags.visibility = View.VISIBLE
    }

    private fun showList() {
        binding.listForumFlags.visibility = View.VISIBLE
        binding.groupForumFlagsEmpty.visibility = View.GONE
        binding.progressForumFlags.visibility = View.GONE
    }

    private fun showMessage(message: String, retry: Boolean) {
        binding.swipeForumFlags.isRefreshing = false
        binding.listForumFlags.visibility = View.GONE
        binding.groupForumFlagsEmpty.visibility = View.VISIBLE
        binding.textForumFlagsEmpty.text = message
        binding.buttonForumFlagsSignIn.visibility = View.GONE
        binding.buttonForumFlagsRetry.visibility = if (retry) View.VISIBLE else View.GONE
        binding.progressForumFlags.visibility = View.GONE
    }

    private fun showSignInState() {
        binding.swipeForumFlags.isRefreshing = false
        binding.listForumFlags.visibility = View.GONE
        binding.groupForumFlagsEmpty.visibility = View.VISIBLE
        binding.textForumFlagsEmpty.setText(R.string.admin_forum_sign_in_required)
        binding.buttonForumFlagsSignIn.visibility = View.VISIBLE
        binding.buttonForumFlagsRetry.visibility = View.GONE
        binding.progressForumFlags.visibility = View.GONE
    }

    private fun openForumAccount() {
        startActivity(
            Intent(this, AccountActivity::class.java).apply {
                putExtra(AccountActivity.EXTRA_ACCOUNT_ID, FORUM_ACCOUNT_ID)
            }
        )
    }

    override fun onDestroy() {
        super.onDestroy()
        mainHandler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
    }

    companion object {
        const val EXTRA_DISCUSSION_ID = "discussion_id"

        private const val FORUM_ACCOUNT_ID = "forum"

        fun intent(context: android.content.Context, discussionId: String?): Intent =
            Intent(context, AdminForumFlagsActivity::class.java).apply {
                if (!discussionId.isNullOrBlank()) {
                    putExtra(EXTRA_DISCUSSION_ID, discussionId)
                }
            }
    }
}
