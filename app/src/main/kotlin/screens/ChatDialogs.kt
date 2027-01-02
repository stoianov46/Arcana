package com.arcana.brain.app.screens

import com.arcana.brain.app.cancelOracul
import com.arcana.brain.app.clearGoal
import com.arcana.brain.app.compact
import com.arcana.brain.app.compare
import com.arcana.brain.app.deleteCurrent
import com.arcana.brain.app.history
import com.arcana.brain.app.offerMemory
import com.arcana.brain.app.open
import com.arcana.brain.app.revise
import com.arcana.brain.app.secondOpinion
import com.arcana.brain.app.startGoal
import com.arcana.brain.app.startNew
import com.arcana.brain.app.takeOver
import com.arcana.brain.core.effectiveContext
import com.arcana.brain.core.contextTokens
import com.arcana.brain.core.contextUsage
import com.arcana.brain.core.thinkOptions
import com.idea.ink.text.wrapRows
import com.idea.ink.text.sanitizeForTerminal
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.arcana.brain.app.AppContext
import com.arcana.brain.app.ChatSession
import com.arcana.brain.app.GenState
import com.arcana.brain.app.Generation
import com.arcana.brain.app.design.*
import com.idea.ink.ui.*
import com.idea.ink.theme.*
import com.idea.ink.input.Key
import com.idea.ink.ui.KeyHandler
import com.idea.ink.ui.TextFieldState
import com.idea.ink.ui.char
import com.arcana.brain.app.navigation.Command
import com.arcana.brain.app.navigation.Commands
import com.arcana.brain.app.navigation.FocusMode
import com.arcana.brain.app.navigation.Hints
import com.arcana.brain.app.navigation.LocalNavigator
import com.arcana.brain.app.navigation.Screen
import com.arcana.brain.core.ChatMessage
import com.arcana.brain.core.Compaction
import com.arcana.brain.core.OraculSteps
import com.arcana.brain.core.RetrievalMode
import com.arcana.brain.app.navigation.LibraryFilter
import com.arcana.brain.core.Artifacts
import com.arcana.brain.core.Events
import com.arcana.brain.core.Flow
import com.arcana.brain.core.MemoryAudit
import com.arcana.brain.core.Oracul
import com.jakewharton.mosaic.ui.Color
import com.idea.ink.chart.Chart
import com.jakewharton.mosaic.ui.TextStyle
import com.arcana.brain.core.ImageFiles
import com.arcana.brain.core.TextFiles
import com.arcana.brain.core.StoredChat
import com.arcana.brain.core.ToolCall
import com.arcana.brain.core.AppConfig
import com.arcana.brain.core.Skills
import com.arcana.brain.core.UsageStats
import com.arcana.brain.core.Vault
import com.arcana.brain.app.SystemOpen
import com.jakewharton.mosaic.ui.Row
import com.jakewharton.mosaic.ui.Box
import com.jakewharton.mosaic.layout.height
import com.jakewharton.mosaic.layout.fillMaxWidth
import com.jakewharton.mosaic.ui.RowScope
import com.jakewharton.mosaic.modifier.Modifier
import androidx.compose.runtime.CompositionLocalProvider
import java.nio.file.Path
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

// The Chat screen's dialogs, each a view of its own that takes only what it shows (proposal 0007, phase 8). Chat.kt keeps their state and keys.

@Composable
internal fun SaveDialog(saveTitle: TextFieldState, lastAnswerOnly: Boolean, messageCount: Int, outputFolder: String) {
        ScreenHeader("Save chat", "Write this conversation to your vault as a Markdown note")
        VGap()
        Panel("Save to vault") {
            TextInput("Note title", saveTitle, true)
            VGap()
            Row {
                Label("Save  ", color = Palette.Muted)
                Badge(if (lastAnswerOnly) "Last answer only" else "Whole chat · ${messageCount} messages")
                Label("   in  ${outputFolder.ifEmpty { "the vault root" }}", color = Palette.Muted)
            }
        }
        ActionBar(
            listOf(
                ActionItem("Enter", "Save note", saveTitle.text.isNotBlank()),
                ActionItem("Tab", if (lastAnswerOnly) "Save the whole chat" else "Save last answer only"),
                ActionItem("Ctrl+O", "Overwrite a note…"),
                ActionItem("Esc", "Cancel", accent = Palette.Cta),
            ),
            style = ActionStyle.Button,
        )
}

@Composable
internal fun LeaveDialog(title: String, unsaved: Int) {
        ScreenHeader("Chat", title)
        VGap()
        Panel("Leave this chat?", accent = Palette.Warn) {
            Warning("This conversation (${unsaved} new messages) is not saved to your vault as a note.")
            Hint("Chats are not being kept (Settings → Console → Keep chats), so it is gone once you leave.")
        }
        ActionBar(listOf(ActionItem("w", "Save to vault first"), ActionItem("Esc", "Leave chat", accent = Palette.Red), ActionItem("any other key", "Stay", accent = Palette.Cta)), style = ActionStyle.Button)
}

@Composable
internal fun ConfirmClearDialog(title: String, messageCount: Int) {
        ScreenHeader("Chat", title)
        VGap()
        Panel("Erase this chat?", accent = Palette.Red) {
            Warning("“${title}” (${messageCount} messages) is deleted from the history. /new keeps it and starts a fresh chat instead.")
        }
        ActionBar(listOf(ActionItem("y", "Erase chat", accent = Palette.Red), ActionItem("any other key", "Keep it", accent = Palette.Cta)), style = ActionStyle.Button)
}

@Composable
internal fun ContextPartView(part: com.arcana.brain.core.ContextPart?, output: OutputState) {
                        ScreenHeader("Context", part?.let { "${it.title} · ~${UsageStats.compact(it.tokens.toLong())} tokens · exactly as sent" } ?: "")
        VGap()
        // the view's scrollbar and a margin take four columns: wrapping to the full width would cut every long line
        val width = (LocalContentWidth.current - 4).coerceAtLeast(20)
        val lines = part?.text.orEmpty().let { sanitizeForTerminal(it) }.split('\n').flatMap { raw -> com.idea.ink.ui.wrapText(raw, width).ifEmpty { listOf("") } }
            .map { com.idea.ink.ui.Line(it, color = if (it.startsWith("── ")) Palette.Accent else Palette.Text, bold = it.startsWith("── ")) }
        ScrollView(lines, outputRows(fixed = 4), output)
}

@Composable
internal fun ArtifactsDialog(artifacts: List<com.arcana.brain.core.Artifact>, root: java.nio.file.Path?, selected: Int, plain: Boolean) {
        val list = Artifacts.entries(artifacts)
                        val openable = list.map { e -> root?.let { Artifacts.libraryNote(e.artifact, it) } != null }
        val sel = selected.coerceIn(0, (list.size - 1).coerceAtLeast(0))
        val rows = 12
        val first = (sel - rows + 1).coerceAtLeast(0)
        ScreenHeader("Chat", "Written or changed in this chat")
        VGap()
        Panel("${list.size} files and notes · newest first · ▤ opens in the Library", accent = Palette.Purple) {
            if (first > 0) Hint("… $first newer")
            list.drop(first).take(rows).forEachIndexed { j, e ->
                val i = first + j
                val a = e.artifact
                val mark = if (plain) (if (openable[i]) "[n]" else "[ ]") else if (openable[i]) "▤" else "❐"
                val num = if (i < 9) "${i + 1}" else " "
                val times = if (e.times > 1) "  ×${e.times}" else ""
                val color = if (a.action == "deleted") Palette.Red else if (openable[i]) Palette.Text else Palette.Muted
                Label("${if (i == sel) "›" else " "} $num $mark ${Artifacts.line(a)}$times", color = if (i == sel) Palette.Cta else color)
            }
            if (first + rows < list.size) Hint("… ${list.size - first - rows} older")
        }
        ActionBar(listOf(ActionItem("↑↓", "Choose"), ActionItem("Enter", "Open in the Library", openable.getOrNull(sel) == true, accent = Palette.Cta), ActionItem("1-9", "Open that one"), ActionItem("any other key", "Back")), style = ActionStyle.Button)
}

/** Which rows of a list of [count] fit in [space] rows with [selected] in view: the first one and how many. A longer list gives up two rows for its "more above" and "more below" lines. */
internal fun listWindow(count: Int, selected: Int, space: Int): Pair<Int, Int> {
    if (count <= space) return 0 to count
    val rows = (space - 2).coerceAtLeast(1)
    return (selected - rows + 1).coerceIn(0, count - rows) to rows
}

/** The lines under the chosen skill in `/skills`, as they take rows at [width]. */
private fun skillDetailRows(sk: com.arcana.brain.core.Skill, width: Int): Int {
    fun rows(text: String) = com.idea.ink.ui.wrapText(text, width).size.coerceAtLeast(1)
    return rows(sk.description) + rows(skillUse(sk)) + (if (sk.handles.isEmpty()) 0 else 1) + rows(skillFile(sk)) + sk.problems.sumOf { rows("⚠ $it") }
}

private fun skillUse(sk: com.arcana.brain.core.Skill) = "Use: /${sk.name}${if (sk.usage.isBlank()) "" else " " + sk.usage}"

private fun skillFile(sk: com.arcana.brain.core.Skill) = "File: ${sk.path} · ${sk.chars} chars${if (sk.files.size > 1) " · ${sk.files.size} files" else ""}"

/**
 * `/skills`: every skill found (the vault's skills folder, then your own), one row each with its version and what it does; the chosen one shows how to use it,
 * where it lives and what needs attention. Listed also while skills are off, so you can see what turning them on gives.
 * The list fills the height of the screen; the box under it is as high as its longest skill needs, so the list keeps its size while you move.
 */
@Composable
internal fun SkillsDialog(skills: List<com.arcana.brain.core.Skill>, folder: String, selected: Int, on: Boolean, tools: Boolean) {
        val sel = selected.coerceIn(0, (skills.size - 1).coerceAtLeast(0))
        val width = (LocalContentWidth.current - 8).coerceAtLeast(30)
        val actions = listOf(ActionItem("↑↓", "Choose"), ActionItem("Enter", "Use it", on && skills.isNotEmpty(), accent = Palette.Cta), ActionItem("o", "Open the note"), ActionItem("s", if (on) "Skills off" else "Skills on"), ActionItem("any other key", "Back"))
        val detail = skills.maxOfOrNull { skillDetailRows(it, width) } ?: 0
        // the header and its gap (3), the frame of each panel (2), and the buttons
        val space = (LocalContentHeight.current - 3 - 2 - (if (skills.isEmpty()) 0 else detail + 2) - actionBarRows(actions, ActionStyle.Button)).coerceAtLeast(3)
        val (first, rows) = listWindow(skills.size, sel, space)
        ScreenHeader("Chat", "Skills")
        VGap()
        val state = if (!on) "off: the model is not told about them (s turns them on)" else if (!tools) "on, but tools are off (/tools): a skill cannot act" else "on"
        Panel("${skills.size} skill${if (skills.size == 1) "" else "s"} · $folder/ · $state", Modifier.height(space + 2), accent = if (on) Palette.Purple else Palette.Dim) {
            if (skills.isEmpty()) Hint("None yet: one folder per skill in $folder/ (see the Skills Guide note).")
            if (first > 0) Hint("… $first more above")
            skills.drop(first).take(rows).forEachIndexed { j, sk ->
                val i = first + j
                val name = sk.name + (if (sk.version.isEmpty()) "" else " v${sk.version}")
                val mark = if (sk.problems.isNotEmpty()) "⚠" else if (on) "✦" else "○"
                val line = "${if (i == sel) "›" else " "} $mark /$name  ${sk.description}"
                Label(if (line.length > width) line.take(width - 1) + "…" else line, color = if (i == sel) Palette.Cta else if (sk.problems.isNotEmpty()) Palette.Orange else if (on) Palette.Text else Palette.Muted)
            }
            if (first + rows < skills.size) Hint("… ${skills.size - first - rows} more below")
        }
        skills.getOrNull(sel)?.let { sk ->
            Panel("/${sk.name}", Modifier.height(detail + 2), accent = Palette.Dim) {
                com.idea.ink.ui.wrapText(sk.description, width).forEach { Label(it) }
                Label(skillUse(sk), color = Palette.Accent)
                if (sk.handles.isNotEmpty()) Label("Offered for: ${sk.handles.joinToString { it.title.lowercase() }} in the Brain", color = Palette.Muted)
                Label(skillFile(sk), color = Palette.Dim)
                sk.problems.forEach { Warning(it) }
            }
        }
        ActionBar(actions, style = ActionStyle.Button)
}

@Composable
internal fun ConfirmMemoryDialog(audit: MemoryAudit?) {
                        ScreenHeader("Chat", "Memory check")
        VGap()
        Panel("Repeated lines · ${audit?.duplicates?.size ?: 0}", accent = if (audit?.duplicates.isNullOrEmpty()) Palette.Dim else Palette.Orange) {
            if (audit == null || audit.duplicates.isEmpty()) Hint("None.")
            audit?.duplicates?.take(8)?.forEach { (dup, kept) -> Label("✕ ${dup.take(70)}", color = Palette.Orange); Label("  same as: ${kept.take(60)}", color = Palette.Dim) }
            if ((audit?.duplicates?.size ?: 0) > 8) Hint("… and ${audit!!.duplicates.size - 8} more")
        }
        Panel("Notes that are not there · ${audit?.deadPaths?.size ?: 0}", accent = if (audit?.deadPaths.isNullOrEmpty()) Palette.Dim else Palette.Red) {
            if (audit == null || audit.deadPaths.isEmpty()) Hint("None.")
            audit?.deadPaths?.take(8)?.forEach { (line, ref) -> Label("✕ ${ref.take(70)}", color = Palette.Red); Label("  in: ${line.take(64)}", color = Palette.Dim) }
            if (audit?.deadPaths?.isNotEmpty() == true) Hint("These are not removed: fix the path in the memory file (/memory).")
        }
        ActionBar(listOf(ActionItem("y", "Remove repeated lines", accent = Palette.Orange), ActionItem("any other key", "Leave it", accent = Palette.Cta)), style = ActionStyle.Button)
}

@Composable
internal fun ConfirmCancelDialog(title: String, reply: Boolean) {
        ScreenHeader("Chat", title)
        VGap()
        Panel(if (reply) "Cancel this reply?" else "Cancel the Oracul?", accent = Palette.Orange) {
            Warning(if (reply) "The reply stops where it is and what was written so far is kept. It keeps running while you decide." else "The Oracul or the judge stops and nothing is added to the chat. It keeps running while you decide.")
        }
        ActionBar(listOf(ActionItem("Enter", "Cancel it", accent = Palette.Orange), ActionItem("any other key", "Keep going", accent = Palette.Cta)), style = ActionStyle.Button)
}

@Composable
internal fun ConfirmReplaceDialog(note: String?, lastAnswer: Boolean) {
        ScreenHeader("Chat", "Replace “${note}”")
        VGap()
        Panel("Replace this note with ${if (lastAnswer) "the last answer" else "this chat"}?", accent = Palette.Orange) {
            Warning("The text of the note is replaced by ${if (lastAnswer) "the answer" else "the chat"}. Its frontmatter is kept, and the old text is saved first in the vault's .trash folder.")
        }
        ActionBar(listOf(ActionItem("y", "Replace note", accent = Palette.Orange), ActionItem("any other key", "Keep the note", accent = Palette.Cta)), style = ActionStyle.Button)
}

@Composable
internal fun HistoryDialog(past: List<StoredChat>, picker: PickerState, currentId: String) {
        ScreenHeader("Chat history", "Pick a conversation to continue. The current one is saved as it is")
        VGap()
        Panel("Saved chats") {
            Picker(
                past, picker,
                label = { it.title },
                rows = bodyRows(extra = 4),
                icon = { if (it.id == currentId) "●" else "»" },
                iconColor = { if (it.id == currentId) Palette.Green else Palette.Accent },
                meta = { "${it.messages.size} msgs · ${relativeTime(it.updated)}" },
            )
        }
}

/**
 * The context inspector (`/context`): what the chat model was sent with the latest request, one row per part with its share of the request, and a mark on the parts Ollama
 * could take from its cache (the start of the request that is the same as last time). Enter opens a part exactly as it was sent. Debugging a confused or slow answer starts here.
 */
@Composable
internal fun ContextInspectorView(snap: com.arcana.brain.core.ContextSnapshot?, selected: Int, plain: Boolean, autoCompactPercent: Int = 0, memoryFile: String = "ARCANA.md", skillsFolder: String = "the skills folder", editedPrompts: Set<String> = emptySet(), ownSystemPrompt: Boolean = false) {
    ScreenHeader("Context", if (snap == null) "Nothing sent yet" else "What ${snap.model} was sent with the last request · ${relativeTime(snap.at)}")
    VGap()
    if (snap == null) { Hint("Send a message first."); return }
    val compact = UsageStats::compact
    val window = if (snap.window > 0) " of ${UsageStats.contextSize(snap.window.toLong())} (${"%.0f".format(snap.share * 100)}%)" else ""
    val cache = if (snap.cachedTokens > 0) " · ~${compact(snap.cachedTokens.toLong())} the same as the request before (Ollama reuses it)" else " · all of it read anew"
    Label("~${compact(snap.total.toLong())} tokens$window$cache", color = Palette.Muted)
    VGap()
    val parts = snap.parts
    // the usage diagram as in Claude Code: the window as 10 x 10 cells, one colour per top-level part, free space faint; beside it the model, the size and the tokens by category
    val cols = 10
    val cells = com.arcana.brain.core.ContextInspector.grid(snap, cols * 10, autoCompactPercent)
    val tops = parts.indices.filter { parts[it].depth == 0 && parts[it].tokens > 0 }
    val swatch = listOf(Palette.Blue, Palette.Green, Palette.Orange, Palette.Purple, Palette.Red, Palette.Muted)
    val colorOf = { part: Int -> swatch[tops.indexOf(part).coerceAtLeast(0) % swatch.size] }
    val whole = if (snap.window > 0) maxOf(snap.window, snap.total) else snap.total
    fun pct(t: Int) = if (whole > 0) (t * 100.0 / whole).let { if (it in 0.01..0.95) "%.1f".format(it) else "%.0f".format(it) } + "%" else ""
    val on = if (plain) "#" else "⛁"
    val off = if (plain) "." else "⛶"
    val zone = if (plain) "x" else "⛝"
    val line = if (snap.window > 0 && autoCompactPercent > 0) snap.window.toLong() * autoCompactPercent / 100 else 0L
    val buffer = if (line > 0) (snap.window - line).toInt() else 0
    val view = compactionView(snap.total.toLong(), true, snap.window, autoCompactPercent)
    // (swatch colour or null, text, text colour) per line beside the grid
    val side = buildList<Triple<Color?, String, Color>> {
        add(Triple(null, snap.model, Palette.Green))
        add(Triple(null, "${compact(snap.total.toLong())}${if (snap.window > 0) "/${UsageStats.contextSize(snap.window.toLong())}" else ""} tokens${if (snap.window > 0) " (${"%.0f".format(snap.share * 100)}%)" else ""}", Palette.Text))
        add(Triple(null, "", Palette.Text))
        add(Triple(null, "Estimated tokens by category", Palette.Muted))
        tops.forEach { add(Triple(colorOf(it), "${parts[it].title}: ${compact(parts[it].tokens.toLong())} (${pct(parts[it].tokens)})", Palette.Text)) }
        val free = if (line > 0) (line - snap.total).coerceAtLeast(0).toInt() else (snap.window - snap.total).coerceAtLeast(0)
        if (snap.window > 0) add(Triple(Palette.Dim, "Free space: ${compact(free.toLong())} (${pct(free)})", Palette.Text))
        if (buffer > 0) add(Triple(Palette.Blue, "Auto-compact zone: ${compact(buffer.toLong())} (${pct(buffer)})", Palette.Muted))
        add(Triple(null, "", Palette.Text))
        add(Triple(null, "Auto-compact: " + (if (autoCompactPercent <= 0) "off (/compact does it by hand)" else if (line > 0) "at $autoCompactPercent% (${compact(line)} tokens)" else "at $autoCompactPercent%"), Palette.Text))
        if (autoCompactPercent > 0 && view.roomText.isNotEmpty()) add(Triple(null, view.roomText.removeSuffix(" left before it") + if (view.warn) "" else " left before it", if (view.warn) Palette.Orange else Palette.Muted))
    }
    // the progress bar of the window, the same as the status pane's: filled (green, orange, red by how full), the room up to the auto-compact line (blue), the rest quiet
    if (snap.window > 0) {
        val share = snap.share
        val c = contextCells(share, autoCompactPercent, 40)
        val tone = contextColor(share)
        val ink = if (plain) "#" else Chart.BarStyle.Slim.on.toString()
        val hollow = if (plain) "-" else Chart.BarStyle.Slim.off.toString()
        Row {
            Label(ink.repeat(c.used), color = tone)
            Label(hollow.repeat(c.room), color = Palette.Blue)
            Label(hollow.repeat(c.free), color = Palette.Dim)
            Label("  ${"%.0f".format(share * 100)}% of the window", color = tone, textStyle = TextStyle.Bold)
        }
        VGap()
    }
    val grid = cells.chunked(cols)
    for (r in 0 until maxOf(grid.size, side.size)) Row {
        val line = grid.getOrNull(r)
        if (line != null) line.forEach { c -> Label((when { c == -2 -> zone; c < 0 -> off; else -> on }) + " ", color = if (c == -2) Palette.Blue else if (c < 0) Palette.Dim else colorOf(c)) } else Label(" ".repeat(cols * 2))
        Label("   ")
        side.getOrNull(r)?.let { (sw, text, tc) -> if (sw != null) Label((if (plain) "# " else "⛁ "), color = sw); Label(text, color = tc) }
    }
    VGap()
    val sel = selected.coerceIn(0, (parts.size - 1).coerceAtLeast(0))
    val rows = 14
    val first = (sel - rows + 1).coerceAtLeast(0)
    val width = LocalContentWidth.current
    val titleWidth = (width - 54).coerceIn(16, 40)
    val sourceOf = { title: String -> com.arcana.brain.core.ContextInspector.source(title, memoryFile, skillsFolder, editedPrompts, ownSystemPrompt) }
    Panel("${parts.size} parts · bars: share of this request · estimates (Ollama's own count is under each reply)", accent = Palette.Blue) {
        if (first > 0) Hint("… $first above")
        parts.drop(first).take(rows).forEachIndexed { j, p ->
            val i = first + j
            val indent = if (p.depth > 0) (if (plain) "  - " else "  └ ") else ""
            val title = (indent + p.title).let { if (it.length > titleWidth) it.take(titleWidth - 1) + "…" else it.padEnd(titleWidth) }
            val tokens = "~${compact(p.tokens.toLong())}".padStart(7)
            val (filled, track) = com.arcana.brain.core.ContextInspector.shareBar(snap, p.tokens, 16, plain)
            val mark = if (p.reused) (if (plain) " cached" else " ✓ cached") else ""
            val color = if (i == sel) Palette.Cta else if (p.depth > 0) Palette.Muted else Palette.Text
            Row {
                Label(if (i in tops) (if (plain) "# " else "■ ") else "  ", color = if (i in tops) colorOf(i) else Palette.Dim)
                Label("${if (i == sel) "›" else " "} $title $tokens ", color = color, textStyle = if (i == sel) TextStyle.Bold else TextStyle.Unspecified)
                // the part's share of the request: filled cells in colour, the rest faint
                Label(filled, color = if (p.depth > 0) Palette.Muted else Palette.Blue)
                Label(track, color = Palette.Dim)
                // where the text is declared; the line under the list says it in full for the chosen row
                Label("  " + (sourceOf(p.title)?.tag ?: "").padEnd(15), color = if (i == sel) Palette.Cta else Palette.Muted)
                Label(mark, color = Palette.Green)
            }
        }
        if (first + rows < parts.size) Hint("… ${parts.size - first - rows} below")
    }
    parts.getOrNull(sel)?.detail?.takeIf { it.isNotEmpty() }?.let { Hint(it) }
    parts.getOrNull(sel)?.let { sourceOf(it.title) }?.let { Label("Source: ${it.where}", color = Palette.Text) }
    ActionBar(listOf(ActionItem("↑↓", "Choose"), ActionItem("Enter", "Read it as sent", accent = Palette.Cta), ActionItem("c", "Copy"), ActionItem("Esc", "Back")))
}

/**
 * The context inspector's own state and keys (`/context`): the part chosen, whether one is open, and its scroll. [handle] returns false when the inspector closes;
 * [copied] is told what `c` copied (or null when the clipboard could not be reached).
 */
internal class ContextInspectorState {
    var index by androidx.compose.runtime.mutableIntStateOf(0)
    var reading by mutableStateOf(false)
        private set
    val output = OutputState()

    fun open() { index = 0; reading = false }

    fun part(snap: com.arcana.brain.core.ContextSnapshot?): com.arcana.brain.core.ContextPart? {
        val parts = snap?.parts.orEmpty()
        return parts.getOrNull(index.coerceIn(0, (parts.size - 1).coerceAtLeast(0)))
    }

    fun handle(key: Key, snap: com.arcana.brain.core.ContextSnapshot?, copied: (com.arcana.brain.core.ContextPart, Boolean) -> Unit): Boolean {
        val parts = snap?.parts.orEmpty()
        val part = part(snap)
        fun copy() { if (part != null) copied(part, com.idea.ink.input.Clipboard.writeText(part.text)) }
        if (reading) when {
            key == Key.Escape || key == Key.Left -> reading = false
            key.char == 'c' -> copy()
            else -> output.handle(key, letters = false)
        } else when {
            key == Key.Up -> index = (index - 1).coerceAtLeast(0)
            key == Key.Down -> index = (index + 1).coerceAtMost((parts.size - 1).coerceAtLeast(0))
            key == Key.Enter || key == Key.Right -> if (part != null) { output.showTop(); reading = true }
            key.char == 'c' -> copy()
            key == Key.Escape -> return false
        }
        return true
    }
}

/** The artifacts list's own state and keys (`/artifacts`): ↑↓ choose, Enter or 1-9 open in the Library ([open] gets the index); any other key closes it (false). */
internal class ArtifactsState {
    var index by androidx.compose.runtime.mutableIntStateOf(0)

    fun handle(key: Key, count: Int, open: (Int) -> Unit): Boolean {
        when {
            key == Key.Up -> index = (index - 1).coerceAtLeast(0)
            key == Key.Down -> index = (index + 1).coerceAtMost((count - 1).coerceAtLeast(0))
            key == Key.Enter -> open(index)
            key.char in '1'..'9' -> open(key.char!! - '1')
            else -> return false
        }
        return true
    }
}
