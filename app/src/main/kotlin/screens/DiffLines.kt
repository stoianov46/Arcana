package com.arcana.brain.app.screens

import com.idea.ink.colors.ColorSupport
import com.idea.ink.text.sanitizeForTerminal
import com.idea.ink.ui.*
import com.jakewharton.mosaic.ui.Color

/** One row of a change as drawn: the line's number in the file ([number]; null when it is not known), its kind (`+`, `-`, a space, or `h` for a heading) and its text. */
internal data class DiffRow(val number: Int?, val kind: Char, val text: String)

private val HUNK = Regex("@@ -(\\d+),\\d+ \\+(\\d+),\\d+ @@")

/**
 * [diff] (the lines of [com.arcana.brain.core.Diff]) with line numbers: a removed line is numbered as in the old file, the others as in the new one. Lines of a
 * preview that has no hunk headers (a new file) carry no number; other lines (a file name, "… more lines") are headings.
 */
internal fun diffRows(diff: List<String>): List<DiffRow> {
    var old = 0
    var new = 0
    var numbered = false
    val rows = ArrayList<DiffRow>()
    for (line in diff) {
        val hunk = HUNK.matchEntire(line)
        if (hunk != null) {
            // a gap between two changes of one file
            if (numbered) rows += DiffRow(null, 'h', "⋯")
            old = hunk.groupValues[1].toInt()
            new = hunk.groupValues[2].toInt()
            numbered = true
            continue
        }
        val kind = line.firstOrNull()
        if (line.length < 2 || line[1] != ' ' || (kind != '+' && kind != '-' && kind != ' ')) {
            rows += DiffRow(null, 'h', line)
            numbered = false
            continue
        }
        val number = if (!numbered) null else if (kind == '-') old else new
        if (kind != '+') old++
        if (kind != '-') new++
        rows += DiffRow(number, kind, line.substring(2))
    }
    return rows
}

/** How many rows of a change are shown until `e` unfolds it. */
internal const val DIFF_FOLDED_ROWS = 10

/** ` +3 −1`: how many lines were added and removed; empty when the diff was cut, as the counts would be wrong. */
internal fun diffCounts(diff: List<String>): String =
    if (diff.any { it.startsWith("…") }) "" else "+${diff.count { it.startsWith("+ ") }} −${diff.count { it.startsWith("- ") }}"

/** The rows of a change: removed lines on red, added lines on green, the lines around them dim. */
internal fun diffLines(diff: List<String>, width: Int, entry: Int, expand: Boolean, plain: Boolean): List<Line> {
    val rows = diffRows(diff)
    val shown = if (expand || rows.size <= DIFF_FOLDED_ROWS) rows else rows.take(DIFF_FOLDED_ROWS)
    val digits = (rows.mapNotNull { it.number }.maxOrNull() ?: 0).toString().length
    fun tint(light: Int, dark: Int): Color = (if (Palette.light) light else dark).toMosaic(ColorSupport.truecolor)
    val lines = shown.map { row ->
        val text = if (row.kind == 'h') "    ${sanitizeForTerminal(row.text)}"
            else "    ${row.number?.toString().orEmpty().padStart(digits)} ${row.kind} ${sanitizeForTerminal(row.text.replace("\t", "    "))}"
        val fill = when (row.kind) { '+' -> tint(0xCCF0D0, 0x17402A); '-' -> tint(0xFFD7D5, 0x4D1F24); else -> Color.Unspecified }
        Line(text.take(width), if (row.kind == ' ' || row.kind == 'h') Palette.Muted else Palette.Text, entry = entry, fill = fill)
    }
    if (shown.size == rows.size) return lines
    return lines + Line("    … ${rows.size - shown.size} more lines (${if (plain) "Esc, e" else "Esc, then e"} unfolds)".take(width), Palette.Orange, entry = entry)
}
