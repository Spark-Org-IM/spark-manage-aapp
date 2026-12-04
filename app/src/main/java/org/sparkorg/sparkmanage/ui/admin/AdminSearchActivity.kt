package org.sparkorg.sparkmanage.ui.admin

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.AdapterView
import android.widget.ArrayAdapter
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.AdminApi
import org.sparkorg.sparkmanage.data.AdminSearchApi
import org.sparkorg.sparkmanage.data.AppLanguageManager
import org.sparkorg.sparkmanage.data.AppLog
import org.sparkorg.sparkmanage.data.AppThemeManager
import org.sparkorg.sparkmanage.data.ContentKind
import org.sparkorg.sparkmanage.databinding.ActivityAdminSearchBinding
import org.sparkorg.sparkmanage.databinding.ItemAdminSearchResultBinding
import org.sparkorg.sparkmanage.util.applyEdgeToEdge
import java.util.concurrent.Executors

/**
 * Global search across news, contacts, platforms, accounts and history.
 *
 * The target list is data-driven: the first target-less request returns the
 * site's `searchable` map and its labels, so adding a searchable type on the
 * server needs no app change. Results are rendered uniformly, then a tap
 * routes by target (editor for content, user detail for accounts, a field
 * dialog for history).
 */
class AdminSearchActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAdminSearchBinding
    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var adapter: SearchAdapter

    /** Target key → server label, kept in the order the server returned. */
    private val targetEntries = ArrayList<Pair<String, String>>()
    private var currentTarget: String? = null
    private var loadingTargets = false
    private var searching = false
    private var opening = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        binding = ActivityAdminSearchBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        binding.toolbarSearch.setNavigationOnClickListener { finish() }

        adapter = SearchAdapter { hit -> onHitClick(hit) }
        binding.listSearchResults.layoutManager = LinearLayoutManager(this)
        binding.listSearchResults.adapter = adapter

        binding.buttonSearchAction.setOnClickListener { performSearch() }
        binding.editSearchQuery.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                performSearch()
                true
            } else {
                false
            }
        }

        loadTargets()
    }

    /* ── targets ──────────────────────────────────────────────────────── */

    private fun loadTargets() {
        if (loadingTargets) return
        loadingTargets = true
        binding.progressSearch.visibility = View.VISIBLE
        showMessage(getString(R.string.tools_search_initial))
        executor.execute {
            val result = AdminSearchApi.overview(applicationContext)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                loadingTargets = false
                binding.progressSearch.visibility = View.GONE
                when (result) {
                    is AdminSearchApi.Result.Ok -> {
                        targetEntries.clear()
                        val searchable = result.value.searchable
                        if (searchable.isEmpty()) {
                            addFallbackTargets()
                        } else {
                            searchable.forEach { (key, label) ->
                                targetEntries.add(key to label)
                            }
                        }
                        if (targetEntries.isEmpty()) {
                            showMessage(getString(R.string.tools_search_targets_empty))
                        } else {
                            bindSpinner()
                            hideMessage()
                        }
                    }

                    is AdminSearchApi.Result.Unauthorized ->
                        showMessage(getString(R.string.tools_search_unauthorized))

                    is AdminSearchApi.Result.Forbidden ->
                        showMessage(getString(R.string.tools_search_forbidden))

                    is AdminSearchApi.Result.Failed -> showMessage(
                        if (result.status == 0) {
                            getString(R.string.tools_search_network_error)
                        } else {
                            getString(R.string.tools_search_targets_failed)
                        }
                    )
                }
            }
        }
    }

    /** Used only when the server returns an empty `searchable` map. */
    private fun addFallbackTargets() {
        listOf(
            "news" to R.string.tools_search_target_news,
            "contact" to R.string.tools_search_target_contact,
            "platform" to R.string.tools_search_target_platform,
            "users" to R.string.tools_search_target_users,
            "history" to R.string.tools_search_target_history
        ).forEach { (key, labelRes) ->
            targetEntries.add(key to getString(labelRes))
        }
    }

    private fun bindSpinner() {
        val labels = targetEntries.map { it.second }
        binding.spinnerSearchTarget.adapter = ArrayAdapter(
            this,
            R.layout.item_language_dropdown,
            labels
        )
        binding.spinnerSearchTarget.setSelection(0)
        currentTarget = targetEntries.firstOrNull()?.first
        binding.spinnerSearchTarget.onItemSelectedListener =
            object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: AdapterView<*>?,
                    view: View?,
                    position: Int,
                    id: Long
                ) {
                    currentTarget = targetEntries.getOrNull(position)?.first
                }

                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
    }

    /* ── search ───────────────────────────────────────────────────────── */

    private fun performSearch() {
        val target = currentTarget
        if (target == null) {
            // The target list failed or was empty; let the same button retry it.
            loadTargets()
            return
        }
        val query = binding.editSearchQuery.text?.toString()?.trim().orEmpty()
        if (query.isEmpty()) {
            binding.editSearchQuery.error = getString(R.string.tools_search_need_query)
            return
        }
        if (searching || opening) return

        searching = true
        binding.progressSearch.visibility = View.VISIBLE
        binding.buttonSearchAction.isEnabled = false
        hideMessage()
        executor.execute {
            val result = AdminSearchApi.search(applicationContext, target, query)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                searching = false
                binding.progressSearch.visibility = View.GONE
                binding.buttonSearchAction.isEnabled = true
                when (result) {
                    is AdminSearchApi.Result.Ok -> {
                        val items = result.value.items
                        adapter.submit(items)
                        if (items.isEmpty()) {
                            showMessage(getString(R.string.tools_search_empty, query))
                        } else {
                            hideMessage()
                        }
                    }

                    is AdminSearchApi.Result.Unauthorized -> {
                        adapter.submit(emptyList())
                        showMessage(getString(R.string.tools_search_unauthorized))
                    }

                    is AdminSearchApi.Result.Forbidden -> {
                        adapter.submit(emptyList())
                        showMessage(getString(R.string.tools_search_forbidden))
                    }

                    is AdminSearchApi.Result.Failed -> {
                        adapter.submit(emptyList())
                        showMessage(failureText(result))
                    }
                }
            }
        }
    }

    /* ── result routing ───────────────────────────────────────────────── */

    private fun onHitClick(hit: AdminSearchApi.Hit) {
        if (searching || opening) return
        when (hit) {
            is AdminSearchApi.ContentHit -> openContent(hit)
            is AdminSearchApi.UserHit -> openUser(hit)
            is AdminSearchApi.HistoryHit -> showDetails(hit)
        }
    }

    /**
     * The editor needs the site language list, which is not part of the search
     * response. Load it first; when it cannot be loaded the row still opens a
     * details dialog instead of failing silently.
     */
    private fun openContent(hit: AdminSearchApi.ContentHit) {
        val kind = ContentKind.fromApiName(hit.target)
        if (kind == null || hit.slug.isBlank()) {
            showDetails(hit)
            return
        }
        opening = true
        binding.progressSearch.visibility = View.VISIBLE
        executor.execute {
            val site = AdminApi.loadSite(applicationContext)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                opening = false
                binding.progressSearch.visibility = View.GONE
                if (site == null) {
                    showDetails(hit)
                    return@post
                }
                val intent = Intent(this, AdminEditActivity::class.java).apply {
                    putExtra(AdminEditActivity.EXTRA_KIND, kind.apiName)
                    putExtra(AdminEditActivity.EXTRA_SLUG, hit.slug)
                    putExtra(AdminEditActivity.EXTRA_LANGUAGES, ArrayList(site.languages))
                    putExtra(AdminEditActivity.EXTRA_DEFAULT_LANGUAGE, site.defaultLanguage)
                }
                startActivity(intent)
            }
        }
    }

    private fun openUser(hit: AdminSearchApi.UserHit) {
        if (hit.username.isBlank()) {
            showDetails(hit)
            return
        }
        startActivity(AdminUserDetailActivity.intent(this, hit.username))
    }

    /* ── details dialog ───────────────────────────────────────────────── */

    private fun showDetails(hit: AdminSearchApi.Hit) {
        AlertDialog.Builder(this)
            .setTitle(R.string.tools_search_detail_title)
            .setMessage(detailMessage(hit))
            .setPositiveButton(R.string.tools_search_detail_close, null)
            .show()
    }

    private fun detailMessage(hit: AdminSearchApi.Hit): String = when (hit) {
        is AdminSearchApi.ContentHit -> listOf(
            detailLine(R.string.tools_search_field_target, hit.target),
            detailLine(R.string.tools_search_field_slug, hit.slug),
            detailLine(R.string.tools_search_field_summary, hit.summary),
            detailLine(R.string.tools_search_field_updated_at, hit.updatedAt),
            detailLine(R.string.tools_search_field_updated_by, hit.updatedBy),
            detailLine(R.string.tools_search_field_url, hit.url)
        ).joinToString("\n")

        is AdminSearchApi.UserHit -> listOf(
            detailLine(R.string.tools_search_field_target, hit.target),
            detailLine(R.string.tools_search_field_username, hit.username),
            detailLine(R.string.tools_search_field_display_name, hit.displayName),
            detailLine(R.string.tools_search_field_role, hit.role),
            detailLine(
                R.string.tools_search_field_permissions,
                hit.permissions.joinToString(", ").ifBlank {
                    getString(R.string.tools_search_permissions_none)
                }
            ),
            detailLine(R.string.tools_search_field_email, hit.email),
            detailLine(R.string.tools_search_field_created_at, hit.createdAt),
            detailLine(R.string.tools_search_field_last_login_at, hit.lastLoginAt),
            detailLine(R.string.tools_search_field_url, hit.url)
        ).joinToString("\n")

        is AdminSearchApi.HistoryHit -> listOf(
            detailLine(R.string.tools_search_field_id, if (hit.id > 0L) hit.id.toString() else ""),
            detailLine(R.string.tools_search_field_target, hit.target),
            detailLine(R.string.tools_search_field_entity, hit.entity),
            detailLine(R.string.tools_search_field_slug, hit.slug),
            detailLine(R.string.tools_search_field_op, hit.op),
            detailLine(R.string.tools_search_field_revert_of, hit.revertOf?.toString().orEmpty()),
            detailLine(R.string.tools_search_field_actor, hit.actor),
            detailLine(R.string.tools_search_field_note, hit.note),
            detailLine(R.string.tools_search_field_created_at, hit.createdAt),
            detailLine(R.string.tools_search_field_summary, hit.summary),
            detailLine(R.string.tools_search_field_url, hit.url)
        ).joinToString("\n")
    }

    private fun detailLine(labelRes: Int, value: String): String = getString(
        R.string.tools_search_detail_line,
        getString(labelRes),
        value.takeIf { it.isNotBlank() } ?: getString(R.string.tools_search_detail_value_empty)
    )

    /* ── list rendering ───────────────────────────────────────────────── */

    private fun primaryText(hit: AdminSearchApi.Hit): String {
        val text = when (hit) {
            is AdminSearchApi.ContentHit -> hit.summary.ifBlank { hit.slug }
            is AdminSearchApi.UserHit -> hit.displayName.ifBlank { hit.username }
            is AdminSearchApi.HistoryHit -> {
                val entitySlug = listOf(hit.entity, hit.slug)
                    .filter { it.isNotBlank() }
                    .joinToString("/")
                if (entitySlug.isBlank()) {
                    getString(R.string.tools_search_history_primary_simple, hit.id)
                } else {
                    getString(R.string.tools_search_history_primary, hit.id, entitySlug)
                }
            }
        }
        return text.ifBlank { getString(R.string.tools_search_detail_value_empty) }
    }

    private fun secondaryText(hit: AdminSearchApi.Hit): String = when (hit) {
        is AdminSearchApi.ContentHit -> {
            val parts = ArrayList<String>()
            if (hit.slug.isNotBlank()) parts.add(hit.slug)
            if (hit.updatedBy.isNotBlank()) parts.add(hit.updatedBy)
            if (parts.isEmpty() && hit.updatedAt.isNotBlank()) parts.add(hit.updatedAt)
            parts.joinToString(" · ")
        }

        is AdminSearchApi.UserHit -> {
            val parts = ArrayList<String>()
            if (hit.username.isNotBlank()) parts.add("@" + hit.username)
            if (hit.role.isNotBlank()) parts.add(hit.role)
            if (hit.email.isNotBlank()) parts.add(hit.email)
            parts.joinToString(" · ")
        }

        is AdminSearchApi.HistoryHit -> {
            val meta = listOf(hit.op, hit.actor, hit.createdAt)
                .filter { it.isNotBlank() }
                .joinToString(" · ")
            when {
                hit.note.isBlank() -> meta
                meta.isBlank() -> hit.note
                else -> meta + "\n" + hit.note
            }
        }
    }

    private inner class SearchAdapter(
        private val onClick: (AdminSearchApi.Hit) -> Unit
    ) : RecyclerView.Adapter<SearchAdapter.Holder>() {

        private val items = ArrayList<AdminSearchApi.Hit>()

        fun submit(values: List<AdminSearchApi.Hit>) {
            items.clear()
            items.addAll(values)
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(
                ItemAdminSearchResultBinding.inflate(
                    LayoutInflater.from(parent.context),
                    parent,
                    false
                )
            )

        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.bind(items[position])
        }

        inner class Holder(
            private val itemBinding: ItemAdminSearchResultBinding
        ) : RecyclerView.ViewHolder(itemBinding.root) {

            fun bind(hit: AdminSearchApi.Hit) {
                itemBinding.textSearchResultPrimary.text = primaryText(hit)
                itemBinding.textSearchResultSecondary.text = secondaryText(hit)
                itemBinding.root.setOnClickListener { onClick(hit) }
            }
        }
    }

    /* ── plumbing ─────────────────────────────────────────────────────── */

    private fun failureText(result: AdminSearchApi.Result.Failed): String {
        val message = result.message?.takeIf { it.isNotBlank() }
            ?: getString(R.string.tools_search_network_error)
        return getString(R.string.tools_search_error, message)
    }

    private fun showMessage(text: String) {
        binding.textSearchMessage.text = text
        binding.textSearchMessage.visibility = View.VISIBLE
    }

    private fun hideMessage() {
        binding.textSearchMessage.visibility = View.GONE
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
    }
}
