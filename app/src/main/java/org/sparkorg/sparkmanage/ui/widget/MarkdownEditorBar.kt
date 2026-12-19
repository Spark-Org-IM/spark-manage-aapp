package org.sparkorg.sparkmanage.ui.widget

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import com.google.android.material.button.MaterialButton
import org.sparkorg.sparkmanage.R
import org.sparkorg.sparkmanage.util.MarkdownEditor

/**
 * Horizontal Markdown formatting bar for a multiline admin input.
 *
 * The buttons are created from [MarkdownEditor.Action] so every field shares
 * the same glyphs and toggle behaviour. Attach the target field with
 * [attach]; buttons never steal focus from the text being edited.
 */
class MarkdownEditorBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : HorizontalScrollView(context, attrs) {

    private val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = android.view.Gravity.CENTER_VERTICAL
        setPadding(dp(4), dp(4), dp(4), dp(4))
    }

    private var target: EditText? = null

    init {
        isHorizontalScrollBarEnabled = false
        fillViewport = false
        background = context.getDrawable(R.drawable.bg_editor_bar)
        addView(row)
        val specs = listOf(
            Triple(MarkdownEditor.Action.BOLD, R.string.admin_md_glyph_bold, R.string.admin_md_bold),
            Triple(MarkdownEditor.Action.ITALIC, R.string.admin_md_glyph_italic, R.string.admin_md_italic),
            Triple(MarkdownEditor.Action.HEADING, R.string.admin_md_glyph_heading, R.string.admin_md_heading),
            Triple(MarkdownEditor.Action.BULLET, R.string.admin_md_glyph_bullet, R.string.admin_md_bullet),
            Triple(MarkdownEditor.Action.NUMBERED, R.string.admin_md_glyph_numbered, R.string.admin_md_numbered),
            Triple(MarkdownEditor.Action.QUOTE, R.string.admin_md_glyph_quote, R.string.admin_md_quote),
            Triple(MarkdownEditor.Action.CODE, R.string.admin_md_glyph_code, R.string.admin_md_code),
            Triple(MarkdownEditor.Action.LINK, R.string.admin_md_link, R.string.admin_md_link)
        )
        for ((action, glyphRes, descRes) in specs) {
            val button = LayoutInflater.from(context)
                .inflate(R.layout.view_md_tool_button, row, false) as MaterialButton
            button.text = context.getString(glyphRes)
            button.contentDescription = context.getString(descRes)
            if (action == MarkdownEditor.Action.BOLD) button.setTypeface(button.typeface, android.graphics.Typeface.BOLD)
            if (action == MarkdownEditor.Action.ITALIC) button.setTypeface(button.typeface, android.graphics.Typeface.ITALIC)
            button.setOnClickListener {
                val edit = target ?: return@setOnClickListener
                MarkdownEditor.apply(edit, action)
            }
            row.addView(button)
        }
    }

    /** Wires the toolbar to [edit]; call after inflating the screen. */
    fun attach(edit: EditText) {
        target = edit
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
