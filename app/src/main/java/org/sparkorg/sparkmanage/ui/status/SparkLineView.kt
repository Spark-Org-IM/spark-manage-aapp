package org.sparkorg.sparkmanage.ui.status

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View

/**
 * A dependency-free line chart for one or more metric series.
 *
 * Chosen over MPAndroidChart to avoid pulling a charting library into a small
 * app: the status screen only needs plain polylines, a grid and a filled area
 * under the first series. Everything is drawn in [onDraw] from the current
 * [Series] list, so there is no allocation-heavy data binding layer.
 *
 * The view auto-scales the Y axis to the union of all series (with a small
 * headroom) and always starts at zero, which is what makes CPU / load curves
 * readable at a glance.
 */
class SparkLineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    /** One plotted line: its values (oldest first) and its color. */
    data class Series(
        val values: List<Float>,
        val color: Int,
        /** When true the area under the line is filled with a translucent tint. */
        val filled: Boolean = false
    )

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(0.5f)
        color = GRID_COLOR
    }

    private val path = Path()

    private var seriesList: List<Series> = emptyList()

    /** Fixed upper bound; when null the axis grows with the data. */
    private var fixedMax: Float? = null

    /** Labels drawn along the Y axis (right side), top to bottom. */
    private var axisLabels: List<String> = emptyList()

    init {
        // Keep a little breathing room so a line touching the max is not clipped.
        setWillNotDraw(false)
    }

    /**
     * Replaces the plotted data.
     *
     * @param series the lines to draw, oldest value first
     * @param fixedMax optional fixed Y maximum (e.g. 100 for CPU percent)
     * @param axisLabels optional right-hand labels, aligned to the top edge first
     */
    fun setData(series: List<Series>, fixedMax: Float? = null, axisLabels: List<String> = emptyList()) {
        this.seriesList = series
        this.fixedMax = fixedMax
        this.axisLabels = axisLabels
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val width = width.toFloat()
        val height = height.toFloat()
        if (width <= 0f || height <= 0f) return

        drawGrid(canvas, width, height)

        val visible = seriesList.filter { it.values.size >= 2 }
        if (visible.isEmpty()) return

        val maxValue = fixedMax ?: computeMax(visible)
        if (maxValue <= 0f) return

        val usableHeight = height - dp(BOTTOM_PADDING_DP)
        val stepX = width / (maxPointsIn(visible) - 1).coerceAtLeast(1)

        for (series in visible) {
            drawSeries(canvas, series, width, usableHeight, maxValue, stepX)
        }
    }

    /** Draws the horizontal grid lines with their labels. */
    private fun drawGrid(canvas: Canvas, width: Float, height: Float) {
        val rows = GRID_ROWS
        val usableHeight = height - dp(BOTTOM_PADDING_DP)
        for (row in 0..rows) {
            val y = usableHeight * row / rows
            canvas.drawLine(0f, y, width, y, gridPaint)
        }
        if (axisLabels.isEmpty()) return
        val labelPaint = linePaint
        canvas.save()
        val yStep = usableHeight / rows
        for ((index, label) in axisLabels.take(rows + 1).withIndex()) {
            canvas.drawText(label, width - dp(2f), yStep * index + dp(10f), labelPaint)
        }
        canvas.restore()
    }

    /** Draws one polyline (and optionally its area fill). */
    private fun drawSeries(
        canvas: Canvas,
        series: Series,
        width: Float,
        usableHeight: Float,
        maxValue: Float,
        stepX: Float
    ) {
        path.reset()
        val points = series.values
        for ((index, value) in points.withIndex()) {
            val x = index * stepX
            val y = usableHeight - (value / maxValue).coerceIn(0f, 1f) * usableHeight
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }

        if (series.filled) {
            // Close the path down to the baseline to create the filled area.
            path.lineTo((points.size - 1) * stepX, usableHeight)
            path.lineTo(0f, usableHeight)
            path.close()
            fillPaint.color = withAlpha(series.color, FILL_ALPHA)
            canvas.drawPath(path, fillPaint)

            // Rebuild the open path so the stroke does not follow the baseline.
            path.reset()
            for ((index, value) in points.withIndex()) {
                val x = index * stepX
                val y = usableHeight - (value / maxValue).coerceIn(0f, 1f) * usableHeight
                if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
        }

        linePaint.color = series.color
        canvas.drawPath(path, linePaint)
    }

    /** Returns the largest value across [series], rounded up to a nice step. */
    private fun computeMax(series: List<Series>): Float {
        var max = 0f
        for (s in series) {
            for (value in s.values) {
                if (value > max) max = value
            }
        }
        if (max <= 0f) return 0f
        // Add 10% headroom so the peak never touches the top border.
        return max * 1.1f
    }

    /** Longest series length, used to keep every line aligned to the right edge. */
    private fun maxPointsIn(series: List<Series>): Int =
        series.maxOfOrNull { it.values.size } ?: 0

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    private companion object {
        const val GRID_ROWS = 2
        const val BOTTOM_PADDING_DP = 4f
        const val FILL_ALPHA = 48
        const val GRID_COLOR = 0x22000000
    }
}