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

/** The colour of a trace row: problems red or orange, guards orange, waits blue, repeats and what is still running quiet or blue. */
internal fun traceColor(status: String, kind: String): Color = when {
    status == TraceStatus.ERROR -> Palette.Red
    status == TraceStatus.DENIED -> Palette.Red
    status == TraceStatus.BLOCKED -> Palette.Warn
    status == TraceStatus.RUNNING -> Palette.Blue
    kind == TraceKind.GUARD -> Palette.Warn
    kind == TraceKind.WAIT -> Palette.Blue
    status == TraceStatus.REPEAT || status == TraceStatus.CANCELLED -> Palette.Muted
    kind == TraceKind.ROUND -> Palette.Text
    else -> Palette.Muted
}

/** The tree as indented lines cut to [width]: `├ ` under the turn, two more columns per level (`- ` with plain glyphs). */
internal fun traceLines(t: TurnTrace, width: Int, plain: Boolean): List<Line> =
    TraceFormat.rows(t).map { r -> Line(fitRow(r, width, plain), traceColor(r.status, r.kind), bold = r.kind == TraceKind.ROUND && r.depth == 0) }

private fun fitRow(r: TraceRow, width: Int, plain: Boolean): String {
    val text = "  ".repeat(r.depth) + (if (plain) "- " else if (r.depth == 0) "● " else "└ ") + sanitizeForTerminal(r.text).replace('\n', ' ')
    return if (text.length > width) text.take((width - 1).coerceAtLeast(1)) + "…" else text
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
            val l = body.getOrNull(i)
            Label(l?.text?.ifEmpty { " " } ?: " ", color = l?.color ?: Palette.Dim, textStyle = if (l?.bold == true) TextStyle.Bold else TextStyle.Unspecified)
        }
        // read so the pane redraws with each step and each half second
        if (tick < 0 || clock < 0) Label("")
    }
}

/** Where `/traces` → `e` writes a turn as Markdown: next to the settings, in `exports/`. */
internal fun exportTrace(t: TurnTrace, chatTitle: String): java.nio.file.Path {
    val dir = ConfigStore.defaultPath().resolveSibling("exports")
    java.nio.file.Files.createDirectories(dir)
    val file = dir.resolve("trace-${t.chat}-turn${t.turn}.md")
    java.nio.file.Files.writeString(file, TraceFormat.markdown(t, chatTitle))
    return file
}

/** The list of turns (newest first) and, after Enter, one turn's tree: `/traces` in Chat and Usage → Traces. */
internal class TracesState {
    var index by mutableIntStateOf(0)
    var reading by mutableStateOf(false)
        private set
    val output = OutputState()

    fun open() { index = 0; reading = false }

    fun picked(list: List<TurnTrace>): TurnTrace? = list.getOrNull(index.coerceIn(0, (list.size - 1).coerceAtLeast(0)))

    /**
     * ↑↓ choose, Enter / → read the tree, Esc / ← back to the list; `c` copies the turn as Markdown, `e` writes it to a file ([act] gets the turn and the letter).
     * True when the key was used; Esc on the list is not (the caller closes the view), nor is a key the list has no use for.
     */
    fun handle(key: Key, list: List<TurnTrace>, act: (TurnTrace, Char) -> Unit): Boolean {
        val t = picked(list)
        if (reading) return when {
            key == Key.Escape || key == Key.Left -> { reading = false; true }
            key.char == 'c' || key.char == 'e' -> { if (t != null) act(t, key.char!!); true }
            else -> output.handle(key, letters = false)
        }
        return when {
            key == Key.Up -> { index = (index - 1).coerceAtLeast(0); true }
            key == Key.Down -> { index = (index + 1).coerceAtMost((list.size - 1).coerceAtLeast(0)); true }
            key == Key.Enter || key == Key.Right -> { if (t != null) { output.showTop(); reading = true }; true }
            key.char == 'c' || key.char == 'e' -> { if (t != null) act(t, key.char!!); true }
            else -> false
        }
    }
}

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
        val head = "${if (i == sel) "›" else " "} ${t.turn.toString().padStart(3)}  ${relativeTime(t.start).padEnd(9)} ${traceSummary(t)}$where  "
        val prompt = sanitizeForTerminal(t.prompt)
        val line = (head + prompt).let { if (it.length > width) it.take(width - 1) + "…" else it }
        val color = when {
            i == sel -> Palette.Cta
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

/** `/traces`: every turn of the chat now open, newest first; Enter reads a turn's tree. */
@Composable
internal fun TracesView(chat: ChatSession, state: TracesState, plain: Boolean) {
    val list = chat.traces.reversed()
    val t = state.picked(list)
    if (state.reading && t != null) {
        ScreenHeader("Trace", "turn ${t.turn} of “${chat.title}” · ${relativeTime(t.start)}")
        VGap()
        TraceTreeView(t, state.output, outputRows(fixed = 4), plain)
        return
    }
    ScreenHeader("Traces", "${list.size} turn${if (list.size == 1) "" else "s"} of “${chat.title}” · newest first · kept with the chat (at most ${com.arcana.brain.core.TraceStore.KEEP})")
    VGap()
    Panel("r rounds · t tool calls · ! problems · yours = waiting for your answer", accent = Palette.Blue) {
        TracesList(list, state.index, (outputRows(fixed = 8)).coerceAtLeast(3))
    }
}
