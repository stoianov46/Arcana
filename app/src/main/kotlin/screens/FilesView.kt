package com.arcana.brain.app.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.arcana.brain.core.ChangeJournal
import com.arcana.brain.core.GitIgnore
import com.arcana.brain.core.WorkFiles
import com.idea.ink.input.Key
import com.idea.ink.text.sanitizeForTerminal
import com.idea.ink.ui.*
import com.jakewharton.mosaic.ui.Color
import com.jakewharton.mosaic.ui.TextStyle
import java.nio.file.Files
import java.nio.file.Path

/** What a key asked of the Chat that the view cannot do itself; [Used] when the view did it all. */
internal enum class FilesKey { Used, Close, Attach, OpenOutside }

/**
 * The Files view of Chat (proposal 0030): the tree of the Working folder beside one file, with what this chat changed in it. A viewer: nothing here writes.
 * The tree has the keyboard first; `Enter` moves it into the file.
 */
internal class FilesState {
    /** What is shown of the file under the cursor. */
    class Shown(val path: Path, val content: WorkFiles.Content, val before: String?, val diff: List<String>, val changed: Boolean) {
        val rows: List<DiffRow> = diffRows(diff)
        /** The numbers (from 1) of the lines this chat added. */
        val added: Set<Int> = rows.filter { it.kind == '+' }.mapNotNull { it.number }.toSet()
    }

    var root: Path? = null
        private set
    var selected: Path? = null
        private set
    var inFile = false
        private set
    var diffOnly = false
        private set
    var entries: List<WorkFiles.Entry> = emptyList()
        private set
    var changes: Map<Path, List<ChangeJournal.Change>> = emptyMap()
        private set
    private val open = HashSet<Path>()
    private var ignore = GitIgnore.NONE
    private var top = 0
    private var scroll = 0
    private var side = 0
    private var shown: Shown? = null

    /** Lines of the file that fit, set by the drawing: what PgUp and PgDn move by. */
    var page = 10

    /** Bumped by everything that changes what is drawn. */
    private var revision by mutableIntStateOf(0)

    /** Shows [folder]; the first time, the cursor starts on the file this chat changed last. */
    fun show(folder: Path, journal: List<ChangeJournal.Change>) {
        val base = folder.toAbsolutePath().normalize()
        val fresh = base != root
        if (fresh) {
            root = base; selected = null; open.clear(); inFile = false; diffOnly = false; top = 0
        }
        reload(journal)
        if (!fresh) return
        val last = changes.entries.lastOrNull { Files.isRegularFile(it.key) }?.key ?: return
        var dir = last.parent
        while (dir != null && dir != base) { open.add(dir); dir = dir.parent }
        rebuild()
        select(last)
    }

    /** Reads the folder and the file again: after a change by the model, or `r`. */
    fun reload(journal: List<ChangeJournal.Change>) {
        val base = root ?: return
        ignore = GitIgnore.forFolder(base)
        changes = WorkFiles.changed(base, journal)
        shown = null
        rebuild()
        revision++
    }

    private fun rebuild() {
        val base = root ?: return
        entries = WorkFiles.tree(base, open, ignore, changes.keys)
        if (entries.none { it.path == selected }) select(entries.firstOrNull()?.path)
    }

    private fun select(path: Path?) {
        selected = path
        shown = null
        side = 0
        scroll = 0
        // a changed file opens at its first change
        current()?.added?.minOrNull()?.let { scroll = (it - 3).coerceAtLeast(0) }
    }

    /** The file under the cursor, read once; null on a folder. */
    fun current(): Shown? {
        val path = selected ?: return null
        if (entries.any { it.path == path && it.dir }) return null
        shown?.takeIf { it.path == path }?.let { return it }
        val content = WorkFiles.read(path)
        val mine = changes[path].orEmpty()
        val before = if (mine.isEmpty()) null else WorkFiles.before(path, mine)
        val diff = if (before == null || content.note != null) emptyList() else WorkFiles.diff(before, content.lines)
        return Shown(path, content, before, diff, mine.isNotEmpty()).also { shown = it }
    }

    private fun length(s: Shown) = if (diffOnly) s.rows.size else s.content.lines.size

    private fun scrollBy(delta: Int) {
        val s = current() ?: return
        scroll = (scroll + delta).coerceIn(0, (length(s) - page).coerceAtLeast(0))
    }

    private fun move(delta: Int) {
        val at = entries.indexOfFirst { it.path == selected }
        if (entries.isNotEmpty()) select(entries[(at + delta).coerceIn(0, entries.size - 1)].path)
    }

    private fun nextChange() {
        val s = current() ?: return
        if (diffOnly) return
        val starts = s.added.filter { it - 1 !in s.added }.sorted()
        val next = starts.firstOrNull { it - 3 > scroll } ?: starts.firstOrNull() ?: return
        scroll = (next - 3).coerceAtLeast(0)
    }

    /** Null when the key is not the view's: screen numbers and pane keys go on. */
    fun handle(key: Key): FilesKey? {
        val entry = entries.firstOrNull { it.path == selected }
        val used = when {
            key == Key.Tab -> return FilesKey.Close
            key == Key.Escape -> if (inFile) { inFile = false; true } else return FilesKey.Close
            key == Key.Up -> { if (inFile) scrollBy(-1) else move(-1); true }
            key == Key.Down -> { if (inFile) scrollBy(1) else move(1); true }
            key == Key.PageUp -> { if (inFile) scrollBy(-page) else move(-page); true }
            key == Key.PageDown -> { if (inFile) scrollBy(page) else move(page); true }
            key == Key.Left && inFile -> { if (side == 0) inFile = false else side = (side - SIDE_STEP).coerceAtLeast(0); true }
            key == Key.Right && inFile -> { side += SIDE_STEP; true }
            key == Key.Left -> {
                if (entry != null && entry.dir && entry.path in open) { open.remove(entry.path); rebuild() }
                else selected?.parent?.takeIf { it != root }?.let { select(it) }
                true
            }
            (key == Key.Enter || key == Key.Right) && !inFile && entry != null -> {
                if (!entry.dir) inFile = true
                else { if (entry.path !in open) open.add(entry.path) else if (key == Key.Enter) open.remove(entry.path); rebuild() }
                true
            }
            key.char == 'd' -> { diffOnly = !diffOnly; scroll = 0; if (!diffOnly) select(selected); true }
            key.char == 'n' -> { nextChange(); true }
            key.char == 'a' -> return if (current() != null) FilesKey.Attach else FilesKey.Used
            key.char == 'o' -> return if (current() != null) FilesKey.OpenOutside else FilesKey.Used
            else -> false
        }
        if (used) revision++
        return if (used) FilesKey.Used else null
    }

    /** `Files · folder · 2 changed`: the title of the frame. */
    fun title(): String {
        val count = changes.keys.count { Files.isRegularFile(it) }
        return "Files · ${root?.fileName ?: ""}" + if (count > 0) " · $count changed" else ""
    }

    fun actions(): List<ActionItem> = listOf(
        if (inFile) ActionItem("↑↓", "Scroll") else ActionItem("↑↓", "Move"),
        if (inFile) ActionItem("←→", "Sideways") else ActionItem("Enter", "Open", accent = Palette.Cta),
        ActionItem("d", if (diffOnly) "Whole file" else "Changes only"),
        ActionItem("n", "Next change"),
        ActionItem("a", "Attach"),
        ActionItem("o", "Open in editor"),
    ) + (if (inFile) listOf(ActionItem("Esc", "Tree")) else emptyList()) + ActionItem("Tab", "Chat")

    /** Exactly [rows] lines of [width] columns: the tree, a rule and the file. */
    fun lines(rows: Int, width: Int, plain: Boolean): List<MdLine> {
        @Suppress("UNUSED_VARIABLE") val redraw = revision
        val treeWidth = (width * 3 / 10).coerceIn(14, 40)
        val fileWidth = (width - treeWidth - 2).coerceAtLeast(10)
        page = (rows - 2).coerceAtLeast(1)
        val at = entries.indexOfFirst { it.path == selected }.coerceAtLeast(0)
        top = followScroll(top, at, rows, entries.size)
        val file = fileLines(rows, fileWidth, plain)
        val rule = if (plain) "| " else "│ "
        return (0 until rows).map { i ->
            MdLine(treeRuns(entries.getOrNull(top + i), treeWidth, plain) + Run(rule, Palette.Dim) + file.getOrElse(i) { emptyList() })
        }
    }

    private fun treeRuns(e: WorkFiles.Entry?, width: Int, plain: Boolean): List<Run> {
        if (e == null) return listOf(Run(" ".repeat(width), Palette.Text))
        val isOpen = e.dir && e.path in open
        val changed = if (e.dir) changes.keys.any { it.startsWith(e.path) } else e.path in changes
        val mark = when {
            e.dir -> if (isOpen) { if (plain) "v " else "▾ " } else { if (plain) "> " else "▸ " }
            changed -> if (plain) "* " else "● "
            else -> "  "
        }
        val name = sanitizeForTerminal(e.name) + if (e.dir && changed && !isOpen) { if (plain) " *" else " ●" } else ""
        val background = when {
            e.path != selected -> Color.Unspecified
            inFile -> Palette.SurfaceHigh
            else -> Palette.Selected
        }
        val color = when { changed -> Palette.Cta; e.dir -> Palette.Accent; else -> Palette.Text }
        return listOf(Run(fit("  ".repeat(e.depth) + mark + name, width), color, background))
    }

    /** The right side: the path and the counts, a blank row, then the file. */
    private fun fileLines(rows: Int, width: Int, plain: Boolean): List<List<Run>> {
        val base = root ?: return emptyList()
        val s = current()
        if (s == null) {
            val text = if (entries.isEmpty()) "This folder has no files to show." else "A folder: Enter opens or closes it."
            return listOf(listOf(Run(text.take(width), Palette.Muted)))
        }
        val name = sanitizeForTerminal(base.relativize(s.path).toString())
        val info = when {
            !s.changed -> ""
            s.before == null -> "changed, earlier text not kept"
            else -> diffCounts(s.diff).ifEmpty { "changed" }
        }
        val room = (width - info.length - 1).coerceAtLeast(5)
        // a long path keeps its end, which names the file
        val path = if (name.length > room) "…" + name.takeLast(room - 1) else name
        val header = listOf(Run(path.padEnd(room + 1), Palette.Text, style = TextStyle.Bold), Run(info, Palette.Cta))
        val out = ArrayList<List<Run>>()
        out += header
        out += emptyList<Run>()
        val note = s.content.note ?: if (diffOnly && s.rows.isEmpty()) {
            if (s.changed && s.before == null) "The text before the change was not kept." else "This chat did not change this file."
        } else null
        if (note != null) {
            out += listOf(Run(note.take(width), Palette.Muted))
            return out
        }
        val body = (rows - 2).coerceAtLeast(1)
        scroll = scroll.coerceIn(0, (length(s) - body).coerceAtLeast(0))
        val digits = s.content.lines.size.toString().length.coerceAtLeast(3)
        val code = Highlighters.code(s.path.fileName.toString().substringAfterLast('.', ""))
        fun row(number: Int?, kind: Char, text: String): List<Run> {
            val line = sanitizeForTerminal(text.replace("\t", "    "))
            val sign = "${if (kind == ' ') ' ' else kind} "
            val gutter = (number?.toString().orEmpty()).padStart(digits) + " "
            val textWidth = (width - gutter.length - sign.length).coerceAtLeast(1)
            val accent = when (kind) { '+' -> Palette.Green; '-' -> Palette.Red; else -> Palette.Dim }
            val band = when (kind) { '+' -> Palette.GreenBg; '-' -> Palette.RedBg; else -> Color.Unspecified }
            val runs = editorLine(line, code.runs(line), null, null, side, textWidth).map { Run(it.text, it.color, band, it.style) }
            val rest = textWidth - runs.sumOf { it.text.length }
            return listOf(Run(gutter, accent, band), Run(sign, accent, band, TextStyle.Bold)) + runs + Run(" ".repeat(rest.coerceAtLeast(0)), accent, band)
        }
        if (diffOnly) s.rows.drop(scroll).take(body).forEach { out += if (it.kind == 'h') listOf(Run(sanitizeForTerminal(it.text).take(width), Palette.Muted)) else row(it.number, it.kind, it.text) }
        else s.content.lines.drop(scroll).take(body).forEachIndexed { i, text ->
            val number = scroll + i + 1
            out += row(number, if (number in s.added) '+' else ' ', text)
        }
        return out
    }

    private companion object { const val SIDE_STEP = 8 }
}

@Composable
internal fun FilesBody(state: FilesState, rows: Int, width: Int, plain: Boolean) {
    StyledLines(state.lines(rows, width, plain))
}
