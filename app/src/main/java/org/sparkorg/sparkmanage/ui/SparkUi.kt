package org.sparkorg.sparkmanage.ui

import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.R as MaterialR
import com.google.android.material.card.MaterialCardView
import org.sparkorg.sparkmanage.R

/**
 * Shared view styling for screens whose fields are built in code (the
 * data-driven i18n editor, settings blocks, permission lists, dialogs).
 *
 * XML screens use the matching `Widget.Spark.*` / `TextAppearance.Spark.*`
 * resources; this object applies the same values programmatically so both
 * kinds of screen look identical.
 */
internal object SparkUi {

    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    fun attrColor(context: Context, attr: Int): Int {
        val value = TypedValue()
        context.theme.resolveAttribute(attr, value, true)
        return if (value.resourceId != 0) ContextCompat.getColor(context, value.resourceId) else value.data
    }

    /** Creates a rounded input matching `Widget.Spark.Input`. */
    fun input(
        context: Context,
        multiline: Boolean = false,
        numeric: Boolean = false
    ): EditText = EditText(context).apply {
        styleInput(context, this, multiline, numeric)
    }

    fun styleInput(
        context: Context,
        edit: EditText,
        multiline: Boolean = false,
        numeric: Boolean = false
    ) {
        edit.setBackgroundResource(R.drawable.bg_spark_input)
        edit.setTextAppearance(R.style.TextAppearance_Spark_Body)
        edit.setTextColor(attrColor(context, MaterialR.attr.colorOnSurface))
        edit.setHintTextColor(attrColor(context, MaterialR.attr.colorOnSurfaceVariant))
        edit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        edit.minHeight = context.resources.getDimensionPixelSize(R.dimen.touch_target)
        edit.setPadding(
            dp(context, 16),
            dp(context, 12),
            dp(context, 16),
            dp(context, 12)
        )
        edit.gravity = if (multiline) Gravity.TOP or Gravity.START else Gravity.START or Gravity.CENTER_VERTICAL
        if (multiline) {
            edit.minLines = 3
            edit.maxLines = 12
            edit.inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        } else if (numeric) {
            edit.inputType = android.text.InputType.TYPE_CLASS_NUMBER
            edit.maxLines = 1
        } else {
            edit.inputType = android.text.InputType.TYPE_CLASS_TEXT
            edit.maxLines = 1
        }
    }

    fun sectionLabel(context: Context, text: CharSequence): TextView = TextView(context).apply {
        this.text = text
        setTextAppearance(R.style.TextAppearance_Spark_SectionLabel)
    }

    fun cardTitle(context: Context, text: CharSequence): TextView = TextView(context).apply {
        this.text = text
        setTextAppearance(R.style.TextAppearance_Spark_CardTitle)
    }

    fun bodyStrong(context: Context, text: CharSequence): TextView = TextView(context).apply {
        this.text = text
        setTextAppearance(R.style.TextAppearance_Spark_BodyStrong)
    }

    fun fieldLabel(context: Context, text: CharSequence): TextView = TextView(context).apply {
        this.text = text
        setTextAppearance(R.style.TextAppearance_Spark_Label)
    }

    /** Medium-weight form label previously hardcoded as 15sp bold. */
    fun formLabel(context: Context, text: CharSequence): TextView = TextView(context).apply {
        this.text = text
        setTextAppearance(R.style.TextAppearance_Spark_CardTitle)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTypeface(typeface, Typeface.BOLD)
    }

    fun body(context: Context, text: CharSequence): TextView = TextView(context).apply {
        this.text = text
        setTextAppearance(R.style.TextAppearance_Spark_Body)
    }

    fun meta(context: Context, text: CharSequence): TextView = TextView(context).apply {
        this.text = text
        setTextAppearance(R.style.TextAppearance_Spark_Meta)
    }

    fun card(context: Context): MaterialCardView = MaterialCardView(context).apply {
        radius = context.resources.getDimension(R.dimen.card_corner_radius)
        cardElevation = 0f
        strokeWidth = dp(context, 1)
        strokeColor = attrColor(context, MaterialR.attr.colorOutlineVariant)
        setCardBackgroundColor(attrColor(context, MaterialR.attr.colorSurfaceContainerLow))
        setContentPadding(
            dp(context, 16),
            dp(context, 12),
            dp(context, 16),
            dp(context, 12)
        )
    }

    /** Creates a rounded spinner matching `Widget.Spark.Spinner`. */
    fun spinner(context: Context): Spinner = Spinner(context).apply {
        background = context.getDrawable(R.drawable.bg_spark_input)
        minimumHeight = context.resources.getDimensionPixelSize(R.dimen.touch_target)
        setPadding(dp(context, 16), dp(context, 8), dp(context, 16), dp(context, 8))
    }

    fun formParams(context: Context, topMarginDp: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = dp(context, topMarginDp)
        }

    /** Inflates one of the shared Material button styles from code. */
    fun button(context: Context, style: ButtonStyle = ButtonStyle.FILLED): MaterialButton {
        val layout = when (style) {
            ButtonStyle.FILLED -> R.layout.view_spark_button
            ButtonStyle.OUTLINED -> R.layout.view_spark_button_outlined
            ButtonStyle.TEXT -> R.layout.view_spark_button_text
        }
        return LayoutInflater.from(context).inflate(layout, null, false) as MaterialButton
    }

    enum class ButtonStyle { FILLED, OUTLINED, TEXT }
}
