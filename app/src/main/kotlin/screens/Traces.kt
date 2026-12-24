package com.arcana.brain.app.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.arcana.brain.app.AppContext
import com.arcana.brain.app.ChatSession
import com.arcana.brain.app.navigation.KeySection
import com.arcana.brain.core.ConfigStore
import com.arcana.brain.core.TraceFormat
import com.arcana.brain.core.TraceKind
import com.arcana.brain.core.TraceRow
import com.arcana.brain.core.TraceStatus
import com.arcana.brain.core.TurnTrace
import com.idea.ink.input.Key
import com.idea.ink.text.sanitizeForTerminal
import com.idea.ink.ui.*
import com.jakewharton.mosaic.layout.height
import com.jakewharton.mosaic.modifier.Modifier
import com.jakewharton.mosaic.ui.Color
import com.jakewharton.mosaic.ui.Row
import com.jakewharton.mosaic.ui.TextStyle
import kotlinx.coroutines.delay

// The turn trace on screen (see core/Trace.kt): the Trace pane that follows the turn under way, and the list of turns with their trees (`/traces` in Chat, Usage → Traces).

/**
 * The colour of a step's mark and of its outcome word: problems red (error, denied) or orange (blocked, guards), blue for what is under way and for waits on you,
 * quiet for the rest. Only the mark and the outcome carry it; the rest of the row stays quiet (see [traceRuns]), so a long tree does not turn into a wall of colour.
 */
internal fun traceColor(status: String, kind: String): Color = when {
    status == TraceStatus.ERROR -> Palette.Red
    status == TraceStatus.DENIED -> Palette.Red
    status == TraceStatus.BLOCKED -> Palette.Warn
    status == TraceStatus.RUNNING -> Palette.Blue
    kind == TraceKind.GUARD -> Palette.Warn
    kind == TraceKind.WAIT -> Palette.Blue
    else -> Palette.Muted
}

/**
 * The tree as indented lines cut to [width]: two columns per level, `└ ` before a step that hangs under another, then the step's mark: a round shows its model's icon (as in
 * the chat, so a helper's round on another model stands out), the other kinds [TraceFormat.glyph] (⚙ tool call, ⧗ wait for you, ✧ helper, ◌ compaction, ⚠ guard).
 */
internal fun traceLines(t: TurnTrace, width: Int, plain: Boolean): List<Line> =
    TraceFormat.rows(t).flatMap { r -> traceRowLines(r, width, plain) }.map { runs -> Line(runs.joinToString("") { it.text }, runs = runs) }

/** The most lines a step's detail may take under its row: more for a step that failed (its error is what the reader needs), fewer for an ordinary one. */
private const val DETAIL_LINES = 3
private const val ERROR_DETAIL_LINES = 8

/**
 * A step as one line when all of it fits [width]; when it does not, the step without its detail on one line and the detail on its own lines under it (up to [DETAIL_LINES], [ERROR_DETAIL_LINES] for a failed step, wrapped
 * to the width, indented under the step's name), so a narrow pane shows the important words, such as an error, without being widened.
 */
internal fun traceRowLines(r: TraceRow, width: Int, plain: Boolean): List<List<Run>> {
    val whole = traceRuns(r, Int.MAX_VALUE, plain)
    if (r.detail.isBlank() || whole.sumOf { it.text.length } <= width) return listOf(traceRuns(r, width, plain))
    val indent = "  ".repeat(r.depth) + (if (r.depth == 0) "" else "  ") + "  "
    val head = r.text.removeSuffix(r.detail).trimEnd()
    val headRuns = traceRuns(r.copy(text = head, detail = ""), Int.MAX_VALUE, plain)
    // the step itself may not fit either: then its name has a line of its own, and the times and the outcome the next
    val first: List<List<Run>> = if (headRuns.sumOf { it.text.length } <= width) listOf(headRuns) else {
        val parts = sanitizeForTerminal(head).replace('\n', ' ').split("  ")
        val meta = parts.drop(1)
        val accent = traceColor(r.status, r.kind)
        listOf(traceRuns(r.copy(text = parts.first()), width, plain)) + (if (meta.isEmpty()) emptyList() else listOf(fitRuns(
            listOf(Run(indent, Palette.Dim)) + meta.flatMap { p -> listOf(Run(p, if (p == r.status) accent else Palette.Dim), Run("  ", Palette.Dim)) }.dropLast(1), width)))
    }
    // a call's argument gets a branch in front; an error keeps the whole width (it is in the state's colour already)
    val argument = r.kind == TraceKind.TOOL && r.status == TraceStatus.OK
    val room = (width - indent.length - if (argument) 2 else 0).coerceAtLeast(10)
    val words = sanitizeForTerminal(r.detail).replace('\n', ' ').split(' ').filter { it.isNotEmpty() }
    val wrapped = ArrayList<String>()
    var current = StringBuilder()
    // a word longer than a line (a path) is broken into lines, after a `/` where it can, not cut off: the file name at its end is the part that matters
    fun pieces(w: String): List<String> {
        if (w.length <= room) return listOf(w)
        val out = ArrayList<String>(); var rest = w
        while (rest.length > room) {
            val cut = rest.lastIndexOf('/', room - 1).takeIf { it > room / 3 }?.plus(1) ?: room
            out += rest.take(cut); rest = rest.drop(cut)
        }
        return out + rest
    }
    for (w in words) for (word in pieces(w)) {
        if (current.isNotEmpty() && (current.length + 1 + word.length > room || word.length >= room / 2 && w.length > room)) { wrapped += current.toString(); current = StringBuilder() }
        if (current.isNotEmpty()) current.append(' ')
        current.append(word)
    }
    if (current.isNotEmpty()) wrapped += current.toString()
    val limit = if (r.status == TraceStatus.OK) DETAIL_LINES else ERROR_DETAIL_LINES
    val shown = wrapped.take(limit).toMutableList()
    if (wrapped.size > limit) shown[limit - 1] = shown.last().take((room - 1).coerceAtLeast(1)).trimEnd() + "…"
    val color = if (r.status == TraceStatus.OK) Palette.Dim else traceColor(r.status, r.kind)
    val prompt = if (argument) promptRun(r, plain) else Run("", Palette.Muted)
    val mark = prompt.text
    return first + shown.mapIndexed { n, line -> listOf(Run(indent, Palette.Dim), if (n == 0) prompt else Run(" ".repeat(mark.length), Palette.Muted), Run(line, color)) }
}

/** A call's argument as a line typed at a prompt, in the tool's colour: `$` before a shell command, `›` before anything else. */
private fun promptRun(r: TraceRow, plain: Boolean): Run {
    val name = r.text.substringBefore("  ")
    val color = if (name.startsWith("mcp:")) com.arcana.brain.app.design.McpColor else com.arcana.brain.app.design.toolColor(name)
    return Run(if (name == "run_command") "$ " else if (plain) "> " else "› ", color)
}

/**
 * One row in layers of emphasis, like an IDE's run tree: the branch faint, the mark in the step's colour ([traceColor]), the step's name plain, even when it failed (a round's a little
 * brighter than a call's), the numbers and arguments dim, and the outcome word (`error`, `denied`, `running`…) in the step's colour again. Cut to [width] with `…`.
 */
internal fun traceRuns(r: TraceRow, width: Int, plain: Boolean): List<Run> {
    val accent = traceColor(r.status, r.kind)
    val mark = if (r.kind == TraceKind.ROUND) com.arcana.brain.app.design.ModelIcon.of(r.model, plain) else if (r.kind == TraceKind.TOOL && r.text.startsWith("mcp:")) (if (plain) "@" else "⧉") else TraceFormat.glyph(r.kind, plain)
    val branch = if (r.depth == 0) "" else if (plain) "- " else "└ "
    // TraceFormat.line separates its parts with two spaces: the name first, then model, length, tokens, outcome, detail
    val parts = sanitizeForTerminal(r.text).replace('\n', ' ').split("  ")
    val name = parts.first()
    val nameColor = if (r.kind == TraceKind.ROUND) Palette.Text else Palette.Muted
    val runs = ArrayList<Run>()
    runs += Run("  ".repeat(r.depth) + branch, Palette.Dim)
    // a call that went well has the colour of what the tool does; any other state keeps the state's colour
    val markColor = when {
        r.kind != TraceKind.TOOL || r.status != TraceStatus.OK -> accent
        r.text.startsWith("mcp:") -> com.arcana.brain.app.design.McpColor
        else -> com.arcana.brain.app.design.toolColor(name)
    }
    runs += Run("$mark ", markColor)
    // a built-in tool is named `tool:…`, as an MCP one is `mcp:server › …`
    val shownName = if (r.kind == TraceKind.TOOL && !name.startsWith("mcp:")) "tool:$name" else name
    runs += Run(shownName, if (r.kind == TraceKind.GUARD) accent else nameColor)
    for (p in parts.drop(1)) {
        runs += Run("  ", Palette.Dim)
        if (r.kind == TraceKind.TOOL && r.status == TraceStatus.OK && r.detail.isNotBlank() && p == parts.last()) runs += promptRun(r, plain)
        runs += Run(p, if (p == r.status) accent else Palette.Dim)
    }
    return fitRuns(runs, width)
}

/** [runs] cut to [width] cells, the last kept run ending in `…` when something was left out. */
private fun fitRuns(runs: List<Run>, width: Int): List<Run> {
    if (runs.sumOf { it.text.length } <= width) return runs
    val room = (width - 1).coerceAtLeast(1)
    val out = ArrayList<Run>()
    var used = 0
    for (r in runs) {
        if (used >= room) break
        val piece = r.text.take(room - used)
        out += Run(piece, r.color)
        used += piece.length
    }
    out += Run("…", out.lastOrNull()?.color ?: Palette.Dim)
    return out
}

/** `12.3s · 3 rounds, 5 calls · ok`: one turn in a list row. */
internal fun traceSummary(t: TurnTrace): String = buildString {
    append(TraceFormat.duration(t.millis))
    if (t.waitMillis > 0) append(" (${TraceFormat.duration(t.waitMillis)} yours)")
    append(" · ${t.rounds}r ${t.toolCalls}t")
    if (t.problems > 0) append(" · ${t.problems}!")
    if (t.tokensIn + t.tokensOut > 0) append(" · ${TraceFormat.tokens(t.tokensIn + t.tokensOut)} tok")
}

/**
 * The Trace pane: the turn under way, live (rounds, tool calls, waits for you, helpers, guards, each with its time so far), or the last finished turn of the chat when
 * nothing runs. The newest rows are shown when the tree is taller than the pane. [height] is the whole pane, frame included.
 */
@Composable
internal fun TracePane(app: AppContext, chat: ChatSession, height: Int) {
    // the tree changes with every step; while a turn runs the times of open steps grow, so it is drawn again twice a second
    val tick = chat.traceTick
    var clock by remember { mutableIntStateOf(0) }
    val live = chat.trace.snapshot()
    LaunchedEffect(live != null) { while (chat.trace.active) { delay(500); clock++ } }
    val shown = live ?: chat.traces.lastOrNull()
    val rows = (height - 2).coerceAtLeast(1)
    val width = panelWidth()
    val title = when {
        shown == null -> "Trace"
        live != null -> "Trace · turn ${shown.turn} · live"
        else -> "Trace · turn ${shown.turn}"
    }
    // a quiet frame, live or not, like the other side panes: the accent colour is the conversation's (it used to turn blue while a turn ran); the title says "live"
    Panel(title, Modifier.height(height), accent = Palette.Muted) {
        if (shown == null) {
            val hint = wrapWords("Each message you send is traced here: model rounds, tool calls, waits for you, helper models, guards, with times and tokens. /traces lists every turn of this chat.", width)
            for (i in 0 until rows) Label(hint.getOrNull(i) ?: " ", color = Palette.Dim)
            return@Panel
        }
        // the full header when it fits, else the short one (a column is narrow); the model is said once here, not on every round
        val full = TraceFormat.header(shown) + " · ${shown.model}"
        val head = (if (full.length <= width) full else traceSummary(shown) + " · ${shown.status}").let { if (it.length > width) it.take(width - 1) + "…" else it }
        val lines = traceLines(shown, width, app.config.plainGlyphs)
        val body = lines.takeLast((rows - 1).coerceAtLeast(0))
        Label(head, color = Palette.Muted)
        for (i in 0 until rows - 1) {
            val runs = body.getOrNull(i)?.runs
            if (runs.isNullOrEmpty()) Label(" ") else Row { runs.forEach { Label(it.text, color = it.color) } }
        }
        // read so the pane redraws with each step and each half second
        if (tick < 0 || clock < 0) Label("")
    }
}

/** Where `/traces` → `e` writes a turn as Markdown: next to the settings, in `exports/`. */
internal fun exportTrace(t: TurnTrace, chatTitle: String): java.nio.file.Path {
    val dir = com.arcana.brain.core.ArcanaPaths.exports()
    java.nio.file.Files.createDirectories(dir)
    val file = dir.resolve("trace-${t.chat}-turn${t.turn}.md")
    java.nio.file.Files.writeString(file, TraceFormat.markdown(t, chatTitle))
    return file
}

/** The list of turns (newest first) and, after Enter, one turn's tree: `/traces` in Chat and Usage → Traces. */
internal class TracesState {
    /** The chosen turn by name, not by row: a turn that starts while the list is open adds a row above. Null = the top one, whichever is newest. */
    private var chosen by mutableStateOf<Pair<String, Int>?>(null)
    var reading by mutableStateOf(false)
        private set
    val output = OutputState()

    fun open() { chosen = null; reading = false }

    fun indexIn(list: List<TurnTrace>): Int = list.indexOfFirst { it.chat to it.turn == chosen }.coerceAtLeast(0)

    fun picked(list: List<TurnTrace>): TurnTrace? = list.getOrNull(indexIn(list))

    private fun choose(list: List<TurnTrace>, i: Int) {
        chosen = if (i <= 0) null else list.getOrNull(i.coerceAtMost(list.lastIndex))?.let { it.chat to it.turn }
    }

    /**
     * ↑↓ choose, Enter / → read the tree, Esc / ← back to the list; `c` copies the turn as Markdown, `e` writes it to a file ([act] gets the turn and the letter).
     * True when the key was used; Esc on the list is not (the caller closes the view), nor is a key the list has no use for.
     */
    fun handle(key: Key, list: List<TurnTrace>, act: (TurnTrace, Char) -> Unit): Boolean {
        val t = picked(list)
        if (reading) return when {
            key == Key.Escape || key == Key.Left -> { reading = false; true }
            key.char == 'c' || key.char == 'e' -> { if (t != null) act(t, key.char!!); true }
            else -> output.handle(key)
        }
        return when {
            key == Key.Up -> { choose(list, indexIn(list) - 1); true }
            key == Key.Down -> { choose(list, indexIn(list) + 1); true }
            key == Key.Enter || key == Key.Right -> {
                if (t != null) {
                    // a running turn is followed at its end, like the pane; a finished one is read from the top
                    if (t.status == TraceStatus.RUNNING) output.reset() else output.showTop()
                    chosen = t.chat to t.turn
                    reading = true
                }
                true
            }
            key.char == 'c' || key.char == 'e' -> { if (t != null) act(t, key.char!!); true }
            else -> false
        }
    }
}

/** [finished] turns (newest first) with the [live] one, when there is one, on top. */
internal fun withLive(finished: List<TurnTrace>, live: TurnTrace?): List<TurnTrace> =
    if (live == null) finished else listOf(live) + finished.filterNot { it.chat == live.chat && it.turn == live.turn }

/** The turns of the chat now open, newest first, the running one included: what `/traces` lists. */
internal fun chatTurns(chat: ChatSession): List<TurnTrace> =
    withLive(chat.traces.reversed(), chat.trace.snapshot()?.takeIf { it.chat == chat.id })

/** The turn under way, or null. Reading it here redraws the caller with every step and twice a second, so times grow and rows appear as in the pane. */
@Composable
internal fun liveTurn(chat: ChatSession): TurnTrace? {
    val tick = chat.traceTick
    var clock by remember { mutableIntStateOf(0) }
    val live = chat.trace.snapshot()
    LaunchedEffect(live != null) { while (chat.trace.active) { delay(500); clock++ } }
    return if (tick < 0 || clock < 0) null else live
}

/** The buttons under the list of turns and under one turn's tree. [extra] are the keys of the screen around them. */
internal fun traceActions(reading: Boolean, hasTurns: Boolean, back: String?, extra: List<ActionItem> = emptyList()): List<ActionItem> = buildList {
    if (reading) add(ActionItem("Esc", "Back to the list", accent = Palette.Cta))
    else add(ActionItem("Enter", "Open the turn", hasTurns, Palette.Cta))
    add(ActionItem("↑↓", if (reading) "Scroll" else "Choose"))
    if (reading) add(ActionItem("PgUp/PgDn", "Page"))
    add(ActionItem("c", "Copy as Markdown", hasTurns))
    add(ActionItem("e", "Export to a file", hasTurns))
    addAll(extra)
    if (!reading && back != null) add(ActionItem("Esc", back))
    add(ActionItem("?", "Help"))
}

/** What `?` shows while traces are on screen. */
internal fun traceKeySections(plain: Boolean): List<KeySection> = listOf(
    KeySection("The list of turns", listOf(
        "↑↓" to "choose a turn (one message of yours is one turn)",
        "Enter, →" to "open it: every model round and tool call",
        "c" to "copy the turn as Markdown",
        "e" to "write it to a file",
        "Esc" to "back",
    )),
    KeySection("One turn", listOf(
        "↑↓ PgUp PgDn" to "scroll; a running turn follows its newest step",
        "g / G" to "top / end",
        "Esc, ←" to "back to the list",
    )),
    KeySection("What a row says", listOf(
        "live" to "the turn is still running",
        "r, t" to "model rounds, tool calls",
        "!" to "problems: errors, denied or blocked calls",
        "yours" to "time spent waiting for your answer",
        TraceFormat.glyph(TraceKind.TOOL, plain) to "a tool call",
        TraceFormat.glyph(TraceKind.WAIT, plain) to "a wait for you",
        TraceFormat.glyph(TraceKind.GUARD, plain) to "Arcana stepped in",
    )),
)

/** The turns, newest first, one row each: number, when, length, steps, problems, and what was asked; [chatTitle] names a turn's chat when the list spans chats. */
@Composable
internal fun TracesList(list: List<TurnTrace>, selected: Int, rows: Int, chatTitle: ((TurnTrace) -> String)? = null) {
    val sel = selected.coerceIn(0, (list.size - 1).coerceAtLeast(0))
    val first = (sel - rows + 1).coerceAtLeast(0)
    val width = panelWidth()
    if (list.isEmpty()) { Hint("No turns traced yet: send a message in Chat (with chats kept, traces are kept with them)."); return }
    if (first > 0) Hint("… $first newer")
    list.drop(first).take(rows).forEachIndexed { j, t ->
        val i = first + j
        // the chat's name, unless it only repeats what was asked (a chat is named after its first message)
        val where = chatTitle?.invoke(t)?.takeIf { !t.prompt.startsWith(it.removeSuffix("…")) }?.let { " · $it" }.orEmpty()
        val running = t.status == TraceStatus.RUNNING
        val head = "${if (i == sel) "›" else " "} ${t.turn.toString().padStart(3)}  ${(if (running) "live" else relativeTime(t.start)).padEnd(9)} ${traceSummary(t)}$where  "
        val prompt = sanitizeForTerminal(t.prompt)
        val line = (head + prompt).let { if (it.length > width) it.take(width - 1) + "…" else it }
        val color = when {
            i == sel -> Palette.Cta
            running -> Palette.Blue
            t.status == TraceStatus.ERROR -> Palette.Red
            t.status == TraceStatus.CANCELLED -> Palette.Muted
            t.problems > 0 -> Palette.Warn
            else -> Palette.Text
        }
        Label(line, color = color, textStyle = if (i == sel) TextStyle.Bold else TextStyle.Unspecified)
    }
    if (first + rows < list.size) Hint("… ${list.size - first - rows} older")
}

/** One turn's tree, scrollable, under its summary and what was asked. */
@Composable
internal fun TraceTreeView(t: TurnTrace, output: OutputState, rows: Int, plain: Boolean) {
    val width = (LocalContentWidth.current - 4).coerceAtLeast(20)
    Label(TraceFormat.header(t).let { if (it.length > width) it.take(width - 1) + "…" else it }, color = Palette.Muted)
    Row { Label("Asked: ", color = Palette.FieldLabel); Label(sanitizeForTerminal(t.prompt).let { if (it.length > width - 7) it.take(width - 8) + "…" else it }, color = Palette.Text) }
    VGap()
    ScrollView(traceLines(t, width, plain), (rows - 3).coerceAtLeast(3), output)
}

/** `/traces`: every turn of the chat now open, newest first, the running one included; Enter reads a turn's tree. */
@Composable
internal fun TracesView(chat: ChatSession, state: TracesState, plain: Boolean) {
    val list = withLive(chat.traces.reversed(), liveTurn(chat)?.takeIf { it.chat == chat.id })
    val t = state.picked(list)
    val reading = state.reading && t != null
    val actions = traceActions(reading, list.isNotEmpty(), back = "Back to chat")
    if (state.reading && t != null) {
        val running = t.status == TraceStatus.RUNNING
        ScreenHeader("Trace", "turn ${t.turn} of “${chat.title}” · ${if (running) "live, still running" else relativeTime(t.start)}")
        VGap()
        TraceTreeView(t, state.output, outputRows(fixed = 5, actions = actions), plain)
    } else {
        ScreenHeader("Traces", "${list.size} turn${if (list.size == 1) "" else "s"} of “${chat.title}” · newest first · kept with the chat (at most ${com.arcana.brain.core.TraceStore.KEEP})")
        VGap()
        Panel("r rounds · t tool calls · ! problems · yours = waiting for your answer", accent = Palette.Blue) {
            TracesList(list, state.indexIn(list), outputRows(fixed = 9, actions = actions))
        }
        Hint("One row is one message of yours. Enter opens it: every model round and tool call, full screen.")
    }
    VGap()
    ActionBar(actions)
}
