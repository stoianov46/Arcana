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
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

// The Chat's "/" menu (commands, skills, tools, their state badges) and its key map. Split out of Chat.kt (proposal 0007, phase 8).

/** One entry of the menu that opens when a message starts with "/": a command, or a tool (which writes the start of a request for it). */
internal class SlashItem(
    val name: String, val hint: String, val tool: Boolean, val skill: Boolean = false,
    val kind: SlashKind = if (skill) SlashKind.Skill else if (tool) SlashKind.Read else SlashKind.Command,
    /** An example of how to type it with its text (`/revise focus on the typo`), shown under the highlighted entry; blank for a command that takes no text. */
    val usage: String = "",
    /** Other names that find it in the menu and run it (`/think` for `/effort`: the old name keeps working). */
    val aliases: List<String> = emptyList(),
    /** What the menu shows instead of [name] when that is not readable (`files › read_file` for `mcp__files__read_file`); [name] is still what is typed and matched. */
    val label: String? = null,
)

/** What a request for each tool might look like when typed after its name (`/read_note Trip Planner`); blank = it needs nothing. */
internal val ToolExamples = mapOf(
    "search_notes" to "oracul second opinion", "list_notes" to "Skills", "read_note" to "Trip Planner", "create_note" to "Ideas/Weekend plan with three bullet points",
    "append_to_note" to "Trip Planner: add a packing list", "set_properties" to "Trip Planner status: done", "add_tags" to "Trip Planner travel, 2026",
    "add_memory" to "I prefer short answers", "add_session_rule" to "do not commit without approval", "use_skill" to "coingecko-forecast", "wait" to "5 seconds", "web_search" to "ollama context window size",
    "fetch_url" to "https://example.com/page", "http_request" to "GET https://api.example.com/status", "run_command" to "ls -la ~/Downloads",
    "search_flights" to "LHR to JFK on 10 March, back 17 March, nonstop", "flight_calendar" to "cheapest day in March from LHR to JFK, 7 nights",
    "git_status" to "in ~/projects/app", "git_log" to "last 5 commits in ~/projects/app", "git_diff" to "in ~/projects/app", "list_dir" to "~/Downloads",
    "find_files" to "*.md in ~/Documents", "grep_files" to "TODO in ~/projects/app", "read_file" to "~/projects/app/README.md", "cat" to "~/projects/app/README.md",
    "write_file" to "~/notes.txt with the text hello", "edit_file" to "README.md: change the title to Arcana", "delete_path" to "~/old/notes.txt", "move_path" to "a.txt to ~/Archive/a.txt",
)

/**
 * The usage line of a tool in the slash menu: `e.g. /read_note Trip Planner` from [ToolExamples], else its required arguments in angle
 * brackets (`/name <path> <content>`), else a note that it needs no text.
 */
internal fun toolUsage(name: String, required: List<String>): String = when {
    name in ToolExamples -> "e.g. /$name ${ToolExamples.getValue(name)}"
    required.isNotEmpty() -> "usage: /$name ${required.joinToString(" ") { "<$it>" }}"
    else -> "needs no text: just /$name"
}

internal val SlashCommands = listOf(
    SlashItem("/new", "Start a new chat (this one stays in /history)", false),
    SlashItem("/history", "Reopen an earlier chat from the saved ones (pick from a list)", false),
    SlashItem("/save", "Save this chat as a note in the vault (also Ctrl+S)", false),
    SlashItem("/note", "Attach a vault note to your next message (or type @ in the field)", false),
    SlashItem("/image", "Attach a picture or a text file to your next message (also Ctrl+O)", false),
    SlashItem("/vault", "On/off: each question searches your notes and the answer cites them", false),
    SlashItem("/tools", "On/off: let the model search, read and change notes and files (asks first)", false),
    SlashItem("/tools-internal", "On/off: the tool that reads Arcana's own data (eval_results); off makes every request smaller", false),
    SlashItem("/tools-worklog", "On/off: the tools that add, close and reopen work items (add_work, update_work)", false),
    SlashItem("/tools-travel", "On/off: the flight tools (search_flights, flight_calendar); they also need Web pages on", false),
    SlashItem("/oracul", "Ask the Oracul model for a second opinion on the last answer", false, usage = "e.g. /oracul qwen3:30b   (ask that model just this once)"),
    SlashItem("/revise", "The main model revises its answer using the Oracul's opinion", false, usage = "e.g. /revise focus on the edge case   (your note is added)"),
    SlashItem("/takeover", "The Oracul model finishes the turn the main model failed (Esc cancels)", false),
    SlashItem("/compare", "The Oracul answers too and a judge compares the answers", false, usage = "e.g. /compare qwen3:30b   (answer with that model instead)"),
    SlashItem("/compact", "Summarize the older part of this chat to free the context window", false),
    SlashItem("/mode", "Cycle the tools mode: ask (each change asks), auto (runs at once), plan (read-only)", false),
    SlashItem("/undo", "Take back the last file change the model made (a file you changed since is never overwritten)", true, usage = "/undo   (/undo 3 takes back the last three, /undo all every file change of this chat)"),
    SlashItem("/fence", "Fence this chat to one folder: files and shell stay inside it", false, usage = "/fence ArcanaRuns/run1   (/fence off removes it, /fence shows it)"),
    SlashItem("/autorun", "On/off: run shell commands without asking (needs Settings → Tools → Shell commands)", false),
    SlashItem("/model", "Switch the chat model: pick from the installed ones, or name one; the chat stays", false, usage = "/model qwen3:30b   or /model qwen3:30b --retry  (and run your last message again)   or just /model to pick"),
    SlashItem("/effort", "Reasoning effort for the next message: pick from the levels this model offers (Ctrl+G)", false, usage = "/effort xhigh   or just /effort to pick from the list", aliases = listOf("/think")),
    SlashItem("/sampling", "How the model picks its next word: temperature, top P, top K, min P, penalties (Ctrl+R)", false, usage = "/sampling   or /sampling model  (the model's own defaults)  or /sampling custom"),
    SlashItem("/memory", "Open ARCANA.md (your standing instructions) in your editor; /memory check audits it", false, usage = "e.g. /memory check   (finds repeated lines and dead note paths, asks before removing)"),
    SlashItem("/skills", "List your skills: what each does and how to run it; on / off switches skills", false, usage = "/skills   or   /skills off   or   /skills on   (to run one: type / and its name)"),
    SlashItem("/reindex", "Build or refresh the meaning-search index of the vault (needs an embedding model)", false),
    SlashItem("/mcp", "MCP servers: a panel to switch servers and tools on the spot; also off / on, connect, edit", false, usage = "/mcp   or   /mcp off  (all)   or   /mcp off files  (one server)   or   /mcp connect   or   /mcp edit  (the mcp.json file)   or   /mcp reload"),
    SlashItem("/eval", "Open an eval suite ready on Settings → Evals: you start it, watch it live, can pause or cancel", false, usage = "/eval  (lists the suites)   or   /eval tools-core   or   /eval answers answer  (one level)"),
    SlashItem("/helpers", "On/off: all helper models (Oracul, judge, flow, specialists, router); off = only the chat model works", false),
    SlashItem("/roles", "On/off: the worker, planner and reviewer roles a skill names; off = the chat model runs the skill alone", false),
    SlashItem("/flow", "Flow: every message goes analyst, planner, worker, reviewer, controller (toggle)", false, usage = "e.g. /flow careful   or   /flow off   (without a name it switches)"),
    SlashItem("/goal", "Set a goal: Arcana keeps working until a checker says it is met", false, usage = "e.g. /goal all notes in Inbox are tagged   (/goal alone shows it, /goal clear removes it)"),
    SlashItem("/artifacts", "List the files and notes the model wrote or changed in this chat (also f in browse mode)", false),
    SlashItem("/files", "The files of the Working folder in place of the chat, with git's state and what changed (also Tab on an empty field)", false),
    SlashItem("/changes-panel", "On/off: pane with the files the model changed (what /undo takes back) and its background commands", false),
    SlashItem("/context", "What the model was sent with the last request, part by part (/context-panel keeps it in a pane)", false),
    SlashItem("/context-panel", "On/off: pane with what the model is sent, part by part, after every request", false),
    SlashItem("/thinking-panel", "On/off: pane with the model's live thoughts (the effort is /effort)", false),
    SlashItem("/status-panel", "On/off: pane with the model, sampling and context window ({ } resize its side)", false),
    SlashItem("/trace-panel", "On/off: pane showing the turn under way as a tree (rounds, tools, waits) with times and tokens", false),
    SlashItem("/traces", "Browse every turn of this chat as a tree with times; copy or export one", false),
    SlashItem("/pane", "Move a pane (thinking, status, trace, context) to another slot, or to its next one; Ctrl+L moves the last used pane", false, usage = "e.g. /pane trace bottom   or   /pane status   (alone it lists the panes and slots)"),
    SlashItem("/append", "Add the last answer to the end of a note you pick", false),
    SlashItem("/replace", "Replace a note you pick with the last answer (asks first)", false),
    SlashItem("/clear", "Erase this chat (asks first)", false),
)

/** Whether the command [name] accepts text after it: exactly the menu entries that carry a usage example (so an example and the refusal of its text can never disagree). */
internal fun takesText(name: String): Boolean = SlashCommands.any { (it.name == name || name in it.aliases) && it.usage.isNotEmpty() }

/** The current state of a setting-like command, as the badge shown next to it: text and colour; null for a command that is not a setting. */
internal fun slashState(name: String, config: AppConfig, toolsSupported: Boolean?): Pair<String, com.jakewharton.mosaic.ui.Color>? = when (name) {
    "/vault" -> if (config.chatUseVault) "ON" to Palette.Green else "OFF" to Palette.Dim
    "/tools" -> when {
        !config.toolsEnabled -> "OFF" to Palette.Dim
        toolsSupported == false -> "NO SUPPORT" to Palette.Red
        else -> "ON" to Palette.Green
    }
    "/tools-internal" -> groupState(config, INTERNAL_TOOLS)
    "/tools-worklog" -> groupState(config, WORKLOG_TOOLS)
    "/tools-travel" -> groupState(config, TRAVEL_TOOLS)
    "/mode" -> if (!config.toolsEnabled) "TOOLS OFF" to Palette.Dim else config.toolMode.uppercase() to when (config.toolMode) { "auto" -> Palette.Orange; "plan" -> Palette.Blue; else -> Palette.Green }
    "/oracul" -> if (!config.oraculEnabled) "HELPERS OFF" to Palette.Dim else if (config.oraculModel.isBlank()) "NO MODEL" to Palette.Dim else (if (config.oraculAuto == "off") "MANUAL" else "AUTO ${config.oraculAuto.uppercase()}") to Palette.Green
    "/compact" -> if (config.autoCompactPercent > 0) "AUTO ${config.autoCompactPercent}%" to Palette.Green else "MANUAL" to Palette.Dim
    "/model" -> config.model.substringBefore(':').uppercase().take(18) to Palette.Accent
    "/effort" -> (if (config.thinking == "default") autoWord(ThinkLevels.defaultWord).uppercase() else thinkText(config.thinking)) to if (config.thinking == "default") Palette.Dim else Palette.Accent
    "/autorun" -> if (!config.toolShell) "SHELL OFF" to Palette.Dim else if (config.toolAutoShell) "ON" to Palette.Red else "OFF" to Palette.Dim
    "/memory" -> if (config.memoryEnabled) "ON" to Palette.Green else "OFF" to Palette.Dim
    "/skills" -> if (config.skillsEnabled) "ON" to Palette.Green else "OFF" to Palette.Dim
    "/thinking-panel" -> if (config.thinkingPane) "ON" to Palette.Green else "OFF" to Palette.Dim
    "/status-panel" -> if (config.statusPane) "ON" to Palette.Green else "OFF" to Palette.Dim
    "/trace-panel" -> if (config.tracePane) "ON" to Palette.Green else "OFF" to Palette.Dim
    "/changes-panel" -> if (config.changesPane) "ON" to Palette.Green else "OFF" to Palette.Dim
    "/context-panel" -> if (config.contextPane) "ON" to Palette.Green else "OFF" to Palette.Dim
    "/mcp" -> if (config.mcpServers.isEmpty()) null else if (!config.mcpEnabled) "OFF" to Palette.Dim else "${config.mcpServers.count { it.enabled }} ON" to Palette.Green
    "/helpers" -> if (config.oraculEnabled) "ON" to Palette.Green else "OFF" to Palette.Dim
    "/roles" -> if (config.skillRolesEnabled) "ON" to Palette.Green else "OFF" to Palette.Dim
    "/flow" -> if (config.flow == Flow.OFF) "OFF" to Palette.Dim else config.flow.uppercase() to Palette.Green
    else -> null
}

/** A typed line that starts with a slash, split into the command word (a trailing `:` or `,` dropped, so `/revise:` works) and the text after it. */
internal fun splitSlash(text: String): Pair<String, String> {
    val line = text.trim()
    val word = line.substringBefore(' ').substringBefore('\n').trimEnd(':', ',')
    return word to line.removePrefix(line.substringBefore(' ').substringBefore('\n')).trim()
}

/** What typing a line that starts with "/" and pressing Enter means. */
internal sealed interface SlashRoute {
    /** A skill or a tool named in the line, with the request after it (maybe empty). */
    class Use(val item: SlashItem, val args: String) : SlashRoute
    /** An Arcana command, [name] as typed (lower case), with its text. */
    class Command(val name: String, val args: String) : SlashRoute
    /** Not understood: [message] says why, and the typed text must stay in the field so nothing is lost. */
    class Refused(val message: String) : SlashRoute
}

/**
 * Decides what a typed "/" line does. A tool is typed with or without its slash in the menu's list (its entry is named `read_note`, the line says `/read_note`), a skill
 * with it; a command takes text only when its menu entry has an example; anything else is refused with the reason, and the caller keeps the text.
 */
internal fun routeSlash(text: String, items: List<SlashItem>): SlashRoute {
    val (word, args) = splitSlash(text)
    val named = items.firstOrNull { it.name.equals(word, ignoreCase = true) || (it.tool && "/${it.name}".equals(word, ignoreCase = true)) }
    if (named != null && (named.skill || named.tool)) return SlashRoute.Use(named, args)
    val command = word.lowercase()
    val entry = SlashCommands.firstOrNull { it.name == command || command in it.aliases } ?: return SlashRoute.Refused(unknownCommand(word, items))
    if (args.isNotEmpty() && entry.usage.isEmpty()) return SlashRoute.Refused("$command takes no text after it. Type just $command.")
    return SlashRoute.Command(command, args)
}

/** The message for a slash word that is no command, skill or tool: says what was typed and offers the closest names. */
internal fun unknownCommand(word: String, items: List<SlashItem>): String {
    val close = slashMatches(items, word).take(3).map { it.name }
    return "Unknown command $word." + (if (close.isEmpty()) "" else " Did you mean ${close.joinToString(", ")}?") + " Type / to see the commands and tools."
}

/** The entries that fit what is typed after the slash, grouped commands, skills, tools; in each group names that start with it first, then names that contain it. */
internal fun slashMatches(items: List<SlashItem>, query: String): List<SlashItem> {
    val q = query.trim().lowercase().removePrefix("/")
    val names = { item: SlashItem -> (listOf(item.name) + item.aliases).map { it.lowercase().removePrefix("/") } }
    // commands, then skills, then tools (so each kind sits together and is easy to tell apart); inside a kind the names that start with the text come first
    return (items.filter { n -> names(n).any { it.startsWith(q) } } + items.filter { n -> names(n).none { it.startsWith(q) } && names(n).any { q in it } }).sortedBy { it.kind.category.ordinal }
}

/** The Chat key map (`?`): every key and command by what it is for, the ones about the model first. */
fun chatKeySections(): List<com.arcana.brain.app.navigation.KeySection> = listOf(
    com.arcana.brain.app.navigation.KeySection("The model: thinking, tools, memory", listOf(
        "/model" to "switch the chat model: pick from the installed ones, /model name switches at once, --retry runs your last message again on it",
        "/effort" to "reasoning effort for the next message: pick from what the model offers (Ctrl+G; /effort xhigh sets it directly)",
        "/sampling" to "temperature, top P, top K, min P and the penalties: model defaults or your values (Ctrl+R)",
        "/thinking-panel" to "thoughts pane beside the conversation (its side resizes with its keys: ] [ left, { } right, ( ) bottom, < > top)",
        "/status-panel" to "status pane: model, sampling options (Ctrl+R edits them in it) and context window in a column ({ } resize the right side, ] [ the left)",
        "/mode" to "cycle the tools mode: ask, auto, plan (read-only)",
        "/tools" to "tools on or off (search, read and change notes and files; changes ask first)",
        "/tools-internal" to "Arcana's own tools on or off (eval_results)",
        "/tools-worklog" to "work log tools on or off (add_work, update_work)",
        "/tools-travel" to "travel tools on or off (search_flights, flight_calendar)",
        "/fence" to "fence this chat to one folder (/fence off removes it)",
        "/files" to "the files of the Working folder in place of the chat (Tab on an empty field): read them, see what changed, attach one or open it in your editor",
        "/undo" to "take back the last file change the model made (/undo 3, /undo all); a file you changed since is not overwritten",
        "/autorun" to "shell commands without asking (needs Settings → Tools → Shell commands)",
        "/vault" to "answer from your vault notes: each question searches them and cites them",
        "/compact" to "summarize the older messages to free the context window",
        "/memory" to "open ARCANA.md, your standing instructions (/memory check audits it)",
    )),
    com.arcana.brain.app.navigation.KeySection("More models: opinion, flow, goal", listOf(
        "/oracul [model]" to "second opinion on the last answer",
        "/revise [note]" to "the main model revises with it",
        "/takeover" to "the Oracul finishes a failed turn",
        "/compare [model]" to "the Oracul answers, a judge compares",
        "/flow [name]" to "analyst, planner, worker, reviewer, controller",
        "/goal [text]" to "keep working until a checker says done",
        "/helpers, /roles" to "helper models, skill roles on or off",
        "/skills" to "list your skills; /skills on and /skills off switch skills",
        "/mcp" to "MCP servers: status and token cost; /mcp off or on (all), /mcp off files (one server), /mcp connect, /mcp edit (the mcp.json file), /mcp reload",
        "/eval [suite] [level]" to "list the eval suites, or open one ready on Settings → Evals (nothing runs until you start it there)",
        "/reindex" to "build or refresh the meaning-search index (needs an embedding model)",
    )),
    com.arcana.brain.app.navigation.KeySection("The message field", listOf(
        "Enter" to "send",
        "Alt+Enter, \\ Enter" to "new line",
        "/" to "commands and tools (↑↓ Tab Enter)",
        "@" to "attach a note",
        Shortcuts.label("Ctrl+O") to "attach a file or picture",
        Shortcuts.label("Ctrl+S") to "save the chat to the vault",
        "↑↓ PgUp PgDn" to "scroll the conversation",
        "Backspace" to "empty field: undo attach, then queued",
        "Esc" to "browse the conversation",
    )),
    com.arcana.brain.app.navigation.KeySection("While the model works", listOf(
        "Enter" to "queue a message for after the reply",
        "Esc" to "cancel the reply (asks first)",
        Shortcuts.label("Ctrl+G") to "reasoning effort: choose what the model offers (off, low, medium, xhigh…) for the next message",
        Shortcuts.label("Ctrl+R") to "sampling: temperature, top P, top K, min P, penalties (model defaults or your values)",
        Shortcuts.label("Ctrl+T") to "the next tab of a docked pane slot that holds several panes (thinking, status, trace)",
        Shortcuts.label("Ctrl+L") to "move the last used pane to its next slot (/pane picks the pane and the slot)",
        "↑↓" to "scroll while it writes",
    )),
    com.arcana.brain.app.navigation.KeySection("Browsing (Esc from the field)", listOf(
        "Enter" to "back to typing",
        "↑↓ j k" to "scroll;  Space PgDn: a page;  g G: top, end",
        "e" to "unfold or fold the results of tools (up to 40 lines each)",
        "s" to "select & copy (Space tick, c copy, b code)",
        "f" to "files and notes the model changed",
    )),
    com.arcana.brain.app.navigation.KeySection("The chat and its notes", listOf(
        "/new, /history" to "a new chat, an earlier chat",
        "/clear" to "erase this chat",
        "/save" to "save it as a note",
        "/append, /replace" to "put the last answer into a note",
        "/note, /image" to "attach a note, a file or picture",
        "/artifacts" to "files and notes written in this chat",
        "/context" to "what the model was sent, part by part",
        "/trace-panel" to "trace pane: the turn under way as a tree (rounds, tool calls, waits for you, helpers, guards) with times and tokens",
        "/traces" to "every turn of this chat as a tree; c copies one as Markdown, e writes it to a file",
        "/pane" to "move a pane to a slot: /pane trace bottom, /pane status right-bottom; /pane trace alone: its next slot",
    )),
)

/** The tools the user can switch off, in the groups of Settings → Tools. */
internal val INTERNAL_TOOLS = setOf("eval_results")
internal val WORKLOG_TOOLS = setOf("add_work", "update_work")
internal val TRAVEL_TOOLS = setOf("search_flights", "flight_calendar")

/** The badge of a group's command: on when all of it is offered, partly when the rows in Settings differ. */
private fun groupState(config: AppConfig, group: Set<String>): Pair<String, com.jakewharton.mosaic.ui.Color> = when (group.count { it in config.toolsOff }) {
    0 -> "ON" to Palette.Green
    group.size -> "OFF" to Palette.Dim
    else -> "PARTLY" to Palette.Orange
}
