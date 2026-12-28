package com.arcana.brain.app.screens

import com.idea.ink.text.sanitizeForTerminal
import com.idea.ink.ui.*
import com.jakewharton.mosaic.ui.Color
import com.jakewharton.mosaic.ui.TextStyle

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

/** A change of at most this many rows is shown whole; a longer one shows a few lines of each changed place until `e` unfolds it. */
internal const val DIFF_FOLDED_ROWS = 12

/** The most runs of removed or added lines a folded change shows, and the changed rows they share. */
private const val FOLDED_RUNS = 8
private const val FOLDED_CHANGED_ROWS = 18

private const val GAP = "⋯"

/**
 * A long change cut down so that every place is seen, not only the first: each run of removed or added lines gets its share of the rows, with the line before
 * it, and `⋯` stands for what was left out. File names of a patch are kept.
 */
internal fun foldRows(rows: List<DiffRow>): List<DiffRow> {
    if (rows.size <= DIFF_FOLDED_ROWS) return rows
    val runs = ArrayList<IntRange>()
    var i = 0
    while (i < rows.size) {
        val kind = rows[i].kind
        var j = i
        if (kind == '+' || kind == '-') {
            while (j + 1 < rows.size && rows[j + 1].kind == kind) j++
            runs += i..j
        }
        i = j + 1
    }
    if (runs.isEmpty()) return rows.take(DIFF_FOLDED_ROWS)
    val shown = runs.take(FOLDED_RUNS)
    val each = (FOLDED_CHANGED_ROWS / shown.size).coerceAtLeast(2)
    val out = ArrayList<DiffRow>()
    var last = -1
    fun gap() { if (out.isNotEmpty() && !out.last().let { it.kind == 'h' && it.text.startsWith(GAP) }) out += DiffRow(null, 'h', GAP) }
    for (run in shown) {
        val lead = run.first - 1
        val withLead = lead > last && rows.getOrNull(lead)?.kind == ' '
        val from = if (withLead) lead else run.first
        if (from > last + 1) {
            gap()
            rows.subList(last + 1, from).lastOrNull { it.kind == 'h' && it.text != GAP }?.let { out += it }
        }
        if (withLead) out += rows[lead]
        val take = minOf(each, run.count())
        out += rows.subList(run.first, run.first + take)
        if (take < run.count()) out += DiffRow(null, 'h', "$GAP ${run.count() - take} more ${if (rows[run.first].kind == '-') "removed" else "added"}")
        last = run.last
    }
    return out
}

/** ` +3 −1`: how many lines were added and removed; empty when the diff was cut, as the counts would be wrong. */
internal fun diffCounts(diff: List<String>): String =
    if (diff.any { it.startsWith("…") }) "" else "+${diff.count { it.startsWith("+ ") }} −${diff.count { it.startsWith("- ") }}"

/** The rows of a change: removed lines on red, added lines on green, the lines around them dim. */
internal fun diffLines(diff: List<String>, width: Int, entry: Int, expand: Boolean, plain: Boolean): List<Line> {
    val rows = diffRows(diff)
    val shown = if (expand) rows else foldRows(rows)
    val digits = (rows.mapNotNull { it.number }.maxOrNull() ?: 0).toString().length
    // the bands start after the gutter and stop short of the right edge, so a change does not read as a message of its own
    val inner = (width - GUTTER - BAND_MARGIN).coerceAtLeast(10)
    val lines = shown.map { row ->
        if (row.kind == 'h') return@map resultLine(sanitizeForTerminal(row.text), Palette.Muted, width, entry, plain)
        val changed = row.kind == '+' || row.kind == '-'
        val number = "${row.number?.toString().orEmpty().padStart(digits)} "
        val sign = "${row.kind} "
        val body = sanitizeForTerminal(row.text.replace("\t", "    "))
        val room = (inner - number.length - sign.length).coerceAtLeast(0)
        val accent = when (row.kind) { '+' -> Palette.Green; '-' -> Palette.Red; else -> Palette.Muted }
        val band = when (row.kind) { '+' -> Palette.GreenBg; '-' -> Palette.RedBg; else -> Color.Unspecified }
        val runs = listOf(
            Run(gutter(plain), Palette.Dim),
            Run(number, accent, background = band),
            Run(sign, accent, background = band, style = TextStyle.Bold),
            Run(if (changed) body.take(room).padEnd(room) else body.take(room), if (changed) Palette.Text else Palette.Muted, background = band),
        )
        Line(runs.joinToString("") { it.text }, if (changed) Palette.Text else Palette.Muted, entry = entry, runs = runs)
    }
    val hidden = rows.count { it.kind != 'h' } - shown.count { it.kind != 'h' }
    if (hidden <= 0) return lines
    return lines + resultLine("… $hidden more lines (${if (plain) "Esc, e" else "Esc, then e"} unfolds)", Palette.Orange, width, entry, plain)
}

/** Columns of [gutter], and those left free after a band of a change. */
private const val GUTTER = 4
private const val BAND_MARGIN = 2

/** The line down the left of everything a tool gave back, so it reads as part of the call above and not as a message. */
private fun gutter(plain: Boolean) = if (plain) "  | " else "  │ "

/** One row of a tool's result, behind the gutter. */
internal fun resultLine(text: String, color: Color, width: Int, entry: Int, plain: Boolean, bold: Boolean = false): Line {
    val runs = listOf(Run(gutter(plain), Palette.Dim), Run(text.take((width - GUTTER).coerceAtLeast(0)), color, style = if (bold) TextStyle.Bold else TextStyle.Unspecified))
    return Line(runs.joinToString("") { it.text }, color, bold = bold, entry = entry, runs = runs)
}
