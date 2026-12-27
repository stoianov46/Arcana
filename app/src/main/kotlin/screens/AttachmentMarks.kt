package com.arcana.brain.app.screens

import com.idea.ink.theme.*
import com.idea.ink.ui.*
import com.jakewharton.mosaic.ui.Color

/**
 * The kinds of attachment that can be pointed at from a message text, as `[Image 2]`: the word in the placeholder and the mark drawn for it. A new kind of
 * attachment is one more line here; the text the model gets is never changed, only what the screen shows.
 */
internal enum class MarkKind(val word: String, val glyph: String) {
    Picture("Image", "▣"),
    File("File", "❐"),
}

private val PLACEHOLDER = Regex("\\[(${MarkKind.entries.joinToString("|") { it.word }}) (\\d+)]")
private val MARK = Regex(MarkKind.entries.joinToString("|") { "\\[(?:${it.glyph}\u00A0)?${it.word}\u00A0\\d+]" })

/** The mark of attachment [n] of [kind]: `[▣ Image 2]`, as typed with the kind's symbol (none in plain words). Its spaces do not break, so it is never split over two rows. */
internal fun attachmentMark(kind: MarkKind, n: Int, plain: Boolean): String = "[${if (plain) "" else "${kind.glyph}\u00A0"}${kind.word}\u00A0$n]"

/** [text] with every placeholder drawn as its mark. */
internal fun markPlaceholders(text: String, plain: Boolean): String =
    PLACEHOLDER.replace(text) { m -> attachmentMark(MarkKind.entries.first { it.word == m.groupValues[1] }, m.groupValues[2].toInt(), plain) }

/** The numbers [text] gives the attachments of [kind], in the order they were attached; empty unless there is one for each of the [count] attachments. */
internal fun attachmentNumbers(text: String, kind: MarkKind, count: Int): List<Int> =
    PLACEHOLDER.findAll(text).filter { it.groupValues[1] == kind.word }.map { it.groupValues[2].toInt() }.distinct().sorted().toList()
        .takeIf { it.size == count }.orEmpty()

/** A drawn row split so that its marks stand out in [mark]; null when it has none. */
internal fun markedRuns(row: String, text: Color, mark: Color): List<Run>? {
    val found = MARK.findAll(row).toList()
    if (found.isEmpty()) return null
    val runs = ArrayList<Run>()
    var at = 0
    for (m in found) {
        if (m.range.first > at) runs += Run(row.substring(at, m.range.first), text)
        runs += Run(m.value, mark, style = com.jakewharton.mosaic.ui.TextStyle.Bold)
        at = m.range.last + 1
    }
    if (at < row.length) runs += Run(row.substring(at), text)
    return runs
}
