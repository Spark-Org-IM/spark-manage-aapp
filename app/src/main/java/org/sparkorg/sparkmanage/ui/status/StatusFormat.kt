package org.sparkorg.sparkmanage.ui.status

import java.util.Locale

/**
 * Presentation helpers shared by the status screens.
 *
 * The models keep raw longs / doubles on purpose (see KomariModels); every
 * human-readable conversion lives here so the list and detail screens format
 * values identically.
 */
internal object StatusFormat {

    private const val UNIT_B = "B"
    private const val UNIT_KB = "KB"
    private const val UNIT_MB = "MB"
    private const val UNIT_GB = "GB"
    private const val UNIT_TB = "TB"

    private const val KIB = 1024.0

    /**
     * Formats a byte count with a binary unit, e.g. "1.92 GB".
     *
     * Two decimals for values under 10, one decimal above, and a plain integer
     * for bytes — matching how the Komari web UI renders its cards.
     */
    fun bytes(value: Long): String = bytes(value.toDouble())

    /** Formats a byte-per-second rate with a binary unit, e.g. "1.2 KB/s". */
    fun rate(bytesPerSecond: Double): String = bytes(bytesPerSecond) + "/s"

    /** Formats an uptime given in seconds as "12d 3h 45m". */
    fun uptime(seconds: Long): String {
        if (seconds <= 0L) return "-"
        val days = seconds / 86_400
        val hours = seconds % 86_400 / 3_600
        val minutes = seconds % 3_600 / 60
        val parts = ArrayList<String>(3)
        if (days > 0) parts += "${days}d"
        if (hours > 0) parts += "${hours}h"
        parts += "${minutes}m"
        return parts.joinToString(" ")
    }

    /** Formats a ratio (0..1) as a percentage with one decimal, e.g. "42.7%". */
    fun percent(fraction: Double): String =
        String.format(Locale.US, "%.1f%%", fraction * 100.0)

    /** Formats a 0..100 percentage with one decimal, e.g. "42.7%". */
    fun percent100(percent: Double): String =
        String.format(Locale.US, "%.1f%%", percent)

    /** Computes `used / total` as a 0..1 fraction, guarding against a zero total. */
    fun ratio(used: Long, total: Long): Double =
        if (total <= 0L) 0.0 else (used.toDouble() / total.toDouble()).coerceIn(0.0, 1.0)

    /** Formats a byte count with a binary unit. */
    private fun bytes(value: Double): String {
        if (value < KIB) {
            return "${value.toLong()} $UNIT_B"
        }
        var scaled = value
        val units = arrayOf(UNIT_KB, UNIT_MB, UNIT_GB, UNIT_TB)
        var index = -1
        while (scaled >= KIB && index < units.lastIndex) {
            scaled /= KIB
            index++
        }
        val pattern = if (scaled < 10.0) "%.2f %s" else "%.1f %s"
        return String.format(Locale.US, pattern, scaled, units[index])
    }
}