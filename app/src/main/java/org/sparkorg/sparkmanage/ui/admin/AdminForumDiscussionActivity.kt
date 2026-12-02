package org.sparkorg.sparkmanage.ui.admin

import android.content.Context
import android.content.Intent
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
import org.sparkorg.sparkmanage.data.ForumDiscussion
import org.sparkorg.sparkmanage.data.ForumException
import org.sparkorg.sparkmanage.data.ForumPost
import org.sparkorg.sparkmanage.data.ForumRepository
import org.sparkorg.sparkmanage.databinding.ActivityAdminForumDiscussionBinding
import org.sparkorg.sparkmanage.util.applyEdgeToEdge
import java.util.concurrent.Executors

/**
 * Read-only discussion context for moderation.
 *
 * Shows the private-discussion ("PM") badge and the posts; posts that the
 * account may moderate get hide / delete actions.
 */
class AdminForumDiscussionActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAdminForumDiscussionBinding
    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private val adapter = AdminForumPostAdapter { post -> showPostActions(post) }

    private var discussionId: String = ""

    private enum class Action { HIDE, UNHIDE, DELETE }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        binding = ActivityAdminForumDiscussionBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        binding.toolbarForumDiscussion.setNavigationOnClickListener { finish() }
        binding.listAdminPosts.layoutManager = LinearLayoutManager(this)
        binding.listAdminPosts.adapter = adapter

        discussionId = intent.getStringExtra(EXTRA_DISCUSSION_ID).orEmpty()
        if (discussionId.isBlank()) {
            finish()
            return
        }
        load()
    }

    private fun load() {
        binding.progressAdminDiscussion.visibility = View.VISIBLE
        executor.execute {
            val loaded = try {
                val discussion = ForumRepository.discussion(applicationContext, discussionId)
                val posts = ForumRepository.posts(applicationContext, discussionId)
                Pair(discussion, posts.items)
            } catch (e: Exception) {
                null
            }
            handler.post {
                if (isFinishing || isDestroyed) return@post
                binding.progressAdminDiscussion.visibility = View.GONE
                if (loaded == null) {
                    binding.textAdminDiscussionEmpty.visibility = View.VISIBLE
                    Toast.makeText(
                        this, R.string.admin_forum_load_failed, Toast.LENGTH_LONG
                    ).show()
                    return@post
                }
                renderHeader(loaded.first)
                adapter.submit(loaded.second)
                binding.textAdminDiscussionEmpty.visibility =
                    if (loaded.second.isEmpty()) View.VISIBLE else View.GONE
            }
        }
    }

    private fun renderHeader(item: ForumDiscussion) {
        binding.textAdminDiscussionTitle.text = item.title
        binding.textAdminDiscussionMeta.text = getString(
            R.string.forum_detail_meta,
            item.authorName.ifBlank { getString(R.string.forum_account_unnamed) },
            org.sparkorg.sparkmanage.data.ForumTime.format(item.createdAt)
        )
        val badges = ArrayList<String>()
        if (item.isPrivateDiscussion) {
            badges.add(getString(R.string.forum_private_discussion))
        }
        if (item.isHidden) badges.add(getString(R.string.admin_forum_hidden))
        binding.textAdminDiscussionBadges.text = badges.joinToString(" · ")
        binding.textAdminDiscussionBadges.visibility =
            if (badges.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun showPostActions(post: ForumPost) {
        val actions = ArrayList<Pair<Action, Int>>()
        if (post.canHide) {
            actions.add(
                if (post.isHidden) Action.UNHIDE to R.string.admin_forum_unhide
                else Action.HIDE to R.string.admin_forum_hide
            )
        }
        if (post.canDelete) actions.add(Action.DELETE to R.string.admin_forum_delete)
        if (actions.isEmpty()) {
            Toast.makeText(this, R.string.admin_forum_no_permission, Toast.LENGTH_LONG).show()
            return
        }
        val labels = actions.map { getString(it.second) }.toTypedArray()
        AlertDialog.Builder(this)
            .setItems(labels) { _, which ->
                when (val action = actions[which].first) {
                    Action.DELETE -> confirmDelete(post, action)
                    else -> runAction(post, action)
                }
            }
            .setNegativeButton(R.string.admin_cancel, null)
            .show()
    }

    private fun confirmDelete(post: ForumPost, action: Action) {
        AlertDialog.Builder(this)
            .setMessage(R.string.admin_forum_post_delete_message)
            .setPositiveButton(R.string.admin_forum_delete) { _, _ -> runAction(post, action) }
            .setNegativeButton(R.string.admin_cancel, null)
            .show()
    }

    private fun runAction(post: ForumPost, action: Action) {
        binding.progressAdminDiscussion.visibility = View.VISIBLE
        executor.execute {
            val error = try {
                when (action) {
                    Action.HIDE -> ForumRepository.hidePost(applicationContext, post.id, true)
                    Action.UNHIDE -> ForumRepository.hidePost(applicationContext, post.id, false)
                    Action.DELETE -> ForumRepository.deletePost(applicationContext, post.id)
                }
                null
            } catch (e: ForumException) {
                e
            } catch (e: Exception) {
                ForumException(0, null)
            }
            handler.post {
                if (isFinishing || isDestroyed) return@post
                binding.progressAdminDiscussion.visibility = View.GONE
                if (error != null) {
                    handleActionError(error)
                    return@post
                }
                Toast.makeText(this, R.string.admin_forum_updated, Toast.LENGTH_SHORT).show()
                load()
            }
        }
    }

    private fun handleActionError(error: ForumException) {
        when {
            error.status == 401 ->
                Toast.makeText(
                    this, R.string.admin_forum_session_expired, Toast.LENGTH_LONG
                ).show()

            error.status == 403 ->
                Toast.makeText(this, R.string.admin_forum_forbidden, Toast.LENGTH_LONG).show()

            !error.detail.isNullOrBlank() ->
                Toast.makeText(this, error.detail.orEmpty(), Toast.LENGTH_LONG).show()

            else ->
                Toast.makeText(this, R.string.admin_forum_failed, Toast.LENGTH_LONG).show()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
    }

    companion object {
        const val EXTRA_DISCUSSION_ID = "discussion_id"

        fun intent(context: Context, discussionId: String): Intent =
            Intent(context, AdminForumDiscussionActivity::class.java)
                .putExtra(EXTRA_DISCUSSION_ID, discussionId)
    }
}
