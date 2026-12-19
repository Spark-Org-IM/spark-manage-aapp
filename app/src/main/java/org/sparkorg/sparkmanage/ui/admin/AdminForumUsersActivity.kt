package org.sparkorg.sparkmanage.ui.admin

import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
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
import org.sparkorg.sparkmanage.data.ForumGroup
import org.sparkorg.sparkmanage.data.ForumRepository
import org.sparkorg.sparkmanage.data.ForumUser
import org.sparkorg.sparkmanage.databinding.ActivityAdminForumUsersBinding
import org.sparkorg.sparkmanage.ui.SparkUi
import org.sparkorg.sparkmanage.util.applyEdgeToEdge
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Forum user management: search, suspend, rename, change groups and delete.
 *
 * Every action is gated by the `can*` flags on the user resource, so a
 * moderator without a grant never sees the action.
 */
class AdminForumUsersActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAdminForumUsersBinding

    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val adapter = AdminForumUserAdapter { user -> showActions(user) }

    private var signedIn = false
    private var nextPageUrl: String? = null
    private var loading = false
    private var loadingMore = false
    private var generation = 0
    private var busy = false

    private enum class Action { SUSPEND, UNSUSPEND, NICKNAME, GROUPS, DELETE }

    private data class ActionItem(val action: Action, val labelRes: Int)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        binding = ActivityAdminForumUsersBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        binding.toolbarForumUsers.setNavigationOnClickListener { finish() }
        binding.listForumUsers.layoutManager = LinearLayoutManager(this)
        binding.listForumUsers.adapter = adapter
        binding.swipeForumUsers.setOnRefreshListener { reload(fromSwipe = true) }
        binding.listForumUsers.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val manager = recyclerView.layoutManager as? LinearLayoutManager ?: return
                if (manager.findLastVisibleItemPosition() >= adapter.itemCount - 3) {
                    loadMore()
                }
            }
        })
        binding.buttonForumUsersSearch.setOnClickListener { reload() }
        binding.editForumUsersSearch.setOnEditorActionListener { _, _, _ ->
            reload()
            true
        }
        binding.buttonForumUsersSignIn.setOnClickListener { openForumAccount() }
        binding.buttonForumUsersRetry.setOnClickListener { reload() }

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

    /* ── loading ───────────────────────────────────────────────────────── */

    private fun reload(fromSwipe: Boolean = false) {
        if (!signedIn) {
            showSignInState()
            return
        }
        val query = binding.editForumUsersSearch.text?.toString().orEmpty().trim()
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
                ForumRepository.users(applicationContext, query)
            } catch (e: Exception) {
                null
            }
            mainHandler.post {
                if (isFinishing || isDestroyed || requestedGeneration != generation) return@post
                loading = false
                binding.swipeForumUsers.isRefreshing = false
                binding.progressForumUsers.visibility = View.GONE
                if (page == null) {
                    showMessage(getString(R.string.admin_forum_users_load_failed), retry = true)
                    return@post
                }
                nextPageUrl = page.nextUrl
                adapter.submit(page.items)
                if (page.items.isEmpty()) {
                    showMessage(getString(R.string.admin_forum_users_empty), retry = false)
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
                ForumRepository.usersPage(applicationContext, url)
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
                    adapter.append(page.items)
                }
            }
        }
    }

    /* ── actions ───────────────────────────────────────────────────────── */

    private fun showActions(user: ForumUser) {
        val actions = ArrayList<ActionItem>()
        if (user.canSuspend) {
            actions.add(
                if (user.suspended) {
                    ActionItem(Action.UNSUSPEND, R.string.admin_forum_users_unsuspend)
                } else {
                    ActionItem(Action.SUSPEND, R.string.admin_forum_users_suspend)
                }
            )
        }
        if (user.canEdit) {
            actions.add(ActionItem(Action.NICKNAME, R.string.admin_forum_users_rename))
        }
        if (user.canEditGroups) {
            actions.add(ActionItem(Action.GROUPS, R.string.admin_forum_users_groups))
        }
        if (user.canDelete) {
            actions.add(ActionItem(Action.DELETE, R.string.admin_forum_delete))
        }
        if (actions.isEmpty()) {
            Toast.makeText(this, R.string.admin_forum_no_permission, Toast.LENGTH_LONG).show()
            return
        }
        val labels = actions.map { getString(it.labelRes) }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(user.label)
            .setItems(labels) { _, which ->
                when (actions[which].action) {
                    Action.SUSPEND -> chooseDuration(user)
                    Action.UNSUSPEND -> unsuspend(user)
                    Action.NICKNAME -> editNickname(user)
                    Action.GROUPS -> editGroups(user)
                    Action.DELETE -> confirmDelete(user)
                }
            }
            .setNegativeButton(R.string.admin_cancel, null)
            .show()
    }

    private fun chooseDuration(user: ForumUser) {
        val labels = arrayOf(
            getString(R.string.admin_forum_users_duration_1d),
            getString(R.string.admin_forum_users_duration_7d),
            getString(R.string.admin_forum_users_duration_30d),
            getString(R.string.admin_forum_users_duration_forever)
        )
        val days = arrayOf(1, 7, 30, null)
        AlertDialog.Builder(this)
            .setTitle(R.string.admin_forum_users_suspend)
            .setItems(labels) { _, which -> askReason(user, days[which]) }
            .setNegativeButton(R.string.admin_cancel, null)
            .show()
    }

    private fun askReason(user: ForumUser, days: Int?) {
        val input = SparkUi.input(this, multiline = true).apply {
            hint = getString(R.string.admin_forum_users_reason)
            minLines = 2
        }
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(SparkUi.dp(this@AdminForumUsersActivity, 24), SparkUi.dp(this@AdminForumUsersActivity, 8), SparkUi.dp(this@AdminForumUsersActivity, 24), 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.admin_forum_users_suspend)
            .setView(wrap)
            .setPositiveButton(R.string.admin_forum_users_suspend) { _, _ ->
                suspend(user, days, input.text.toString().trim())
            }
            .setNegativeButton(R.string.admin_cancel, null)
            .show()
    }

    private fun suspend(user: ForumUser, days: Int?, reason: String) {
        runUserOp(
            successRes = R.string.admin_forum_users_suspended_done,
            block = {
                ForumRepository.suspend(applicationContext, user.id, days, reason)
            }
        )
    }

    private fun unsuspend(user: ForumUser) {
        runUserOp(
            successRes = R.string.admin_forum_users_unsuspended,
            block = {
                ForumRepository.unsuspend(applicationContext, user.id)
            }
        )
    }

    private fun editNickname(user: ForumUser) {
        val input = SparkUi.input(this).apply {
            hint = getString(R.string.admin_forum_users_nickname)
            setText(user.displayName)
            setSelection(user.displayName.length)
        }
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(SparkUi.dp(this@AdminForumUsersActivity, 24), SparkUi.dp(this@AdminForumUsersActivity, 8), SparkUi.dp(this@AdminForumUsersActivity, 24), 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.admin_forum_users_rename)
            .setView(wrap)
            .setPositiveButton(R.string.admin_save) { _, _ ->
                val nickname = input.text.toString().trim()
                if (nickname.isBlank()) {
                    Toast.makeText(
                        this, R.string.admin_forum_users_nickname_empty, Toast.LENGTH_SHORT
                    ).show()
                    return@setPositiveButton
                }
                runUserOp(
                    successRes = R.string.admin_forum_updated,
                    block = {
                        ForumRepository.editUser(
                            applicationContext, user.id, nickname, null
                        )
                    }
                )
            }
            .setNegativeButton(R.string.admin_cancel, null)
            .show()
    }

    private fun editGroups(user: ForumUser) {
        if (busy) return
        busy = true
        binding.progressForumUsers.visibility = View.VISIBLE
        executor.execute {
            val groups = try {
                ForumRepository.groups(applicationContext)
            } catch (e: Exception) {
                null
            }
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                busy = false
                binding.progressForumUsers.visibility = View.GONE
                if (groups == null) {
                    Toast.makeText(
                        this, R.string.admin_forum_users_load_failed, Toast.LENGTH_LONG
                    ).show()
                    return@post
                }
                showGroupDialog(user, groups)
            }
        }
    }

    private fun showGroupDialog(user: ForumUser, groups: List<ForumGroup>) {
        if (groups.isEmpty()) {
            Toast.makeText(this, R.string.admin_forum_users_no_groups, Toast.LENGTH_SHORT).show()
            return
        }
        val names = groups.map { it.name }.toTypedArray()
        val current = user.groups.map { it.id }.toSet()
        val checked = groups.map { it.id in current }.toBooleanArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.admin_forum_users_groups)
            .setMultiChoiceItems(
                names,
                checked
            ) { _: DialogInterface, which: Int, isChecked: Boolean ->
                checked[which] = isChecked
            }
            .setPositiveButton(R.string.admin_save) { _, _ ->
                val selected = groups.filterIndexed { index, _ -> checked[index] }
                    .map { it.id }
                runUserOp(
                    successRes = R.string.admin_forum_updated,
                    block = {
                        ForumRepository.setUserGroups(
                            applicationContext, user.id, selected
                        )
                    }
                )
            }
            .setNegativeButton(R.string.admin_cancel, null)
            .show()
    }

    private fun confirmDelete(user: ForumUser) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.admin_forum_users_delete_title, user.label))
            .setMessage(R.string.admin_forum_users_delete_message)
            .setPositiveButton(R.string.admin_forum_delete) { _, _ ->
                runUserOp(
                    successRes = R.string.admin_forum_deleted,
                    block = {
                        ForumRepository.deleteUser(applicationContext, user.id)
                    }
                )
            }
            .setNegativeButton(R.string.admin_cancel, null)
            .show()
    }

    private fun runUserOp(successRes: Int, block: () -> Unit) {
        if (busy) return
        busy = true
        binding.progressForumUsers.visibility = View.VISIBLE
        executor.execute {
            val error = try {
                block()
                null
            } catch (e: ForumException) {
                e
            } catch (e: Exception) {
                ForumException(0, null)
            }
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                busy = false
                binding.progressForumUsers.visibility = View.GONE
                if (error != null) {
                    handleActionError(error)
                    return@post
                }
                Toast.makeText(this, successRes, Toast.LENGTH_SHORT).show()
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

    /* ── state helpers ─────────────────────────────────────────────────── */

    private fun showLoading() {
        binding.listForumUsers.visibility = View.GONE
        binding.groupForumUsersEmpty.visibility = View.GONE
        binding.progressForumUsers.visibility = View.VISIBLE
    }

    private fun showList() {
        binding.groupForumUsersSearch.visibility = View.VISIBLE
        binding.listForumUsers.visibility = View.VISIBLE
        binding.groupForumUsersEmpty.visibility = View.GONE
        binding.progressForumUsers.visibility = View.GONE
    }

    private fun showMessage(message: String, retry: Boolean) {
        binding.swipeForumUsers.isRefreshing = false
        binding.listForumUsers.visibility = View.GONE
        binding.groupForumUsersEmpty.visibility = View.VISIBLE
        binding.textForumUsersEmpty.text = message
        binding.buttonForumUsersSignIn.visibility = View.GONE
        binding.buttonForumUsersRetry.visibility = if (retry) View.VISIBLE else View.GONE
        binding.progressForumUsers.visibility = View.GONE
    }

    private fun showSignInState() {
        binding.swipeForumUsers.isRefreshing = false
        binding.groupForumUsersSearch.visibility = View.GONE
        binding.listForumUsers.visibility = View.GONE
        binding.groupForumUsersEmpty.visibility = View.VISIBLE
        binding.textForumUsersEmpty.setText(R.string.admin_forum_sign_in_required)
        binding.buttonForumUsersSignIn.visibility = View.VISIBLE
        binding.buttonForumUsersRetry.visibility = View.GONE
        binding.progressForumUsers.visibility = View.GONE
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
        const val FORUM_ACCOUNT_ID = "forum"
    }
}
