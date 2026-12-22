package org.sparkorg.sparkmanage.ui.admin

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.AccountProfile
import org.sparkorg.sparkmanage.data.AccountRepository
import org.sparkorg.sparkmanage.data.AdminReviewApi
import org.sparkorg.sparkmanage.data.AppLanguageManager
import org.sparkorg.sparkmanage.data.AppLog
import org.sparkorg.sparkmanage.data.AppThemeManager
import org.sparkorg.sparkmanage.databinding.ActivityAdminReviewsBinding
import org.sparkorg.sparkmanage.ui.SparkUi
import org.sparkorg.sparkmanage.util.applyEdgeToEdge
import java.util.concurrent.Executors

/**
 * Permission reviews (site 0.20):
 *
 *  - My requests: every signed-in account sees permissions whose effective
 *    state is 2 ("needs review"), can submit a request with an optional note
 *    and review their own history. State 2 never authorizes by itself.
 *  - Queue: only `reviews.view`; approve/reject additionally needs
 *    `reviews.manage` and the target permission must be within the caller's
 *    own authority (the server re-checks all of this).
 */
class AdminReviewsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAdminReviewsBinding
    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    private var profile: AccountProfile? = null
    private var signedIn = false
    private var canViewQueue = false
    private var canManageQueue = false
    private var username = ""
    private var mine: AdminReviewApi.Mine? = null
    private val queueItems = ArrayList<AdminReviewApi.Review>()
    private var queueHasMore = false
    private var queueStatus = "pending"
    private var queueLoading = false
    private var busy = false
    private var queueGeneration = 0
    private var resumedOnce = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        binding = ActivityAdminReviewsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        binding.toolbarReviews.setNavigationOnClickListener { finish() }
        binding.buttonReviewsRetry.setOnClickListener { loadAll() }

        val labels = listOf(
            getString(R.string.tools_reviews_filter_pending),
            getString(R.string.tools_reviews_filter_approved),
            getString(R.string.tools_reviews_filter_rejected),
            getString(R.string.tools_reviews_filter_all)
        )
        binding.spinnerReviewsStatus.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            labels
        ).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        binding.spinnerReviewsStatus.onItemSelectedListener =
            object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: AdapterView<*>?,
                    view: View?,
                    position: Int,
                    id: Long
                ) {
                    val selected = QUEUE_STATUSES.getOrElse(position) { "pending" }
                    if (selected == queueStatus && queueItems.isNotEmpty()) return
                    queueStatus = selected
                    if (canViewQueue && signedIn) loadQueue(reset = true)
                }

                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
        binding.buttonReviewsMore.setOnClickListener { loadQueue(reset = false) }

        binding.groupReviewsQueue.visibility = View.GONE
        loadAll()
    }

    override fun onResume() {
        super.onResume()
        if (resumedOnce && signedIn) loadMine()
        resumedOnce = true
    }

    private fun loadAll() {
        if (AccountRepository.isSignedIn(applicationContext, "home")) {
            signedIn = true
        }
        setLoading(true)
        hideError()
        executor.execute {
            val loadedProfile = AccountRepository.loadProfile(applicationContext, "home")
            handler.post {
                if (isFinishing || isDestroyed) return@post
                profile = loadedProfile
                signedIn = loadedProfile != null
                canViewQueue = loadedProfile?.hasPermission("reviews.view") == true
                canManageQueue = loadedProfile?.hasPermission("reviews.manage") == true
                username = loadedProfile?.username.orEmpty()
                binding.groupReviewsQueue.visibility =
                    if (canViewQueue) View.VISIBLE else View.GONE
                if (!signedIn) {
                    setLoading(false)
                    showError(getString(R.string.admin_sign_in_required), retry = true)
                    return@post
                }
                loadMineInternal()
                if (canViewQueue) loadQueueInternal(reset = true)
            }
        }
    }

    private fun loadMine() {
        if (!signedIn) return
        loadMineInternal()
    }

    private fun loadMineInternal() {
        executor.execute {
            val result = AdminReviewApi.mine(applicationContext)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                setLoading(false)
                when (result) {
                    is AdminReviewApi.Result.Ok -> {
                        mine = result.value
                        renderMine(result.value)
                        if (queueItems.isNotEmpty()) renderQueue()
                    }

                    is AdminReviewApi.Result.Unauthorized -> {
                        signedIn = false
                        showError(getString(R.string.admin_sign_in_required), retry = true)
                    }

                    is AdminReviewApi.Result.Forbidden ->
                        showError(getString(R.string.admin_no_permission), retry = true)

                    is AdminReviewApi.Result.Failed ->
                        showError(getString(R.string.tools_reviews_load_failed, failureMessage(result)), retry = true)
                }
            }
        }
    }

    private fun renderMine(value: AdminReviewApi.Mine) {
        val container = binding.containerReviewsEligible
        container.removeAllViews()
        if (value.eligible.isEmpty()) {
            container.addView(noteView(getString(R.string.tools_reviews_eligible_empty)))
        } else {
            val pendingIds = value.reviews
                .filter { it.isPending && it.username == username }
                .map { it.permissionId }
                .toSet()
            for (permissionId in value.eligible) {
                container.addView(
                    eligibleRow(
                        permissionId,
                        labelFor(value, permissionId),
                        pendingIds.contains(permissionId)
                    )
                )
            }
        }

        val mineContainer = binding.containerReviewsMine
        mineContainer.removeAllViews()
        if (value.reviews.isEmpty()) {
            mineContainer.addView(noteView(getString(R.string.tools_reviews_my_empty)))
        } else {
            for (review in value.reviews) {
                mineContainer.addView(reviewView(review, labelFor(value, review.permissionId), showUser = false))
            }
        }
    }

    private fun eligibleRow(
        permissionId: String,
        label: String,
        pending: Boolean
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, SparkUi.dp(context, 8), 0, SparkUi.dp(context, 8))
        }
        val text = SparkUi.body(this, permissionText(label, permissionId)).apply {
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        }
        row.addView(text)
        if (pending) {
            row.addView(
                SparkUi.meta(this, getString(R.string.tools_reviews_pending)).apply {
                    setPadding(SparkUi.dp(context, 8), 0, 0, 0)
                }
            )
        } else {
            row.addView(
                SparkUi.button(this, SparkUi.ButtonStyle.OUTLINED).apply {
                    setText(R.string.tools_reviews_request)
                    setOnClickListener { showRequestDialog(permissionId, label) }
                }
            )
        }
        return row
    }

    private fun reviewView(
        review: AdminReviewApi.Review,
        permissionLabel: String,
        showUser: Boolean
    ): View {
        val card = SparkUi.card(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = SparkUi.dp(context, 8) }
        }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        card.addView(inner)

        val title = if (showUser) {
            getString(
                R.string.tools_reviews_permission_label,
                "@${review.username} · ${permissionText(permissionLabel, review.permissionId)}",
                statusText(review.status)
            )
        } else {
            permissionText(permissionLabel, review.permissionId) +
                " · " + statusText(review.status)
        }
        inner.addView(SparkUi.bodyStrong(this, title))

        val lines = ArrayList<String>()
        if (review.createdAt.isNotBlank()) {
            lines.add(getString(R.string.tools_reviews_item_created, review.createdAt))
        }
        if (review.requestNote.isNotBlank()) {
            lines.add(getString(R.string.tools_reviews_item_request_note, review.requestNote))
        }
        review.reviewer?.let {
            lines.add(getString(R.string.tools_reviews_item_reviewer, it))
        }
        if (review.reviewNote.isNotBlank()) {
            lines.add(getString(R.string.tools_reviews_item_review_note, review.reviewNote))
        }
        review.reviewedAt?.let {
            lines.add(getString(R.string.tools_reviews_item_reviewed_at, it))
        }
        if (lines.isNotEmpty()) {
            inner.addView(
                SparkUi.meta(this, lines.joinToString("\n")).apply {
                    setPadding(0, SparkUi.dp(context, 4), 0, 0)
                }
            )
        }

        if (showUser && canManageQueue && review.isPending &&
            review.username != username && mineAllows(review.permissionId)
        ) {
            val actions = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, SparkUi.dp(context, 6), 0, 0)
            }
            val actionGap = SparkUi.dp(this, 8)
            actions.addView(
                SparkUi.button(this).apply {
                    setText(R.string.tools_reviews_approve)
                    setOnClickListener {
                        showDecisionDialog(review, permissionLabel, approve = true)
                    }
                },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = actionGap }
            )
            actions.addView(
                SparkUi.button(this, SparkUi.ButtonStyle.OUTLINED).apply {
                    setText(R.string.tools_reviews_reject)
                    setOnClickListener {
                        showDecisionDialog(review, permissionLabel, approve = false)
                    }
                }
            )
            inner.addView(actions)
        }
        return card
    }

    /** The caller's own effective permissions, used only for UI hints. */
    private fun mineAllows(permissionId: String): Boolean {
        return profile?.hasPermission(permissionId) == true
    }

    /* ── request / decision dialogs ───────────────────────────────────── */

    private fun showRequestDialog(permissionId: String, label: String) {
        val input = SparkUi.input(this).apply {
            hint = getString(R.string.tools_reviews_note_hint)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        val padding = SparkUi.dp(this, 24)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding / 2, padding, 0)
            addView(SparkUi.body(this@AdminReviewsActivity, getString(
                R.string.tools_reviews_request_message,
                permissionText(label, permissionId)
            )))
            addView(input, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = SparkUi.dp(this@AdminReviewsActivity, 8) })
        }
        if (busy) return
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.tools_reviews_request_title)
            .setView(container)
            .setPositiveButton(R.string.tools_reviews_submit, null)
            .setNegativeButton(R.string.admin_cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val note = input.text.toString().trim()
                if (note.length > AdminReviewApi.NOTE_MAX) {
                    input.error = getString(R.string.tools_reviews_note_too_long)
                    return@setOnClickListener
                }
                busy = true
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
                executor.execute {
                    val result = AdminReviewApi.request(applicationContext, permissionId, note)
                    handler.post {
                        if (isFinishing || isDestroyed) return@post
                        busy = false
                        if (dialog.isShowing) dialog.dismiss()
                        when (result) {
                            is AdminReviewApi.Result.Ok -> {
                                toast(R.string.tools_reviews_submitted)
                                loadMine()
                            }

                            is AdminReviewApi.Result.Unauthorized ->
                                toast(R.string.admin_sign_in_required)

                            is AdminReviewApi.Result.Forbidden ->
                                toast(R.string.tools_reviews_error_forbidden)

                            is AdminReviewApi.Result.Failed ->
                                toast(failureMessage(result))
                        }
                    }
                }
            }
        }
        dialog.show()
    }

    private fun showDecisionDialog(
        review: AdminReviewApi.Review,
        label: String,
        approve: Boolean
    ) {
        if (busy) return
        val input = SparkUi.input(this).apply {
            hint = getString(R.string.tools_reviews_note_hint)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        val padding = SparkUi.dp(this, 24)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding / 2, padding, 0)
            addView(SparkUi.body(this@AdminReviewsActivity, getString(
                R.string.tools_reviews_decision_message,
                review.username,
                permissionText(label, review.permissionId)
            )))
            addView(input, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = SparkUi.dp(this@AdminReviewsActivity, 8) })
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(
                if (approve) R.string.tools_reviews_decision_title_approve
                else R.string.tools_reviews_decision_title_reject
            )
            .setView(container)
            .setPositiveButton(
                if (approve) R.string.tools_reviews_approve else R.string.tools_reviews_reject,
                null
            )
            .setNegativeButton(R.string.admin_cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val note = input.text.toString().trim()
                if (note.length > AdminReviewApi.NOTE_MAX) {
                    input.error = getString(R.string.tools_reviews_note_too_long)
                    return@setOnClickListener
                }
                busy = true
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
                executor.execute {
                    val result = if (approve) {
                        AdminReviewApi.approve(applicationContext, review.id, note)
                    } else {
                        AdminReviewApi.reject(applicationContext, review.id, note)
                    }
                    handler.post {
                        if (isFinishing || isDestroyed) return@post
                        busy = false
                        if (dialog.isShowing) dialog.dismiss()
                        when (result) {
                            is AdminReviewApi.Result.Ok -> {
                                toast(
                                    if (approve) R.string.tools_reviews_approved
                                    else R.string.tools_reviews_rejected
                                )
                                loadMine()
                                if (canViewQueue) loadQueue(reset = true)
                            }

                            is AdminReviewApi.Result.Unauthorized ->
                                toast(R.string.admin_sign_in_required)

                            is AdminReviewApi.Result.Forbidden ->
                                toast(R.string.tools_reviews_error_forbidden)

                            is AdminReviewApi.Result.Failed ->
                                toast(failureMessage(result))
                        }
                    }
                }
            }
        }
        dialog.show()
    }

    /* ── queue ────────────────────────────────────────────────────────── */

    private fun loadQueue(reset: Boolean) {
        if (!canViewQueue) return
        queueGeneration++
        loadQueueInternal(reset)
    }

    private fun loadQueueInternal(reset: Boolean) {
        queueLoading = true
        val generation = queueGeneration
        val offset = if (reset) 0 else queueItems.size
        val status = queueStatus
        binding.buttonReviewsMore.visibility = View.GONE
        executor.execute {
            val result = AdminReviewApi.queue(
                applicationContext,
                status,
                AdminReviewApi.PAGE_SIZE,
                offset
            )
            handler.post {
                if (isFinishing || isDestroyed || generation != queueGeneration) return@post
                queueLoading = false
                when (result) {
                    is AdminReviewApi.Result.Ok -> {
                        if (reset) queueItems.clear()
                        queueItems.addAll(result.value.reviews)
                        queueHasMore = result.value.hasMore
                        renderQueue()
                    }

                    is AdminReviewApi.Result.Unauthorized ->
                        showError(getString(R.string.admin_sign_in_required), retry = true)

                    is AdminReviewApi.Result.Forbidden ->
                        showError(getString(R.string.tools_reviews_queue_forbidden), retry = false)

                    is AdminReviewApi.Result.Failed -> {
                        toast(failureMessage(result))
                        renderQueue()
                    }
                }
                setLoading(false)
            }
        }
    }

    private fun renderQueue() {
        val container = binding.containerReviewsQueue
        container.removeAllViews()
        val value = mine
        if (queueItems.isEmpty()) {
            container.addView(noteView(getString(R.string.tools_reviews_queue_empty)))
        } else {
            for (review in queueItems) {
                val label = value?.permissions?.get(review.permissionId)
                    ?: review.permissionId
                container.addView(reviewView(review, label, showUser = true))
            }
        }
        binding.buttonReviewsMore.visibility =
            if (queueHasMore) View.VISIBLE else View.GONE
    }

    /* ── presentation / plumbing ──────────────────────────────────────── */

    private fun permissionText(label: String, permissionId: String): String =
        if (label.isBlank() || label == permissionId) permissionId
        else getString(R.string.tools_reviews_permission_label, label, permissionId)

    private fun labelFor(value: AdminReviewApi.Mine, permissionId: String): String =
        value.permissions[permissionId] ?: permissionId

    private fun statusText(status: String): String = getString(
        when (status) {
            "pending" -> R.string.tools_reviews_status_pending
            "approved" -> R.string.tools_reviews_status_approved
            "rejected" -> R.string.tools_reviews_status_rejected
            else -> R.string.tools_reviews_status_unknown
        }
    )

    private fun noteView(text: String): TextView {
        val horizontal = SparkUi.dp(this, 4)
        val vertical = SparkUi.dp(this, 6)
        return SparkUi.meta(this, text).apply {
            setPadding(horizontal, vertical, horizontal, vertical)
        }
    }

    private fun failureMessage(result: AdminReviewApi.Result.Failed): String {
        result.code?.let { code ->
            val mapped = when (code) {
                "unknown_permission" -> R.string.tools_reviews_error_unknown_permission
                "not_reviewable" -> R.string.tools_reviews_error_not_reviewable
                "already_pending" -> R.string.tools_reviews_error_already_pending
                "self_review" -> R.string.tools_reviews_error_self_review
                "forbidden" -> R.string.tools_reviews_error_forbidden
                "not_pending" -> R.string.tools_reviews_error_not_pending
                "not_found", "review_not_found" -> R.string.tools_reviews_error_not_found
                "user_not_found" -> R.string.tools_reviews_error_user_not_found
                "invalid_request" -> R.string.tools_reviews_error_invalid_request
                else -> 0
            }
            if (mapped != 0) return getString(mapped)
        }
        return result.message?.takeIf { it.isNotBlank() }
            ?: getString(R.string.tools_reviews_error_network)
    }

    private fun setLoading(value: Boolean) {
        binding.progressReviews.visibility = if (value) View.VISIBLE else View.GONE
    }

    private fun showError(message: String, retry: Boolean) {
        binding.textReviewsError.text = message
        binding.textReviewsError.visibility = View.VISIBLE
        binding.buttonReviewsRetry.visibility = if (retry) View.VISIBLE else View.GONE
    }

    private fun hideError() {
        binding.textReviewsError.visibility = View.GONE
        binding.buttonReviewsRetry.visibility = View.GONE
    }

    private fun toast(res: Int) {
        Toast.makeText(this, res, Toast.LENGTH_SHORT).show()
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
    }

    private companion object {
        val QUEUE_STATUSES = listOf("pending", "approved", "rejected", "all")
    }
}
