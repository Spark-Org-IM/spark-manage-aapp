package org.sparkorg.sparkmanage.ui.admin

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.AccountProfile
import org.sparkorg.sparkmanage.data.AccountRepository
import org.sparkorg.sparkmanage.data.AdminApi
import org.sparkorg.sparkmanage.data.AdminSiteConfig
import org.sparkorg.sparkmanage.data.AdminSummary
import org.sparkorg.sparkmanage.data.AppLanguageManager
import org.sparkorg.sparkmanage.data.AppLog
import org.sparkorg.sparkmanage.data.AppThemeManager
import org.sparkorg.sparkmanage.data.ContentCache
import org.sparkorg.sparkmanage.data.ContentKind
import org.sparkorg.sparkmanage.data.SiteApi
import org.sparkorg.sparkmanage.databinding.ActivityAdminBinding
import org.sparkorg.sparkmanage.util.applyEdgeToEdge
import java.net.HttpURLConnection
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Management screen for the home site.
 *
 * The visible tabs are derived from the signed-in account's live grants: a
 * tab needs the kind's view grant (legacy `news.edit` expands to its granular
 * grants), the FAB needs create, row taps need update and delete buttons need
 * delete. An administrator sees all three content kinds. The site language list is loaded from
 * `/api/v2/site.json`, so nothing here assumes a fixed language pair.
 *
 * The list itself is the public v2 index (which already carries `priority` and
 * news' `active`). Edits are delegated to [AdminEditActivity], which works on
 * the raw payload from `history.json`.
 */
class AdminActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAdminBinding

    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private val adapter = AdminEntryAdapter(
        onEdit = { item -> openEditor(item.slug) },
        onDelete = { item -> confirmDelete(item) }
    )

    private var siteConfig: AdminSiteConfig? = null
    private var allowedKinds: List<ContentKind> = emptyList()
    private var selectedKind: ContentKind? = null
    private var profile: AccountProfile? = null

    /** Drops a list response that arrived after the user switched tabs. */
    private var listGeneration = 0

    private val editLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            // The editor saved: the public content cache is stale.
            ContentCache.clearAll(applicationContext)
            showMessage(getString(R.string.admin_saved))
            loadList()
        }
    }

    private val homeNewsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            // The picks changed: the home screen and news feed must reload.
            ContentCache.clearAll(applicationContext)
            loadList()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        binding = ActivityAdminBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        binding.toolbarAdmin.setNavigationOnClickListener { finish() }
        binding.toolbarAdmin.inflateMenu(R.menu.menu_admin)
        binding.toolbarAdmin.setOnMenuItemClickListener { item ->
            if (item.itemId == R.id.action_admin_home_news) {
                openHomeNewsPicker()
                true
            } else {
                false
            }
        }
        binding.listAdmin.layoutManager = LinearLayoutManager(this)
        binding.listAdmin.adapter = adapter
        binding.fabAdminAdd.setOnClickListener {
            val kind = selectedKind ?: return@setOnClickListener
            if (profile?.hasPermission(kind.createPermission) == true) {
                openEditor(slug = null)
            }
        }

        loadIdentityAndSite()
    }

    /**
     * Loads the profile and the site configuration, then builds the tabs.
     *
     * Re-checking the account here is deliberate: the drawer may have shown the
     * entry from an older profile, and the grants can change at any time.
     */
    private fun loadIdentityAndSite() {
        if (!AccountRepository.isSignedIn(applicationContext, "home")) {
            showMessageAndFinish(getString(R.string.admin_sign_in_required))
            return
        }
        setLoading(true)
        executor.execute {
            val profile = AccountRepository.loadProfile(applicationContext, "home")
            val site = AdminApi.loadSite(applicationContext)
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                if (profile == null) {
                    showMessageAndFinish(getString(R.string.admin_sign_in_required))
                    return@post
                }
                if (site == null) {
                    showMessageAndFinish(getString(R.string.admin_no_site))
                    return@post
                }
                this@AdminActivity.profile = profile
                val kinds = ContentKind.values().filter {
                    profile.hasPermission(it.viewPermission)
                }
                if (kinds.isEmpty()) {
                    showMessageAndFinish(getString(R.string.admin_no_permission))
                    return@post
                }
                siteConfig = site
                allowedKinds = kinds
                buildTabs()
            }
        }
    }

    /** Creates one tab per permitted kind and starts on the first one. */
    private fun buildTabs() {
        binding.tabAdmin.removeAllTabs()
        for (kind in allowedKinds) {
            binding.tabAdmin.addTab(
                binding.tabAdmin.newTab()
                    .setText(kindLabel(kind))
                    .setTag(kind)
            )
        }
        binding.tabAdmin.addOnTabSelectedListener(
            object : com.google.android.material.tabs.TabLayout.OnTabSelectedListener {
                override fun onTabSelected(tab: com.google.android.material.tabs.TabLayout.Tab) {
                    selectedKind = tab.tag as? ContentKind
                    updateHomeNewsMenu()
                    updateEntryPermissions()
                    loadList()
                }

                override fun onTabUnselected(
                    tab: com.google.android.material.tabs.TabLayout.Tab
                ) = Unit

                override fun onTabReselected(
                    tab: com.google.android.material.tabs.TabLayout.Tab
                ) = Unit
            }
        )
        selectedKind = allowedKinds.first()
        updateHomeNewsMenu()
        updateEntryPermissions()
        loadList()
    }

    /** The home-news picker makes sense on News and needs update permission. */
    private fun updateHomeNewsMenu() {
        binding.toolbarAdmin.menu
            .findItem(R.id.action_admin_home_news)
            ?.isVisible = selectedKind == ContentKind.NEWS &&
            profile?.hasPermission("news.update") == true
    }

    /** FAB (create) and row actions (update/delete) follow the kind's grants. */
    private fun updateEntryPermissions() {
        val kind = selectedKind ?: return
        val owner = profile
        val canCreate = owner?.hasPermission(kind.createPermission) == true
        val canUpdate = owner?.hasPermission(kind.updatePermission) == true
        val canDelete = owner?.hasPermission(kind.deletePermission) == true
        binding.fabAdminAdd.visibility = if (canCreate) View.VISIBLE else View.GONE
        adapter.setPermissions(canUpdate, canDelete)
    }

    /** Opens the pinned-news editor (requires `news.edit`, enforced upstream). */
    private fun openHomeNewsPicker() {
        if (selectedKind != ContentKind.NEWS) return
        if (profile?.hasPermission("news.update") != true) return
        homeNewsLauncher.launch(Intent(this, AdminHomeNewsActivity::class.java))
    }

    /** Loads the current tab's index rows. */
    private fun loadList() {
        val kind = selectedKind ?: return
        val config = siteConfig ?: return
        val generation = ++listGeneration
        setLoading(true)
        binding.textAdminEmpty.visibility = View.GONE

        executor.execute {
            // Prefer the admin content list (carries view permission, totals,
            // updated_at/by and home picks). Fall back to the public index for
            // older servers; labels there follow the requested language.
            val adminEntries = ArrayList<AdminSummary>()
            var offset = 0
            var adminAvailable = true
            var pinned = emptyList<String>()
            var pageCount = 0
            while (pageCount < 50) {
                val page = AdminApi.loadContentPage(
                    applicationContext,
                    kind,
                    limit = 100,
                    offset = offset
                )
                if (page == null) {
                    adminAvailable = adminEntries.isNotEmpty() || offset == 0
                    break
                }
                adminEntries.addAll(page.entries)
                if (kind == ContentKind.NEWS) pinned = page.homePicks
                if (!page.hasMore || page.entries.isEmpty()) break
                offset += page.entries.size
                pageCount++
            }
            val items = if (adminAvailable && adminEntries.isNotEmpty()) {
                adminEntries
            } else {
                val language = config.displayLanguage(
                    SiteApi.apiLanguage(applicationContext)
                )
                AdminApi.loadIndex(applicationContext, kind, language)
            }
            // News is grouped by the home-page picks plus active state. The
            // other kinds stay a flat list.
            if (kind == ContentKind.NEWS && pinned.isEmpty() && adminEntries.isEmpty()) {
                pinned = AdminApi.loadHomePicks(applicationContext)
            }
            mainHandler.post {
                if (isFinishing || isDestroyed || generation != listGeneration) return@post
                setLoading(false)
                if (items == null) {
                    binding.textAdminEmpty.text = getString(R.string.admin_load_failed)
                    binding.textAdminEmpty.visibility = View.VISIBLE
                    adapter.submit(emptyList())
                    return@post
                }
                binding.textAdminEmpty.text = getString(R.string.admin_empty)
                binding.textAdminEmpty.visibility =
                    if (items.isEmpty()) View.VISIBLE else View.GONE
                adapter.submit(buildRows(kind, items, pinned))
            }
        }
    }

    /** Builds the flat or grouped row list for [kind]. */
    private fun buildRows(
        kind: ContentKind,
        items: List<AdminSummary>,
        pinnedSlugs: List<String>
    ): List<AdminListRow> {
        if (kind != ContentKind.NEWS) {
            return items.map { AdminListRow.Entry(it) }
        }
        return buildNewsRows(items, pinnedSlugs)
    }

    /**
     * Groups news into Pinned / Enabled / Disabled.
     *
     * A pinned item appears only in the Pinned group even when its `active`
     * flag is false, matching the home page: the picks list is the sole source
     * of truth for pinning. Pinned order follows `home-news.json`; the other
     * groups keep the index order.
     */
    private fun buildNewsRows(
        items: List<AdminSummary>,
        pinnedSlugs: List<String>
    ): List<AdminListRow> {
        val bySlug = items.associateBy { it.slug }
        val pinned = pinnedSlugs.distinct().mapNotNull { bySlug[it] }
        val pinnedSet = pinned.map { it.slug }.toSet()
        val enabled = items.filter { it.slug !in pinnedSet && it.active != false }
        val disabled = items.filter { it.slug !in pinnedSet && it.active == false }

        val rows = ArrayList<AdminListRow>()
        if (pinned.isNotEmpty()) {
            rows.add(
                AdminListRow.Header(getString(R.string.admin_group_pinned, pinned.size))
            )
            pinned.forEach { rows.add(AdminListRow.Entry(it)) }
        }
        if (enabled.isNotEmpty()) {
            rows.add(
                AdminListRow.Header(getString(R.string.admin_group_enabled, enabled.size))
            )
            enabled.forEach { rows.add(AdminListRow.Entry(it)) }
        }
        if (disabled.isNotEmpty()) {
            rows.add(
                AdminListRow.Header(getString(R.string.admin_group_disabled, disabled.size))
            )
            disabled.forEach { rows.add(AdminListRow.Entry(it)) }
        }
        return rows
    }

    /** Opens the editor for [slug], or the create form when it is null. */
    private fun openEditor(slug: String?) {
        val kind = selectedKind ?: return
        val required = if (slug == null) kind.createPermission else kind.updatePermission
        if (profile?.hasPermission(required) != true) return
        val config = siteConfig ?: return
        val intent = Intent(this, AdminEditActivity::class.java).apply {
            putExtra(AdminEditActivity.EXTRA_KIND, kind.apiName)
            putExtra(AdminEditActivity.EXTRA_LANGUAGES, ArrayList(config.languages))
            putExtra(AdminEditActivity.EXTRA_DEFAULT_LANGUAGE, config.defaultLanguage)
            if (slug != null) putExtra(AdminEditActivity.EXTRA_SLUG, slug)
        }
        editLauncher.launch(intent)
    }

    /** Confirms, then deletes [item] and refreshes the list. */
    private fun confirmDelete(item: AdminSummary) {
        val kind = selectedKind ?: return
        if (profile?.hasPermission(kind.deletePermission) != true) return
        val title = item.title.ifBlank { item.slug }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.admin_delete_title, title))
            .setMessage(R.string.admin_delete_message)
            .setPositiveButton(R.string.admin_delete) { _, _ ->
                deleteEntry(kind, item)
            }
            .setNegativeButton(R.string.admin_cancel, null)
            .show()
    }

    private fun deleteEntry(kind: ContentKind, item: AdminSummary) {
        setLoading(true)
        executor.execute {
            val result = AdminApi.delete(applicationContext, kind, item.slug)
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                setLoading(false)
                when {
                    result.ok -> {
                        ContentCache.clearAll(applicationContext)
                        showMessage(getString(R.string.admin_deleted))
                        loadList()
                    }
                    result.status == HttpURLConnection.HTTP_UNAUTHORIZED ->
                        showSessionExpired()
                    result.status == HttpURLConnection.HTTP_FORBIDDEN ->
                        showMessage(getString(R.string.admin_error_forbidden))
                    else -> showMessage(
                        result.message ?: getString(R.string.admin_delete_failed)
                    )
                }
            }
        }
    }

    private fun setLoading(loading: Boolean) {
        binding.progressAdmin.visibility = if (loading) View.VISIBLE else View.GONE
    }

    private fun showMessage(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }

    private fun showSessionExpired() {
        AlertDialog.Builder(this)
            .setMessage(R.string.admin_session_expired)
            .setPositiveButton(android.R.string.ok) { _, _ -> finish() }
            .setCancelable(false)
            .show()
    }

    /** Shows [message] and closes the screen (no profile / no permission). */
    private fun showMessageAndFinish(message: String) {
        setLoading(false)
        showMessage(message)
        finish()
    }

    private fun kindLabel(kind: ContentKind): String = getString(
        when (kind) {
            ContentKind.NEWS -> R.string.admin_kind_news
            ContentKind.CONTACT -> R.string.admin_kind_contact
            ContentKind.PLATFORM -> R.string.admin_kind_platform
        }
    )

    override fun onDestroy() {
        super.onDestroy()
        mainHandler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
    }
}
