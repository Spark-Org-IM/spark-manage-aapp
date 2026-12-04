package org.sparkorg.sparkmanage.ui.admin

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.AdminTokenApi
import org.sparkorg.sparkmanage.data.AppLanguageManager
import org.sparkorg.sparkmanage.data.AppLog
import org.sparkorg.sparkmanage.data.AppThemeManager
import org.sparkorg.sparkmanage.databinding.ActivityAdminTokensBinding
import org.sparkorg.sparkmanage.databinding.DialogAdminTokenCreateBinding
import org.sparkorg.sparkmanage.databinding.ItemAdminEntryBinding
import org.sparkorg.sparkmanage.util.applyEdgeToEdge
import java.net.HttpURLConnection
import java.util.concurrent.Executors

/**
 * Service API tokens: list, search, revoke and create (the machine twin of the
 * web panel's token table).
 *
 * Requires `tokens.manage`. The list only queries `kind=service`; personal
 * tokens are not exposed by this screen. A new token's plaintext is shown once
 * in a non-cancellable dialog with a copy button.
 */
class AdminTokensActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAdminTokensBinding
    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var adapter: AdminTokenAdapter

    private var loading = false
    private var loadingMore = false
    private var hasMore = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        binding = ActivityAdminTokensBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        binding.toolbarTokens.setNavigationOnClickListener { finish() }

        adapter = AdminTokenAdapter(
            onRevoke = { token -> confirmRevoke(token) },
            onDetails = { token -> showDetails(token) }
        )
        val layoutManager = LinearLayoutManager(this)
        binding.listTokens.layoutManager = layoutManager
        binding.listTokens.adapter = adapter
        binding.listTokens.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy <= 0 || loading || loadingMore || !hasMore) return
                if (layoutManager.findLastVisibleItemPosition() >= adapter.itemCount - 5) {
                    loadMore(adapter.itemCount)
                }
            }
        })

        binding.fabTokenAdd.setOnClickListener { showCreateDialog() }
        binding.switchTokensRevoked.setOnCheckedChangeListener { _, _ -> load() }
        binding.editTokensSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                load()
                true
            } else {
                false
            }
        }
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    /* ── list ─────────────────────────────────────────────────────────── */

    private fun load() {
        if (loading) return
        loading = true
        binding.progressTokens.visibility = View.VISIBLE
        binding.textTokensEmpty.visibility = View.GONE
        val query = binding.editTokensSearch.text.toString().trim()
        val includeRevoked = binding.switchTokensRevoked.isChecked
        executor.execute {
            val result = AdminTokenApi.list(
                applicationContext,
                query,
                includeRevoked,
                AdminTokenApi.PAGE_SIZE,
                0
            )
            handler.post {
                if (isFinishing || isDestroyed) return@post
                loading = false
                binding.progressTokens.visibility = View.GONE
                when (result) {
                    is AdminTokenApi.Result.Ok -> {
                        adapter.submit(result.value.tokens)
                        hasMore = result.value.hasMore
                        binding.textTokensEmpty.visibility =
                            if (result.value.tokens.isEmpty()) View.VISIBLE else View.GONE
                    }

                    is AdminTokenApi.Result.Unauthorized -> {
                        toast(R.string.admin_sign_in_required)
                        finish()
                    }

                    is AdminTokenApi.Result.Forbidden -> {
                        toast(R.string.admin_error_forbidden)
                        finish()
                    }

                    is AdminTokenApi.Result.Failed -> toastFailed(result)
                }
            }
        }
    }

    private fun loadMore(offset: Int) {
        if (loadingMore || !hasMore) return
        loadingMore = true
        val query = binding.editTokensSearch.text.toString().trim()
        val includeRevoked = binding.switchTokensRevoked.isChecked
        executor.execute {
            val result = AdminTokenApi.list(
                applicationContext,
                query,
                includeRevoked,
                AdminTokenApi.PAGE_SIZE,
                offset
            )
            handler.post {
                if (isFinishing || isDestroyed) return@post
                loadingMore = false
                when (result) {
                    is AdminTokenApi.Result.Ok -> {
                        adapter.append(result.value.tokens)
                        hasMore = result.value.hasMore
                    }

                    is AdminTokenApi.Result.Unauthorized ->
                        toast(R.string.admin_sign_in_required)

                    is AdminTokenApi.Result.Forbidden ->
                        toast(R.string.admin_error_forbidden)

                    is AdminTokenApi.Result.Failed -> toastFailed(result)
                }
            }
        }
    }

    /* ── revoke / details ─────────────────────────────────────────────── */

    private fun confirmRevoke(token: AdminTokenApi.Token) {
        val label = token.label.ifBlank { getString(R.string.tools_tokens_untitled) }
        AlertDialog.Builder(this)
            .setTitle(R.string.tools_tokens_revoke_title)
            .setMessage(getString(R.string.tools_tokens_revoke_message, label))
            .setPositiveButton(R.string.tools_tokens_revoke) { _, _ -> revoke(token) }
            .setNegativeButton(R.string.admin_cancel, null)
            .show()
    }

    private fun revoke(token: AdminTokenApi.Token) {
        binding.progressTokens.visibility = View.VISIBLE
        executor.execute {
            val result = AdminTokenApi.revoke(applicationContext, token.id)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                binding.progressTokens.visibility = View.GONE
                when (result) {
                    is AdminTokenApi.Result.Ok -> {
                        toast(R.string.tools_tokens_revoked)
                        load()
                    }

                    is AdminTokenApi.Result.Unauthorized -> {
                        toast(R.string.admin_sign_in_required)
                        finish()
                    }

                    is AdminTokenApi.Result.Forbidden -> {
                        toast(R.string.admin_error_forbidden)
                        finish()
                    }

                    is AdminTokenApi.Result.Failed -> toastFailed(result)
                }
            }
        }
    }

    private fun showDetails(token: AdminTokenApi.Token) {
        val lines = ArrayList<String>()
        if (token.label.isNotBlank()) lines.add(token.label)
        lines.add(
            token.scopes.joinToString(", ").ifBlank {
                getString(R.string.tools_tokens_no_scopes)
            }
        )
        lines.add(tokenStatus(this, token))
        if (token.createdBy.isNotBlank()) {
            lines.add(getString(R.string.tools_tokens_detail_created_by, token.createdBy))
        }
        if (token.createdAt.isNotBlank()) {
            lines.add(getString(R.string.tools_tokens_detail_created_at, token.createdAt))
        }
        if (token.lastUsedAt != null) {
            lines.add(getString(R.string.tools_tokens_last_used, token.lastUsedAt))
        }
        if (token.revokedAt != null) {
            lines.add(getString(R.string.tools_tokens_detail_revoked_at, token.revokedAt))
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.tools_tokens_details_title)
            .setMessage(lines.joinToString("\n"))
            .setPositiveButton(R.string.tools_tokens_close, null)
            .show()
    }

    /* ── create ───────────────────────────────────────────────────────── */

    private fun showCreateDialog() {
        val view = DialogAdminTokenCreateBinding.inflate(layoutInflater)
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.tools_tokens_create_title)
            .setView(view.root)
            .setPositiveButton(R.string.admin_create, null)
            .setNegativeButton(R.string.admin_cancel, null)
            .create()

        // Installed by hand so a validation failure keeps the dialog open.
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                submitCreate(dialog, view)
            }
        }
        dialog.show()
    }

    private fun submitCreate(
        dialog: AlertDialog,
        view: DialogAdminTokenCreateBinding
    ) {
        val label = view.editTokenLabel.text.toString().trim()
        if (label.isBlank()) {
            view.editTokenLabel.error = getString(R.string.tools_tokens_error_label)
            return
        }

        val scopes = ArrayList<String>()
        if (view.checkTokenScopeContentRead.isChecked) scopes.add("content.read")
        if (view.checkTokenScopeNewsEdit.isChecked) scopes.add("news.edit")
        if (view.checkTokenScopeContactEdit.isChecked) scopes.add("contact.edit")
        if (view.checkTokenScopePlatformEdit.isChecked) scopes.add("platform.edit")
        if (view.checkTokenScopeHistoryRevert.isChecked) scopes.add("history.revert")
        if (view.checkTokenScopeUsersManage.isChecked) scopes.add("users.manage")
        if (view.checkTokenScopeTokensManage.isChecked) scopes.add("tokens.manage")

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
        executor.execute {
            val result = AdminTokenApi.create(applicationContext, label, scopes)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                when (result) {
                    is AdminTokenApi.Result.Ok -> {
                        dialog.dismiss()
                        showCreatedToken(result.value.plaintext, result.value.warning)
                        load()
                    }

                    is AdminTokenApi.Result.Unauthorized -> {
                        dialog.dismiss()
                        toast(R.string.admin_sign_in_required)
                        finish()
                    }

                    is AdminTokenApi.Result.Forbidden -> {
                        dialog.dismiss()
                        toast(R.string.admin_error_forbidden)
                        finish()
                    }

                    is AdminTokenApi.Result.Failed -> {
                        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = true
                        toastFailed(result)
                    }
                }
            }
        }
    }

    /**
     * Shows the one-time plaintext. The dialog cannot be dismissed by back or
     * an outside tap; the copy button puts the token on the clipboard.
     */
    private fun showCreatedToken(plaintext: String, warning: String?) {
        val density = resources.displayMetrics.density
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                (24 * density).toInt(),
                (8 * density).toInt(),
                (24 * density).toInt(),
                0
            )
        }
        container.addView(
            TextView(this).apply {
                text = plaintext
                typeface = Typeface.MONOSPACE
                setTextIsSelectable(true)
                textSize = 16f
            }
        )
        container.addView(
            TextView(this).apply {
                text = warning ?: getString(R.string.tools_tokens_created_message)
                setPadding(0, (12 * density).toInt(), 0, 0)
            }
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.tools_tokens_created_title)
            .setView(container)
            .setPositiveButton(R.string.tools_tokens_copy) { _, _ ->
                copyToClipboard(plaintext)
            }
            .setNegativeButton(R.string.tools_tokens_close, null)
            .setCancelable(false)
            .show()
    }

    private fun copyToClipboard(value: String) {
        val manager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        manager.setPrimaryClip(ClipData.newPlainText(getString(R.string.tools_tokens_toolbar_title), value))
        toast(R.string.tools_tokens_copied)
    }

    /* ── plumbing ─────────────────────────────────────────────────────── */

    private fun toastFailed(result: AdminTokenApi.Result.Failed) {
        val message = result.message?.takeIf { it.isNotBlank() }
            ?: getString(R.string.admin_group_network_error)
        val text = if (result.status == HttpURLConnection.HTTP_NOT_FOUND) {
            getString(R.string.admin_error_not_found)
        } else {
            getString(R.string.admin_group_failed, message)
        }
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }

    private fun toast(stringRes: Int) {
        Toast.makeText(this, stringRes, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
    }
}

/** One token row: label, scopes, status/meta. Tap shows details; revoke inline. */
private class AdminTokenAdapter(
    private val onRevoke: (AdminTokenApi.Token) -> Unit,
    private val onDetails: (AdminTokenApi.Token) -> Unit
) : RecyclerView.Adapter<AdminTokenAdapter.Holder>() {

    private val items = ArrayList<AdminTokenApi.Token>()

    fun submit(newItems: List<AdminTokenApi.Token>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    fun append(newItems: List<AdminTokenApi.Token>) {
        if (newItems.isEmpty()) return
        val start = items.size
        items.addAll(newItems)
        notifyItemRangeInserted(start, newItems.size)
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(
            ItemAdminEntryBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
        )

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(items[position], onRevoke, onDetails)
    }

    class Holder(
        private val binding: ItemAdminEntryBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(
            token: AdminTokenApi.Token,
            onRevoke: (AdminTokenApi.Token) -> Unit,
            onDetails: (AdminTokenApi.Token) -> Unit
        ) {
            val context = binding.root.context
            binding.textAdminEntryTitle.text = token.label.ifBlank {
                context.getString(R.string.tools_tokens_untitled)
            }
            binding.textAdminEntrySlug.text = token.scopes.joinToString(", ").ifBlank {
                context.getString(R.string.tools_tokens_no_scopes)
            }
            binding.textAdminEntryMeta.text = tokenMeta(context, token)
            binding.buttonAdminEntryDelete.contentDescription =
                context.getString(R.string.tools_tokens_revoke)
            binding.buttonAdminEntryDelete.visibility =
                if (token.active) View.VISIBLE else View.GONE
            binding.buttonAdminEntryDelete.setOnClickListener { onRevoke(token) }
            binding.root.setOnClickListener { onDetails(token) }
        }
    }
}

private fun tokenStatus(context: Context, token: AdminTokenApi.Token): String =
    context.getString(
        if (token.active) R.string.tools_tokens_status_active
        else R.string.tools_tokens_status_revoked
    )

private fun tokenMeta(context: Context, token: AdminTokenApi.Token): String {
    val parts = ArrayList<String>()
    parts.add(tokenStatus(context, token))
    if (token.createdBy.isNotBlank()) parts.add(token.createdBy)
    if (token.createdAt.isNotBlank()) parts.add(token.createdAt)
    if (token.lastUsedAt != null) {
        parts.add(context.getString(R.string.tools_tokens_last_used, token.lastUsedAt))
    }
    return parts.joinToString(" · ")
}
