package org.sparkorg.sparkmanage.util

import android.widget.EditText

/**
 * Formatting actions for the Markdown toolbar.
 *
 * Plain-text admin fields (notice body, news description, …) accept Markdown
 * syntax; the toolbar only wraps the current selection in the markers the
 * site's Markdown renderer understands. Markers toggle, so pressing B on
 * already-bold text removes them again.
 */
internal object MarkdownEditor {

    enum class Action { BOLD, ITALIC, LINK, HEADING, BULLET, NUMBERED, QUOTE, CODE }

    fun apply(edit: EditText, action: Action) {
        when (action) {
            Action.BOLD -> toggleWrap(edit, "**")
            Action.ITALIC -> toggleWrap(edit, "*")
            Action.LINK -> insertLink(edit)
            Action.HEADING -> toggleLinePrefix(edit, "## ", Regex("^#{1,6} "))
            Action.BULLET -> toggleLinePrefix(edit, "- ", Regex("^[-*+] "))
            Action.NUMBERED -> toggleNumbered(edit)
            Action.QUOTE -> toggleLinePrefix(edit, "> ", Regex("^> ?"))
            Action.CODE -> insertCode(edit)
        }
        edit.requestFocus()
    }

    /* ── inline ────────────────────────────────────────────────────────── */

    private fun selection(edit: EditText): IntRange {
        val a = edit.selectionStart
        val b = edit.selectionEnd
        val start = minOf(a, b).coerceIn(0, edit.length())
        val end = maxOf(a, b).coerceIn(0, edit.length())
        return start..end
    }

    private fun toggleWrap(edit: EditText, marker: String) {
        val range = selection(edit)
        val start = range.first
        val end = range.last
        val text = edit.text
        val selected = text.subSequence(start, end).toString()
        val before = start >= marker.length &&
            text.subSequence(start - marker.length, start).toString() == marker
        val after = end + marker.length <= text.length &&
            text.subSequence(end, end + marker.length).toString() == marker

        if (before && after) {
            text.replace(start - marker.length, end + marker.length, selected)
            val innerStart = start - marker.length
            edit.setSelection(innerStart, innerStart + selected.length)
            return
        }
        val replacement = marker + selected + marker
        text.replace(start, end, replacement)
        val innerStart = start + marker.length
        edit.setSelection(innerStart, innerStart + selected.length)
    }

    private fun insertLink(edit: EditText) {
        val range = selection(edit)
        val start = range.first
        val end = range.last
        val text = edit.text
        val selected = text.subSequence(start, end).toString()
        val label = selected.ifEmpty { "text" }
        val url = "https://"
        val replacement = "[$label]($url)"
        text.replace(start, end, replacement)
        val urlStart = start + 1 + label.length + 2
        edit.setSelection(urlStart, urlStart + url.length)
    }

    private fun insertCode(edit: EditText) {
        val range = selection(edit)
        val start = range.first
        val end = range.last
        val text = edit.text
        val selected = text.subSequence(start, end).toString()
        if (selected.isNotEmpty() && '\n' !in selected) {
            val replacement = "`$selected`"
            text.replace(start, end, replacement)
            edit.setSelection(start + 1, start + 1 + selected.length)
            return
        }
        // Fenced block for multi-line or empty selections.
        val prefix = if (start > 0 && text[start - 1] != '\n') "\n" else ""
        val suffix = if (end < text.length && text[end] != '\n') "\n" else ""
        val body = selected.trimEnd('\n')
        val replacement = "$prefix```\n$body\n```$suffix"
        text.replace(start, end, replacement)
        val bodyStart = start + prefix.length + 4
        edit.setSelection(bodyStart, bodyStart + body.length)
    }

    /* ── line prefixes ─────────────────────────────────────────────────── */

    private fun lineBounds(text: CharSequence, range: IntRange): Pair<Int, Int> {
        var from = range.first
        while (from > 0 && text[from - 1] != '\n') from--
        // A selection ending right after a newline does not include the next
        // line; selecting exactly one empty line still gets its own prefix.
        val endIndex = if (range.last > range.first && range.last - 1 < text.length &&
            text[range.last - 1] == '\n'
        ) {
            range.last - 1
        } else {
            range.last
        }
        var to = endIndex
        while (to < text.length && text[to] != '\n') to++
        return from to to
    }

    private fun toggleLinePrefix(edit: EditText, prefix: String, existing: Regex) {
        val range = selection(edit)
        val text = edit.text
        val (from, to) = lineBounds(text, range)
        val block = text.subSequence(from, to).toString()
        val lines = block.split('\n')
        val nonBlank = lines.filter { it.isNotBlank() }
        val allPrefixed = nonBlank.isNotEmpty() && nonBlank.all { existing.containsMatchIn(it) }
        val updated = lines.joinToString("\n") { line ->
            when {
                allPrefixed -> line.replace(existing, "")
                existing.containsMatchIn(line) -> line
                else -> prefix + line
            }
        }
        text.replace(from, to, updated)
        edit.setSelection(from, (from + updated.length).coerceAtMost(edit.length()))
    }

    private fun toggleNumbered(edit: EditText) {
        val range = selection(edit)
        val text = edit.text
        val (from, to) = lineBounds(text, range)
        val block = text.subSequence(from, to).toString()
        val lines = block.split('\n')
        val nonBlank = lines.filter { it.isNotBlank() }
        val numbered = Regex("^\\d+\\. ")
        val allNumbered = nonBlank.isNotEmpty() && nonBlank.all { numbered.containsMatchIn(it) }
        var number = 1
        val updated = lines.joinToString("\n") { line ->
            when {
                allNumbered -> line.replace(numbered, "")
                numbered.containsMatchIn(line) -> line
                line.isBlank() -> line
                else -> "${number++}. $line"
            }
        }
        text.replace(from, to, updated)
        edit.setSelection(from, (from + updated.length).coerceAtMost(edit.length()))
    }
}
