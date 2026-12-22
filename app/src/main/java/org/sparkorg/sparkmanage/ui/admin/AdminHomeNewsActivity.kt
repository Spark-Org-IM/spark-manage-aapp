package org.sparkorg.sparkmanage.ui.admin

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.data.AccountRepository
import org.sparkorg.sparkmanage.data.AdminApi
import org.sparkorg.sparkmanage.data.AdminResponse
import org.sparkorg.sparkmanage.data.AppLanguageManager
import org.sparkorg.sparkmanage.data.AppLog
import org.sparkorg.sparkmanage.data.AppThemeManager
import org.sparkorg.sparkmanage.data.ContentCache
import org.sparkorg.sparkmanage.data.NewsRepository
import org.sparkorg.sparkmanage.databinding.ActivityAdminHomeNewsBinding
import org.sparkorg.sparkmanage.util.applyEdgeToEdge
import java.net.HttpURLConnection
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Manages the home-page pinned news list.
 *
 * The server owns the order: every add/remove/move is a single API call, then
 * the screen reloads `home-news.json`. `reorder` is only accepted when the
 * submitted array is a permutation of the current picks, so a 409 means the
 * list changed elsewhere; the screen refreshes and asks the user to retry.
 *
 * Requires `news.update`; the entry point is only shown from the News tab.
 */
class AdminHomeNewsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAdminHomeNewsBinding

    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private val adapter = AdminHomeNewsAdapter(
        onMoveUp = { slug -> move(slug, -1) },
        onMoveDown = { slug -> move(slug, 1) },
        onRemove = { slug -> confirmRemove(slug) }
    )

    /** Last successfully loaded payload; null until the first load. */
    private var home: NewsRepository.HomeNews? = null

    /** Guards against overlapping mutations while a request is in flight. */
    private var busy = false

    /** True once something was persisted, so the caller can drop its cache. */
    private var changed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        AppLanguageManager.applyStoredLanguage(this)
        AppThemeManager.applyStoredTheme(this)
        AppLog.init(applicationContext)

        binding = ActivityAdminHomeNewsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyEdgeToEdge(binding.root)

        binding.toolbarAdminHomeNews.setNavigationOnClickListener { finish() }
        binding.listAdminHomeNews.layoutManager = LinearLayoutManager(this)
        binding.listAdminHomeNews.adapter = adapter
        binding.fabAdminHomeNewsAdd.setOnClickListener { showAddDialog() }

        checkPermissionAndLoad()
    }

    private fun checkPermissionAndLoad() {
        setLoading(true)
        executor.execute {
            val profile = AccountRepository.loadProfile(applicationContext, "home")
            val allowed = profile?.hasPermission("news.update") == true
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                setLoading(false)
                if (!allowed) {
                    showMessage(getString(R.string.admin_error_forbidden))
                    finish()
                    return@post
                }
                loadPicks(showSpinner = true)
            }
        }
    }

    /** Reloads the picks (public fields plus editor candidates). */
    private fun loadPicks(showSpinner: Boolean) {
        if (showSpinner) setLoading(true)
        executor.execute {
            val response = AdminApi.loadHomeNews(applicationContext)
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                setLoading(false)
                val body = response.body
                when {
                    response.status == HttpURLConnection.HTTP_OK && body != null -> {
                        val parsed = NewsRepository.parseHomeNews(body)
                        home = parsed
                        render(parsed)
                    }
                    response.status == HttpURLConnection.HTTP_UNAUTHORIZED ->
                        showSessionExpired()
                    response.status == HttpURLConnection.HTTP_FORBIDDEN ->
                        showMessage(getString(R.string.admin_error_forbidden))
                    else -> {
                        binding.textAdminHomeNewsEmpty.setText(R.string.admin_home_news_load_failed)
                        binding.textAdminHomeNewsEmpty.visibility =
                            if (adapter.itemCount == 0) View.VISIBLE else View.GONE
                    }
                }
            }
        }
    }

    /** Pushes the server state into the list and the counter. */
    private fun render(parsed: NewsRepository.HomeNews) {
        binding.textAdminHomeNewsCount.text =
            getString(R.string.admin_home_news_count, parsed.items.size, parsed.max)
        binding.textAdminHomeNewsEmpty.setText(R.string.admin_home_news_empty)
        binding.textAdminHomeNewsEmpty.visibility =
            if (parsed.items.isEmpty()) View.VISIBLE else View.GONE
        binding.fabAdminHomeNewsAdd.isEnabled = parsed.items.size < parsed.max
        binding.fabAdminHomeNewsAdd.alpha =
            if (binding.fabAdminHomeNewsAdd.isEnabled) 1f else 0.5f
        adapter.submit(parsed.items)
    }

    /* ── add ──────────────────────────────────────────────────────────── */

    /**
     * Loads fresh candidates and lets the editor pick one.
     *
     * Candidates are only returned to `news.edit` callers, which is exactly
     * the audience of this screen.
     */
    private fun showAddDialog() {
        val current = home ?: return
        if (current.items.size >= current.max) {
            showMessage(getString(R.string.admin_home_news_full))
            return
        }
        if (busy) return
        busy = true
        setLoading(true)

        executor.execute {
            val response = AdminApi.loadHomeNews(applicationContext)
            mainHandler.post {
                busy = false
                setLoading(false)
                if (isFinishing || isDestroyed) return@post
                if (response.status == HttpURLConnection.HTTP_UNAUTHORIZED) {
                    showSessionExpired()
                    return@post
                }
                val body = response.body
                if (response.status != HttpURLConnection.HTTP_OK || body == null) {
                    showMessage(getString(R.string.admin_home_news_load_failed))
                    return@post
                }
                val fresh = NewsRepository.parseHomeNews(body)
                home = fresh
                render(fresh)
                val candidates = fresh.candidates.filterNot { it.used }
                if (candidates.isEmpty()) {
                    showMessage(getString(R.string.admin_home_news_no_candidates))
                    return@post
                }
                val titles = candidates
                    .map { it.title.ifBlank { it.slug } }
                    .toTypedArray()
                AlertDialog.Builder(this)
                    .setTitle(R.string.admin_home_news_add_title)
                    .setItems(titles) { _, which ->
                        addHomeNews(candidates[which].slug)
                    }
                    .setNegativeButton(R.string.admin_cancel, null)
                    .show()
            }
        }
    }

    private fun addHomeNews(slug: String) {
        mutate(
            action = { AdminApi.addHomeNews(applicationContext, slug) },
            successMessage = getString(R.string.admin_home_news_added)
        )
    }

    /* ── remove / order ───────────────────────────────────────────────── */

    private fun confirmRemove(slug: String) {
        val title = home?.items?.firstOrNull { it.slug == slug }?.title
            ?.takeIf { it.isNotBlank() } ?: slug
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.admin_home_news_remove))
            .setMessage(title)
            .setPositiveButton(R.string.admin_home_news_remove) { _, _ ->
                mutate(
                    action = { AdminApi.removeHomeNews(applicationContext, slug) },
                    successMessage = getString(R.string.admin_home_news_removed)
                )
            }
            .setNegativeButton(R.string.admin_cancel, null)
            .show()
    }

    /**
     * Moves [slug] inside the stored pick array and submits the full order.
     *
     * The whole array (including any dangling slugs missing from `items`) is
     * sent, because `reorder` rejects an array whose set differs from the
     * server's current picks.
     */
    private fun move(slug: String, delta: Int) {
        val picks = home?.picks?.toMutableList() ?: return
        val from = picks.indexOf(slug)
        if (from < 0) return
        val to = from + delta
        if (to !in picks.indices) return
        val moved = picks[from]
        picks[from] = picks[to]
        picks[to] = moved
        mutate(
            action = { AdminApi.reorderHomeNews(applicationContext, picks) },
            successMessage = getString(R.string.admin_home_news_reordered)
        )
    }

    /* ── shared mutation flow ─────────────────────────────────────────── */

    /**
     * Runs one mutation, then reloads the list. 409 is treated as "someone
     * else changed the list": refresh and ask the user to retry instead of
     * silently overwriting.
     */
    private fun mutate(action: () -> AdminResponse, successMessage: String) {
        if (busy) return
        busy = true
        setLoading(true)

        executor.execute {
            val response = action()
            mainHandler.post {
                busy = false
                setLoading(false)
                if (isFinishing || isDestroyed) return@post
                when {
                    response.isSuccess -> {
                        changed = true
                        setResult(Activity.RESULT_OK)
                        ContentCache.clearAll(applicationContext)
                        showMessage(successMessage)
                        loadPicks(showSpinner = false)
                    }
                    response.status == HttpURLConnection.HTTP_CONFLICT -> {
                        showMessage(getString(R.string.admin_home_news_conflict))
                        loadPicks(showSpinner = false)
                    }
                    response.status == HttpURLConnection.HTTP_UNAUTHORIZED ->
                        showSessionExpired()
                    response.status == HttpURLConnection.HTTP_FORBIDDEN ->
                        showMessage(getString(R.string.admin_error_forbidden))
                    response.status == HttpURLConnection.HTTP_NOT_FOUND ->
                        showMessage(getString(R.string.admin_error_not_found))
                    response.status == 0 ->
                        showMessage(getString(R.string.admin_error_network))
                    else -> showMessage(
                        response.errorMessage
                            ?: getString(R.string.admin_home_news_load_failed)
                    )
                }
            }
        }
    }

    private fun setLoading(loading: Boolean) {
        binding.progressAdminHomeNews.visibility = if (loading) View.VISIBLE else View.GONE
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

    override fun finish() {
        if (changed) setResult(Activity.RESULT_OK)
        super.finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        mainHandler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
    }
}
