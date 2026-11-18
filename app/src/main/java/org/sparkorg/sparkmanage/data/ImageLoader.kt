package org.sparkorg.sparkmanage.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Minimal asynchronous image loader.
 *
 * The project deliberately ships no image library, so this class covers the
 * single use case we need: load a remote image once, cache it in memory, and
 * hand it back on the main thread. A view tag guards against recycled views
 * showing a stale bitmap.
 */
object ImageLoader {

    private const val TAG = "ImageLoader"
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 10_000

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newFixedThreadPool(4)

    /** Roughly one eighth of the available heap, expressed in kilobytes. */
    private val cache = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 1024 / 8).toInt()
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    /**
     * Loads [url] into [view] on the main thread.
     *
     * Any previous request for the same view is cancelled by overwriting its
     * tag, so fast scrolling never shows the wrong picture. When
     * [placeholderResId] is supplied it is shown immediately and remains if the
     * download fails (used by the drawer avatar).
     */
    fun load(view: ImageView, url: String, placeholderResId: Int? = null) {
        val token = AtomicInteger()
        view.tag = token
        if (placeholderResId != null) {
            view.setImageResource(placeholderResId)
        } else {
            view.setImageDrawable(null)
        }

        val cached = synchronized(cache) { cache.get(url) }
        if (cached != null) {
            view.setImageBitmap(cached)
            return
        }

        executor.execute {
            val bitmap = download(url)
            if (bitmap == null) {
                AppLog.w(TAG, "Failed to load image $url")
                return@execute
            }
            synchronized(cache) { cache.put(url, bitmap) }
            mainHandler.post {
                // Skip if the view was recycled for another URL in the meantime.
                if (view.tag === token) view.setImageBitmap(bitmap)
            }
        }
    }

    /** Cancels any pending result for [view] without clearing the current bitmap. */
    fun cancel(view: ImageView) {
        view.tag = AtomicInteger()
    }

    private fun download(url: String): Bitmap? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "image/*")
            }
            if (connection.responseCode != HttpURLConnection.HTTP_OK) return null
            connection.inputStream.use { BitmapFactory.decodeStream(it) }
        } catch (e: Exception) {
            AppLog.w(TAG, "Error fetching $url", e)
            null
        } finally {
            connection?.disconnect()
        }
    }
}