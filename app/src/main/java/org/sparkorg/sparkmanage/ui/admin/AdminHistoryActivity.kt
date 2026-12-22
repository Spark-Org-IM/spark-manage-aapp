package org.sparkorg.sparkmanage.ui.admin

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.AccountRepository
import org.sparkorg.sparkmanage.data.AdminHistoryApi
import org.sparkorg.sparkmanage.data.AppLanguageManager
import org.sparkorg.sparkmanage.data.AppLog
import org.sparkorg.sparkmanage.data.AppThemeManager
import org.sparkorg.sparkmanage.databinding.ActivityAdminHistoryBinding
import org.sparkorg.sparkmanage.databinding.ItemAdminEntryBinding
import org.sparkorg.sparkmanage.util.applyEdgeToEdge
import java.net.HttpURLConnection
import java.util.concurrent.Executors

/**
 * History browser and revert screen (the twin of the web panel's
 * `/admin/history` page).
 *
 * One row per `data_ops` entry. Tapping a row shows the full payload and the
 * two revert choices; the whole-content reset is called what it is, because it
 * discards every later change. User operations are read-only.
 *
 * Reading needs `history.view`, reverting `history.revert` (legacy
 * `history.revert` expands to `history.view`); the server enforces both.
 */
class AdminHistoryActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAdminHistoryBinding
    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var adapter: AdminHistoryAdapter

    private var loading = false
    private var loadingMore = false
    private var busy = false
    private var hasMore = false
    private var loadedEntity = ""
    private var loadedQuery = ""
    private var canRevert = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        binding = ActivityAdminHistoryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        binding.toolbarHistory.setNavigationOnClickListener { finish() }

        val labels = listOf(
            getString(R.string.tools_history_filter_all),
            getString(R.string.tools_history_filter_news),
            getString(R.string.tools_history_filter_contact),
            getString(R.string.tools_history_filter_platform)
        )
        val spinnerAdapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            labels
        )
        spinnerAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        binding.spinnerHistoryEntity.adapter = spinnerAdapter

        adapter = AdminHistoryAdapter { entry -> showDetail(entry) }
        binding.listHistory.layoutManager = LinearLayoutManager(this)
        binding.listHistory.adapter = adapter

        binding.buttonHistorySearch.setOnClickListener { load() }
        binding.editHistoryQuery.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                load()
                true
            } else {
                false
            }
        }
        binding.buttonHistoryMore.setOnClickListener { loadMore() }

        executor.execute {
            val profile = AccountRepository.loadProfile(applicationContext, "home")
            val allowed = profile?.hasPermission("history.revert") == true
            handler.post {
                if (isFinishing || isDestroyed) return@post
                canRevert = allowed
            }
        }
        load()
    }

    /* ── list ─────────────────────────────────────────────────────────── */

    private fun load() {
        if (loading || busy) return
        loading = true
        loadedEntity = ENTITIES[
            binding.spinnerHistoryEntity.selectedItemPosition.coerceIn(0, ENTITIES.lastIndex)
        ]
        loadedQuery = binding.editHistoryQuery.text.toString().trim()

        binding.progressHistory.visibility = View.VISIBLE
        binding.textHistoryEmpty.visibility = View.GONE
        binding.buttonHistoryMore.visibility = View.GONE
        binding.buttonHistorySearch.isEnabled = false

        val entity = loadedEntity
        val query = loadedQuery
        executor.execute {
            val result = AdminHistoryApi.list(
                applicationContext,
                AdminHistoryApi.PAGE_SIZE,
                0,
                entity,
                query
            )
            handler.post {
                if (isFinishing || isDestroyed) return@post
                loading = false
                binding.progressHistory.visibility = View.GONE
                binding.buttonHistorySearch.isEnabled = true
                when (result) {
                    is AdminHistoryApi.Result.Ok -> {
                        val page = result.value
                        adapter.submit(page.entries)
                        hasMore = page.hasMore
                        binding.textHistoryEmpty.visibility =
                            if (page.entries.isEmpty()) View.VISIBLE else View.GONE
                        binding.buttonHistoryMore.visibility =
                            if (hasMore) View.VISIBLE else View.GONE
                    }

                    is AdminHistoryApi.Result.Unauthorized -> {
                        toast(R.string.admin_sign_in_required)
                        finish()
                    }

                    is AdminHistoryApi.Result.Forbidden -> {
                        toast(R.string.admin_no_permission)
                        finish()
                    }

                    is AdminHistoryApi.Result.Failed -> toastFailed(result)
                }
            }
        }
    }

    private fun loadMore() {
        if (loading || loadingMore || busy || !hasMore) return
        loadingMore = true
        binding.buttonHistoryMore.visibility = View.GONE
        val offset = adapter.itemCount
        val entity = loadedEntity
        val query = loadedQuery
        executor.execute {
            val result = AdminHistoryApi.list(
                applicationContext,
                AdminHistoryApi.PAGE_SIZE,
                offset,
                entity,
                query
            )
            handler.post {
                if (isFinishing || isDestroyed) return@post
                loadingMore = false
                when (result) {
                    is AdminHistoryApi.Result.Ok -> {
                        val page = result.value
                        adapter.append(page.entries)
                        hasMore = page.hasMore
                        binding.buttonHistoryMore.visibility =
                            if (hasMore) View.VISIBLE else View.GONE
                    }

                    is AdminHistoryApi.Result.Unauthorized -> {
                        toast(R.string.admin_sign_in_required)
                        finish()
                    }

                    is AdminHistoryApi.Result.Forbidden -> {
                        toast(R.string.admin_no_permission)
                        finish()
                    }

                    is AdminHistoryApi.Result.Failed -> {
                        toastFailed(result)
                        binding.buttonHistoryMore.visibility =
                            if (hasMore) View.VISIBLE else View.GONE
                    }
                }
            }
        }
    }

    /* ── detail and revert ────────────────────────────────────────────── */

    private fun showDetail(entry: AdminHistoryApi.Entry) {
        if (loading || busy) return
        val text = buildString {
            append(getString(R.string.tools_history_detail_payload))
            append('\n')
            append(
                entry.payload?.toString(2)
                    ?: getString(R.string.tools_history_no_payload)
            )
            entry.note?.let {
                append("\n\n")
                append(getString(R.string.tools_history_detail_note))
                append(": ")
                append(it)
            }
            entry.revertOf?.let {
                append("\n\n")
                append(getString(R.string.tools_history_detail_revert_of, it))
            }
            append("\n\n")
            append(getString(R.string.tools_history_detail_created))
            append(": ")
            append(entry.createdAt)
            if (!entry.isRevertable) {
                append("\n\n")
                append(getString(R.string.tools_history_detail_user))
            }
        }

        val builder = AlertDialog.Builder(this)
            .setTitle(getString(R.string.tools_history_detail_title, entry.id))
            .setMessage(text)
            .setPositiveButton(R.string.tools_history_close, null)
        if (canRevert && entry.isRevertable) {
            builder.setNegativeButton(R.string.tools_history_revert_entry) { _, _ ->
                confirmRevert(entry, entryOnly = true)
            }
            builder.setNeutralButton(R.string.tools_history_revert_all) { _, _ ->
                confirmRevert(entry, entryOnly = false)
            }
        }
        builder.show()
    }

    private fun confirmRevert(entry: AdminHistoryApi.Entry, entryOnly: Boolean) {
        val builder = AlertDialog.Builder(this)
        if (entryOnly) {
            val target = if (entry.slug.isBlank()) {
                entry.entity
            } else {
                "${entry.entity}/${entry.slug}"
            }
            builder
                .setTitle(R.string.tools_history_confirm_entry_title)
                .setMessage(
                    getString(
                        R.string.tools_history_confirm_entry_message,
                        target,
                        entry.id
                    )
                )
                .setPositiveButton(R.string.tools_history_revert_entry) { _, _ ->
                    performRevert(entry.id, entryOnly = true)
                }
        } else {
            builder
                .setTitle(getString(R.string.tools_history_confirm_all_title, entry.id))
                .setMessage(getString(R.string.tools_history_confirm_all_message, entry.id))
                .setPositiveButton(R.string.tools_history_revert_all) { _, _ ->
                    performRevert(entry.id, entryOnly = false)
                }
        }
        builder.setNegativeButton(R.string.admin_cancel, null)
        builder.show()
    }

    private fun performRevert(id: Long, entryOnly: Boolean) {
        if (busy || !canRevert) return
        busy = true
        binding.progressHistory.visibility = View.VISIBLE
        binding.buttonHistorySearch.isEnabled = false
        binding.buttonHistoryMore.isEnabled = false

        executor.execute {
            val result = if (entryOnly) {
                AdminHistoryApi.revertEntry(applicationContext, id)
            } else {
                AdminHistoryApi.revert(applicationContext, id)
            }
            handler.post {
                if (isFinishing || isDestroyed) return@post
                busy = false
                binding.progressHistory.visibility = View.GONE
                binding.buttonHistorySearch.isEnabled = true
                binding.buttonHistoryMore.isEnabled = true
                when (result) {
                    is AdminHistoryApi.Result.Ok -> {
                        val value = result.value
                        val message = when {
                            !value.changed ->
                                value.message ?: getString(R.string.tools_history_revert_noop)
                            value.affected.isNotEmpty() -> getString(
                                R.string.tools_history_revert_done,
                                value.affected.size
                            )
                            entryOnly -> getString(R.string.tools_history_revert_entry_done)
                            else -> getString(R.string.tools_history_revert_all_done)
                        }
                        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                        load()
                    }

                    is AdminHistoryApi.Result.Unauthorized -> {
                        toast(R.string.admin_sign_in_required)
                        finish()
                    }

                    is AdminHistoryApi.Result.Forbidden -> {
                        toast(R.string.admin_no_permission)
                        finish()
                    }

                    is AdminHistoryApi.Result.Failed -> toastFailed(result)
                }
            }
        }
    }

    /* ── plumbing ─────────────────────────────────────────────────────── */

    private fun toastFailed(result: AdminHistoryApi.Result.Failed) {
        val message = result.message?.takeIf { it.isNotBlank() }
            ?: getString(R.string.admin_group_network_error)
        val text = when (result.status) {
            HttpURLConnection.HTTP_NOT_FOUND -> getString(R.string.admin_error_not_found)
            HttpURLConnection.HTTP_CONFLICT -> message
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

    private companion object {
        /** Must match the order of the filter labels built in onCreate. */
        val ENTITIES = arrayOf("", "news", "contact", "platform")
    }
}

/**
 * One history row: `#id entity/slug`, then `op · actor · createdAt`, then the
 * note / revert marker. The delete button is not used here.
 */
internal class AdminHistoryAdapter(
    private val onOpen: (AdminHistoryApi.Entry) -> Unit
) : RecyclerView.Adapter<AdminHistoryAdapter.Holder>() {

    private val items = ArrayList<AdminHistoryApi.Entry>()

    fun submit(newItems: List<AdminHistoryApi.Entry>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    fun append(newItems: List<AdminHistoryApi.Entry>) {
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
        holder.bind(items[position], onOpen)
    }

    class Holder(
        private val binding: ItemAdminEntryBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(entry: AdminHistoryApi.Entry, onOpen: (AdminHistoryApi.Entry) -> Unit) {
            val context = binding.root.context
            val target = if (entry.slug.isBlank()) {
                entry.entity
            } else {
                "${entry.entity}/${entry.slug}"
            }
            binding.textAdminEntryTitle.text = context.getString(
                R.string.tools_history_row_title,
                entry.id,
                target
            )
            binding.textAdminEntrySlug.text = listOf(
                entry.op,
                entry.actor,
                entry.createdAt
            ).filter { it.isNotBlank() }.joinToString(" · ")

            val meta = ArrayList<String>(2)
            entry.note?.let {
                meta.add(context.getString(R.string.tools_history_note_short, it))
            }
            entry.revertOf?.let {
                meta.add(context.getString(R.string.tools_history_revert_of, it))
            }
            binding.textAdminEntryMeta.text = meta.joinToString(" · ")
            binding.textAdminEntryMeta.visibility =
                if (meta.isEmpty()) View.GONE else View.VISIBLE

            binding.buttonAdminEntryDelete.visibility = View.GONE
            binding.root.setOnClickListener { onOpen(entry) }
        }
    }
}
