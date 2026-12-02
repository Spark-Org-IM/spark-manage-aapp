package org.sparkorg.sparkmanage.ui.admin

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.inputmethod.EditorInfo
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
import org.sparkorg.sparkmanage.data.ForumDiscussion
import org.sparkorg.sparkmanage.data.ForumException
import org.sparkorg.sparkmanage.data.ForumRepository
import org.sparkorg.sparkmanage.databinding.ActivityAdminForumBinding
import org.sparkorg.sparkmanage.util.applyEdgeToEdge
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Forum management: discussion moderation using the forum-only token.
 *
 * The account's Flarum grants decide the available actions (`canSticky`,
 * `canLock`, `canHide`, `canDelete`). The screen never uses the main-site
 * `spark_...` token and never asks for a separate admin password; signing in
 * happens on the Account screen's Forum tab.
 */
class AdminForumActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAdminForumBinding

    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private val adapter = AdminForumAdapter { discussion -> showActions(discussion) }

    private var signedIn = false
    private var nextPageUrl: String? = null
    private var loading = false
    private var loadingMore = false
    private var generation = 0

    private enum class Action { STICKY, LOCK, HIDE, DELETE, FLAGS }

    private data class ActionItem(val action: Action, val labelRes: Int)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        binding = ActivityAdminForumBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        binding.toolbarAdminForum.setNavigationOnClickListener { finish() }
        binding.listAdminForum.layoutManager = LinearLayoutManager(this)
        binding.listAdminForum.adapter = adapter
        binding.swipeAdminForum.setOnRefreshListener { reload(fromSwipe = true) }
        binding.listAdminForum.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val manager = recyclerView.layoutManager as? LinearLayoutManager ?: return
                if (manager.findLastVisibleItemPosition() >= adapter.itemCount - 3) {
                    loadMore()
                }
            }
        })

        binding.buttonAdminForumSearch.setOnClickListener { reload() }
        binding.editAdminForumSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                reload()
                true
            } else {
                false
            }
        }
        binding.buttonAdminForumRetry.setOnClickListener { reload() }
        binding.buttonAdminForumSignIn.setOnClickListener { openForumAccount() }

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
        if (!wasSignedIn || adapter.itemCount == 0) {
            reload()
        }
    }

    /** Loads the first page for the current search text. */
    private fun reload(fromSwipe: Boolean = false) {
        if (!signedIn) {
            showSignInState()
            return
        }
        val query = binding.editAdminForumSearch.text?.toString().orEmpty().trim()
        val requestedGeneration = ++generation
        nextPageUrl = null
        loading = true
        loadingMore = false
        if (fromSwipe) {
            binding.swipeAdminForum.isRefreshing = true
        } else {
            adapter.submit(emptyList())
            showLoading()
        }

        val context = applicationContext
        executor.execute {
            val page = try {
                ForumRepository.discussions(context, query, null)
            } catch (e: Exception) {
                null
            }
            mainHandler.post {
                if (isFinishing || isDestroyed || requestedGeneration != generation) return@post
                loading = false
                binding.swipeAdminForum.isRefreshing = false
                binding.progressAdminForum.visibility = View.GONE
                if (page == null) {
                    if (fromSwipe && adapter.itemCount > 0) {
                        binding.groupAdminForumEmpty.visibility = View.GONE
                        Toast.makeText(
                            this,
                            R.string.admin_forum_load_failed,
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        showMessage(getString(R.string.admin_forum_load_failed), retry = true)
                    }
                    return@post
                }
                nextPageUrl = page.nextUrl
                adapter.submit(page.items)
                if (page.items.isEmpty()) {
                    showMessage(getString(R.string.admin_forum_empty), retry = false)
                } else {
                    showList()
                }
            }
        }
    }

    /** Appends the next page; silently ignores repeated scroll events. */
    private fun loadMore() {
        val url = nextPageUrl ?: return
        if (loading || loadingMore) return
        loadingMore = true
        val requestedGeneration = generation
        val context = applicationContext

        executor.execute {
            val page = try {
                ForumRepository.discussionsPage(context, url)
            } catch (e: Exception) {
                null
            }
            mainHandler.post {
                if (isFinishing || isDestroyed || requestedGeneration != generation) return@post
                loadingMore = false
                if (page == null) {
                    Toast.makeText(
                        this,
                        R.string.admin_forum_load_more_failed,
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    nextPageUrl = page.nextUrl
                    adapter.append(page.items)
                }
            }
        }
    }

    /** Builds the action menu from the flags Flarum returned for this row. */
    private fun showActions(discussion: ForumDiscussion) {
        val actions = ArrayList<ActionItem>()
        if (discussion.canSticky) {
            actions.add(
                ActionItem(
                    Action.STICKY,
                    if (discussion.isSticky) R.string.admin_forum_unpin else R.string.admin_forum_pin
                )
            )
        }
        if (discussion.canLock) {
            actions.add(
                ActionItem(
                    Action.LOCK,
                    if (discussion.isLocked) R.string.admin_forum_unlock else R.string.admin_forum_lock
                )
            )
        }
        if (discussion.canHide) {
            actions.add(
                ActionItem(
                    Action.HIDE,
                    if (discussion.isHidden) R.string.admin_forum_unhide else R.string.admin_forum_hide
                )
            )
        }
        if (discussion.canDelete) {
            actions.add(ActionItem(Action.DELETE, R.string.admin_forum_delete))
        }
        actions.add(ActionItem(Action.FLAGS, R.string.admin_forum_view_flags))

        if (actions.isEmpty()) {
            Toast.makeText(this, R.string.admin_forum_no_permission, Toast.LENGTH_LONG).show()
            return
        }

        val labels = actions.map { getString(it.labelRes) }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(discussion.title)
            .setItems(labels) { _, which ->
                val action = actions[which].action
                when (action) {
                    Action.DELETE -> confirmDelete(discussion)
                    Action.FLAGS -> startActivity(
                        AdminForumFlagsActivity.intent(this, discussion.id)
                    )
                    else -> runAction(discussion, action)
                }
            }
            .setNegativeButton(R.string.admin_cancel, null)
            .show()
    }

    private fun confirmDelete(discussion: ForumDiscussion) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.admin_forum_delete_title, discussion.title))
            .setMessage(R.string.admin_forum_delete_message)
            .setPositiveButton(R.string.admin_forum_delete) { _, _ ->
                runAction(discussion, Action.DELETE)
            }
            .setNegativeButton(R.string.admin_cancel, null)
            .show()
    }

    /** Runs one moderation call and refreshes the list on success. */
    private fun runAction(discussion: ForumDiscussion, action: Action) {
        binding.progressAdminForum.visibility = View.VISIBLE
        val context = applicationContext
        executor.execute {
            val error = try {
                when (action) {
                    Action.STICKY ->
                        ForumRepository.setSticky(context, discussion.id, !discussion.isSticky)
                    Action.LOCK ->
                        ForumRepository.setLocked(context, discussion.id, !discussion.isLocked)
                    Action.HIDE ->
                        ForumRepository.setHidden(context, discussion.id, !discussion.isHidden)
                    Action.DELETE ->
                        ForumRepository.deleteDiscussion(context, discussion.id)
                    Action.FLAGS -> Unit
                }
                null
            } catch (e: ForumException) {
                e
            } catch (e: Exception) {
                ForumException(0, null)
            }

            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                binding.progressAdminForum.visibility = View.GONE
                if (error != null) {
                    handleActionError(error)
                    return@post
                }
                Toast.makeText(
                    this,
                    if (action == Action.DELETE) {
                        R.string.admin_forum_deleted
                    } else {
                        R.string.admin_forum_updated
                    },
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
                    this,
                    R.string.admin_forum_session_expired,
                    Toast.LENGTH_LONG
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
        binding.listAdminForum.visibility = View.GONE
        binding.groupAdminForumEmpty.visibility = View.GONE
        binding.progressAdminForum.visibility = View.VISIBLE
    }

    private fun showList() {
        binding.groupAdminForumSearch.visibility = View.VISIBLE
        binding.listAdminForum.visibility = View.VISIBLE
        binding.groupAdminForumEmpty.visibility = View.GONE
        binding.progressAdminForum.visibility = View.GONE
    }

    private fun showMessage(message: String, retry: Boolean) {
        binding.swipeAdminForum.isRefreshing = false
        binding.listAdminForum.visibility = View.GONE
        binding.groupAdminForumEmpty.visibility = View.VISIBLE
        binding.textAdminForumEmpty.text = message
        binding.buttonAdminForumSignIn.visibility = View.GONE
        binding.buttonAdminForumRetry.visibility = if (retry) View.VISIBLE else View.GONE
        binding.progressAdminForum.visibility = View.GONE
    }

    private fun showSignInState() {
        binding.swipeAdminForum.isRefreshing = false
        binding.groupAdminForumSearch.visibility = View.GONE
        binding.listAdminForum.visibility = View.GONE
        binding.groupAdminForumEmpty.visibility = View.VISIBLE
        binding.textAdminForumEmpty.setText(R.string.admin_forum_sign_in_required)
        binding.buttonAdminForumSignIn.visibility = View.VISIBLE
        binding.buttonAdminForumRetry.visibility = View.GONE
        binding.progressAdminForum.visibility = View.GONE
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

    private companion object {
        /** Account id used by the Account screen's Forum tab. */
        const val FORUM_ACCOUNT_ID = "forum"
    }
}
