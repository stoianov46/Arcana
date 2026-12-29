package com.arcana.brain.app.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.arcana.brain.core.ChangeJournal
import com.arcana.brain.core.GitIgnore
import com.arcana.brain.core.WorkFiles
import com.idea.ink.colors.mix
import com.idea.ink.input.Key
import com.idea.ink.text.sanitizeForTerminal
import com.idea.ink.theme.InkColors
import com.idea.ink.ui.*
import com.jakewharton.mosaic.ui.Color
import com.jakewharton.mosaic.ui.TextStyle
import java.nio.file.Files
import java.nio.file.Path

/** What a key asked of the Chat that the view cannot do itself; [Used] when the view did it all. */
internal enum class FilesKey { Used, Close, Attach, OpenOutside }

/**
 * The Files view of Chat (proposal 0030): the tree of the Working folder beside one file, with git's state and what this chat changed. A viewer: nothing here writes.
 * The tree has the keyboard first; `Enter` moves it into the file, and only `Esc` brings it back.
 */
internal class FilesState {
    /**
     * What is shown of the file under the cursor. [before] is what the Changes view compares with: the last commit in a repository ([committed]),
     * else the text before this chat's first change.
     */
    class Shown(val path: Path, val content: WorkFiles.Content, val before: String?, val diff: List<String>, val committed: Boolean, val changed: Boolean) {
        val rows: List<DiffRow> = diffRows(diff)
    }

    var root: Path? = null
        private set
    var selected: Path? = null
        private set
    var inFile = false
        private set
    /** The Changes view of a file instead of its code. */
    var changesView = false
        private set
    /** Which files the tree lists. */
    enum class Filter(val word: String) { All("all"), Changed("changed"), New("new") }

    var filter = Filter.All
        private set
    /** The folders closed by hand while the tree is filtered: there every folder starts open. */
    private val closed = HashSet<Path>()

    /** Folders that hold only one folder share its row. */
    var compact = true
        private set
    var git: WorkFiles.GitState? = null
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
            root = base; selected = null; open.clear(); inFile = false; changesView = false; top = 0; filter = Filter.All; closed.clear()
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
        git = WorkFiles.git(base)
        shown = null
        rebuild()
        revision++
    }

    private fun rebuild() {
        val base = root ?: return
        val marked = git?.files.orEmpty()
        val only = matching()
        val opened = if (only == null) open else only.flatMapTo(HashSet()) { foldersAbove(it) }.apply { removeAll(closed) }
        entries = WorkFiles.tree(base, opened, ignore, changes.keys + marked.keys, marked.filterValues { it.mark == WorkFiles.GitMark.Deleted }.keys, compact, only)
        if (entries.none { it.path == selected }) {
            // a folder that joined a row is found in that row
            val joined = selected?.let { old -> entries.firstOrNull { it.dir && it.path.startsWith(old) } }
            select((joined ?: entries.firstOrNull())?.path)
        }
    }

    /** The files the filter keeps, null for all of them: git's list in a repository, else what this chat changed or made. */
    private fun matching(): Set<Path>? {
        if (filter == Filter.All) return null
        val new = setOf(WorkFiles.GitMark.Added, WorkFiles.GitMark.Untracked)
        val repo = git
        return when {
            repo != null -> repo.files.filterValues { filter == Filter.Changed || it.mark in new }.keys
            filter == Filter.Changed -> changes.keys
            else -> changes.filterValues { it.first().kind == ChangeJournal.Kind.Created }.keys
        }
    }

    /** The folders between the root and [path]. */
    private fun foldersAbove(path: Path): List<Path> = generateSequence(path.parent) { it.parent }.takeWhile { it != root && it.startsWith(root) }.toList()

    private fun isOpen(folder: Path) = if (filter == Filter.All) folder in open else folder !in closed

    private fun setOpen(folder: Path, value: Boolean) {
        if (filter == Filter.All) { if (value) open.add(folder) else open.remove(folder) }
        else if (value) closed.remove(folder) else closed.add(folder)
    }

    private fun nextFilter() {
        filter = Filter.entries[(filter.ordinal + 1) % Filter.entries.size]
        closed.clear()
        // back with all the files, the one you were on stays in sight
        if (filter == Filter.All) selected?.let { open.addAll(foldersAbove(it)) }
        val before = selected
        rebuild()
        // on a filtered list the cursor goes to a file, not to the folder above it
        if (filter != Filter.All && entries.none { it.path == before && !it.dir }) select(entries.firstOrNull { !it.dir }?.path)
    }

    private fun toggleCompact() {
        compact = !compact
        // the folders that were inside a shared row are open ones once they have rows of their own
        if (!compact) open.toList().forEach { folder ->
            var dir = folder.parent
            while (dir != null && dir != root) { open.add(dir); dir = dir.parent }
        }
        rebuild()
    }

    /** The row of the closest folder above [path] that has one. */
    private fun above(path: Path): Path? = generateSequence(path.parent) { it.parent }.takeWhile { it != root }.firstOrNull { dir -> entries.any { it.path == dir } }

    private fun select(path: Path?) {
        selected = path
        shown = null
        side = 0
        scroll = 0
    }

    /** The file under the cursor, read once; null on a folder. */
    fun current(): Shown? {
        val path = selected ?: return null
        if (entries.any { it.path == path && it.dir }) return null
        shown?.takeIf { it.path == path }?.let { return it }
        val repo = git
        val marked = repo?.files?.get(path)
        val gone = marked?.mark == WorkFiles.GitMark.Deleted
        val content = if (gone) WorkFiles.Content(emptyList()) else WorkFiles.read(path)
        val mine = changes[path].orEmpty()
        var before: String? = null
        var committed = false
        if (repo != null) {
            // a file git does not list is clean, or ignored: only the clean one is in the last commit
            val rel = if (marked != null) marked.base else repo.prefix + (root?.relativize(path)?.joinToString("/") ?: "")
            before = if (marked != null && rel == null) "" else rel?.let { WorkFiles.committed(repo, it) }
            committed = before != null || marked != null
        }
        if (!committed && mine.isNotEmpty()) before = WorkFiles.before(path, mine)
        val diff = if (before == null || content.note != null) emptyList() else WorkFiles.diff(before, content.lines)
        return Shown(path, content, before, diff, committed, mine.isNotEmpty()).also { shown = it }
    }

    private fun length(s: Shown) = if (changesView) s.rows.size else s.content.lines.size

    private fun scrollBy(delta: Int) {
        val s = current() ?: return
        scroll = (scroll + delta).coerceIn(0, (length(s) - page).coerceAtLeast(0))
    }

    private fun move(delta: Int) {
        val at = entries.indexOfFirst { it.path == selected }
        if (entries.isNotEmpty()) select(entries[(at + delta).coerceIn(0, entries.size - 1)].path)
    }

    /** In the Changes view, down to the next block of changed lines, then round to the first. */
    private fun nextChange() {
        val s = current() ?: return
        if (!changesView) return
        fun changed(i: Int) = s.rows.getOrNull(i)?.kind.let { it == '+' || it == '-' }
        val starts = s.rows.indices.filter { changed(it) && !changed(it - 1) }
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
            key == Key.Left && inFile -> { side = (side - SIDE_STEP).coerceAtLeast(0); true }
            key == Key.Right && inFile -> { side += SIDE_STEP; true }
            key == Key.Left -> {
                if (entry != null && entry.dir && isOpen(entry.path)) { setOpen(entry.path, false); rebuild() }
                else selected?.let { above(it) }?.let { select(it) }
                true
            }
            (key == Key.Enter || key == Key.Right) && !inFile && entry != null -> {
                if (!entry.dir) inFile = true
                else { if (!isOpen(entry.path)) setOpen(entry.path, true) else if (key == Key.Enter) setOpen(entry.path, false); rebuild() }
                true
            }
            key == Key.Enter && inFile -> true
            key.char == 'd' -> { changesView = !changesView; scroll = 0; side = 0; true }
            key.char == 'n' -> { nextChange(); true }
            key.char == 'c' -> { toggleCompact(); true }
            key.char == 'f' && !inFile -> { nextFilter(); true }
            // a deleted file has nothing to send or open
            key.char == 'a' -> return if (current() != null && selected?.let { Files.exists(it) } == true) FilesKey.Attach else FilesKey.Used
            key.char == 'o' -> return if (current() != null && selected?.let { Files.exists(it) } == true) FilesKey.OpenOutside else FilesKey.Used
            else -> false
        }
        if (used) revision++
        return if (used) FilesKey.Used else null
    }

    /** `Files · folder · branch · 2 changed`: the title of the frame. */
    fun title(): String {
        // the title is drawn outside the view: reading this redraws it when a key changes it
        @Suppress("UNUSED_VARIABLE") val redraw = revision
        val count = git?.files?.size ?: changes.keys.count { Files.isRegularFile(it) }
        val branch = git?.branch.orEmpty()
        return "Files · ${root?.fileName ?: ""}" + (if (branch.isNotEmpty()) " · $branch" else "") + (if (count > 0) " · $count changed" else "") +
            if (filter != Filter.All) " · only ${filter.word}" else ""
    }

    /** A key and what it does, as one hint of the view. There is no key bar under it: that would cost the chat a row. */
    private fun hints(items: List<Pair<String, String>>): List<Run> = items.flatMapIndexed { i, (key, word) ->
        listOfNotNull(if (i > 0) Run("  ", Palette.Dim) else null, Run(key, Palette.Cta, style = TextStyle.Bold), Run(" $word", Palette.Muted))
    }

    /** The first [width] columns of [runs]. */
    private fun cut(runs: List<Run>, width: Int): List<Run> {
        var left = width
        return runs.mapNotNull { run ->
            val text = run.text.take(left.coerceAtLeast(0))
            left -= text.length
            if (text.isEmpty()) null else Run(text, run.color, run.background, run.style)
        }
    }

    /** The second row of the file: what **Changes** compares with, and the keys that work on the file. */
    private fun fileHints(s: Shown, width: Int): List<Run> {
        val keys = hints(listOfNotNull(
            if (inFile) "Esc" to "tree" else "Enter" to "open",
            if (changesView) "n" to "next" else null,
            "a" to "attach",
            "o" to "editor",
        ))
        val length = keys.sumOf { it.text.length }
        val since = if (changesView && s.before != null) { if (s.committed) "since the last commit" else "since this chat first changed it" } else ""
        // in a narrow view the keys stay and the words about the comparison go
        if (since.isEmpty() || since.length + 2 + length > width) return cut(keys, width)
        return listOf(Run(since + " ".repeat(width - since.length - length), Palette.Dim)) + keys
    }

    /** Exactly [rows] lines of [width] columns: the tree, a rule and the file. */
    fun lines(rows: Int, width: Int, plain: Boolean): List<MdLine> {
        @Suppress("UNUSED_VARIABLE") val redraw = revision
        val treeWidth = (width * 3 / 10).coerceIn(14, 40)
        val fileWidth = (width - treeWidth - 3).coerceAtLeast(10)
        page = (rows - 2).coerceAtLeast(1)
        val at = entries.indexOfFirst { it.path == selected }.coerceAtLeast(0)
        top = followScroll(top, at, rows - 1, entries.size)
        val keys = cut(hints(listOf("f" to filter.word, "c" to if (!compact) "compact" else if (plain) "compact *" else "compact ✓")), treeWidth)
        val treeHead = keys + Run(" ".repeat(treeWidth - keys.sumOf { it.text.length }), Palette.Text)
        // a file longer than its rows gets a scrollbar in the last column
        val long = current()?.let { it.content.note == null && length(it) > page } == true
        val file = fileLines(rows, if (long) fileWidth - 1 else fileWidth, plain).let { if (long) withBar(it, rows, fileWidth, plain) else it }
        // a column of air on both sides: the tree's rows are coloured up to their last column and would touch the line
        val rule = if (plain) " | " else " │ "
        val bands = bands()
        return (0 until rows).map { i ->
            val tree = if (i == 0) treeHead else treeRuns(entries.getOrNull(top + i - 1), treeWidth, plain, bands)
            MdLine(tree + Run(rule, Palette.Dim) + file.getOrElse(i) { emptyList() })
        }
    }

    /** The rows of the file with a scrollbar beside the text: the thumb is as tall as the share on screen and sits where the window is. */
    private fun withBar(file: List<List<Run>>, rows: Int, width: Int, plain: Boolean): List<List<Run>> {
        val total = current()?.let { length(it) } ?: return file
        val thumb = (page * page / total).coerceIn(1, page)
        val at = ((scroll.toLong() * (page - thumb) + (total - page) / 2) / (total - page)).toInt()
        return (0 until rows).map { i ->
            val row = file.getOrElse(i) { emptyList() }
            val body = i - 2
            if (body < 0) return@map row
            val gap = (width - 1 - row.sumOf { it.text.length }).coerceAtLeast(0)
            val on = body in at until at + thumb
            row + Run(" ".repeat(gap), Palette.Text) + Run(if (on) { if (plain) "#" else "█" } else { if (plain) "|" else "│" }, if (on) Palette.Muted else Palette.Dim)
        }
    }

    /** The background of a row for each git state: the theme's own green and red, and weaker mixes for the other two. */
    private fun bands(): Map<WorkFiles.GitMark, Color> {
        val ink = InkColors(Palette.spec)
        return mapOf(
            WorkFiles.GitMark.Modified to mix(ink.orange, ink.surface, 0.18).toMosaic(),
            WorkFiles.GitMark.Added to Palette.GreenBg,
            WorkFiles.GitMark.Untracked to mix(ink.green, ink.surface, 0.08).toMosaic(),
            WorkFiles.GitMark.Deleted to Palette.RedBg,
        )
    }

    private fun treeRuns(e: WorkFiles.Entry?, width: Int, plain: Boolean, bands: Map<WorkFiles.GitMark, Color>): List<Run> {
        if (e == null) return listOf(Run(" ".repeat(width), Palette.Text))
        val isOpen = e.dir && isOpen(e.path)
        val inside = if (e.dir) git?.files?.filterKeys { it.startsWith(e.path) }?.values?.map { it.mark }.orEmpty() else emptyList()
        // a folder takes the state its files share, else "changed"
        val state = if (e.dir) inside.distinct().let { if (it.isEmpty()) null else it.singleOrNull() ?: WorkFiles.GitMark.Modified } else git?.files?.get(e.path)?.mark
        val chat = if (e.dir) changes.keys.any { it.startsWith(e.path) } else e.path in changes
        val mark = when {
            e.dir -> if (isOpen) { if (plain) "v " else "▾ " } else { if (plain) "> " else "▸ " }
            state != null -> "${state.letter} "
            else -> "  "
        }
        val suffix = if (e.dir && state != null && !isOpen) " ${state.letter}" else ""
        val full = sanitizeForTerminal(e.name)
        // a shared row that is too long keeps its end, the folder you would open
        val room = (width - 2 - e.depth * 2 - mark.length - suffix.length).coerceAtLeast(2)
        val name = (if ('/' in full && full.length > room) "…" + full.takeLast(room - 1) else full) + suffix
        val background = when {
            e.path == selected -> if (inFile) Palette.SurfaceHigh else Palette.Selected
            else -> state?.let { bands[it] } ?: Color.Unspecified
        }
        val color = when (state) {
            WorkFiles.GitMark.Modified -> Palette.Orange
            WorkFiles.GitMark.Added, WorkFiles.GitMark.Untracked -> Palette.Green
            WorkFiles.GitMark.Deleted -> Palette.Red
            null -> if (e.dir) Palette.Accent else Palette.Text
        }
        val dot = if (!chat) "  " else if (plain) " *" else " ●"
        return listOf(Run(fit("  ".repeat(e.depth) + mark + name, width - 2), color, background), Run(dot, Palette.Cta, background))
    }

    /** The right side: the path and the two views, what is compared, then the file. */
    private fun fileLines(rows: Int, width: Int, plain: Boolean): List<List<Run>> {
        val base = root ?: return emptyList()
        val s = current()
        if (s == null) {
            val text = when {
                entries.isNotEmpty() -> "A folder: Enter opens or closes it."
                filter != Filter.All -> "No ${filter.word} files. f shows the next list."
                else -> "This folder has no files to show."
            }
            return listOf(listOf(Run(text.take(width), Palette.Muted)))
        }
        val name = sanitizeForTerminal(base.relativize(s.path).toString())
        val counts = if (s.diff.isEmpty()) "" else diffCounts(s.diff)
        fun tab(label: String, on: Boolean) = if (on) Run(if (plain) "[$label]" else " $label ", Palette.Ink, Palette.Accent, TextStyle.Bold) else Run(" $label ", Palette.Muted)
        val tabs = listOf(Run("d ", Palette.Cta, style = TextStyle.Bold), tab("Code", !changesView), tab("Changes", changesView))
        val right = tabs.sumOf { it.text.length } + if (counts.isEmpty()) 0 else counts.length + 1
        val room = (width - right - 1).coerceAtLeast(5)
        // a long path keeps its end, which names the file
        val path = if (name.length > room) "…" + name.takeLast(room - 1) else name
        val out = ArrayList<List<Run>>()
        out += listOf(Run(path.padEnd(room + 1), Palette.Text, style = TextStyle.Bold)) + tabs + if (counts.isEmpty()) emptyList() else listOf(Run(" $counts", Palette.Cta))
        out += fileHints(s, width)
        val note = s.content.note ?: when {
            !changesView -> if (git?.files?.get(s.path)?.mark == WorkFiles.GitMark.Deleted) "Deleted. Press d to see what was in it." else null
            s.rows.isNotEmpty() -> null
            s.committed -> "No changes since the last commit."
            !s.changed -> "This chat did not change this file."
            else -> "The text before the change was not kept."
        }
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
        if (changesView) s.rows.drop(scroll).take(body).forEach { out += if (it.kind == 'h') listOf(Run(sanitizeForTerminal(it.text).take(width), Palette.Muted)) else row(it.number, it.kind, it.text) }
        else s.content.lines.drop(scroll).take(body).forEachIndexed { i, text -> out += row(scroll + i + 1, ' ', text) }
        return out
    }

    private companion object { const val SIDE_STEP = 8 }
}

@Composable
internal fun FilesBody(state: FilesState, rows: Int, width: Int, plain: Boolean) {
    StyledLines(state.lines(rows, width, plain))
}
