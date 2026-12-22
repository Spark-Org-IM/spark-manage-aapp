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
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.AccountRepository
import org.sparkorg.sparkmanage.data.AdminOauthApi
import org.sparkorg.sparkmanage.data.AppLanguageManager
import org.sparkorg.sparkmanage.data.AppLog
import org.sparkorg.sparkmanage.data.AppThemeManager
import org.sparkorg.sparkmanage.databinding.ActivityAdminOauthBinding
import org.sparkorg.sparkmanage.ui.SparkUi
import org.sparkorg.sparkmanage.databinding.DialogAdminOauthCreateBinding
import org.sparkorg.sparkmanage.databinding.ItemAdminEntryBinding
import org.sparkorg.sparkmanage.util.applyEdgeToEdge
import java.net.HttpURLConnection
import java.util.concurrent.Executors

/**
 * OAuth client registry: list, register and delete clients (the machine twin
 * of the web panel's OAuth page).
 *
 * Reading needs `oauth.clients.view`, create/delete `oauth.clients.manage`
 * (legacy `tokens.manage` expands to both). Creating a confidential client returns its secret
 * exactly once; a public client has no secret and must use PKCE S256. The
 * create dialog only sends the scope subset the server accepts
 * (`basic`, `profile`, `email`, space-separated).
 */
class AdminOauthActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAdminOauthBinding
    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var adapter: AdminOauthAdapter

    private var loading = false
    private var canManage = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        binding = ActivityAdminOauthBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        binding.toolbarOauth.setNavigationOnClickListener { finish() }

        adapter = AdminOauthAdapter(
            onDelete = { client -> confirmDelete(client) },
            onDetails = { client -> showDetails(client) }
        )
        binding.listOauth.layoutManager = LinearLayoutManager(this)
        binding.listOauth.adapter = adapter
        binding.fabOauthAdd.setOnClickListener { showCreateDialog() }
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    /* ── list ─────────────────────────────────────────────────────────── */

    private fun load() {
        if (loading) return
        loading = true
        binding.progressOauth.visibility = View.VISIBLE
        binding.textOauthEmpty.visibility = View.GONE
        executor.execute {
            val profile = AccountRepository.loadProfile(applicationContext, "home")
            val result = AdminOauthApi.list(applicationContext)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                loading = false
                binding.progressOauth.visibility = View.GONE
                canManage = profile?.hasPermission("oauth.clients.manage") == true
                binding.fabOauthAdd.visibility = if (canManage) View.VISIBLE else View.GONE
                when (result) {
                    is AdminOauthApi.Result.Ok -> {
                        adapter.submit(result.value, canManage)
                        binding.textOauthEmpty.visibility =
                            if (result.value.isEmpty()) View.VISIBLE else View.GONE
                    }

                    is AdminOauthApi.Result.Unauthorized -> {
                        toast(R.string.admin_sign_in_required)
                        finish()
                    }

                    is AdminOauthApi.Result.Forbidden -> {
                        toast(R.string.admin_error_forbidden)
                        finish()
                    }

                    is AdminOauthApi.Result.Failed -> toastFailed(result)
                }
            }
        }
    }

    /* ── delete / details ─────────────────────────────────────────────── */

    private fun confirmDelete(client: AdminOauthApi.Client) {
        if (!canManage) return
        val id = client.clientId.ifBlank { getString(R.string.tools_oauth_untitled) }
        AlertDialog.Builder(this)
            .setTitle(R.string.tools_oauth_delete_title)
            .setMessage(getString(R.string.tools_oauth_delete_message, id))
            .setPositiveButton(R.string.admin_delete) { _, _ -> delete(client) }
            .setNegativeButton(R.string.admin_cancel, null)
            .show()
    }

    private fun delete(client: AdminOauthApi.Client) {
        binding.progressOauth.visibility = View.VISIBLE
        executor.execute {
            val result = AdminOauthApi.delete(applicationContext, client.id)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                binding.progressOauth.visibility = View.GONE
                when (result) {
                    is AdminOauthApi.Result.Ok -> {
                        toast(R.string.admin_deleted)
                        load()
                    }

                    is AdminOauthApi.Result.Unauthorized -> {
                        toast(R.string.admin_sign_in_required)
                        finish()
                    }

                    is AdminOauthApi.Result.Forbidden -> {
                        toast(R.string.admin_error_forbidden)
                        finish()
                    }

                    is AdminOauthApi.Result.Failed -> toastFailed(result)
                }
            }
        }
    }

    private fun showDetails(client: AdminOauthApi.Client) {
        val lines = ArrayList<String>()
        lines.add(oauthTypeLabel(this, client.clientType))
        lines.add(
            client.scope.ifBlank { getString(R.string.tools_oauth_no_scope) }
        )
        if (client.redirectUri.isNotBlank()) {
            lines.add(getString(R.string.tools_oauth_detail_redirect, client.redirectUri))
        }
        if (client.createdAt.isNotBlank()) {
            lines.add(getString(R.string.tools_oauth_detail_created, client.createdAt))
        }
        if (client.notes != null) {
            lines.add(getString(R.string.tools_oauth_detail_notes, client.notes))
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.tools_oauth_details_title)
            .setMessage(lines.joinToString("\n"))
            .setPositiveButton(R.string.tools_oauth_close, null)
            .show()
    }

    /* ── create ───────────────────────────────────────────────────────── */

    private fun showCreateDialog() {
        if (!canManage) return
        val view = DialogAdminOauthCreateBinding.inflate(layoutInflater)
        val types = listOf(
            getString(R.string.tools_oauth_type_confidential),
            getString(R.string.tools_oauth_type_public)
        )
        view.spinnerOauthType.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            types
        ).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.tools_oauth_create_title)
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
        view: DialogAdminOauthCreateBinding
    ) {
        val clientId = view.editOauthClientId.text.toString().trim()
        if (clientId.isBlank()) {
            view.editOauthClientId.error = getString(R.string.tools_oauth_error_client_id)
            return
        }
        val redirectUri = view.editOauthRedirect.text.toString().trim()
        if (redirectUri.isBlank()) {
            view.editOauthRedirect.error = getString(R.string.tools_oauth_error_redirect)
            return
        }
        val clientType =
            if (view.spinnerOauthType.selectedItemPosition == 1) "public" else "confidential"

        val scopes = ArrayList<String>()
        if (view.checkOauthScopeBasic.isChecked) scopes.add("basic")
        if (view.checkOauthScopeProfile.isChecked) scopes.add("profile")
        if (view.checkOauthScopeEmail.isChecked) scopes.add("email")

        val notes = view.editOauthNotes.text.toString().trim()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
        executor.execute {
            val result = AdminOauthApi.create(
                applicationContext,
                clientId,
                redirectUri,
                scopes.joinToString(" "),
                clientType,
                notes
            )
            handler.post {
                if (isFinishing || isDestroyed) return@post
                when (result) {
                    is AdminOauthApi.Result.Ok -> {
                        dialog.dismiss()
                        showCreatedClient(result.value)
                        load()
                    }

                    is AdminOauthApi.Result.Unauthorized -> {
                        dialog.dismiss()
                        toast(R.string.admin_sign_in_required)
                        finish()
                    }

                    is AdminOauthApi.Result.Forbidden -> {
                        dialog.dismiss()
                        toast(R.string.admin_error_forbidden)
                        finish()
                    }

                    is AdminOauthApi.Result.Failed -> {
                        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = true
                        toastFailed(result)
                    }
                }
            }
        }
    }

    /**
     * Shows the one-time secret (confidential) or the PKCE note (public).
     * The dialog cannot be dismissed by back or an outside tap.
     */
    private fun showCreatedClient(created: AdminOauthApi.Created) {
        val secret = created.clientSecret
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

        if (secret != null) {
            container.addView(
                SparkUi.body(this, secret).apply {
                    typeface = Typeface.MONOSPACE
                    setTextIsSelectable(true)
                }
            )
        } else {
            container.addView(
                SparkUi.body(
                    this,
                    if (created.clientType == "public") {
                        getString(R.string.tools_oauth_public_no_secret)
                    } else {
                        getString(R.string.tools_oauth_no_secret)
                    }
                )
            )
        }
        container.addView(
            SparkUi.meta(this, created.warning ?: getString(R.string.tools_oauth_secret_warning)).apply {
                setPadding(0, (12 * density).toInt(), 0, 0)
            }
        )

        val builder = AlertDialog.Builder(this)
            .setTitle(R.string.tools_oauth_secret_title)
            .setView(container)
            .setCancelable(false)
        if (secret != null) {
            builder
                .setPositiveButton(R.string.tools_oauth_copy) { _, _ ->
                    copyToClipboard(secret)
                }
                .setNegativeButton(R.string.tools_oauth_close, null)
        } else {
            builder.setPositiveButton(R.string.tools_oauth_close, null)
        }
        builder.show()
    }

    private fun copyToClipboard(value: String) {
        val manager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        manager.setPrimaryClip(ClipData.newPlainText(getString(R.string.tools_oauth_toolbar_title), value))
        toast(R.string.tools_oauth_copied)
    }

    /* ── plumbing ─────────────────────────────────────────────────────── */

    private fun toastFailed(result: AdminOauthApi.Result.Failed) {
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

/** One client row: client id, redirect URI, type/scope/notes and created time. */
private class AdminOauthAdapter(
    private val onDelete: (AdminOauthApi.Client) -> Unit,
    private val onDetails: (AdminOauthApi.Client) -> Unit
) : RecyclerView.Adapter<AdminOauthAdapter.Holder>() {

    private val items = ArrayList<AdminOauthApi.Client>()
    private var canManage = false

    fun submit(newItems: List<AdminOauthApi.Client>, manage: Boolean = canManage) {
        items.clear()
        items.addAll(newItems)
        canManage = manage
        notifyDataSetChanged()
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
        holder.bind(items[position], canManage, onDelete, onDetails)
    }

    class Holder(
        private val binding: ItemAdminEntryBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(
            client: AdminOauthApi.Client,
            canManage: Boolean,
            onDelete: (AdminOauthApi.Client) -> Unit,
            onDetails: (AdminOauthApi.Client) -> Unit
        ) {
            val context = binding.root.context
            binding.textAdminEntryTitle.text = client.clientId.ifBlank {
                context.getString(R.string.tools_oauth_untitled)
            }
            binding.textAdminEntrySlug.text = client.redirectUri
            binding.textAdminEntrySlug.visibility =
                if (client.redirectUri.isBlank()) View.GONE else View.VISIBLE
            binding.textAdminEntryMeta.text = oauthMeta(context, client)
            binding.buttonAdminEntryDelete.visibility =
                if (canManage) View.VISIBLE else View.GONE
            binding.buttonAdminEntryDelete.setOnClickListener { onDelete(client) }
            binding.root.setOnClickListener { onDetails(client) }
        }
    }
}

private fun oauthTypeLabel(context: Context, clientType: String): String =
    context.getString(
        if (clientType == "public") R.string.tools_oauth_type_public
        else R.string.tools_oauth_type_confidential
    )

private fun oauthMeta(context: Context, client: AdminOauthApi.Client): String {
    val parts = ArrayList<String>()
    parts.add(oauthTypeLabel(context, client.clientType))
    parts.add(
        client.scope.ifBlank { context.getString(R.string.tools_oauth_no_scope) }
    )
    if (client.createdAt.isNotBlank()) parts.add(client.createdAt)
    if (client.notes != null) parts.add(client.notes)
    return parts.joinToString(" · ")
}
