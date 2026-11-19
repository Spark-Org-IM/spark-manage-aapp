package org.sparkorg.sparkmanage.util

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Keeps the status bar un-tinted and the content clear of the system bars.
 *
 * Android 11+ (including the edge-to-edge enforcement on Android 15+): the
 * app draws behind the bars and [root] paints the bar area with its own
 * background. Its original padding is preserved and the bar/cutout/IME insets
 * are added on top.
 *
 * Older releases keep the normal resizable window, where the IME insets are
 * not exposed; the status bar is painted with the app surface instead, so it
 * never picks up the platform's accent color.
 */
fun Activity.applyEdgeToEdge(root: View) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // Transparent on every release that still honours the call; Android 15
        // forces transparent bars anyway.
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.TRANSPARENT
        installInsets(root)
    } else {
        @Suppress("DEPRECATION")
        window.statusBarColor = surfaceColor()
    }

    val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
        Configuration.UI_MODE_NIGHT_YES
    WindowInsetsControllerCompat(window, root).isAppearanceLightStatusBars = !night
}

private fun Activity.installInsets(root: View) {
    val initialLeft = root.paddingLeft
    val initialTop = root.paddingTop
    val initialRight = root.paddingRight
    val initialBottom = root.paddingBottom

    ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
        val bars = insets.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
        )
        val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
        view.setPadding(
            initialLeft + bars.left,
            initialTop + bars.top,
            initialRight + bars.right,
            initialBottom + maxOf(bars.bottom, ime.bottom)
        )
        insets
    }
    ViewCompat.requestApplyInsets(root)
}

private fun Activity.surfaceColor(): Int {
    val typed = obtainStyledAttributes(
        intArrayOf(com.google.android.material.R.attr.colorSurface)
    )
    return try {
        typed.getColor(0, Color.TRANSPARENT)
    } finally {
        typed.recycle()
    }
}
