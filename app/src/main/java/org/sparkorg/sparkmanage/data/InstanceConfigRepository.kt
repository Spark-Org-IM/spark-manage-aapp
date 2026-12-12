package org.sparkorg.sparkmanage.data

import android.content.Context
import android.content.SharedPreferences
import java.net.URI

/**
 * The four configurable instance addresses plus their auto-sync fallbacks.
 *
 * Defaults:
 *  - sync source: the GitHub Pages services.json (required, never blank)
 *  - main business server: blank = auto from the sync source
 *  - status server: blank = auto from the sync source's STATUS, else the
 *    built-in default
 *  - forum server: blank = auto from the sync source's FORUM, else the
 *    built-in default
 *
 * `autoMainUrl` / `autoStatusUrl` / `autoForumUrl` are the last successfully
 * synced values. They are persisted even while the corresponding input is
 * blank, so a broken sync source never leaves the app without a usable
 * address.
 */
internal object InstanceConfigRepository {

    private const val TAG = "InstanceConfig"

    private const val PREFS_NAME = "spark_instance_config"
    private const val KEY_SYNC_URL = "sync_url"
    private const val KEY_MAIN_OVERRIDE = "main_override"
    private const val KEY_STATUS_OVERRIDE = "status_override"
    private const val KEY_FORUM_OVERRIDE = "forum_override"
    private const val KEY_AUTO_MAIN = "auto_main"
    private const val KEY_AUTO_STATUS = "auto_status"
    private const val KEY_AUTO_FORUM = "auto_forum"
    private const val KEY_MIGRATED = "migrated_from_home_url"

    /** New static sync source; it carries HOME, FORUM and STATUS. */
    const val DEFAULT_SYNC_URL = "https://spark-org-im.github.io/api/services.json"

    /** Built-in main site used when no override and no synced value exist. */
    const val DEFAULT_MAIN_URL = SettingsRepository.DEFAULT_HOME_URL

    /** Built-in status server used when neither the override nor sync has one. */
    const val DEFAULT_STATUS_URL = "https://status.sparkorg.dpdns.org"

    /** Built-in forum server used when neither the override nor sync has one. */
    const val DEFAULT_FORUM_URL = "https://forum.sparkorg.dpdns.org"

    /**
     * Hosts retired when the service moved to the root domain.
     *
     * `new.sparkorg.dpdns.org` stopped answering on 2026-12-11. A device that
     * saved it as a MANUAL override would never run the sync (overrides skip
     * it), so every sign-in would go to a dead host forever.
     */
    private val RETIRED_HOSTS = mapOf(
        "new.sparkorg.dpdns.org" to "sparkorg.dpdns.org"
    )

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * Migrates the old single home URL:
     *  - `custom_home_url` becomes the main manual override;
     *  - `updated_home_url` becomes the cached auto main.
     * The old `domain.json` default is replaced by the new services.json.
     * Finally any saved retired host is rewritten (idempotent).
     */
    private fun migrateIfNeeded(context: Context) {
        val target = prefs(context)
        if (!target.getBoolean(KEY_MIGRATED, false)) {
            val old = context.applicationContext
                .getSharedPreferences("spark_settings", Context.MODE_PRIVATE)
            val custom = normalizeUrl(old.getString("custom_home_url", null))
            val synced = normalizeUrl(old.getString("updated_home_url", null))

            val editor = target.edit()
            if (custom != null) editor.putString(KEY_MAIN_OVERRIDE, custom)
            if (synced != null) editor.putString(KEY_AUTO_MAIN, synced)
            editor.putBoolean(KEY_MIGRATED, true)
            editor.apply()
        }
        retireLegacyHosts(target)
    }

    /** Rewrites every saved retired host in place; only writes when something changed. */
    private fun retireLegacyHosts(prefs: SharedPreferences) {
        val editor = prefs.edit()
        var changed = false
        for (key in listOf(KEY_MAIN_OVERRIDE, KEY_AUTO_MAIN, KEY_SYNC_URL)) {
            val raw = prefs.getString(key, null) ?: continue
            val fixed = withRetiredHost(raw) ?: continue
            if (fixed != raw) {
                editor.putString(key, fixed)
                changed = true
            }
        }
        if (changed) editor.apply()
    }

    /**
     * Returns [raw] with a retired host replaced, or null when the value is not
     * a URL. Scheme, port and path are preserved; a URL on a live host comes
     * back unchanged.
     */
    private fun withRetiredHost(raw: String): String? {
        val url = normalizeUrl(raw) ?: return null
        return try {
            val uri = URI(url)
            val replacement = RETIRED_HOSTS[uri.host?.lowercase()] ?: return url
            URI(
                uri.scheme,
                uri.userInfo,
                replacement,
                uri.port,
                uri.path,
                uri.query,
                uri.fragment
            ).toString().trimEnd('/')
        } catch (e: Exception) {
            url
        }
    }

    /** The sync endpoint, always a usable value. */
    fun syncUrl(context: Context): String {
        migrateIfNeeded(context)
        return normalizeUrl(prefs(context).getString(KEY_SYNC_URL, null))
            ?: DEFAULT_SYNC_URL
    }

    /** Persists a validated sync URL; returns false for an invalid/blank value. */
    fun setSyncUrl(context: Context, raw: String): Boolean {
        migrateIfNeeded(context)
        // A retired host is accepted and corrected instead of stored dead.
        val value = withRetiredHost(raw) ?: return false
        prefs(context).edit().putString(KEY_SYNC_URL, value).apply()
        return true
    }

    /** Manual main override, or null when the main server is auto. */
    fun mainOverride(context: Context): String? {
        migrateIfNeeded(context)
        return normalizeUrl(prefs(context).getString(KEY_MAIN_OVERRIDE, null))
    }

    /** Manual status override, or null when the status server is auto. */
    fun statusOverride(context: Context): String? {
        migrateIfNeeded(context)
        return normalizeUrl(prefs(context).getString(KEY_STATUS_OVERRIDE, null))
    }

    /** Manual forum override, or null when the forum server is auto. */
    fun forumOverride(context: Context): String? {
        migrateIfNeeded(context)
        return normalizeForumUrl(prefs(context).getString(KEY_FORUM_OVERRIDE, null))
    }

    /** Stores/clears the main manual override; blank clears it. */
    fun setMainOverride(context: Context, raw: String?): Boolean {
        migrateIfNeeded(context)
        val editor = prefs(context).edit()
        if (raw.isNullOrBlank()) {
            editor.remove(KEY_MAIN_OVERRIDE).apply()
            return true
        }
        // Correct a retired host on the way in, so the settings screen shows
        // the address that will actually be used.
        val value = withRetiredHost(raw) ?: return false
        editor.putString(KEY_MAIN_OVERRIDE, value).apply()
        return true
    }

    /** Stores/clears the status manual override; blank clears it. */
    fun setStatusOverride(context: Context, raw: String?): Boolean {
        migrateIfNeeded(context)
        val editor = prefs(context).edit()
        if (raw.isNullOrBlank()) {
            editor.remove(KEY_STATUS_OVERRIDE).apply()
            return true
        }
        val value = normalizeUrl(raw) ?: return false
        editor.putString(KEY_STATUS_OVERRIDE, value).apply()
        return true
    }

    /** Stores/clears the forum manual override; blank clears it. */
    fun setForumOverride(context: Context, raw: String?): Boolean {
        migrateIfNeeded(context)
        val editor = prefs(context).edit()
        if (raw.isNullOrBlank()) {
            editor.remove(KEY_FORUM_OVERRIDE).apply()
            return true
        }
        val value = normalizeForumUrl(raw) ?: return false
        editor.putString(KEY_FORUM_OVERRIDE, value).apply()
        return true
    }

    /** Last successfully synced main address, or null. */
    fun autoMain(context: Context): String? {
        migrateIfNeeded(context)
        return normalizeUrl(prefs(context).getString(KEY_AUTO_MAIN, null))
    }

    /** Last successfully synced status address, or null. */
    fun autoStatus(context: Context): String? {
        migrateIfNeeded(context)
        return normalizeUrl(prefs(context).getString(KEY_AUTO_STATUS, null))
    }

    /** Last successfully synced forum address, or null. */
    fun autoForum(context: Context): String? {
        migrateIfNeeded(context)
        return normalizeForumUrl(prefs(context).getString(KEY_AUTO_FORUM, null))
    }

    fun setAutoMain(context: Context, raw: String?) {
        migrateIfNeeded(context)
        val editor = prefs(context).edit()
        val value = normalizeUrl(raw)
        if (value == null) editor.remove(KEY_AUTO_MAIN) else editor.putString(KEY_AUTO_MAIN, value)
        editor.apply()
    }

    fun setAutoStatus(context: Context, raw: String?) {
        migrateIfNeeded(context)
        val editor = prefs(context).edit()
        val value = normalizeUrl(raw)
        if (value == null) editor.remove(KEY_AUTO_STATUS) else editor.putString(KEY_AUTO_STATUS, value)
        editor.apply()
    }

    fun setAutoForum(context: Context, raw: String?) {
        migrateIfNeeded(context)
        val editor = prefs(context).edit()
        val value = normalizeForumUrl(raw)
        if (value == null) editor.remove(KEY_AUTO_FORUM) else editor.putString(KEY_AUTO_FORUM, value)
        editor.apply()
    }

    /** Effective main business URL: manual override, synced value, default. */
    fun effectiveMain(context: Context): String =
        mainOverride(context) ?: autoMain(context) ?: DEFAULT_MAIN_URL

    /** Effective status URL: manual override, synced value, default. */
    fun effectiveStatus(context: Context): String =
        statusOverride(context) ?: autoStatus(context) ?: DEFAULT_STATUS_URL

    /** Effective forum URL: manual override, synced value, default. */
    fun effectiveForum(context: Context): String =
        forumOverride(context) ?: autoForum(context) ?: DEFAULT_FORUM_URL

    /**
     * Normalizes a user-entered URL or a bare domain from the sync source.
     *
     * Returns null for blank/invalid values. A bare domain gets `https://`;
     * trailing slash is removed.
     */
    fun normalizeUrl(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val withScheme = when {
            trimmed.startsWith("http://", ignoreCase = true) -> trimmed
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            else -> "https://$trimmed"
        }
        return try {
            val uri = URI(withScheme)
            if (uri.host.isNullOrBlank()) null else withScheme.trimEnd('/')
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Forum root URL.
     *
     * Accepts either the forum root (`https://forum.example.com`) or the API
     * root (`https://forum.example.com/api`); the latter is normalized back to
     * the root because [ForumApi] appends `/api` itself.
     */
    fun normalizeForumUrl(raw: String?): String? {
        val value = normalizeUrl(raw) ?: return null
        return if (value.endsWith("/api", ignoreCase = true)) {
            value.dropLast(4)
        } else {
            value
        }
    }
}
