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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

// How messages are drawn in the conversation: replies, thoughts, sources, tool results, the Oracul's blocks, comparisons side by side, approvals. Split out of Chat.kt (proposal 0007, phase 8).

/** [text] cut into rows of at most [width] characters at spaces (a word longer than a row is cut), a line break starting a new row. */
internal fun wrapWords(text: String, width: Int): List<String> {
    val w = width.coerceAtLeast(8)
    val rows = ArrayList<String>()
    for (line in text.lines()) {
        var row = StringBuilder()
        for (word in line.split(' ').filter { it.isNotEmpty() }) {
            var rest = word
            while (rest.length > w) {
                if (row.isNotEmpty()) { rows += row.toString(); row = StringBuilder() }
                rows += rest.take(w); rest = rest.drop(w)
            }
            if (row.isNotEmpty() && row.length + 1 + rest.length > w) { rows += row.toString(); row = StringBuilder() }
            if (row.isNotEmpty()) row.append(' ')
            row.append(rest)
        }
        rows += row.toString()
    }
    return rows
}

/** A message as Chat draws it; [continued] is a further call of the reply above, drawn without the model's name again. */
internal class Shown(val message: ChatMessage, val continued: Boolean = false)

/**
 * [messages] in the order they are drawn: each result right under its call. A reply that asked for several tools is stored as the reply and then the results (that is what
 * the model reads), which on screen looks shuffled, so it is drawn call by call. Calls still waiting for their results stay together under the last one.
 */
internal fun inOrder(messages: List<ChatMessage>): List<Shown> = buildList {
    var i = 0
    while (i < messages.size) {
        val m = messages[i++]
        if (m.toolCalls.size < 2) { add(Shown(m)); continue }
        var n = 0
        while (n < m.toolCalls.size && messages.getOrNull(i + n)?.role == "tool") n++
        // one piece per answered call, and one for those not answered yet; the closing line (and the sources) go with the last
        val pieces = (0 until n).map { listOf(m.toolCalls[it]) } + listOfNotNull(m.toolCalls.drop(n).takeIf { it.isNotEmpty() })
        pieces.forEachIndexed { p, calls ->
            var piece = m.copy(toolCalls = calls)
            if (p > 0) piece = piece.copy(content = "", thinking = "")
            if (p < pieces.lastIndex) piece = piece.copy(stats = null, sources = emptyList(), sourcesCut = emptyList(), toolsUsed = emptyList())
            add(Shown(piece, continued = p > 0))
            if (p < n) add(Shown(messages[i + p]))
        }
        i += n
    }
}

/** The lines of one message; [entry] is the number of its first select-mode entry (a reply uses one per Markdown block). */
internal fun messageLines(app: AppContext, message: ChatMessage, entry: Int, width: Int, applyHint: Boolean = false, expandTools: Boolean = false, continued: Boolean = false, /** What to say under the first call while it runs; null = none is running. */ running: String? = null, /** The result below draws the change, so the call does not repeat its text. */ changeShown: Boolean = false): List<Line> {
    if (Compaction.isSummary(message)) return summaryLines(message, entry, app.config.plainGlyphs, width)
    OraculSteps.parse(message)?.let { return oraculStepLines(it, entry, app.config.plainGlyphs, width) }
    if (Oracul.isOpinion(message)) return opinionLines(message, entry, app.config, width, applyHint)
    // what Arcana sent in the user's name: marked as a system message (or left out), never shown as "You"
    if (Oracul.isSystemPrompt(message)) {
        if (app.config.systemMessages == "hidden") return emptyList()
        return buildList {
            val source = Oracul.systemSource(message) ?: "Arcana"
            // one selectable entry like any message, so the cursor never rests on rows that are not there
            add(Line(if (app.config.plainGlyphs) "[arcana -> model] $source" else "⚙ Arcana → model · $source", Palette.ConsoleLink, bold = true, entry = entry))
            wrapText(sanitizeForTerminal(message.content), (width - 2).coerceAtLeast(10)).forEach { add(Line("  $it", Palette.Muted, entry = entry)) }
            // where to change the text, for every message Arcana wrote (nothing is sent that cannot be found and changed)
            com.arcana.brain.core.PromptCatalog.nudgeOf(message.content)?.let { n -> add(Line("  ↳ Arcana wrote this, not you: it was sent to the model. Change it in Settings → Prompts → ${n.title}", Palette.Dim, entry = entry)) }
            add(Line(""))
        }
    }
    val user = message.role == "user"
    val config = app.config
    if (message.role == "tool") return toolResultLines(message, config.plainGlyphs, width, entry, expandTools)
    return buildList {
        if (user) {
            // Your messages sit on an amber band, so they stand apart from the model's answers.
            val band = Palette.UserBg
            add(Line("${ModelIcon.user(config.plainGlyphs)} You" + if (message.think.isEmpty()) "" else "  ·  ${if (config.plainGlyphs) "" else "✦ "}think ${message.think}", Palette.UserName, bold = true, background = band, entry = entry))
            wrapText(markPlaceholders(sanitizeForTerminal(message.content), config.plainGlyphs), width).forEach { add(Line(it, Palette.UserText, background = band, entry = entry, runs = markedRuns(it, Palette.UserText, Palette.Cta))) }
            message.noteNames.forEach { add(Line(Skills.chipLabel(it)?.let { chip -> sanitizeForTerminal(chip) } ?: "▤ ${sanitizeForTerminal(it.removeSuffix(".md"))}", Palette.UserName, background = band, entry = entry)) }
            // the same number as in the text, so it is clear which attachment each mark means
            fun attached(kind: MarkKind, names: List<String>, sizes: List<Long>, note: String = "") {
                val numbers = attachmentNumbers(message.content, kind, names.size)
                names.forEachIndexed { i, name ->
                    val mark = numbers.getOrNull(i)?.let { attachmentMark(kind, it, config.plainGlyphs) } ?: if (config.plainGlyphs) "${kind.word}:" else kind.glyph
                    val size = sizes.getOrNull(i)?.takeIf { it > 0 }?.let { " (${ImageFiles.size(it)})" }.orEmpty()
                    add(Line("$mark ${sanitizeForTerminal(name)}$size$note", Palette.UserName, background = band, entry = entry))
                }
            }
            attached(MarkKind.File, message.files.map { it.name }, message.files.map { it.size })
            attached(MarkKind.Picture, message.imageNames, message.imageSizes, if (message.images.isEmpty()) " (picture not kept)" else "")
            add(Line("", background = band, entry = entry))
        } else {
            // the header belongs to the reply's first entry (its first block, else its first tool call); a reply with neither has none, so it never borrows the next message's entry
            val blocks = parseMarkdown(message.content).size
            if (!continued) add(Line(ModelIcon.label(message.model.ifEmpty { config.model }, config.plainGlyphs), Palette.Accent, bold = true, entry = if (blocks > 0 || message.toolCalls.isNotEmpty()) entry else -1))
            addAll(thinkingLines(message.thinking, config.thinkingView, config.plainGlyphs, width))
            addAll(renderMarkdown(parseMarkdown(message.content), width, entry = { entry + it }, rich = config.renderMarkdown, plainGlyphs = config.plainGlyphs))
            // the tools it asked for, one line and one select entry each
            message.toolCalls.forEachIndexed { i, call ->
                // a call that leaves Arcana for an MCP server has its own mark and colour, so it is never taken for a built-in tool
                val outside = mcpName(call.name)
                val head = if (outside != null) "${mcpMark(config.plainGlyphs)} $outside" else "${if (config.plainGlyphs) "[tool]" else "⚙"} tool:${call.name}"
                // the arguments hang under the call behind a bar, one a line (the TODO and consult lines say what they do in words instead)
                val words = call.name == com.arcana.brain.core.TODO || call.name == com.arcana.brain.core.CONSULT
                val args = if (words) emptyList() else callArgs(call).filterNot { changeShown && it.first in CHANGE_ARGS }
                val after = if (words) "  " + sanitizeForTerminal(callSummary(call, config)) else ""
                val text = cut("$head$after", width)
                val color = when { outside != null -> Palette.Muted; call.name == com.arcana.brain.core.TODO -> TodoDone; else -> toolColor(call.name) }
                val headRuns = if (outside != null) mcpRuns(text.take(head.length), config.plainGlyphs, color)
                    else {
                        val tag = (head.length - call.name.length).coerceAtMost(text.length)
                        val end = head.length.coerceAtMost(text.length)
                        val name = if (call.name == com.arcana.brain.core.ASK_USER) text.substring(tag, end).mapIndexed { n, ch -> Run(ch.toString(), askColors[n % askColors.size], style = TextStyle.Bold) }
                            else listOf(Run(text.substring(tag, end), color, style = TextStyle.Bold))
                        // the icon takes the tool's colour (cyan, the first of them, for `ask_user`); only `tool:` stays slate
                        val icon = (tag - "tool:".length).coerceAtLeast(0)
                        listOf(Run(text.take(icon), color, style = TextStyle.Bold), Run(text.substring(icon, tag), ToolTag, style = TextStyle.Bold)) + name
                    }
                add(Line(text, color, entry = entry + blocks + i, runs = headRuns + Run(text.drop(head.length), Palette.Muted)))
                if (args.isNotEmpty()) {
                    val shown = args.take(MAX_ARGS)
                    // each argument is a line at a prompt in the tool's colour: `› name  value`, a shell command as `$ …`
                    val pad = shown.filter { it.first != "command" }.maxOfOrNull { it.first.length } ?: 0
                    val prompt = if (config.plainGlyphs) ">" else "›"
                    val promptColor = if (outside != null) McpColor else color
                    fun row(mark: String, name: String, value: String) {
                        val head = "    $mark "
                        val line = cut(head + name + value, width)
                        add(Line(line, Palette.Muted, entry = entry + blocks + i, runs = listOf(Run(line.take(head.length), promptColor), Run(line.drop(head.length).take(name.length), ToolTag), Run(line.drop(head.length + name.length), Palette.Text))))
                    }
                    shown.forEach { (key, value) -> if (key == "command") row("$", "", value) else row(prompt, key.padEnd(pad) + "  ", quoted(key, value)) }
                    if (args.size > MAX_ARGS) row(prompt, "… ${args.size - MAX_ARGS} more", "")
                }
                if (i == 0 && running != null) add(Line(cut("    $running", width), Palette.Cta, entry = entry + blocks + i))
            }
            // the notes the answer was built from, when the vault was searched
            if (message.sources.isNotEmpty()) {
                addAll(sourceLines(message, config.plainGlyphs, width))
                // notes longer than Chars per note were shown to the model only in part: the answer may miss what is further down
                if (message.sourcesCut.isNotEmpty()) wrapText("${if (config.plainGlyphs) "!" else "⚠"} Only the start was read of: " + message.sourcesCut.joinToString(", ") { sanitizeForTerminal(it.removeSuffix(".md")) } + " (Settings → Search → Chars per note)", width).forEach { add(Line(it, Palette.Warn)) }
            }
            // the tools the model used for this answer, so it is plain which instruments were at work
            val (outside, own) = message.toolsUsed.partition { it.startsWith(com.arcana.brain.core.mcp.McpTools.PREFIX) }
            if (own.isNotEmpty()) add(Line("${if (config.plainGlyphs) "tools" else "⚙ tools"}: ${own.joinToString(" · ")}".take(width), Palette.ConsoleTool))
            if (outside.isNotEmpty()) {
                val text = "${mcpMark(config.plainGlyphs)} ${outside.joinToString(" · ") { mcpName(it.substringBefore(" (")) + it.substring(it.substringBefore(" (").length) }}".take(width)
                add(Line(text, Palette.Muted, runs = mcpRuns(text, config.plainGlyphs, Palette.Muted)))
            }
            // the closing line of a finished reply: Done, time, tokens, speed
            message.stats?.let { add(replyFooter(it, config.plainGlyphs, step = message.toolCalls.isNotEmpty())) }
        }
        // the gap after a message belongs to no entry, so the cursor never rests on it
        add(Line(""))
    }
}

/**
 * What a reasoning model thought, kept apart from its answer: nothing ([view] "hidden"), one dim line with the length ("summary"), or all of it,
 * dimmed, under a header ("full"). These lines belong to no select entry, so copying takes only the answer.
 */
internal fun thinkingLines(thinking: String, view: String, plain: Boolean, width: Int): List<Line> {
    val text = thinking.trim()
    if (text.isEmpty() || view == "hidden") return emptyList()
    val words = text.split(Regex("\\s+")).size
    val mark = if (plain) "..." else "◌"
    val header = "$mark thinking · $words ${if (words == 1) "word" else "words"}"
    if (view != "full") return listOf(Line(header, Palette.ConsoleDim))
    return listOf(Line(header, Palette.ConsoleDim, bold = true)) + wrapText(sanitizeForTerminal(text), (width - 2).coerceAtLeast(10)).map { Line("  $it", Palette.ConsoleDim) } + Line("")
}

/**
 * The notes an answer is built from, one per line, so the list can be read: `Sources (3) · vault search: keywords + meaning`, then `▤ Title` with, in a dim run, how it came to the answer
 * (`read` = the model opened it, `context` = it was sent with the question; and how it was found, with its evidence: `keywords + meaning · words 3/3 · similarity 0.64`).
 */
internal fun sourceLines(message: ChatMessage, plain: Boolean, width: Int): List<Line> = buildList {
    val head = "Sources (${message.sources.size})" + (if (message.sourcesBy.isEmpty()) "" else "  ·  vault search: ${message.sourcesBy}")
    add(Line(head.take(width), Palette.Accent, bold = true))
    message.sources.forEachIndexed { i, path ->
        val title = sanitizeForTerminal(path.removeSuffix(".md").substringAfterLast('/'))
        val info = message.sourcesInfo.getOrNull(i).orEmpty()
        val mark = if (plain) "-" else "▤"
        val text = "  $mark $title" + if (info.isEmpty()) "" else "   $info"
        add(Line(text.take(width), Palette.Accent, runs = listOf(Run("  $mark $title", Palette.Accent), Run(if (info.isEmpty()) "" else "   $info", Palette.Muted))))
    }
}

/** A tool call of the Oracul, quiet and dim like a tool's own lines but in the Oracul's colour: `Ψ model  tool  what it was about`, then `↳ ✓ how it ended`. */
internal fun oraculStepLines(step: OraculSteps.Step, entry: Int, plain: Boolean, width: Int): List<Line> {
    if (step.status == OraculSteps.START) {
        // the heading of what follows: who is working and why, so the steps below are not taken for the chat model's own
        val text = "${if (plain) "*" else Oracul.GLYPH} ${sanitizeForTerminal(step.model)} ${sanitizeForTerminal(step.summary)}".trim()
        return listOf(Line(text.take(width), Palette.Blue, bold = true, entry = entry))
    }
    val failed = step.status != OraculSteps.OK
    val head = "${if (plain) "*" else Oracul.GLYPH} ${sanitizeForTerminal(step.model)}  ${step.tool}  ${sanitizeForTerminal(step.summary)}".trim()
    val mark = if (plain) (if (failed) "x" else "ok") else if (failed) "✕" else "✓"
    val size = if (step.status == OraculSteps.OK && step.size > 80) "  (${step.size} characters)" else ""
    val said = when (step.status) {
        OraculSteps.DENIED -> "you did not allow it"
        else -> sanitizeForTerminal(step.outcome).ifEmpty { "done" }
    }
    val room = (width - 8 - size.length).coerceAtLeast(10)
    val arrow = "  ${if (plain) "->" else "↳"} $mark "
    // a failure is worth reading whole (two lines); a success is a quiet single line
    val said2 = if (failed && said.length > room) said.drop(room).take(room) else ""
    return listOfNotNull(
        Line("  ".plus(head).take(width), Palette.Blue, entry = entry),
        Line("  ".plus(arrow.trimStart()).plus(said.take(room)).plus(size).take(width), if (failed) Palette.Red else Palette.Muted, entry = entry),
        said2.takeIf { it.isNotEmpty() }?.let { Line("      $it".take(width), Palette.Red, entry = entry) },
        Line(""),
    )
}

/** What the Oracul said: a header with the model(s), then the text as Markdown, dimmed apart from its own colours. The whole block is one entry for select mode. */
internal fun opinionLines(message: ChatMessage, entry: Int, config: AppConfig, width: Int, applyHint: Boolean): List<Line> = buildList {
    // a comparison in the window is drawn as columns when the setting says so and every column is wide enough to read
    val comparison = if (config.comparisonView == "side") Oracul.comparisonParts(message) else null
    val columns = comparison != null && columnCount(comparison.answers.size, width) >= 2
    // a verdict is the judge model's own words: it wears that model's family glyph, like a reply does; the other helper blocks keep the Oracul's
    val glyph = if (Oracul.isVerdict(message)) ModelIcon.of(Oracul.title(message).substringAfter("· ", "").trim(), config.plainGlyphs) else if (config.plainGlyphs) "*" else Oracul.GLYPH
    val title = "$glyph ${sanitizeForTerminal(Oracul.title(message))}"
    // over columns the model names in the title wear the colours of their columns
    if (columns && comparison != null) add(Line(title, Palette.Blue, bold = true, entry = entry, runs = comparisonTitleRuns(title, comparison)))
    else add(Line(title, Palette.Blue, bold = true, entry = entry))
    if (comparison != null && columns) {
        addAll(sideBySide(comparison, entry, config, width))
        add(Line(""))
        return@buildList
    }
    // the worker's own sentence that introduces a review is for the model, not for the reader
    val body = Oracul.body(message)
    addAll(renderMarkdown(parseMarkdown(body), width, entry = { entry }, rich = config.renderMarkdown, plainGlyphs = config.plainGlyphs))
    // while nobody has answered it: how to act on it (nothing is applied by itself)
    if (applyHint) add(Line("› /revise: the main model corrects its answer with this  ·  or just carry on".take(width), Palette.Hint, entry = -1))
    add(Line(""))
}

/** A compaction summary: a dim divider, the summary, and a line saying the model no longer sees what is above. */
internal fun summaryLines(message: ChatMessage, entry: Int, plain: Boolean, width: Int): List<Line> = buildList {
    val rule = if (plain) "-" else "─"
    val title = " ${if (plain) "" else "◌ "}compacted: the model sees this summary instead of the messages above "
    add(Line((rule.repeat(3) + title + rule.repeat(width)).take(width), Palette.ConsoleDim, bold = true, entry = entry))
    wrapText(sanitizeForTerminal(Compaction.summaryText(message)), width).forEach { add(Line(it, Palette.ConsoleDim, entry = entry)) }
    add(Line(rule.repeat(width), Palette.ConsoleDim, entry = entry))
    add(Line(""))
}

/** What select mode can pick in [m]: your message as one entry, a reply as its Markdown blocks, tool results as none. */
internal fun entriesOf(m: ChatMessage, hideSystem: Boolean = false): List<String> = if (Oracul.isSystemPrompt(m)) {
    // what Arcana sent in your name: an entry only while it is drawn (Settings → Console → system messages), so a hidden one is never ticked or copied unseen
    if (hideSystem) emptyList() else listOf("System · ${Oracul.systemSource(m)} → model:\n${m.content.trim()}")
} else when (m.role) {
    // what the Oracul did with a tool: one entry, so it can be copied
    OraculSteps.ROLE -> listOf(OraculSteps.parse(m)?.let { OraculSteps.text(it) } ?: m.content)
    "user" -> listOf(m.content)
    // a tool result is one entry, so it can be selected and copied like an answer
    "tool" -> listOf("${m.toolName ?: "tool"} result:\n${m.content.trim()}")
    // a reply: its Markdown blocks, then one entry per tool call (what it asked for), in the order they are drawn
    else -> parseMarkdown(m.content).map { it.raw } + m.toolCalls.map { "${it.name}  ${callSummary(it)}".trim() }
}

/** The one thing a tool call is about, for its line in the chat: its path, query or title. */
internal fun callSummary(call: ToolCall, config: AppConfig? = null): String {
    val args = call.arguments
    if (call.name == com.arcana.brain.core.CONSULT && config != null) {
        val stage = (args["stage"] as? JsonPrimitive)?.contentOrNull.orEmpty().trim().lowercase()
        val kind = com.arcana.brain.core.Flow.consultKind(stage) ?: return stage
        val model = com.arcana.brain.core.Flow.consultModel(config, kind)
        return if (model.isEmpty()) "$stage → no model set" else "$stage → $model (${com.arcana.brain.core.Flow.consultSource(config, kind)})"
    }
    if (call.name == com.arcana.brain.core.TODO) {
        val list = com.arcana.brain.core.Todos.parse(com.arcana.brain.core.Todos.text(args["items"]))
        return if (list.isEmpty()) (if (com.arcana.brain.core.Todos.clears(args["items"])) "clear the list" else "update the list") else "${list.size} items, ${com.arcana.brain.core.Todos.doneCount(list)} done"
    }
    val key = ARG_ORDER.filter { args[it] != null }
    if (key.isEmpty()) return ""
    // a search names what it looks for and where; the others have one subject
    return key.take(2).joinToString("  ") { (args[it] as? JsonPrimitive)?.contentOrNull.orEmpty().replace('\n', ' ') }.trim()
}

/** The arguments that say most about a call, first; any other follows in the order the model gave. */
private val ARG_ORDER = listOf("command", "url", "question", "from", "path", "query", "pattern", "name", "glob", "title", "folder", "reason", "seconds")

/** Arguments that carry a whole text: a long one is counted, not quoted. */
private val TEXT_ARGS = setOf("content", "text", "body", "old_text", "new_text", "markdown", "code")

private const val MAX_ARGS = 5

/** The arguments that carry the new text of a file change. */
private val CHANGE_ARGS = setOf("edits", "old", "new", "content", "patch")

/** A call's arguments as name and one-line value, for its lines in the chat; an empty one is left out. */
internal fun callArgs(call: ToolCall): List<Pair<String, String>> =
    call.arguments.entries.sortedBy { e -> ARG_ORDER.indexOf(e.key).let { if (it < 0) ARG_ORDER.size else it } }.mapNotNull { (key, element) ->
        val raw = when (element) {
            is JsonPrimitive -> element.contentOrNull.orEmpty()
            is JsonArray -> element.joinToString(", ") { (it as? JsonPrimitive)?.contentOrNull ?: it.toString() }
            else -> element.toString()
        }.trim()
        val value = if (key in TEXT_ARGS && (raw.length > 80 || '\n' in raw)) "${raw.length} characters" else raw.replace(Regex("\\s+"), " ")
        if (value.isEmpty()) null else sanitizeForTerminal(key) to sanitizeForTerminal(value)
    }

/** A value with spaces in quotes, as a shell would want it; a command and a counted text stay as they are. */
internal fun quoted(key: String, value: String): String =
    if (key == "command" || ' ' !in value || (key in TEXT_ARGS && value.endsWith(" characters"))) value else "\"$value\""

private fun cut(text: String, width: Int): String = if (text.length <= width) text else text.take((width - 1).coerceAtLeast(0)) + "…"

/** [text] with every `⧉ mcp:server ›` in bold MCP colour, the indicator of a call that leaves Arcana, and the rest in [rest]. */
private fun mcpRuns(text: String, plain: Boolean, rest: com.jakewharton.mosaic.ui.Color): List<Run> {
    val indicator = Regex("(?:${Regex.escape(mcpMark(plain))} )?mcp:\\S+ ›")
    val runs = mutableListOf<Run>()
    var at = 0
    indicator.findAll(text).forEach { m ->
        if (m.range.first > at) runs += quiet(text.substring(at, m.range.first), rest)
        runs += Run(m.value, McpColor, style = TextStyle.Bold)
        at = m.range.last + 1
    }
    // a line cut before its "›" still starts with the mark in colour
    if (runs.isEmpty()) return listOf(Run(text, McpColor, style = TextStyle.Bold))
    return runs + if (at < text.length) quiet(text.substring(at), rest) else emptyList()
}

/** [text] in [color], with the server's `◎ read` / `✎ write` dimmer than the words around it. */
private fun quiet(text: String, color: com.jakewharton.mosaic.ui.Color): List<Run> {
    val mark = listOf(" ◎ read", " ✎ write").firstOrNull { it in text } ?: return listOf(Run(text, color))
    return listOf(Run(text.substringBefore(mark), color), Run(mark, Palette.Dim), Run(text.substringAfter(mark), color))
}

/** `mcp:server › tool` for a tool of an MCP server, null for a built-in one. */
private fun mcpName(tool: String): String? = com.arcana.brain.core.mcp.McpTools.label(tool)

/** The mark of everything that comes from an MCP server (the same as in the "/" menu). */
private fun mcpMark(plain: Boolean): String = if (plain) "[mcp]" else "⧉"

/** A numbered row of the list a `todo` call answers with (the line after them, "1 of 2 done", is not one). */
private val TODO_ROW = Regex("""^\d+\. """)

/** The result of a tool, as a quiet line (or two) under the call: ✓ with what happened, ✕ with why not. */
/** Lines of one result shown when the results are expanded (`e` while browsing); the rest is counted. */
internal const val EXPANDED_RESULT_LINES = 40

internal fun toolResultLines(message: ChatMessage, plain: Boolean, width: Int, entry: Int = -1, expand: Boolean = false): List<Line> {
    // outside material is wrapped in <untrusted> tags for the model: the user is shown what is inside them
    val raw = message.content.trim()
    val text = if (raw.startsWith("<untrusted source=") && raw.endsWith("</untrusted>")) raw.substringAfter("\n").removeSuffix("</untrusted>").trim() else raw
    val mcp = message.toolName?.startsWith(com.arcana.brain.core.mcp.McpTools.PREFIX) == true
    // the task list is shown whole: it is the plan the user follows along
    if (message.toolName == com.arcana.brain.core.TODO && !text.startsWith("Error:")) {
        val items = text.lineSequence().takeWhile { TODO_ROW.containsMatchIn(it) }.map { sanitizeForTerminal(it) }.toList()
        val summary = text.lineSequence().drop(items.size).firstOrNull().orEmpty()
        return items.map { l -> resultLine(if (plain) l else l.replace("[x]", "☑").replace("[~]", "▸").replace("[ ]", "☐"), if ("[~]" in l) TodoActive else if ("[x]" in l) TodoDone else TodoOpen, width, entry, plain, bold = "[~]" in l) } +
            listOf(resultLine(sanitizeForTerminal(summary), TodoDone, width, entry, plain), Line(""))
    }
    val failed = text.startsWith("Error:") || text.startsWith("The user denied") || text.startsWith("The user did not allow") ||
        text.startsWith("Timed out") || (text.startsWith("exit code ") && !text.startsWith("exit code 0"))
    // a web search says who answered it; the words are already under the call
    val search = if (message.toolName == "web_search" && !failed) com.arcana.brain.core.WebSearch.summary(text) else null
    val first = if (search != null) "${search.first} · ${search.second}" else sanitizeForTerminal(if (mcp) text.take(400).replace(Regex("\\s+"), " ") else text.lineSequence().firstOrNull().orEmpty())
    val diff = message.diff.takeIf { !failed }.orEmpty()
    val size = if (diff.isNotEmpty()) diffCounts(diff).let { if (it.isEmpty()) "" else "  ($it)" }
        else if (text.length > 80 || '\n' in text) "  (${text.length} characters · ${if (expand) "e folds" else "Esc, e unfolds"})" else ""
    val mark = if (plain) (if (failed) "x" else "ok") else if (failed) "✕" else "✓"
    val from = if (mcp) "${mcpMark(plain)} " else ""
    val body = "  ${if (plain) "->" else "↳"} $mark $from${first.take((width - 8 - from.length - size.length).coerceAtLeast(10))}$size"
    // what the tool left out, said plainly: the model was not given it, and a character count hides that
    val cut = com.arcana.brain.core.ToolCuts.marker(text)
    // a result of an MCP server carries only its mark in colour; a failure stays red as a whole
    val shown = body.take(width)
    val at = if (mcp && !failed) shown.indexOf(from) else -1
    // the counts of a change are coloured like its rows
    val counts = if (diff.isEmpty()) null else Regex("\\(\\+\\d+ −\\d+\\)$").find(shown)
    val runs = if (counts != null) {
        val (added, removed) = counts.value.drop(1).dropLast(1).split(' ')
        listOf(Run(shown.take(counts.range.first + 1), Palette.Muted), Run(added, Palette.Green), Run(" ", Palette.Muted), Run(removed, Palette.Red), Run(")", Palette.Muted))
    } else if (search != null && search.first in shown) {
        val name = shown.indexOf(search.first)
        listOf(Run(shown.take(name), Palette.Muted), Run(search.first, toolColor("web_search"), style = TextStyle.Bold), Run(shown.drop(name + search.first.length), Palette.Muted))
    } else if (at < 0) null else listOf(Run(shown.take(at), Palette.Muted), Run(mcpMark(plain), McpColor), Run(shown.drop(at + mcpMark(plain).length), Palette.Muted))
    val lines = mutableListOf(Line(shown, if (failed) Palette.Red else Palette.Muted, entry = entry, runs = runs))
    // a file change shows what changed instead of the text the model got
    if (diff.isNotEmpty()) lines += diffLines(diff, width, entry, expand, plain)
    else if (expand && (text.length > 80 || '\n' in text)) {
        val all = text.lines().flatMap { l -> wrapText(sanitizeForTerminal(l), (width - 6).coerceAtLeast(10)).ifEmpty { listOf("") } }
        all.take(EXPANDED_RESULT_LINES).forEach { lines += resultLine(it, Palette.Dim, width, entry, plain) }
        if (all.size > EXPANDED_RESULT_LINES) lines += resultLine("… ${all.size - EXPANDED_RESULT_LINES} more lines (e folds the results; /traces has them whole)", Palette.Orange, width, entry, plain)
    }
    if (cut != null) lines += resultLine("${if (plain) "[cut]" else "✂"} ${sanitizeForTerminal(cut)}", Palette.Orange, width, entry, plain)
    return lines + Line("")
}

/**
 * The rows of a change or command waiting for an answer, cut to [max] with a note of how many are left out. An entry may hold line breaks (a command of many
 * lines): each is a row of its own here, or the dialog would grow past its place and push the buttons off the screen.
 */
internal fun approvalLines(a: ChatSession.Approval, max: Int): List<String> = dialogRows(a.lines, max)

internal fun dialogRows(entries: List<String>, max: Int): List<String> {
    val rows = entries.flatMap { it.replace("\r\n", "\n").replace('\r', '\n').split('\n') }
    return if (rows.size <= max) rows else rows.take(max - 1) + "… ${rows.size - max + 1} more lines"
}

/** How many lines of a change fit above the buttons: about a third of the screen, at least 8. */
@Composable
internal fun approvalMax(reserve: Int = 0): Int = (LocalContentHeight.current / 3 - reserve).coerceIn(5, 24)

internal fun approvalActions(a: ChatSession.Approval) = listOfNotNull(
    ActionItem("y", a.yes, accent = Palette.Cta),
    ActionItem("n", if (a.tool == "access" || a.tool == "steps" || a.tool == "memory" || a.tool == "mode" || a.tool == "pull") "Not now" else "Deny"),
    if (a.always) ActionItem("a", a.alwaysLabel ?: "Always this session") else null,
)

/** The whole conversation as Markdown: a heading per speaker. */
internal fun transcript(messages: List<ChatMessage>, model: String): String =
    messages.filter { it.role != "tool" && !it.displayOnly && !(it.toolCalls.isNotEmpty() && it.content.isBlank()) }.joinToString("\n\n") {
        val attached = (it.imageNames + it.files.map { f -> f.name } + it.noteNames.map { n -> "[[${n.removeSuffix(".md")}]]" }).let { a -> if (a.isEmpty()) "" else "\n\n_Attached: ${a.joinToString(", ")}_" }
        val sources = if (it.sources.isEmpty()) "" else "\n\n_Sources: ${it.sources.joinToString(", ") { s -> "[[${s.removeSuffix(".md")}]]" }}_"
        if (Oracul.isOpinion(it)) "## ${Oracul.title(it)}\n\n${Oracul.body(it)}"
        else if (Compaction.isSummary(it)) "## Summary of the earlier conversation (compacted)\n\n${Compaction.summaryText(it)}"
        else "## ${if (it.role == "user") "You" else model}\n\n${it.content.trim()}$attached$sources"
    }

/** The narrowest an answer column may be before the comparison is stacked instead. */
internal const val MIN_COLUMN = 38

/** How many answers fit in a row of [width] cells: up to three, each at least [MIN_COLUMN] wide with a 3-cell gutter between them. */
internal fun columnCount(answers: Int, width: Int): Int = minOf(answers, 3, (width + 3) / (MIN_COLUMN + 3))

/** What a line is made of, as runs (so two lines can be joined into one row), and how many cells it takes. */
internal fun runsOf(line: Line): List<Run> = line.runs ?: listOf(Run(line.text, if (line.color == Color.Unspecified) Palette.ConsoleText else line.color, line.background, if (line.bold) TextStyle.Bold else TextStyle.Unspecified))

/** The colour of the n-th answer of a comparison: the main model's is the accent, the Oracul models' follow the palette. Used by the column pills and the title. */
internal fun partColor(comparison: Oracul.Comparison, index: Int): Color {
    val palette = listOf(Palette.Blue, Palette.Cta, Palette.Green)
    return if (comparison.answers[index].main) Palette.Accent else palette[(index - 1).coerceAtLeast(0) % palette.size]
}

/** The comparison's title with each model name in the colour of its column and the judge's in the verdict's orange; `Ψ Comparison` keeps the title's blue and the words between the names are muted. */
internal fun comparisonTitleRuns(title: String, comparison: Oracul.Comparison): List<Run> {
    // `Ψ Comparison` keeps the title's blue; what follows is muted, with the names coloured
    val head = title.indexOf(" · ").let { if (it < 0) 0 else it }
    val judgedAt = title.lastIndexOf("judged by ").let { if (it < 0) title.length else it + "judged by ".length }
    val spans = ArrayList<Triple<Int, Int, Color>>()
    spans += Triple(0, head, Palette.Blue)
    var cursor = head
    comparison.answers.forEachIndexed { i, part ->
        val at = title.indexOf(part.name, cursor)
        if (at >= 0 && at + part.name.length <= judgedAt) { spans += Triple(at, at + part.name.length, partColor(comparison, i)); cursor = at + part.name.length }
    }
    if (judgedAt < title.length) spans += Triple(judgedAt, minOf(title.length, judgedAt + comparison.judge.length), Palette.Orange)
    val runs = ArrayList<Run>()
    var at = 0
    for ((from, to, color) in spans) {
        if (to <= from) continue
        if (from > at) runs += Run(title.substring(at, from), Palette.Muted, Color.Unspecified, TextStyle.Bold)
        runs += Run(title.substring(from, to), color, Color.Unspecified, TextStyle.Bold)
        at = to
    }
    if (at < title.length) runs += Run(title.substring(at), Palette.Muted, Color.Unspecified, TextStyle.Bold)
    return runs
}

/**
 * A comparison as columns: a coloured pill with the model's name over each answer (the main model's, then the Oracul models', each in its
 * own colour), the answers next to each other with a dim bar between them, and the judge's verdict under them across the whole width.
 * More answers than columns continue in further rows of columns.
 */
internal fun sideBySide(comparison: Oracul.Comparison, entry: Int, config: AppConfig, width: Int): List<Line> = buildList {
    val plain = config.plainGlyphs
    val columns = columnCount(comparison.answers.size, width)
    val gutter = 3
    val cw = (width - gutter * (columns - 1)) / columns
    fun pill(text: String, color: Color) = Run(" $text ", Palette.Ink, color, TextStyle.Bold)
    comparison.answers.chunked(columns).forEach { rowOfParts ->
        val cells = rowOfParts.map { part ->
            val index = comparison.answers.indexOf(part)
            val color = partColor(comparison, index)
            val glyph = if (plain) "*" else if (part.main) ModelIcon.of(part.name) else Oracul.GLYPH
            val label = sanitizeForTerminal("$glyph ${part.name} · ${if (part.main) "main" else "oracul"}").take(cw - 2)
            val rule = Line((if (plain) "-" else "─").repeat(cw), color, entry = entry)
            val body = renderMarkdown(parseMarkdown(part.text), cw, entry = { entry }, rich = config.renderMarkdown, plainGlyphs = plain)
                .dropWhile { it.text.isBlank() && it.runs == null }.dropLastWhile { it.text.isBlank() && it.runs == null }
            listOf(Line(label, color, bold = true, entry = entry, runs = listOf(pill(label, color)))) + rule + body
        }
        for (row in 0 until (cells.maxOf { it.size })) {
            val runs = ArrayList<Run>()
            val text = StringBuilder()
            cells.forEachIndexed { c, cell ->
                val line = cell.getOrNull(row)
                val own = if (line == null) emptyList() else runsOf(line)
                val used = line?.let { l -> l.runs?.sumOf { it.text.length } ?: l.text.length } ?: 0
                if (c > 0) { runs += Run(" ${if (plain) "|" else "│"} ", Palette.ConsoleDim); text.append(" | ") }
                runs += own
                line?.let { text.append(it.text) }
                if (c < cells.size - 1 && used < cw) { runs += Run(" ".repeat(cw - used), Palette.ConsoleText, line?.fill ?: Color.Unspecified); text.append(" ".repeat(cw - used)) }
            }
            add(Line(text.toString(), entry = entry, runs = runs))
        }
        add(Line("", entry = entry))
    }
    // the judge speaks across the whole width, in a colour of its own so it is the thing the eye goes to
    val verdictLabel = sanitizeForTerminal("${if (plain) "=" else "⚖"} Verdict · ${comparison.judge}").take(width - 2)
    add(Line(verdictLabel, Palette.Orange, bold = true, entry = entry, runs = listOf(pill(verdictLabel, Palette.Orange))))
    addAll(renderMarkdown(parseMarkdown(comparison.verdict), width, entry = { entry }, rich = config.renderMarkdown, plainGlyphs = plain))
}

/** The line under a call that is running: a turning mark, how long it has run, and the last line it printed. */
internal fun runningLine(seconds: Long, millis: Long, last: String, plain: Boolean, width: Int = Int.MAX_VALUE): String {
    val mark = if (plain) "..." else "⠋⠙⠹⠸⠼⠴⠦⠧⠇⠏"[((millis / 500) % 10).toInt()].toString()
    val time = if (seconds < 60) "${seconds}s" else "${seconds / 60}m ${(seconds % 60).toString().padStart(2, '0')}s"
    val head = "$mark running · $time"
    return head + if (last.isBlank()) "" else " · ${middleCut(sanitizeForTerminal(last.trim()), (width - head.length - 3).coerceAtLeast(20))}"
}

/** [text] in at most [max] characters: the home folder as `~`, and a longer line loses its middle, so the end (the name of a file, a result) stays readable. */
internal fun middleCut(text: String, max: Int, home: String = System.getProperty("user.home")): String {
    val short = if (home.length > 1) text.replace("$home/", "~/") else text
    if (short.length <= max) return short
    val start = (max - 1) / 3
    return short.take(start) + "…" + short.takeLast(max - 1 - start)
}
