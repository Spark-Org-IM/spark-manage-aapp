package org.sparkorg.sparkmanage.data

import android.content.Context

/**
 * Compatibility facade for the old single home-URL API.
 *
 * The real configuration now lives in [InstanceConfigRepository]; this object
 * keeps existing callers (site API, account backend, home FAB, and the current
 * settings screen until the new instance page replaces it) working while the
 * migration is in progress.
 */
object HomeUrlRepository {

    /** The effective main business URL. */
    fun getHomeUrl(context: Context): String =
        InstanceConfigRepository.effectiveMain(context)

    /** True when the main server has a manual override. */
    fun hasCustomHomeUrl(context: Context): Boolean =
        InstanceConfigRepository.mainOverride(context) != null

    /** True when a synced auto main address is cached. */
    fun hasUpdatedHomeUrl(context: Context): Boolean =
        InstanceConfigRepository.autoMain(context) != null

    /** Stores a manual main address; returns the effective main URL. */
    fun setCustomHomeUrl(context: Context, url: String): String {
        InstanceConfigRepository.setMainOverride(context, url)
        return InstanceConfigRepository.effectiveMain(context)
    }

    /** Removes the manual main address so auto sync applies again. */
    fun clearCustomHomeUrl(context: Context) {
        InstanceConfigRepository.setMainOverride(context, null)
    }

    /**
     * Startup sync: skipped when the main address is a manual override.
     * Returns the effective main URL on success, or null when skipped/failed.
     */
    fun syncHomeUrl(context: Context): String? {
        if (hasCustomHomeUrl(context)) return null
        return refreshHomeUrl(context)
    }

    /**
     * Forces a sync (used by the old settings button until the new page is
     * wired). Returns the effective main URL.
     */
    fun refreshHomeUrl(context: Context): String? {
        val outcome = InstanceSyncService.sync(context)
        return if (outcome.success) {
            InstanceConfigRepository.effectiveMain(context)
        } else {
            null
        }
    }
}
