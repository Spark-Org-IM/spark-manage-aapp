package org.sparkorg.sparkmanage

import android.app.Application
import org.sparkorg.sparkmanage.data.AppLog
import org.sparkorg.sparkmanage.data.InstanceSyncService
import org.sparkorg.sparkmanage.data.ThemeColorManager
import java.util.concurrent.Executors

/**
 * Application entry point.
 *
 * Registers the optional wallpaper-derived color palette for every activity,
 * then resolves the main and forum addresses once at startup so the first
 * screen uses the same effective values as the settings page. The sync is a
 * network call, so it runs on a single background thread; failures are
 * non-fatal and the cached/default addresses stay in use.
 */
class SparkApplication : Application() {

    private val startupExecutor = Executors.newSingleThreadExecutor()

    override fun onCreate() {
        super.onCreate()

        // No-op below Android 12; below that the built-in theme is used.
        ThemeColorManager.install(this)

        startupExecutor.execute {
            try {
                InstanceSyncService.sync(applicationContext)
            } catch (e: Exception) {
                AppLog.w(TAG, "Instance address sync failed", e)
            }
        }
    }

    private companion object {
        const val TAG = "SparkApplication"
    }
}
