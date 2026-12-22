package org.sparkorg.sparkmanage.ui.admin

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.AccountRepository
import org.sparkorg.sparkmanage.data.AdminHookApi
import org.sparkorg.sparkmanage.data.AppLanguageManager
import org.sparkorg.sparkmanage.data.AppLog
import org.sparkorg.sparkmanage.data.AppThemeManager
import org.sparkorg.sparkmanage.databinding.ActivityAdminWebhooksBinding
import org.sparkorg.sparkmanage.ui.SparkUi
import org.sparkorg.sparkmanage.databinding.DialogAdminHookCreateBinding
import org.sparkorg.sparkmanage.databinding.ItemAdminEntryBinding
import org.sparkorg.sparkmanage.util.applyEdgeToEdge
import java.net.HttpURLConnection
import java.util.concurrent.Executors

/**
 * Webhook registry (the twin of the web panel's `/admin/webhooks` page).
 *
 * Inbound rows expose their endpoint and token hint; the full token is only
 * shown once, in the create dialog. Outbound rows can be test-fired or
 * deleted. Requires `settings.manage`; the server enforces it as well.
 */
class AdminWebhooksActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAdminWebhooksBinding
    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var adapter: AdminHookAdapter

    private var loading = false
    private var canManage = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        binding = ActivityAdminWebhooksBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        binding.toolbarHooks.setNavigationOnClickListener { finish() }

        adapter = AdminHookAdapter(
            onOpen = { hook -> openHook(hook) },
            onDelete = { hook -> confirmDelete(hook) }
        )
        binding.listHooks.layoutManager = LinearLayoutManager(this)
        binding.listHooks.adapter = adapter
        binding.swipeHooks.setOnRefreshListener { load(fromSwipe = true) }
        binding.fabHookAdd.setOnClickListener { showCreateDialog() }

        load()
    }

    /* ── list ─────────────────────────────────────────────────────────── */

    private fun load(fromSwipe: Boolean = false) {
        if (loading) return
        loading = true
        if (!fromSwipe) binding.progressHooks.visibility = View.VISIBLE
        binding.textHooksEmpty.visibility = View.GONE
        executor.execute {
            val profile = AccountRepository.loadProfile(applicationContext, "home")
            val result = AdminHookApi.list(applicationContext, AdminHookApi.PAGE_SIZE, 0)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                loading = false
                binding.progressHooks.visibility = View.GONE
                binding.swipeHooks.isRefreshing = false
                canManage = profile?.hasPermission("webhooks.manage") == true
                binding.fabHookAdd.visibility = if (canManage) View.VISIBLE else View.GONE
                when (result) {
                    is AdminHookApi.Result.Ok -> {
                        val page = result.value
                        adapter.submit(page.hooks, canManage)
                        binding.textHooksEmpty.visibility =
                            if (page.hooks.isEmpty()) View.VISIBLE else View.GONE
                    }

                    is AdminHookApi.Result.Unauthorized -> {
                        toast(R.string.admin_sign_in_required)
                        finish()
                    }

                    is AdminHookApi.Result.Forbidden -> {
                        toast(R.string.admin_no_permission)
                        finish()
                    }

                    is AdminHookApi.Result.Failed -> toastFailed(result)
                }
            }
        }
    }

    /* ── row actions ──────────────────────────────────────────────────── */

    private fun openHook(hook: AdminHookApi.Hook) {
        if (hook.isInbound) {
            showInboundInfo(hook)
        } else {
            showOutboundActions(hook)
        }
    }

    private fun showInboundInfo(hook: AdminHookApi.Hook) {
        val endpoint = hook.endpoint?.takeIf { it.isNotBlank() }
            ?: getString(R.string.tools_hooks_none)
        val hint = hook.tokenHint?.takeIf { it.isNotBlank() }
            ?: getString(R.string.tools_hooks_none)
        AlertDialog.Builder(this)
            .setTitle(R.string.tools_hooks_inbound_title)
            .setMessage(
                getString(
                    R.string.tools_hooks_inbound_message,
                    endpoint,
                    hint,
                    formatLabel(hook.format)
                )
            )
            .setPositiveButton(R.string.tools_hooks_close, null)
            .show()
    }

    /** Localised payload format; unknown values are shown verbatim. */
    private fun formatLabel(format: String): String = when (format) {
        "json" -> getString(R.string.tools_hooks_format_json)
        "form" -> getString(R.string.tools_hooks_format_form)
        else -> format
    }

    private fun showOutboundActions(hook: AdminHookApi.Hook) {
        if (!canManage) return
        val items = arrayOf(
            getString(R.string.tools_hooks_action_test),
            getString(R.string.tools_hooks_action_delete)
        )
        AlertDialog.Builder(this)
            .setTitle(hook.name.ifBlank { getString(R.string.tools_hooks_untitled) })
            .setItems(items) { _, which ->
                if (which == 0) {
                    test(hook)
                } else {
                    confirmDelete(hook)
                }
            }
            .setNegativeButton(R.string.admin_cancel, null)
            .show()
    }

    private fun test(hook: AdminHookApi.Hook) {
        if (!canManage) return
        binding.progressHooks.visibility = View.VISIBLE
        executor.execute {
            val result = AdminHookApi.test(applicationContext, hook.id)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                binding.progressHooks.visibility = View.GONE
                when (result) {
                    is AdminHookApi.Result.Ok -> {
                        val message = result.value.message?.takeIf { it.isNotBlank() }
                            ?: getString(R.string.tools_hooks_test_default)
                        AlertDialog.Builder(this)
                            .setTitle(R.string.tools_hooks_test_title)
                            .setMessage(
                                getString(
                                    R.string.tools_hooks_test_message,
                                    result.value.statusCode,
                                    message
                                )
                            )
                            .setPositiveButton(R.string.tools_hooks_close, null)
                            .show()
                        // The last status/at columns change after a test.
                        load()
                    }

                    is AdminHookApi.Result.Unauthorized -> {
                        toast(R.string.admin_sign_in_required)
                        finish()
                    }

                    is AdminHookApi.Result.Forbidden -> {
                        toast(R.string.admin_no_permission)
                        finish()
                    }

                    is AdminHookApi.Result.Failed -> toastFailed(result)
                }
            }
        }
    }

    private fun confirmDelete(hook: AdminHookApi.Hook) {
        if (!canManage) return
        val name = hook.name.ifBlank { getString(R.string.tools_hooks_untitled) }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.admin_delete_title, name))
            .setMessage(R.string.tools_hooks_delete_message)
            .setPositiveButton(R.string.admin_delete) { _, _ -> delete(hook) }
            .setNegativeButton(R.string.admin_cancel, null)
            .show()
    }

    private fun delete(hook: AdminHookApi.Hook) {
        binding.progressHooks.visibility = View.VISIBLE
        executor.execute {
            val result = AdminHookApi.delete(applicationContext, hook.id)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                binding.progressHooks.visibility = View.GONE
                when (result) {
                    is AdminHookApi.Result.Ok -> {
                        toast(R.string.admin_deleted)
                        load()
                    }

                    is AdminHookApi.Result.Unauthorized -> {
                        toast(R.string.admin_sign_in_required)
                        finish()
                    }

                    is AdminHookApi.Result.Forbidden -> {
                        toast(R.string.admin_no_permission)
                        finish()
                    }

                    is AdminHookApi.Result.Failed -> toastFailed(result)
                }
            }
        }
    }

    /* ── create ───────────────────────────────────────────────────────── */

    private fun showCreateDialog() {
        if (!canManage) return
        val view = DialogAdminHookCreateBinding.inflate(layoutInflater)

        val directions = arrayOf(
            getString(R.string.tools_hooks_direction_in),
            getString(R.string.tools_hooks_direction_out)
        )
        view.spinnerHookDirection.adapter = spinnerAdapter(directions)

        val formats = arrayOf(
            getString(R.string.tools_hooks_format_json),
            getString(R.string.tools_hooks_format_form)
        )
        view.spinnerHookFormat.adapter = spinnerAdapter(formats)

        view.spinnerHookDirection.onItemSelectedListener =
            object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: AdapterView<*>?,
                    spinnerView: View?,
                    position: Int,
                    id: Long
                ) {
                    updateDirection(view)
                }

                override fun onNothingSelected(parent: AdapterView<*>?) {
                    updateDirection(view)
                }
            }
        updateDirection(view)

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.tools_hooks_create_title)
            .setView(view.root)
            .setPositiveButton(R.string.admin_create, null)
            .setNegativeButton(R.string.admin_cancel, null)
            .create()

        // Installed by hand so a validation failure keeps the dialog open.
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).apply {
                setText(R.string.admin_create)
                setOnClickListener { submitCreate(dialog, view) }
            }
        }
        dialog.show()
    }

    private fun spinnerAdapter(labels: Array<String>): ArrayAdapter<String> =
        ArrayAdapter(this, android.R.layout.simple_spinner_item, labels).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }

    private fun updateDirection(view: DialogAdminHookCreateBinding) {
        val outbound = view.spinnerHookDirection.selectedItemPosition == 1
        view.groupHookInbound.visibility = if (outbound) View.GONE else View.VISIBLE
        view.groupHookOutbound.visibility = if (outbound) View.VISIBLE else View.GONE
    }

    private fun submitCreate(
        dialog: AlertDialog,
        view: DialogAdminHookCreateBinding
    ) {
        val outbound = view.spinnerHookDirection.selectedItemPosition == 1
        val name = view.editHookName.text.toString().trim()
        val target = view.editHookTarget.text.toString().trim()
        val targetUrl = view.editHookUrl.text.toString().trim()
        if (outbound &&
            !targetUrl.startsWith("http://") &&
            !targetUrl.startsWith("https://")
        ) {
            view.editHookUrl.error = getString(R.string.tools_hooks_error_url)
            toast(R.string.tools_hooks_error_url)
            return
        }

        // Only the active direction contributes fields; hidden sections are
        // never read back into the request.
        val direction = if (outbound) "out" else "in"
        val format = if (outbound && view.spinnerHookFormat.selectedItemPosition == 1) {
            "form"
        } else {
            "json"
        }
        val secret = if (outbound) view.editHookSecret.text.toString() else ""
        val headerAuth = if (outbound) view.editHookAuth.text.toString().trim() else ""
        val enabled = if (outbound) view.checkHookEnabled.isChecked else true

        val button = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        button.isEnabled = false
        executor.execute {
            val result = AdminHookApi.save(
                applicationContext,
                direction,
                name,
                target,
                targetUrl,
                format,
                secret,
                headerAuth,
                enabled
            )
            handler.post {
                if (isFinishing || isDestroyed) return@post
                if (dialog.isShowing) button.isEnabled = true
                when (result) {
                    is AdminHookApi.Result.Ok -> {
                        if (dialog.isShowing) dialog.dismiss()
                        toast(R.string.tools_hooks_created)
                        showCredentialDialog(result.value)
                        load()
                    }

                    is AdminHookApi.Result.Unauthorized -> {
                        if (dialog.isShowing) dialog.dismiss()
                        toast(R.string.admin_sign_in_required)
                        finish()
                    }

                    is AdminHookApi.Result.Forbidden -> {
                        if (dialog.isShowing) dialog.dismiss()
                        toast(R.string.admin_no_permission)
                        finish()
                    }

                    is AdminHookApi.Result.Failed -> toastFailed(result)
                }
            }
        }
    }

    private fun showCredentialDialog(result: AdminHookApi.Created) {
        val credential = result.token ?: result.secret
        val content = buildString {
            append(getString(R.string.tools_hooks_credential_intro))
            result.token?.let {
                append("\n\n")
                append(getString(R.string.tools_hooks_token_label))
                append('\n')
                append(it)
            }
            result.secret?.let {
                append("\n\n")
                append(getString(R.string.tools_hooks_secret_label))
                append('\n')
                append(it)
            }
            result.hook?.endpoint?.takeIf { it.isNotBlank() }?.let {
                append("\n\n")
                append(getString(R.string.tools_hooks_endpoint_label))
                append('\n')
                append(it)
            }
            result.warning?.takeIf { it.isNotBlank() }?.let {
                append("\n\n")
                append(getString(R.string.tools_hooks_warning_label))
                append('\n')
                append(it)
            }
        }

        val textView = SparkUi.body(this, content).apply {
            val padding = (20 * resources.displayMetrics.density).toInt()
            setPadding(padding, padding / 2, padding, 0)
            setTextIsSelectable(true)
        }

        val builder = AlertDialog.Builder(this)
            .setTitle(R.string.tools_hooks_credential_title)
            .setView(textView)
            .setPositiveButton(R.string.tools_hooks_close, null)
        if (credential != null) {
            builder.setNeutralButton(R.string.tools_hooks_copy) { _, _ ->
                copyToClipboard(credential)
            }
        }
        builder.show()
    }

    private fun copyToClipboard(value: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(
            ClipData.newPlainText(
                getString(R.string.tools_hooks_credential_title),
                value
            )
        )
        toast(R.string.tools_hooks_copied)
    }

    /* ── plumbing ─────────────────────────────────────────────────────── */

    private fun toastFailed(result: AdminHookApi.Result.Failed) {
        val message = result.message?.takeIf { it.isNotBlank() }
            ?: getString(R.string.admin_group_network_error)
        val text = when (result.status) {
            HttpURLConnection.HTTP_NOT_FOUND -> getString(R.string.admin_error_not_found)
            else -> getString(R.string.admin_group_failed, message)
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

/**
 * One webhook row: name, direction/enabled/format and the endpoint or target
 * details. Tapping opens the row actions; the trash button deletes.
 */
internal class AdminHookAdapter(
    private val onOpen: (AdminHookApi.Hook) -> Unit,
    private val onDelete: (AdminHookApi.Hook) -> Unit
) : RecyclerView.Adapter<AdminHookAdapter.Holder>() {

    private val items = ArrayList<AdminHookApi.Hook>()
    private var canManage = false

    fun submit(newItems: List<AdminHookApi.Hook>, manage: Boolean = canManage) {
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
        holder.bind(items[position], canManage, onOpen, onDelete)
    }

    class Holder(
        private val binding: ItemAdminEntryBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(
            hook: AdminHookApi.Hook,
            canManage: Boolean,
            onOpen: (AdminHookApi.Hook) -> Unit,
            onDelete: (AdminHookApi.Hook) -> Unit
        ) {
            val context = binding.root.context
            binding.textAdminEntryTitle.text = hook.name.ifBlank {
                context.getString(R.string.tools_hooks_untitled)
            }
            binding.textAdminEntrySlug.text = listOf(
                context.getString(
                    if (hook.isInbound) {
                        R.string.tools_hooks_direction_in
                    } else {
                        R.string.tools_hooks_direction_out
                    }
                ),
                context.getString(
                    if (hook.enabled) {
                        R.string.admin_status_active
                    } else {
                        R.string.admin_status_inactive
                    }
                ),
                when (hook.format) {
                    "json" -> context.getString(R.string.tools_hooks_format_json)
                    "form" -> context.getString(R.string.tools_hooks_format_form)
                    else -> hook.format
                }
            ).filter { it.isNotBlank() }.joinToString(" · ")

            val parts = ArrayList<String>(3)
            if (hook.isInbound) {
                hook.endpoint?.let {
                    parts.add(context.getString(R.string.tools_hooks_meta_endpoint, it))
                }
                hook.targetUser?.let {
                    parts.add(context.getString(R.string.tools_hooks_meta_target, it))
                }
                hook.tokenHint?.let {
                    parts.add(context.getString(R.string.tools_hooks_meta_token, it))
                }
            } else {
                hook.targetUrl?.let {
                    parts.add(context.getString(R.string.tools_hooks_meta_url, it))
                }
                hook.targetUser?.let {
                    parts.add(context.getString(R.string.tools_hooks_meta_target, it))
                }
                hook.lastStatus?.let {
                    parts.add(context.getString(R.string.tools_hooks_meta_status, it))
                }
                hook.lastAt?.let {
                    parts.add(context.getString(R.string.tools_hooks_meta_last_at, it))
                }
            }
            binding.textAdminEntryMeta.text = parts.joinToString(" · ")
            binding.textAdminEntryMeta.visibility =
                if (parts.isEmpty()) View.GONE else View.VISIBLE

            binding.buttonAdminEntryDelete.visibility =
                if (canManage) View.VISIBLE else View.GONE
            binding.buttonAdminEntryDelete.setOnClickListener { onDelete(hook) }
            binding.root.setOnClickListener { onOpen(hook) }
        }
    }
}
