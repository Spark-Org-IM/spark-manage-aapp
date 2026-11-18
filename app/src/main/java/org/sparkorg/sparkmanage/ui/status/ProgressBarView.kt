package org.sparkorg.sparkmanage.ui.status

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * A minimal horizontal usage bar: a rounded track with a rounded fill.
 *
 * Used for memory / swap / disk usage, where the exact byte counts are shown as
 * text next to the bar and only the proportion needs to be visual. Kept
 * dependency-free and drawn directly in [onDraw] rather than using a
 * `ProgressBar`, because the default widget cannot be tinted per-instance on
 * API 21 without a `ProgressTintList` compatibility dance.
 */
class ProgressBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = TRACK_COLOR
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = DEFAULT_FILL_COLOR
    }

    private val bounds = RectF()

    /** Fill ratio in 0..1. */
    private var ratio: Float = 0f

    /** Sets the filled proportion; values outside 0..1 are clamped. */
    fun setRatio(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        if (clamped == ratio) return
        ratio = clamped
        invalidate()
    }

    /** Overrides the fill color, e.g. to flag a nearly full disk in red. */
    fun setFillColor(color: Int) {
        if (color == fillPaint.color) return
        fillPaint.color = color
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // The height is intrinsic (a thin bar); the width follows the parent.
        val height = resolveSize(dp(DEFAULT_HEIGHT_DP).toInt() + paddingTop + paddingBottom, heightMeasureSpec)
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = paddingLeft.toFloat()
        val top = paddingTop.toFloat()
        val right = width - paddingRight.toFloat()
        val bottom = height - paddingBottom.toFloat()
        if (right <= left || bottom <= top) return

        val radius = (bottom - top) / 2f
        bounds.set(left, top, right, bottom)
        canvas.drawRoundRect(bounds, radius, radius, trackPaint)

        val filledRight = left + (right - left) * ratio
        if (filledRight <= left) return
        bounds.set(left, top, filledRight, bottom)
        // Use the bar height as the corner radius so a near-empty bar still
        // renders as a circle cap instead of a distorted sliver.
        canvas.drawRoundRect(bounds, radius, radius, fillPaint)
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    private companion object {
        const val DEFAULT_HEIGHT_DP = 6f
        const val TRACK_COLOR = 0x1F000000
        const val DEFAULT_FILL_COLOR = 0xFF3F7BF6.toInt()
    }
}
