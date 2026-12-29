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
import com.jakewharton.mosaic.layout.background
import com.jakewharton.mosaic.layout.padding
import com.arcana.brain.app.navigation.Command
import com.arcana.brain.app.navigation.Commands
import com.arcana.brain.app.navigation.FocusMode
import com.arcana.brain.app.navigation.Hints
import com.arcana.brain.app.navigation.KeyHelp
import com.arcana.brain.app.navigation.LocalNavigator
import com.arcana.brain.app.navigation.Screen
import com.arcana.brain.core.ChatMessage
import com.arcana.brain.core.ModelSwitch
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
import com.arcana.brain.core.Skill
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

/** Below this many tokens a long chat, an attached note or a few tool results no longer fit and the oldest text is silently dropped. */
internal const val COMFORTABLE_CONTEXT = 32_768

/**
 * The question and its options as one row each (what the panel shows and what its height is counted from). A question longer than [maxText] rows shows a window of
 * it with a line saying where it is, so the options under it are always on screen.
 */
internal fun questionLines(q: ChatSession.Question, width: Int, maxText: Int): List<String> {
    val all = com.idea.ink.ui.wrapText(sanitizeForTerminal(q.text).replace("`", ""), width)
    val room = maxText.coerceAtLeast(3)
    val text = if (all.size <= room) all else {
        val shown = room - 1
        val from = q.scroll.coerceIn(0, all.size - shown)
        all.subList(from, from + shown) + "… lines ${from + 1}-${from + shown} of ${all.size} · PgUp PgDn scroll"
    }
    val options = q.options.mapIndexed { i, option ->
        val mark = if (q.multiple) (if (i in q.picked) "[x] " else "[ ] ") else ""
        (if (i == q.cursor) "▸ " else "  ") + "$mark${i + 1}  ${sanitizeForTerminal(option).replace('\n', ' ')}".take(width - 2)
    }
    return text + options
}

/** How many rows of a question's text fit: half the screen, less what its options take. */
@Composable
private fun questionRows(q: ChatSession.Question, reserve: Int): Int = (LocalContentHeight.current / 2 - q.options.size - reserve).coerceAtLeast(3)

/** PageUp and PageDown move through a long question; other keys are not taken. */
private fun scrollQuestion(q: ChatSession.Question, key: Key, width: Int): Boolean {
    if (key != Key.PageUp && key != Key.PageDown) return false
    val last = (com.idea.ink.ui.wrapText(sanitizeForTerminal(q.text).replace("`", ""), width).size - 1).coerceAtLeast(0)
    // kept a few rows short of the end, so a page down never shows one lonely line
    q.scroll = (q.scroll + if (key == Key.PageDown) QUESTION_PAGE else -QUESTION_PAGE).coerceIn(0, (last - QUESTION_PAGE).coerceAtLeast(0))
    return true
}

private const val QUESTION_PAGE = 5

internal fun questionActions(q: ChatSession.Question) =
    if (q.typing) listOfNotNull(ActionItem("Enter", "Send answer", q.field.text.isNotBlank(), Palette.Cta), if (q.options.isNotEmpty()) ActionItem("↑", "Back to options") else null, ActionItem("Esc", "Skip"))
    else listOfNotNull(
        ActionItem("↑↓", "Move"),
        ActionItem("Enter", if (q.multiple) "Confirm" else "Choose", accent = Palette.Cta),
        if (q.multiple) ActionItem("Space", "Tick") else null,
        ActionItem("1-${q.options.size}", "Pick"),
        ActionItem("t", "Type my own"),
        ActionItem("Esc", "Skip"),
    )

internal fun endsWithBackslash(field: com.idea.ink.ui.TextFieldState): Boolean {
    val at = if (field.caretAt in 0..field.text.length) field.caretAt else field.text.length
    return at > 0 && field.text[at - 1] == '\\' && field.selection == null
}

/** How tall the message field may grow before it scrolls: a quarter of the screen, between 3 and 8 rows. */
@Composable
internal fun maxInputRows(): Int = (LocalContentHeight.current / 4).coerceIn(3, 8)
internal const val MaxNotes = 5

/** How many queued messages are listed at the bottom of the conversation; the rest are counted. */
internal const val QUEUE_SHOWN = 3

internal enum class ChatMode { Chat, History, PickNote, PickTarget, ConfirmReplace, Save, Leave, ConfirmClear, ConfirmCancel, ConfirmMemory, Artifacts, Think, Sampling, Status, Context, Traces, Model, Skills, Mcp, Files }

/** What happens to the last answer when it is sent to an existing note. */
internal enum class Target(val verb: String) { Append("Append"), Replace("Replace") }

/** One row of the `/think` picker: [value] is what is stored (blank = the Settings value), [label] and [note] are what is shown. */
internal class ThinkChoice(val value: String, val label: String, val note: String)

/** A note offered in a picker: its vault path and when it last changed. */
internal class NoteChoice(val path: String, val modified: Long)

/**
 * The conversation with the model, and the hub of the app: the message field always has the keyboard. `@` attaches a
 * note, `Ctrl+O` a file or picture, `Ctrl+S` saves the chat, `Ctrl+P` lists every action, and `/vault` makes answers come from
 * your notes, with the notes they used listed under them. `Esc` leaves the field to scroll, select and copy.
 */
@Composable
fun ChatScreen(app: AppContext) {
    val chat = app.chat
    val gen = chat.gen
    val navigator = LocalNavigator.current
    val output = remember { OutputState() }
    val historyPicker = remember { PickerState() }
    val thinkPicker = remember { PickerState() }
    val modelPicker = remember { ModelPickerState() }
    val sampling = remember { SamplingDialog() }
    val mcp = remember { McpDialog() }
    val paneEditor = remember { PaneEditor() }
    // with the status pane on screen, Ctrl+R edits the sampling in the pane itself instead of opening the full dialog
    val contentWidth = LocalContentWidth.current
    val contentHeight = LocalContentHeight.current
    val statusFits = Docks.plan(app.config, contentWidth, contentHeight, contentHeight, app.paneTabs).showing(PaneId.Status.id) != null
    var thinkChoices by remember { mutableStateOf(emptyList<ThinkChoice>()) }
    val notePicker = remember { PickerState() }
    val input = chat.input
    var mode by remember { mutableStateOf(ChatMode.Chat) }
    val artifactsDialog = remember { ArtifactsState() }
    // `/skills`: every skill found (also while skills are off), read when the list opens
    val skillsDialog = remember { ArtifactsState() }
    var skillsFound by remember { mutableStateOf<List<Skill>>(emptyList()) }
    // the context inspector: the part chosen, and the scroll of the part opened with Enter
    val inspector = remember { ContextInspectorState() }
    // /traces: every turn of the chat, and one turn's tree
    val tracesView = remember { TracesState() }
    // Chat opens with the field NOT focused (browsing): j/k/g/s and the number keys are shortcuts until Enter starts typing; Esc leaves the field again.
    var browsing by remember { mutableStateOf(true) }
    // e while browsing: every tool result unfolded (a few dozen lines each) or one line again
    var expandTools by remember { mutableStateOf(false) }
    var past by remember { mutableStateOf<List<StoredChat>>(emptyList()) }
    var leaving by remember { mutableStateOf<Screen?>(null) }
    var saving by remember { mutableStateOf<SaveRequest?>(null) }
    val saveTitle = remember { TextFieldState() }
    var target by remember { mutableStateOf(Target.Append) }
    var replaceTarget by remember { mutableStateOf<String?>(null) }
    // set while the Save dialog is picking an existing note to overwrite with the chat (or its last answer) instead of creating a new one
    var overwriting by remember { mutableStateOf<SaveRequest?>(null) }

    fun toast(text: String, error: Boolean = false) = navigator.showToast(text, error)

    // Chats are kept in the history automatically, so nothing is lost by leaving: ask only when they are not being kept
    val latestUnsaved by rememberUpdatedState(chat.unsaved && !app.config.keepChats)
    DisposableEffect(navigator) {
        navigator.leaveGuard = { to ->
            if (latestUnsaved && to != Screen.Chat) {
                leaving = to
                mode = ChatMode.Leave
                true
            } else {
                false
            }
        }
        onDispose { navigator.leaveGuard = null }
    }

    val lastAnswer = chat.messages.lastOrNull { it.role == "assistant" && it.toolCalls.isEmpty() }?.content

    fun startNew() {
        if (gen.state == GenState.Running) {
            toast("Wait for the reply to finish (or press Esc to cancel it) before starting a new chat.", error = true)
            return
        }
        gen.reset()
        output.reset()
        chat.startNew()
        browsing = false
        toast(if (app.config.keepChats) "New chat. The previous one is in the history." else "New chat.")
    }

    fun openHistory() {
        val chats = chat.history()
        if (chats.isEmpty()) {
            toast(if (app.config.keepChats) "No saved chats yet." else "Chats are not being kept. Turn on Keep chats in Settings → Console.", error = true)
            return
        }
        historyPicker.reset()
        past = chats
        mode = ChatMode.History
    }

    fun noteChoices(): List<NoteChoice> =
        app.brain.index?.notes?.sortedByDescending { it.modified }?.map { NoteChoice(it.path, it.modified) }
            ?: app.openVault().getOrNull()?.notes()?.map { NoteChoice(it.path, it.modified) }.orEmpty()

    fun openNotePick() {
        if (app.openVault().isFailure) {
            toast("Choose your vault folder in Settings first.", error = true)
            return
        }
        if (chat.attachments.notes.size >= MaxNotes) {
            toast("At most $MaxNotes notes per message.", error = true)
            return
        }
        notePicker.reset()
        notePicker.startFiltering()
        mode = ChatMode.PickNote
    }

    fun openTargetPick(action: Target) {
        if (lastAnswer == null) {
            toast("There is no answer to use yet.", error = true)
            return
        }
        target = action
        notePicker.reset()
        notePicker.startFiltering()
        mode = ChatMode.PickTarget
    }

    fun openAttach() {
        mode = ChatMode.Chat
        chat.attachments.open { text, error -> toast(text, error) }
    }

    fun openSave(after: Screen?) {
        if (chat.messages.isEmpty()) {
            toast("Nothing to save yet. Send a message first.", error = true)
            return
        }
        saveTitle.set(Vault.sanitizeTitle("Chat - ${chat.title}"))
        saving = SaveRequest(after)
        mode = ChatMode.Save
    }

    fun doSave(request: SaveRequest) {
        val result = runCatching {
            val vault = app.openVault().getOrThrow()
            val body = if (request.lastAnswerOnly) lastAnswer ?: error("There is no answer to save yet.") else transcript(chat.messages, app.config.model)
            vault.create(app.config.outputFolder, saveTitle.text, body, app.config.model, via = "save-chat", why = "You saved the chat “${chat.title}”").path
        }
        result.onSuccess { path ->
            chat.savedMessages = chat.messages.size
            app.brain.changed()
            toast("Saved as $path")
            saving = null
            mode = ChatMode.Chat
            request.after?.let { navigator.navigate(it, force = true) }
        }.onFailure { toast(it.message ?: "Could not save.", error = true) }
    }

    fun applyToNote(path: String) {
        val whole = overwriting
        val answer = (if (whole == null) lastAnswer else if (whole.lastAnswerOnly) lastAnswer else transcript(chat.messages, app.config.model)) ?: return
        val result = runCatching {
            val vault = app.openVault().getOrThrow()
            when (target) {
                Target.Append -> { vault.append(path, "From chat", answer); "Added the answer to $path" }
                Target.Replace -> "Replaced $path. The old text is in ${vault.replace(path, answer)}"
            }
        }
        result.onSuccess {
            app.brain.changed()
            toast(it)
            // the chat is in the vault now, so leaving it does not ask again
            if (whole != null) { chat.savedMessages = chat.messages.size; saving = null; whole.after?.let { next -> navigator.navigate(next, force = true) } }
        }.onFailure { toast(it.message ?: "Could not write to the note.", error = true) }
        replaceTarget = null
        overwriting = null
        mode = ChatMode.Chat
    }

    fun toggleVault() {
        val on = !app.config.chatUseVault
        app.update(app.config.copy(chatUseVault = on))
        toast(if (on) "Answering from your vault: each question searches your notes and the answer cites them." else "Answering from the model's own knowledge.")
    }

    /** `/tools-internal`, `/tools-worklog`: the whole group off when any of it is on, else all of it on. */
    fun toggleToolGroup(what: String, group: Set<String>) {
        val off = group.any { it !in app.config.toolsOff }
        app.update(app.config.copy(toolsOff = if (off) app.config.toolsOff + group else app.config.toolsOff - group))
        toast("$what ${if (off) "off" else "on"} (${group.joinToString(", ")})")
    }

    fun toggleTools() {
        val on = !app.config.toolsEnabled
        app.update(app.config.copy(toolsEnabled = on))
        when {
            !on -> toast("Tools are off: the model only answers.")
            app.tools == false -> toast("${app.config.model} does not support tools, so it will only answer. Choose another model in Settings → Ollama → Model.", error = true)
            else -> toast("Tools are on: the model may search and read your notes and files, and ask before changing anything. Folders: Settings → Tools.")
        }
    }

    fun openContext() {
        if (chat.lastContext == null) toast("Nothing has been sent in this chat yet: send a message, then /context shows exactly what the model was sent.")
        else { inspector.open(); mode = ChatMode.Context }
    }

    /** The keys of [dock] for a message: `{ larger, } smaller`. */
    fun sideKeys(dock: com.idea.ink.layout.Dock) = Docks.KEYS.getValue(dock).let { (w, n) -> "$w larger, $n smaller" }

    /** The footer's pane keys: the size keys of each side that holds a pane (`{ }  right side`), `Ctrl+T` when a slot has tabs, `Ctrl+L` when a pane is on. */
    fun paneHints(): Array<String> {
        val c = app.config
        val sides = com.idea.ink.layout.Dock.entries.filter { Docks.panesOn(c, it).isNotEmpty() }.map { d -> Docks.KEYS.getValue(d).let { (w, n) -> "$n $w  ${d.id} side" } }
        val tabs = PaneId.entries.filter { Docks.enabled(c, it) && Docks.placement(c, it).dock !in Docks.hidden(c) }.groupBy { Docks.placement(c, it) }.any { it.value.size > 1 }
        return (sides + listOfNotNull("Ctrl+T  tab".takeIf { tabs }, "Ctrl+L  move pane".takeIf { sides.isNotEmpty() })).toTypedArray()
    }

    /** A pane switched on comes to the front of its slot (it may share the slot with others as tabs). */
    fun showPane(id: PaneId) {
        val slot = Docks.placement(app.config, id)
        app.paneTabs[slot] = id.id
        app.focusPane = id.id
        // a pane switched on (or moved) onto a folded side unfolds it, or it would not be seen
        if (slot.dock in Docks.hidden(app.config)) app.update(Docks.withHidden(app.config, slot.dock, false))
    }

    /**
     * Ctrl+L / `/pane`: moves a pane to [to], or to its next slot (the status pane only through the columns); a pane that is off is switched on there. Without [id], the pane
     * used last (switched on, shown with Ctrl+T, moved) is moved, else the first one that is on.
     */
    fun movePane(id: PaneId? = null, to: com.idea.ink.layout.Slot? = null) {
        val c = app.config
        val pane = id ?: PaneId.of(app.focusPane.orEmpty())?.takeIf { Docks.enabled(c, it) } ?: PaneId.entries.firstOrNull { Docks.enabled(c, it) }
            ?: return toast("No pane is on to move. Switch one on: /thinking, /status, /trace or /context pane (or /pane trace bottom: on, in that slot).")
        val places = Docks.places(pane)
        val now = Docks.placement(c, pane)
        val target = to ?: places[(places.indexOf(now) + 1) % places.size]
        Docks.refusal(pane, target)?.let { return toast(it, error = true) }
        app.update(Docks.withHidden(Docks.withEnabled(Docks.withPlacement(c, pane, target), pane, true), target.dock, false))
        app.paneTabs[target] = pane.id
        app.focusPane = pane.id
        val next = places[(places.indexOf(target) + 1) % places.size]
        toast("${pane.tab} pane → ${target.title}. Ctrl+L again: ${next.title}. To move another pane: /pane ${PaneId.entries.first { it != pane }.id} (or show it with Ctrl+T first).")
    }

    /** `/pane`: `/pane trace` moves it to its next slot, `/pane trace bottom` to that slot (and switches it on); alone it lists the panes and their slots. */
    fun runPane(args: String) {
        val words = args.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return toast("Panes: " + PaneId.entries.joinToString(" · ") { "${it.id} ${if (Docks.enabled(app.config, it)) Docks.placement(app.config, it).title.lowercase() else "off"}" } + ". /pane <thinking|status|trace|context> [slot]; slots: " + com.idea.ink.layout.Slot.entries.joinToString(", ") { it.id } + ". Ctrl+L moves the last used pane to its next slot.")
        val pane = PaneId.of(words[0]) ?: return toast("No pane called “${words[0]}”: thinking, status, trace, context or changes.", error = true)
        val slot = words.drop(1).joinToString("-").takeIf { it.isNotEmpty() }?.let { w -> com.idea.ink.layout.Slot.entries.firstOrNull { it.id == w } ?: com.idea.ink.layout.Slot.of(w, com.idea.ink.layout.Slot.Top).takeIf { w in listOf("left-top", "right-top", "bottom-left", "top-left", "top") } ?: return toast("No slot called “$w”: " + com.idea.ink.layout.Slot.entries.joinToString(", ") { it.id } + ".", error = true) }
        movePane(pane, slot)
    }

    fun toggleThinkingPane() {
        val on = !app.config.thinkingPane
        if (on) showPane(PaneId.Thinking)
        app.update(app.config.copy(thinkingPane = on))
        toast(if (on) "Thinking pane on (${Docks.placement(app.config, PaneId.Thinking).title.lowercase()}): it follows the model's thoughts (${sideKeys(Docks.placement(app.config, PaneId.Thinking).dock)} size its side; needs a model that can think)." else "Thinking pane off.")
    }

    fun toggleStatusPane() {
        val on = !app.config.statusPane
        if (on) showPane(PaneId.Status)
        app.update(app.config.copy(statusPane = on))
        toast(if (on) "Status pane on: the model, sampling options and context window in a column (${Docks.placement(app.config, PaneId.Status).title.lowercase()}; ${sideKeys(Docks.placement(app.config, PaneId.Status).dock)} size its side; Ctrl+R edits the sampling in it)." else "Status pane off.")
    }

    fun toggleTracePane() {
        val on = !app.config.tracePane
        if (on) showPane(PaneId.Trace)
        app.update(app.config.copy(tracePane = on))
        toast(if (on) "Trace pane on (${Docks.placement(app.config, PaneId.Trace).title.lowercase()}): the turn under way as a tree of rounds, tool calls and waits, with times and tokens. /traces opens every turn of this chat; panes in one slot are tabs (Ctrl+T)." else "Trace pane off.")
    }

    val files = remember { FilesState() }
    fun openFiles() {
        val folder = com.arcana.brain.core.ToolSettings.projectFolder(app.config) ?: return toast("Set a Working folder (Settings → Tools → Working folder) to see its files here.", error = true)
        files.show(folder, chat.changeJournal.changes())
        mode = ChatMode.Files
    }

    fun toggleChangesPane() {
        val on = !app.config.changesPane
        if (on) showPane(PaneId.Changes)
        app.update(app.config.copy(changesPane = on))
        toast(if (on) "Changes pane on (${Docks.placement(app.config, PaneId.Changes).title.lowercase()}): the files the model changed, newest first (/undo takes the last back), and its background commands. Panes in one slot are tabs (Ctrl+T)." else "Changes pane off.")
    }

    fun toggleContextPane() {
        val on = !app.config.contextPane
        if (on) showPane(PaneId.Context)
        app.update(app.config.copy(contextPane = on))
        toast(if (on) "Context pane on (${Docks.placement(app.config, PaneId.Context).title.lowercase()}): what the model was sent with each request, part by part, with what Ollama could reuse. /context opens a part as it was sent; panes in one slot are tabs (Ctrl+T)." else "Context pane off.")
    }

    /** Ctrl+T: the next tab of the box that holds several panes (only one can, with three panes); says how to get tabs when none does. */
    fun nextPaneTab() {
        val plan = app.shownPlan ?: Docks.plan(app.config, contentWidth, contentHeight, contentHeight, app.paneTabs)
        val boxes = plan.boxes.filter { it.tabs.size > 1 }
        if (boxes.isEmpty()) return toast("Ctrl+T switches between panes that share a slot, and none do now. Put two panes in one slot in Settings → Console (or switch more on: /thinking, /status, /trace).")
        // every box that shows tabs moves on (there can be two, with four panes)
        boxes.forEach { box ->
            val next = box.tabs[(box.tabs.indexOf(box.active) + 1) % box.tabs.size]
            app.paneTabs[box.slot] = next
            app.focusPane = next
            // the slot as the user set it, so the choice stays when the split comes back
            PaneId.of(next)?.let { app.paneTabs[Docks.placement(app.config, it)] = next }
        }
    }

    /**
     * A side's size key (empty field or browsing): `[` `]` the left side, `{` `}` the right, `(` `)` the bottom, `<` `>` the top: the right key of each pair makes the side larger, the left key smaller. The size belongs to the side, whatever panes
     * it holds; at the smallest size the smaller key folds the side away (its panes stay on) and the larger key brings it back. The rules are in [Docks.sideStep].
     */
    fun stepSide(dock: com.idea.ink.layout.Dock, larger: Boolean) {
        val c = app.config
        // the strips' share is of the conversation's rows, about the window less the field and bars
        val step = Docks.sideStep(dock, Docks.sidePercent(c, dock), dock in Docks.hidden(c), larger, Docks.floorPercent(dock, contentWidth, (contentHeight - 12).coerceAtLeast(8)))
        val next = Docks.withHidden(Docks.withSidePercent(c, dock, step.percent), dock, step.hidden)
        if (next != c) app.update(next)
        if (step.message.isNotEmpty()) toast(step.message)
    }

    fun openSkills() {
        val vault = app.openVault().getOrNull() ?: return toast("Choose a vault first (Settings → Vault).", error = true)
        skillsFound = Skills.discoverAll(vault, app.skillsFolder())
        skillsDialog.index = 0
        mode = ChatMode.Skills
    }

    fun toggleSkills() {
        val on = !app.config.skillsEnabled
        app.update(app.config.copy(skillsEnabled = on))
        if (!on) return toast("Skills are off: the model is not told about them.")
        val vault = app.openVault().getOrNull() ?: return toast("Choose a vault first (Settings → Vault).", error = true)
        val found = Skills.discoverAll(vault, app.skillsFolder())
        toast(when {
            found.isEmpty() -> "Skills are on, but there are none in ${app.skillsShown()} yet (one folder per skill; see the Skills Guide note)."
            !app.config.toolsEnabled -> "${found.size} skill(s): ${found.joinToString { it.name }}. Turn tools on (/tools) so the model can load them."
            else -> "${found.size} skill(s): ${found.joinToString { Skills.summary(it) }}. Type / and pick one."
        }, error = found.any { it.problems.isNotEmpty() })
    }

    /** `/mcp`: what each server says now and what the tools cost in context (nothing is started by asking); `/mcp on|off [server]` switches all of MCP or one server; `/mcp connect` starts the enabled ones and reports. */
    fun mcpCommand(args: String) {
        val servers = app.config.mcpServers
        com.arcana.brain.core.mcp.McpSetup.control(servers, app.config.mcpEnabled, args)?.let { c ->
            app.update(app.config.copy(mcpServers = c.servers, mcpEnabled = c.enabled))
            return toast(c.message, error = c.message.startsWith("No MCP server") || c.message.startsWith("/mcp"))
        }
        when (args.trim().lowercase()) {
            "edit" -> { app.settingsRequest = "mcp-edit"; navigator.navigate(com.arcana.brain.app.navigation.Screen.Settings); return toast("mcp.json is open in the editor in Settings: Ctrl+S saves it, Esc closes.") }
            "reload" -> return toast(app.reloadMcp()?.let { "mcp.json: $it. The servers are unchanged." } ?: "Loaded ${app.config.mcpServers.size} server(s) from mcp.json.", error = app.mcpProblem != null)
        }
        if (servers.isEmpty()) return toast("No MCP servers yet. Add one in Settings → Tools → MCP servers, or /mcp edit to write mcp.json by hand; its tools then join the chat, and every one asks before it runs.")
        fun report(): String {
            val st = com.arcana.brain.core.mcp.McpRegistry.shared.status(servers)
            val head = if (app.config.mcpEnabled) "" else "MCP tools are OFF (/mcp on). "
            val body = st.joinToString("; ") { s ->
                "${s.name}: " + (if (!s.enabled) "off" else s.error?.let { "⚠ $it" } ?: if (s.running) "${s.tools.size} tools, ~${com.arcana.brain.core.UsageStats.compact((s.tokens).toLong())} tokens" else "not connected (/mcp connect)")
            }
            return head + body + (if (app.config.mcpEnabled) " · each tool offered costs context on every request: /mcp off [server] to save it" else "")
        }
        when (args.trim().lowercase()) {
            "" -> { mcp.open(); mode = ChatMode.Mcp }
            "connect" -> {
                if (!app.config.mcpEnabled) return toast("MCP tools are off: /mcp on first.", error = true)
                toast("Connecting to ${servers.count { it.enabled }} server(s)…")
                val web = app.config.toolWeb
                app.scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    com.arcana.brain.core.mcp.McpRegistry.shared.retryFailed()
                    runCatching { com.arcana.brain.core.mcp.McpRegistry.shared.tools(servers, web = web) }
                    toast(report(), error = com.arcana.brain.core.mcp.McpRegistry.shared.status(servers).any { it.enabled && it.error != null })
                }
            }
            else -> toast("/mcp shows the servers; /mcp on|off [server] switches all of MCP or one server; /mcp connect starts them; /mcp edit opens mcp.json, /mcp reload reads it again.", error = true)
        }
    }

    /** `/eval`: lists the suites; `/eval <suite> [level]` opens the Evals screen with that suite ready, where the user starts it, watches it and can pause, skip or cancel it (proposal 0010). It never starts by itself. */
    fun evalCommand(args: String) {
        val vaultRoot = app.openVault().getOrNull()?.root
        val parts = args.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (parts.isEmpty()) return toast("Suites: ${com.arcana.brain.core.eval.EvalCatalog.names(vaultRoot).joinToString()}. /eval <suite> opens the Evals screen with it ready (nothing runs until you start it there); it would use ${app.config.model}.")
        val level = parts.getOrNull(1)?.also { if (it !in listOf("retrieval", "tools", "answer")) return toast("The level is retrieval, tools or answer, not \"$it\".", error = true) }
        val suite = runCatching { com.arcana.brain.core.eval.EvalCatalog.load(parts[0], vaultRoot) }.getOrElse { return toast(it.message ?: "Cannot read the suite.", error = true) }
        app.evalRequest = com.arcana.brain.app.EvalRequest(parts[0].removeSuffix(".json"), level)
        navigator.navigate(com.arcana.brain.app.navigation.Screen.Evals)
        toast("${suite.name} is open on the Evals screen: choose the models and reasoning there, then Enter starts it; you can pause, skip a case or cancel.")
    }

    fun skillsCommand(args: String) = when (args.trim().lowercase()) {
        "" -> openSkills()
        "on" -> if (app.config.skillsEnabled) toast("Skills are already on.") else toggleSkills()
        "off" -> if (!app.config.skillsEnabled) toast("Skills are already off.") else toggleSkills()
        else -> toast("/skills lists your skills; /skills on and /skills off turn them on or off.", error = true)
    }

    fun openMemory() {
        val vault = app.openVault().getOrNull() ?: return toast("Choose a vault first (Settings → Vault).", error = true)
        val file = runCatching { vault.ensureMemory() }.getOrElse { return toast("Could not create ${vault.memoryName()}.", error = true) }
        val opened = SystemOpen.open(file.toString())
        toast(if (opened) "${vault.memoryName()} opened in your editor. Save it; the next message uses it." else "Edit ${file} (it is read in every chat).")
    }

    /** What `/memory check` found, shown in a panel that asks before the repeated lines are removed. */
    var memoryAudit by remember { mutableStateOf<MemoryAudit?>(null) }

    fun openMemoryCheck() {
        val vault = app.openVault().getOrNull() ?: return toast("Choose a vault first (Settings → Vault).", error = true)
        val audit = runCatching { vault.auditMemory() }.getOrElse { return toast("Could not read ${vault.memoryName()}.", error = true) }
        if (audit.clean) return toast("${vault.memoryName()} is clean: no repeated lines and no dead note paths (${vault.memoryEntries().size} entries).")
        memoryAudit = audit
        mode = ChatMode.ConfirmMemory
    }

    // everything the slash menu knows (commands, skills, tools); set once the menu's list is built, read when a typed line is sent
    var slashItemsNow: List<SlashItem> = SlashCommands
    var useSlashNow: (SlashItem) -> Unit = {}

    /** [only]: ask this model instead of the Oracul model, for this one call (`/oracul qwen3:30b`). */
    fun runOracul(compare: Boolean, only: String? = null) {
        if (gen.state == GenState.Running) return toast("Wait for the reply to finish first.", error = true)
        if (chat.consulting != null) return toast("The Oracul is already working.", error = true)
        toast("Asking ${if (compare) "the Oracul and the judge" else (only ?: com.arcana.brain.core.Oracul.model(app.config)).ifEmpty { "the Oracul" }}… (Esc cancels)")
        chat.manualConsult = app.scope.launch {
            runCatching { if (compare) chat.compare(only) else chat.secondOpinion(only) }.onSuccess { toast(it) }.onFailure { if (it is kotlinx.coroutines.CancellationException) toast("Cancelled: nothing was added.") else toast(it.message ?: "The Oracul could not answer.", error = true) }
        }
    }

    fun runTakeover() {
        if (gen.state == GenState.Running) return toast("Wait for the reply to finish first.", error = true)
        if (chat.consulting != null) return toast("The Oracul is already working.", error = true)
        toast("${com.arcana.brain.core.Oracul.model(app.config).ifEmpty { "The Oracul" }} is taking over… (Esc cancels)")
        chat.manualConsult = app.scope.launch {
            runCatching { chat.takeOver() }.onSuccess { gen.reset(); toast(it) }.onFailure { if (it is kotlinx.coroutines.CancellationException) toast("Cancelled.") else toast(it.message ?: "The Oracul could not take over.", error = true) }
        }
    }

    fun runCompact() {
        if (gen.state == GenState.Running) return toast("Wait for the reply to finish before compacting.", error = true)
        if (chat.compacting) return toast("Already compacting.", error = true)
        toast("Compacting: the model is summarizing the older messages…")
        app.scope.launch {
            runCatching { chat.compact() }.onSuccess { toast(it) }.onFailure { toast(it.message ?: "Could not compact.", error = true) }
        }
    }

    /** `/effort xhigh`: the next message's level typed directly; it must be one the model lists (`auto` = the model default, `settings` = the Settings value). */
    fun setEffortFromText(text: String) {
        val options = thinkOptions(app.thinkingValues)
        if (app.thinkingValues.isEmpty()) return toast("${app.config.model} does not offer a thinking switch (Ollama lists none), so nothing is sent.", error = true)
        val word = text.trim().lowercase().let { if (it == "auto" || it == "model default") "default" else it }
        if (word == "settings") { chat.thinkNext = ""; return toast("The next message uses the Settings value (think ${thinkLabel(app.config.thinking).lowercase()}).") }
        if (word !in options) return toast("${app.config.model} offers: ${options.joinToString(", ") { if (it == "default") "auto" else it }}. Type /effort alone to pick from the list.", error = true)
        chat.thinkNext = word
        toast("Next message: think ${if (word == "default") "auto" else word}. After you send it, the Settings value is used again.")
    }

    /**
     * `/effort` (and `/think`, the old name): a list of the reasoning choices **the current model offers** (read from Ollama's `/api/show` → `thinking.values`: `off`/`on` for most, `low · medium · high` for gpt-oss,
     * `low · medium · xhigh` for qwen3.8). Enter picks one for the next message only; `d` makes it the Settings value.
     */
    fun openThinkPicker() {
        val options = thinkOptions(app.thinkingValues)
        if (app.thinkingValues.isEmpty()) return toast("${app.config.model} does not offer a thinking switch (Ollama lists none), so nothing is sent.", error = true)
        val modelDefault = thinkDefaultWord(app.thinkingDefault)
        val settingNow = app.config.thinking.takeIf { it in options } ?: "default"
        fun note(v: String) = when (v) {
            "default" -> "model decides${if (modelDefault.isEmpty()) "" else " ($modelDefault)"}"
            "off" -> "no reasoning: fast"
            "on" -> "reasons first"
            else -> "effort level${if (v == modelDefault) " · default" else ""}"
        }
        thinkChoices = listOf(ThinkChoice("", "Use the Settings value", "now: ${if (settingNow == "default") "model default" + (if (modelDefault.isEmpty()) "" else " ($modelDefault)") else thinkLabel(settingNow).lowercase()}")) + options.map { ThinkChoice(it, thinkLabel(it), note(it)) }
        thinkPicker.reset()
        thinkPicker.index = if (chat.thinkNext.isEmpty()) 0 else thinkChoices.indexOfFirst { it.value == chat.thinkNext }.coerceAtLeast(0)
        mode = ChatMode.Think
    }

    /**
     * Makes [model] the chat model (the same setting as Settings → Ollama → Model: saved, and used from the next message; the conversation stays). Not while a reply or
     * the Oracul is at work. With [retry], once Ollama has said what the new model can do (tools, thinking levels, vision), your last message is sent again to it.
     */
    fun switchModel(model: String, retry: Boolean) {
        if (gen.state == GenState.Running || chat.consulting != null) return toast("Wait for the reply to finish (or Esc to stop it), then switch the model.", error = true)
        val old = app.config.model
        if (old != model) app.update(app.config.copy(model = model))
        app.scope.launch {
            app.refreshConnection()
            val toolsNote = if (app.config.toolsEnabled && app.tools == false) " It cannot use tools, so it answers from the chat alone." else ""
            val same = if (old == model) "$model is already the chat model." else "Chat model: $model (was $old).$toolsNote"
            if (!retry) return@launch toast(same, error = toolsNote.isNotEmpty())
            if (chat.retryLastTask()) toast("$same Running your last message again.") else toast("$same Nothing to run again: you have not written a message yet.", error = true)
        }
    }

    /**
     * `/model`: the installed models in a list ([ModelPickerState]); `/model qwen3:30b` switches at once (a part of a name is enough when only one model has it:
     * `/model inkling`); `--retry` (or `retry`, `again`) after it also sends your last message again to the new model.
     */
    fun modelCommand(args: String) {
        val request = ModelSwitch.parse(args)
        if (request.retry && ModelSwitch.lastTask(chat.messages.toList()) == null) return toast("Nothing to run again yet: you have not written a message in this chat.", error = true)
        app.scope.launch {
            val details = runCatching { app.client.modelDetails() }.getOrElse { return@launch toast("Could not list the models: ${it.message}. Is Ollama running at ${app.config.ollamaUrl}?", error = true) }
            if (details.isEmpty()) return@launch toast("Ollama has no models installed. Install one with ollama pull, for example ollama pull qwen3:8b.", error = true)
            if (request.name.isEmpty()) { modelPicker.open(details, app.config.model, request.retry); mode = ChatMode.Model; return@launch }
            when (val match = ModelSwitch.resolve(request.name, details.map { it.name })) {
                is ModelSwitch.Match.Found -> switchModel(match.model, request.retry)
                is ModelSwitch.Match.Ambiguous -> toast("“${match.typed}” fits ${match.candidates.size} models: ${match.candidates.take(5).joinToString(", ")}. Type more of the name, or /model to pick.", error = true)
                is ModelSwitch.Match.Missing -> toast("${match.typed} is not installed. /model lists what is; ollama pull ${match.typed} installs it.", error = true)
            }
        }
    }

    /** `/sampling` (Ctrl+R): the dialog for temperature, top P, top K, min P and the penalties; `/sampling model` sets the model's own defaults, `/sampling custom` switches to your values. */
    fun openSampling(args: String = "") {
        when (args.trim().lowercase()) {
            "" -> if (statusFits) { paneEditor.open(); mode = ChatMode.Status } else { sampling.open(); mode = ChatMode.Sampling }
            "model" -> { app.update(com.arcana.brain.core.Sampling.toModel(app.config)); toast("Model defaults: nothing is sent, the model\'s own settings apply.") }
            "custom" -> { app.update(com.arcana.brain.core.Sampling.toCustom(app.config, app.modelParameters)); toast("Custom: your values are sent (Ctrl+R changes them).") }
            else -> toast("/sampling takes model or custom, or nothing to open the dialog.", error = true)
        }
    }

    /** `/fence <folder>`: the file tools and shell commands of this chat work only inside that folder ([com.arcana.brain.core.RunFence]); `/fence off` removes it, `/fence` says where it stands. */
    fun fenceCommand(args: String) {
        val a = args.trim()
        when {
            a.isEmpty() -> toast(if (chat.fence.isBlank()) "No fence: the tools may use every allowed folder. /fence <folder> limits this chat to one folder." else "Fenced to ${chat.fence}. /fence off removes it.")
            a.equals("off", true) || a.equals("none", true) -> { chat.fence = ""; toast("Fence removed: the tools may use every allowed folder again.") }
            !app.config.toolsEnabled -> toast("Tools are off, so there is nothing to fence. Turn them on with /tools.", error = true)
            else -> runCatching { chat.resolveFence(a) }
                .onSuccess { chat.fence = it.toString(); toast("Fenced to $it: files and shell commands work only there. /fence off removes it.") }
                .onFailure { toast(it.message ?: "Could not use that folder.", error = true) }
        }
    }

    /** `/undo` takes back the last file change the model's tools made in this chat; `/undo 3` the last three, `/undo all` every one. A file that changed since is never overwritten. */
    fun undoCommand(args: String) {
        val a = args.trim().lowercase()
        val count = when { a.isEmpty() -> 1; a == "all" -> Int.MAX_VALUE; else -> a.toIntOrNull()?.takeIf { it > 0 } ?: return toast("/undo takes a number or all: /undo 3 takes back the last three file changes.", error = true) }
        val lines = chat.changeJournal.undo(count)
        toast(lines.joinToString("  ·  ").take(300), error = lines.any { "not " in it })
    }

    fun toggleAutoRun() {
        if (!app.config.toolShell) return toast("Shell commands are off. Turn them on in Settings → Tools first.", error = true)
        val on = !app.config.toolAutoShell
        app.update(app.config.copy(toolAutoShell = on))
        toast(if (on) "Auto-run: shell commands now run WITHOUT asking (sudo, rm -rf / and the like are still refused)." else "Commands ask before they run again.", error = on)
    }

    /** `/flow` switches the flow on (the first preset) or off; `/flow careful` or `/flow off` sets it by name. */
    fun setFlow(name: String) {
        val wanted = name.trim().lowercase().ifEmpty { if (app.config.flow == Flow.OFF) Flow.CAREFUL else Flow.OFF }
        if (wanted !in Flow.NAMES) return toast("There is no flow called “$wanted”. Flows: ${Flow.NAMES.joinToString(", ")}.", error = true)
        app.update(app.config.copy(flow = wanted))
        toast(if (wanted == Flow.OFF) "Flow off: the chat model answers alone." else "Flow $wanted: every message goes analyst → planner → worker → reviewer → controller (several models run for each message; messages under 60 characters go straight to the worker).")
    }

    /** `/goal text` sets the goal and starts on it, `/goal` shows it, `/goal clear` drops it. */
    fun runGoal(args: String) {
        when {
            args.isEmpty() -> toast(chat.goal?.let { "Goal: $it" } ?: "No goal. Set one with /goal <what must be true>.")
            args.equals("clear", ignoreCase = true) -> { chat.clearGoal(); toast("Goal cleared.") }
            gen.state == GenState.Running -> toast("Wait for the reply to finish before setting a goal.", error = true)
            else -> chat.startGoal(args)
        }
    }

    fun cycleMode() {
        val next = when (app.config.toolMode) { "ask" -> "auto"; "auto" -> "plan"; else -> "ask" }
        app.update(app.config.copy(toolMode = next))
        toast(when (next) {
            "auto" -> "Auto mode: changes run at once; replaced files are backed up."
            "plan" -> "Plan mode: read-only. The model investigates and proposes a plan; nothing is changed."
            else -> "Ask mode: every change waits for your approval."
        })
    }

    fun runCommand(command: String, args: String = "") {
        // text after a command is only meaningful for these; anywhere else say so instead of guessing
        if (args.isNotEmpty() && !takesText(command)) return toast("$command takes no text after it. Type just $command.", error = true)
        when (command) {
            "/new" -> startNew()
            "/history" -> openHistory()
            "/clear" -> mode = ChatMode.ConfirmClear
            "/save" -> openSave(null)
            "/image" -> openAttach()
            "/note" -> openNotePick()
            "/vault" -> toggleVault()
            "/tools" -> toggleTools()
            "/tools-internal" -> toggleToolGroup("Internal tools", INTERNAL_TOOLS)
            "/tools-worklog" -> toggleToolGroup("Work log tools", WORKLOG_TOOLS)
            "/memory" -> when (args.lowercase()) { "" -> openMemory(); "check" -> openMemoryCheck(); else -> toast("/memory takes only “check” after it.", error = true) }
            "/skills" -> skillsCommand(args)
            "/mcp" -> mcpCommand(args)
            "/eval" -> evalCommand(args)
            "/reindex" -> chat.semantic.reindex { text, error -> toast(text, error = error) }
            "/thinking" -> toggleThinkingPane()
            "/status" -> toggleStatusPane()
            "/flow" -> setFlow(args)
            "/helpers" -> { val on = !app.config.oraculEnabled; app.update(app.config.copy(oraculEnabled = on)); toast(if (on) "Helper models on." else "Helper models off: only ${app.config.model} works (skill roles are separate: /roles).") }
            "/roles" -> { val on = !app.config.skillRolesEnabled; app.update(app.config.copy(skillRolesEnabled = on)); toast(if (on) "Skill roles on: skills use the worker, planner and reviewer they name." else "Skill roles off: a skill is run by ${app.config.model} alone.") }
            "/context" -> when (args.trim().lowercase()) {
                "" -> openContext()
                "pane" -> toggleContextPane()
                else -> toast("/context alone opens the inspector; /context pane keeps it in a pane that follows every request.", error = true)
            }
            "/context-pane" -> toggleContextPane()
            "/changes" -> toggleChangesPane()
            "/files" -> openFiles()
            "/trace" -> toggleTracePane()
            "/pane" -> runPane(args)
            "/traces" -> { tracesView.open(); mode = ChatMode.Traces }
            "/artifacts" -> if (chat.artifacts.isEmpty()) toast("Nothing written or changed in this chat yet.") else { artifactsDialog.index = 0; mode = ChatMode.Artifacts }
            "/goal" -> runGoal(args)
            "/mode" -> cycleMode()
            "/autorun" -> toggleAutoRun()
            "/fence" -> fenceCommand(args)
            "/undo" -> undoCommand(args)
            "/effort", "/think" -> if (args.isBlank()) openThinkPicker() else setEffortFromText(args)
            "/sampling" -> openSampling(args)
            "/model" -> modelCommand(args)
            "/compact" -> runCompact()
            "/oracul" -> runOracul(compare = false, only = args.ifEmpty { null })
            "/compare" -> runOracul(compare = true, only = args.ifEmpty { null })
            "/takeover" -> runTakeover()
            "/revise" -> runCatching { chat.revise(args) }.onFailure { toast(it.message ?: "Nothing to revise.", error = true) }
            "/append" -> openTargetPick(Target.Append)
            "/replace" -> openTargetPick(Target.Replace)
            else -> toast(unknownCommand(command, slashItemsNow), error = true)
        }
    }

    fun send() {
        var text = input.text.trim()
        if (text.isEmpty() && chat.attachments.isEmpty) return
        if (chat.compacting) return toast("Compacting the chat: wait until the summary is ready, then send your message (your text stays in the field).", error = true)
        // while the model works a message is queued: it joins the turn at the next tool round, or follows the reply
        if (gen.state == GenState.Running) {
            // pictures and files go with the queued message; a note or a skill has to start its own turn
            if (text.startsWith("/") || chat.attachments.peek().notes.isNotEmpty()) return toast("Commands, notes and skills cannot be queued. Wait for the reply, or cancel it with Esc Esc.", error = true)
            val body = chat.attachments.takePastedPictures(text)
            input.clear()
            chat.enqueue(body, chat.attachments.drain())
            return
        }
        if (text.startsWith("/") && chat.attachments.isEmpty) {
            when (val route = routeSlash(text, slashItemsNow)) {
                // not understood: say why and keep what was typed, so nothing is lost
                is SlashRoute.Refused -> return toast(route.message, error = true)
                is SlashRoute.Command -> { input.clear(); return runCommand(route.name, route.args) }
                is SlashRoute.Use -> {
                    val known = route.item
                    input.clear()
                    // a skill or a tool typed out with its request after it (`/forecast ETH`, `/read_note Plan`) does what the menu would have done, then the request is sent
                    if (known.skill) useSlashNow(known)
                    if (route.args.isEmpty()) { if (known.tool) input.set("Use the ${known.name} tool to "); return }
                    text = if (known.tool) "Use the ${known.name} tool to ${route.args}" else route.args
                }
            }
        }
        input.clear()
        output.reset()
        if (app.config.toolsEnabled && app.tools == false) toast("${app.config.model} cannot use tools, so it will only answer. Choose another model in Settings → Ollama → Model.", error = true)
        chat.send(text) { input.set(text) }
    }

    // a prompt template run from the Prompts tab: its text is in the field, and it goes out as soon as the chat is shown
    LaunchedEffect(chat.autoSend) { if (chat.autoSend) { chat.autoSend = false; send() } }

    // Select mode walks entries: each of your messages is one, and a reply is split into its Markdown blocks.
    val shownMessages = chat.messages.toList() + if (gen.text.isNotEmpty()) listOf(ChatMessage.assistant(gen.text)) else emptyList()
    val hideSystem = app.config.systemMessages == "hidden"
    val drawn = inOrder(shownMessages)
    var runningTick by remember { mutableStateOf(0) }
    LaunchedEffect(chat.runningTool) { while (chat.runningTool != null) { kotlinx.coroutines.delay(500); runningTick++ } }
    val entries = drawn.flatMap { entriesOf(it.message, hideSystem) }

    Commands(
        listOf(
            Command("New chat", "Chat", "/new") { startNew() },
            Command("Chat history…", "Chat", "/history") { openHistory() },
            Command("Save chat to the vault…", "Chat", "Ctrl+S") { openSave(null) },
            Command("Attach a note…", "Chat", "@") { openNotePick() },
            Command("Attach a file or picture…", "Chat", "Ctrl+O") { openAttach() },
            Command("Paste from the clipboard", "Chat", "Ctrl+V") { chat.attachments.paste(input) { text, error -> toast(text, error) } },
            Command("Memory file (ARCANA.md): open and edit", "Chat", "/memory") { openMemory() },
            Command("Skills: list them (what each does, how to use it)", "Chat", "/skills") { openSkills() },
            Command("MCP servers: status and what their tools cost in context", "Chat", "/mcp", app.config.mcpServers.isNotEmpty()) { mcpCommand("") },
            Command(if (app.config.mcpEnabled) "MCP tools: switch all off (saves their context)" else "MCP tools: switch all on", "Chat", "/mcp", app.config.mcpServers.isNotEmpty()) { mcpCommand(if (app.config.mcpEnabled) "off" else "on") },
            Command("Evals: list the suites (run one with /eval <suite>)", "Chat", "/eval") { evalCommand("") },
            Command(if (app.config.skillsEnabled) "Skills: turn off" else "Skills: turn on", "Chat", if (app.config.skillsEnabled) "/skills off" else "/skills on") { toggleSkills() },
            Command("Semantic search: build or refresh the index of the vault", "Chat", "/reindex") { chat.semantic.reindex { text, error -> toast(text, error = error) } },
            Command("Reasoning effort: choose for the next message (what the model offers)", "Chat", "Ctrl+G") { openThinkPicker() },
            Command("Chat model: switch to another installed model", "Chat", "/model") { modelCommand("") },
            Command("Chat model: switch and run my last message again", "Chat", "/model --retry", ModelSwitch.lastTask(chat.messages.toList()) != null) { modelCommand("--retry") },
            Command("Sampling: temperature, top P, top K, min P, penalties", "Chat", "Ctrl+R") { openSampling() },
            Command(if (app.config.thinkingPane) "Thinking pane: turn off" else "Thinking pane: show the model's thoughts live", "Chat", "/thinking") { toggleThinkingPane() },
            Command(if (app.config.statusPane) "Status pane: turn off (model, sampling, context window)" else "Status pane: show model, sampling and context window", "Chat", "/status") { toggleStatusPane() },
            Command("Tools mode: ${app.config.toolMode} → next (ask, auto, plan)", "Chat", "/mode", app.config.toolsEnabled) { cycleMode() },
            Command("Oracul: second opinion on the last answer", "Chat", "/oracul", lastAnswer != null) { runOracul(compare = false) },
            Command("Oracul: compare with another model's answer", "Chat", "/compare", lastAnswer != null) { runOracul(compare = true) },
            Command("Oracul: take over the turn the main model failed", "Chat", "/takeover", gen.state == GenState.Failed) { runTakeover() },
            Command("Oracul: have the main model revise its answer", "Chat", "/revise", Oracul.hasOpenOpinion(chat.messages.toList())) { runCatching { chat.revise() }.onFailure { toast(it.message ?: "Nothing to revise.", error = true) } },
            Command("Compact the chat: summarize the older part", "Chat", "/compact", chat.messages.size >= Compaction.MIN_MESSAGES) { runCompact() },
            Command(if (app.config.toolAutoShell) "Shell commands: ask before running again" else "Shell commands: run without asking", "Chat", "/autorun", app.config.toolsEnabled && app.config.toolShell) { toggleAutoRun() },
            Command(if (app.config.toolsEnabled) "Tools: turn off" else "Tools: turn on (read and write notes and files)", "Chat", "/tools") { toggleTools() },
            Command(if (app.config.chatUseVault) "Answer from my vault: turn off" else "Answer from my vault: turn on", "Chat", "/vault") { toggleVault() },
            Command("Files of the Working folder: read them and see what this chat changed", "Chat", "Tab", app.config.projectFolder.isNotBlank()) { openFiles() },
            Command("Files and notes changed in this chat", "Chat", "Esc then f", chat.artifacts.isNotEmpty()) { artifactsDialog.index = 0; mode = ChatMode.Artifacts },
            Command("What the model was sent (context inspector)", "Chat", "/context", chat.lastContext != null) { openContext() },
            Command(if (app.config.contextPane) "Context pane: turn off" else "Context pane: follow what the model is sent, part by part", "Chat", "/context-pane") { toggleContextPane() },
            Command(if (app.config.tracePane) "Trace pane: turn off" else "Trace pane: follow the turn (rounds, tools, waits, times)", "Chat", "/trace") { toggleTracePane() },
            Command("Traces: every turn of this chat as a tree with times", "Chat", "/traces") { tracesView.open(); mode = ChatMode.Traces },
            Command("Move the last used pane to its next slot", "Chat", Shortcuts.label("Ctrl+L"), PaneId.entries.any { Docks.enabled(app.config, it) }) { movePane() },
            Command("Select & copy", "Chat", "Esc then s", entries.isNotEmpty()) { browsing = true; output.beginSelect { toast(it.text) } },
            Command("Append the last answer to a note…", "Chat", "/append", lastAnswer != null) { openTargetPick(Target.Append) },
            Command("Replace a note with the last answer…", "Chat", "/replace", lastAnswer != null) { openTargetPick(Target.Replace) },
            Command("Erase this chat…", "Chat", "/clear", chat.messages.isNotEmpty()) { mode = ChatMode.ConfirmClear },
        ),
    )

    // typing "/" at the start of a message opens a menu of commands and tools (↑↓ choose, Tab or Enter use, Esc close)
    val slashQuery = input.text.takeIf { mode == ChatMode.Chat && !browsing && chat.question == null && chat.approval == null && it.startsWith("/") && ' ' !in it && '\n' !in it }?.drop(1)
    // the skills are read from the vault folder (never hardcoded): when Chat opens, after each message, and again every time the menu opens, so one added in Obsidian shows up at once
    val skillList = remember(app.config.vaultPath, app.config.skillsEnabled, app.config.skillsFolder, chat.messages.size, slashQuery != null) {
        val vault = app.openVault().getOrNull()
        if (vault == null || !app.config.skillsEnabled) emptyList() else Skills.discoverAll(vault, app.skillsFolder())
    }
    val slashItems = remember(app.config.vaultPath, skillList) {
        SlashCommands + skillList.map { SlashItem("/" + it.name, it.description.ifEmpty { "(no description)" }.substringBefore(". ").take(80).trimEnd('.'), false, skill = true, usage = if (it.usage.isEmpty()) "e.g. /${it.name} <what you want>   (attaches the skill and sends your request)" else "/${it.name} ${it.usage}   (attaches the skill; type the arguments and press Enter)") } + (chat.toolboxFor(app.config.copy(toolsEnabled = true, toolMode = "ask"))?.specs.orEmpty())
            .map { SlashItem(it.name, it.description.substringBefore(". ").substringBefore("\n").take(80).trimEnd('.'), true, kind = SlashKind.forTool(it.name, it.risk), label = com.arcana.brain.core.mcp.McpTools.display(it.name)?.removeSuffix(" (MCP)"), usage = toolUsage(it.name, (it.parameters["required"] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { r -> (r as? kotlinx.serialization.json.JsonPrimitive)?.content }.orEmpty())) }
    }
    slashItemsNow = slashItems
    val slashMatches = if (slashQuery == null) emptyList() else slashMatches(slashItems, slashQuery).take(8)
    var slashIndex by remember(slashQuery) { androidx.compose.runtime.mutableIntStateOf(0) }
    // an example of how to type the highlighted entry, one row under it
    val slashUsage = slashMatches.getOrNull(slashIndex.coerceIn(0, (slashMatches.size - 1).coerceAtLeast(0)))?.usage.orEmpty()

    fun useSlash(item: SlashItem) {
        if (item.skill) {
            // attaching is explicit: a chip above the field, and Arcana puts the skill's text into the message when it is sent (the model need not call use_skill)
            val skill = skillList.firstOrNull { "/" + it.name == item.name }
            input.clear()
            if (skill == null) return toast("That skill is no longer in ${app.skillsShown()}.", error = true)
            if (skill.path !in chat.attachments.notes) chat.attachments.notes += skill.path
            toast(if (app.config.toolsEnabled) "Skill ${skill.name} attached. Type what you want and press Enter (Backspace on an empty field removes it)."
                else "Skill ${skill.name} attached, but tools are off, so it cannot act. Turn them on with /tools.", error = !app.config.toolsEnabled)
        } else if (item.tool) input.set("Use the ${item.name} tool to ")
        else { input.clear(); runCommand(item.name) }
    }

    useSlashNow = ::useSlash
    val attachments = chat.attachments
    val request = saving
    val leave = leaving
    val approval = chat.approval
    val question = chat.question
    FocusMode(
        if (approval != null || question != null) true else when (mode) {
            // no field here: the screen numbers, ? and Ctrl+P keep working
            ChatMode.Traces -> false
            ChatMode.Files -> false
            // while a reply runs and the field is empty, the number keys switch screens (the reply keeps going); the first letter typed brings the field back
            ChatMode.Chat -> if (attachments.browsing) attachments.filtering else !browsing && !(gen.state == GenState.Running && input.text.isEmpty())
            ChatMode.History -> historyPicker.filtering
            ChatMode.Think -> thinkPicker.filtering
            ChatMode.Model -> modelPicker.picker.filtering
            ChatMode.Sampling -> sampling.typing
            ChatMode.Mcp -> if (mcp.server == null) mcp.servers.filtering else mcp.tools.filtering
            ChatMode.Status -> paneEditor.typing
            ChatMode.PickNote, ChatMode.PickTarget -> notePicker.filtering
            else -> true
        },
    )
    if (question != null) Hints(*(if (question.typing) arrayOf("Enter  send the answer", *(if (question.options.isNotEmpty()) arrayOf("↑  back to options") else emptyArray()), "Esc  skip") else arrayOf("↑↓  move", if (question.multiple) "Space  tick" else "Enter  choose", *(if (question.multiple) arrayOf("Enter  confirm") else emptyArray()), "1-${question.options.size}  pick", "t  type my own", "Esc  skip")))
    else if (approval != null) Hints("y  ${approval.yes.lowercase()}", "n  no", *(if (approval.always) arrayOf("a  ${approval.alwaysLabel?.lowercase() ?: "always this session"}") else emptyArray())) else if (attachments.browsing) Hints(*attachBrowserHints(attachments).toTypedArray()) else when (mode) {
        ChatMode.Save -> Hints("Enter  save", "Tab  whole chat / last answer", "Ctrl+O  overwrite a note", "Esc  cancel")
        ChatMode.Leave -> Hints("w  save to vault", "Esc  leave chat", "any other key  stay")
        ChatMode.ConfirmClear -> Hints("y  erase this chat", "any other key  keep")
        ChatMode.Artifacts -> Hints("↑↓  choose", "Enter  open the note in the Library", "1-9  open that one", "any other key  back")
        ChatMode.Skills -> Hints("↑↓  choose", "Enter  use it", "o  open the skill note", "s  skills ${if (app.config.skillsEnabled) "off" else "on"}", "any other key  back")
        ChatMode.Traces -> {} // its buttons are on the screen
        ChatMode.Files -> {} // its buttons are on the screen
        ChatMode.Context -> if (inspector.reading) Hints("↑↓  scroll", "PgUp/PgDn  page", "c  copy it", "Esc  back to the parts") else Hints("↑↓  choose", "Enter  read the part as sent", "c  copy it", "Esc  back")
        ChatMode.ConfirmMemory -> Hints("y  remove the repeated lines", "any other key  leave it as it is")
        ChatMode.ConfirmCancel -> Hints("Enter  cancel it", "y  cancel it", "any other key  keep going")
        ChatMode.ConfirmReplace -> Hints("y  replace", "any other key  keep the note")
        ChatMode.History -> Hints("↑↓  move", "Enter  open", "/  filter", "Esc  back")
        ChatMode.Think -> Hints("↑↓  move", "Enter  use for the next message", "d  make it the Settings value", "Esc  back")
        ChatMode.Model -> if (modelPicker.retry) Hints("↑↓  move", "Enter  switch and run the last message again", "/  filter", "Esc  back") else Hints("↑↓  move", "Enter  switch", "r  switch and run the last message again", "/  filter", "Esc  back")
        ChatMode.Sampling -> if (sampling.typing) Hints("Enter  save", "blank  the model's own", "Ctrl+U  clear line", "Esc  cancel") else Hints("↑↓  move", "←→  change", "Enter  type a value", "m  mode", "r  model defaults", "Esc  back")
        ChatMode.Mcp -> Hints(*mcp.hints())
        ChatMode.Status -> if (paneEditor.typing) Hints("Enter  save", "Ctrl+U  clear line", "Esc  cancel") else Hints("↑↓  move", "←→  change", "Enter  type or next", "m  sampling mode", "r  model defaults", "Esc  done")
        ChatMode.PickNote -> Hints("type  search", "↑↓  move", "Enter  attach", "Esc  cancel")
        ChatMode.PickTarget -> Hints("type  search", "↑↓  move", "Enter  ${target.verb.lowercase()}", "Esc  cancel")
        ChatMode.Chat -> when {
            output.selecting -> Hints("↑↓  move", "Space  tick", "c  copy", "b  code only", "Esc  leave")
            chat.compacting -> Hints("Wait: summarizing the chat, then you can send", "↑↓  scroll")
            gen.state == GenState.Running -> Hints("Enter  ${if (browsing) "type a message" else "queue a message"}", *(if (chat.queued.isNotEmpty()) arrayOf("Backspace  remove queued") else emptyArray()), if (browsing) "Esc  cancel reply" else "Esc  leave the field", "↑↓  scroll", *paneHints())
            browsing -> Hints("Enter  type a message", "e  expand tool results", "s  select & copy", "↑↓/Space  scroll", "1-9  screens", *paneHints())
            slashMatches.isNotEmpty() -> Hints("↑↓  choose", "Tab  complete", "Enter  run", "Esc  close")
            else -> Hints("Enter  send", "Alt+Enter  new line", "/  commands", "@  note", "Ctrl+O  attach", "Ctrl+V  paste", "Ctrl+S  save", "↑↓  scroll", *paneHints())
        }
    }

    KeyHelp(if (mode == ChatMode.Traces) traceKeySections(app.config.plainGlyphs) else null)
    // the question and approval dialogs are drawn in the chat only: a turn watched in /traces goes back there to ask, and returns once answered
    var backToTraces by remember { mutableStateOf(false) }
    val waiting = question != null || approval != null
    androidx.compose.runtime.LaunchedEffect(waiting) {
        if (waiting && mode == ChatMode.Traces) { backToTraces = true; mode = ChatMode.Chat }
        else if (!waiting && backToTraces) { backToTraces = false; if (mode == ChatMode.Chat) mode = ChatMode.Traces }
    }

    // a vault without ARCANA.md gets one, with an offer to fill it in
    androidx.compose.runtime.LaunchedEffect(Unit) { chat.offerMemory() }
    // a skill asked for a model that cannot be used: say so once
    androidx.compose.runtime.LaunchedEffect(chat.routeNote) { chat.routeNote?.let { toast(it); chat.routeNote = null } }
    androidx.compose.runtime.LaunchedEffect(chat.roleNote) { chat.roleNote?.let { toast(it, error = true); chat.roleNote = null } }
    // the worker failed this turn: offer the Oracul (never automatic, it is one keystroke away)
    // a reply that was cancelled or failed does not send what was queued behind it: it goes back to the message field
    androidx.compose.runtime.LaunchedEffect(gen.state) {
        if ((gen.state == GenState.Failed || gen.state == GenState.Cancelled) && chat.queued.isNotEmpty()) {
            val back = chat.takeQueued()
            chat.attachments.restore(back.sent + chat.attachments.peek())
            if (back.text.isNotEmpty()) input.set(if (input.text.isBlank()) back.text else back.text + "\n\n" + input.text)
            toast("Your queued message is back in the field.")
        }
    }
    androidx.compose.runtime.LaunchedEffect(gen.state) {
        if (gen.state == GenState.Failed && com.arcana.brain.core.Oracul.model(app.config).isNotEmpty() && app.config.oraculAuto != "off") toast("The model failed this turn. Type /takeover to let ${com.arcana.brain.core.Oracul.model(app.config)} finish it.")
    }

    val pace = remember { KeyPace() }
    val questionWidth = panelWidth()
    KeyHandler { key ->
        val pasted = pace.next()
        if (question != null) {
            if (scrollQuestion(question, key, questionWidth)) return@KeyHandler true
            // a question from the model owns the keys: digits pick, t types an answer, Esc skips; other keys (Ctrl+C, screen numbers) still work
            if (question.typing) {
                // the last row is a text field inside the dialog: typed letters and digits go to it
                return@KeyHandler when {
                    key == Key.Escape -> { chat.answerQuestion(null); true }
                    key == Key.Enter -> { chat.activate(); true }
                    key == Key.Up && question.options.isNotEmpty() -> { chat.move(-1); true }
                    key == Key.Down && question.options.isNotEmpty() -> { chat.move(1); true }
                    key == Key.PasteImage -> { com.idea.ink.input.Clipboard.readText()?.let { com.arcana.brain.app.design.insertPasted(question.field, it) }; true }
                    else -> question.field.onKey(key)
                }
            }
            return@KeyHandler when {
                key == Key.Up -> { chat.move(-1); true }
                key == Key.Down -> { chat.move(1); true }
                key == Key.Enter -> { chat.activate(); true }
                key.char == ' ' && question.multiple -> { chat.tickCurrent(); true }
                key.char != null && key.char!!.isDigit() && key.char != '0' -> { chat.pick(key.char!! - '0'); true }
                key.char == 't' || key.char == 'T' -> { question.cursor = question.options.size; true }
                key == Key.Escape -> { chat.answerQuestion(null); true }
                else -> false
            }
        }
        if (approval != null) {
            // a pending change owns y / n / a / Esc; other keys (screen numbers, Ctrl+C) still work
            return@KeyHandler when {
                key.char == 'y' || key.char == 'Y' -> { chat.answer(ChatSession.ApprovalChoice.Allow); true }
                key.char == 'a' || key.char == 'A' -> { if (approval.always) chat.answer(ChatSession.ApprovalChoice.Always); true }
                key.char == 'n' || key.char == 'N' || key == Key.Escape -> { chat.answer(ChatSession.ApprovalChoice.Deny); true }
                else -> false
            }
        }
        if (attachments.browsing) return@KeyHandler attachments.handle(key)
        when (mode) {
            ChatMode.Save -> when {
                key == Key.Escape -> { saving = null; mode = ChatMode.Chat; true }
                key == Key.Enter -> { if (saveTitle.text.isNotBlank()) request?.let { doSave(it) }; true }
                key == Key.Tab -> { saving = request?.copy(lastAnswerOnly = !request.lastAnswerOnly); true }
                // Ctrl+O: overwrite a note that is already in the vault instead of creating a new one
                key == Key.Browse -> {
                    if (request?.lastAnswerOnly == true && lastAnswer == null) toast("There is no answer to save yet.", error = true)
                    else { target = Target.Replace; overwriting = request; notePicker.reset(); notePicker.startFiltering(); mode = ChatMode.PickTarget }
                    true
                }
                else -> saveTitle.onKey(key)
            }
            ChatMode.Leave -> {
                when {
                    key == Key.Escape -> { mode = ChatMode.Chat; leave?.let { navigator.navigate(it, force = true) }; leaving = null }
                    key.char == 'w' || key.char == 'W' || key == Key.Save -> { val to = leave; leaving = null; openSave(to) }
                    else -> { leaving = null; mode = ChatMode.Chat }
                }
                true
            }
            ChatMode.ConfirmClear -> {
                if (key.char == 'y' || key.char == 'Y') {
                    gen.reset()
                    output.reset()
                    chat.deleteCurrent()
                    toast("Chat erased")
                }
                mode = ChatMode.Chat
                true
            }
            ChatMode.Traces -> {
                val title = chat.title
                val used = tracesView.handle(key, chatTurns(chat)) { t, what ->
                        if (what == 'c') toast(if (com.idea.ink.input.Clipboard.writeText(com.arcana.brain.core.TraceFormat.markdown(t, title))) "Copied turn ${t.turn} as Markdown." else "Could not reach the clipboard.")
                        else runCatching { exportTrace(t, title) }.onSuccess { toast("Turn ${t.turn} written to ${it.toString().replace(System.getProperty("user.home"), "~")}") }.onFailure { toast("Could not write the trace: ${it.message}", error = true) }
                    }
                // a key the view has no use for goes on to the shell (screen numbers, ?, Ctrl+P)
                if (!used && key == Key.Escape) { mode = ChatMode.Chat; true } else used
            }
            ChatMode.Files -> when (files.handle(key)) {
                FilesKey.Used -> true
                FilesKey.Close -> { mode = ChatMode.Chat; true }
                FilesKey.Attach -> {
                    files.selected?.let {
                        if (com.arcana.brain.core.SecretFiles.isSecret(it)) toast("${it.fileName} holds secrets: it is not sent to the model.", error = true)
                        else chat.attachments.add(it).let { (text, error) -> toast(text, error) }
                    }
                    true
                }
                FilesKey.OpenOutside -> { files.selected?.let { if (!SystemOpen.edit(it)) toast("Could not open ${it.fileName}.", error = true) }; true }
                null -> when {
                    key == Key.NextTab -> { nextPaneTab(); true }
                    key == Key.MovePane -> { movePane(); true }
                    key.char?.let { Docks.sideOfKey(it) }?.let { (dock, _) -> Docks.panesOn(app.config, dock).isNotEmpty() } == true ->
                        { Docks.sideOfKey(key.char!!)!!.let { (dock, larger) -> stepSide(dock, larger) }; true }
                    else -> false
                }
            }
            ChatMode.Context -> {
                if (!inspector.handle(key, chat.lastContext) { part, ok -> toast(if (ok) "Copied “${part.title}” (~${part.tokens} tokens)." else "Could not reach the clipboard.") }) mode = ChatMode.Chat
                true
            }
            ChatMode.Artifacts -> {
                val list = Artifacts.entries(chat.artifacts.toList())
                val root = app.openVault().getOrNull()?.root
                fun open(i: Int) {
                    val picked = list.getOrNull(i)?.artifact ?: return
                    val note = root?.let { Artifacts.libraryNote(picked, it) }
                    if (note != null) { mode = ChatMode.Chat; navigator.openLibrary(LibraryFilter.All, note = note) }
                    else toast(if (picked.action == "deleted") "${picked.path} is deleted." else "${picked.path} is not a note the Library can open (only Markdown notes in the vault).", error = picked.action == "deleted")
                }
                if (!artifactsDialog.handle(key, list.size, ::open)) mode = ChatMode.Chat
                true
            }
            ChatMode.Skills -> {
                val picked = skillsFound.getOrNull(skillsDialog.index)
                when {
                    key.char == 's' || key.char == 'S' -> toggleSkills()
                    key.char == 'o' || key.char == 'O' -> {
                        val root = app.openVault().getOrNull()?.root
                        val inVault = picked != null && root != null && runCatching { java.nio.file.Files.isRegularFile(root.resolve(picked.path)) && !java.nio.file.Path.of(picked.path).isAbsolute }.getOrDefault(false)
                        if (inVault) { mode = ChatMode.Chat; navigator.openLibrary(LibraryFilter.All, note = picked!!.path) }
                        else if (picked != null) toast("${picked.name} is not in your vault (${picked.path}): open it in an editor.", error = true)
                    }
                    else -> if (!skillsDialog.handle(key, skillsFound.size) { i ->
                        val skill = skillsFound.getOrNull(i) ?: return@handle
                        when {
                            !app.config.skillsEnabled -> toast("Skills are off: press s to turn them on, then Enter.", error = true)
                            skill.problems.isNotEmpty() -> toast("${skill.name} needs attention: ${skill.problems.first()}", error = true)
                            else -> { mode = ChatMode.Chat; useSlash(SlashItem("/" + skill.name, skill.description, false, skill = true)) }
                        }
                    }) mode = ChatMode.Chat
                }
                true
            }
            ChatMode.ConfirmMemory -> {
                if (key.char == 'y' || key.char == 'Y') {
                    val removed = app.openVault().getOrNull()?.let { runCatching { it.cleanMemory() }.getOrDefault(0) } ?: 0
                    toast(if (removed == 0) "Nothing to remove." else "Removed $removed repeated line${if (removed == 1) "" else "s"}.")
                }
                memoryAudit = null
                mode = ChatMode.Chat
                true
            }
            ChatMode.ConfirmCancel -> {
                // the reply may have finished while the question was open: then there is nothing left to cancel
                if (key == Key.Enter || key.char == 'y' || key.char == 'Y') { if (gen.state == GenState.Running) gen.cancel() else chat.cancelOracul(); app.recordEvent(Events.CANCEL) }
                mode = ChatMode.Chat
                true
            }
            ChatMode.ConfirmReplace -> {
                if (key.char == 'y' || key.char == 'Y') replaceTarget?.let { applyToNote(it) } else { replaceTarget = null; overwriting = null; saving = null; mode = ChatMode.Chat }
                true
            }
            ChatMode.History -> when {
                historyPicker.handle(key, past) { it.title } -> true
                key == Key.Enter -> {
                    historyPicker.selected(past) { it.title }?.let {
                        gen.reset()
                        output.reset()
                        chat.open(it)
                        toast("Opened “${it.title}”")
                    }
                    mode = ChatMode.Chat
                    true
                }
                key == Key.Escape -> { mode = ChatMode.Chat; true }
                else -> false
            }
            ChatMode.Sampling -> sampling.handle(key, app, { toast(it) }) { mode = ChatMode.Chat }
            ChatMode.Mcp -> { mcp.handle(key, app, { mode = ChatMode.Chat; mcpCommand("edit") }) { mode = ChatMode.Chat }; true }
            ChatMode.Status -> paneEditor.handle(key, app) { mode = ChatMode.Chat }
            ChatMode.Model -> modelPicker.handle(key, ::switchModel) { mode = ChatMode.Chat }
            ChatMode.Think -> when {
                thinkPicker.handle(key, thinkChoices) { it.label } -> true
                key == Key.Enter -> {
                    thinkPicker.selected(thinkChoices) { it.label }?.let { picked ->
                        chat.thinkNext = picked.value
                        toast(if (picked.value.isEmpty()) "The next message uses the Settings value (think ${thinkLabel(app.config.thinking).lowercase()})." else "Next message: think ${picked.value}. After you send it, the Settings value (${thinkLabel(app.config.thinking).lowercase()}) is used again.")
                    }
                    mode = ChatMode.Chat
                    true
                }
                key.char == 'd' && !thinkPicker.filtering -> {
                    thinkPicker.selected(thinkChoices) { it.label }?.let { picked ->
                        app.update(app.config.copy(thinking = picked.value.ifEmpty { app.config.thinking }))
                        chat.thinkNext = ""
                        toast("Settings → Thinking is now ${thinkLabel(app.config.thinking).lowercase()} for every message.")
                    }
                    mode = ChatMode.Chat
                    true
                }
                key == Key.Escape -> { mode = ChatMode.Chat; true }
                else -> false
            }
            ChatMode.PickNote, ChatMode.PickTarget -> {
                val choices = noteChoices()
                when {
                    key == Key.Escape -> { mode = if (overwriting != null) ChatMode.Save else ChatMode.Chat; overwriting = null; true }
                    key == Key.Enter -> {
                        val picked = notePicker.selected(choices) { it.path }
                        if (picked == null) {
                            true
                        } else if (mode == ChatMode.PickNote) {
                            if (picked.path !in chat.attachments.notes) chat.attachments.notes += picked.path
                            mode = ChatMode.Chat
                            true
                        } else if (target == Target.Replace) {
                            replaceTarget = picked.path
                            mode = ChatMode.ConfirmReplace
                            true
                        } else {
                            applyToNote(picked.path)
                            true
                        }
                    }
                    else -> {
                        notePicker.handle(key, choices) { it.path }
                        if (!notePicker.filtering) notePicker.startFiltering()
                        true
                    }
                }
            }
            ChatMode.Chat -> when {
                // `?` on an empty field is the key map, as the footer says ("? keys"), also while the field has the keyboard; with text in the field it is just a question mark
                key.char == '?' && input.text.isEmpty() && !browsing && slashMatches.isEmpty() -> false
                // a digit with an empty field during a reply is a screen number: leave it to the shell
                gen.state == GenState.Running && input.text.isEmpty() && !browsing && key.char?.let { it in '0'..'9' } == true -> false
                // a side's size keys ([ ] left, { } right, ( ) bottom, < > top): only with nothing typed yet (or while browsing), and only for a side that holds a pane (shown or folded),
                // so a bracket opening a message is still typed when no pane docks there
                key.char?.let { Docks.sideOfKey(it) }?.let { (dock, _) -> Docks.panesOn(app.config, dock).isNotEmpty() } == true && (input.text.isEmpty() || browsing) ->
                    { Docks.sideOfKey(key.char!!)!!.let { (dock, larger) -> stepSide(dock, larger) }; true }
                key == Key.NextTab -> { nextPaneTab(); true }
                key == Key.MovePane -> { movePane(); true }
                key == Key.Effort -> { openThinkPicker(); true }
                key == Key.Sampling -> { openSampling(); true }
                key == Key.Save -> { openSave(null); true }
                key == Key.Browse -> { openAttach(); true }
                key == Key.PasteImage -> { chat.attachments.paste(input) { text, error -> toast(text, error) }; true }
                output.selecting -> output.handle(key, entries, onNotice = { toast(it.text) })
                slashMatches.isNotEmpty() && key == Key.Escape -> { input.clear(); true }
                slashMatches.isNotEmpty() && key == Key.Up -> { slashIndex = (slashIndex - 1).mod(slashMatches.size); true }
                slashMatches.isNotEmpty() && key == Key.Down -> { slashIndex = (slashIndex + 1).mod(slashMatches.size); true }
                // Tab completes the highlighted name into the field (`/revise `), ready for the text that follows; Enter runs it
                slashMatches.isNotEmpty() && key == Key.Tab -> { input.set(slashMatches[slashIndex.coerceIn(0, slashMatches.size - 1)].name.let { if (it.startsWith("/")) it else "/$it" } + " "); true }
                // Tab on an empty field: the files of the Working folder in place of the conversation
                key == Key.Tab && input.text.isEmpty() && app.config.projectFolder.isNotBlank() -> { openFiles(); true }
                slashMatches.isNotEmpty() && key == Key.Enter -> { useSlash(slashMatches[slashIndex.coerceIn(0, slashMatches.size - 1)]); true }
                key == Key.Escape -> when {
                    // typing while a reply runs: the first Esc only leaves the field (to scroll, select and copy, or switch screens); the next one asks about cancelling
                    !browsing && (gen.state == GenState.Running || chat.consulting != null) && chat.messages.isNotEmpty() -> { browsing = true; toast("Left the field. Esc again cancels the reply, Enter types."); true }
                    // a running reply is never cancelled by a stray key: Esc asks first (Settings → Console → Confirm before cancelling)
                    gen.state == GenState.Running -> { if (app.config.confirmCancel) mode = ChatMode.ConfirmCancel else { gen.cancel(); app.recordEvent(Events.CANCEL) }; true }
                    // the Oracul or the judge working on its own (an opinion, a comparison, a takeover): the same question, then nothing is added
                    chat.consulting != null -> { if (app.config.confirmCancel) mode = ChatMode.ConfirmCancel else { chat.cancelOracul(); app.recordEvent(Events.CANCEL) }; true }
                    browsing -> { browsing = false; true }
                    chat.messages.isNotEmpty() -> { browsing = true; true }
                    else -> false
                }
                browsing -> when {
                    key == Key.Enter -> { browsing = false; true }
                    // f: the files and notes the model wrote or changed in this chat (the ✦ pill)
                    key.char == 'e' -> { expandTools = !expandTools; toast(if (expandTools) "Tool results unfolded (up to $EXPANDED_RESULT_LINES lines each). e folds them." else "Tool results folded."); true }
                    key.char == 'f' && chat.artifacts.isNotEmpty() -> { artifactsDialog.index = 0; mode = ChatMode.Artifacts; true }
                    else -> output.handle(key, entries, letters = true, onNotice = { toast(it.text) })
                }
                // in a message of several lines Up/Down move the caret between them; on the first / last line they scroll the conversation
                (key == Key.Up || key == Key.Down) && input.text.contains('\n') && input.onKey(key) -> true
                // Up/Down and PageUp/PageDown scroll while typing; letters and Space always type.
                output.handle(key, entries, letters = false, onNotice = { toast(it.text) }) -> true
                // `@` picks a note when typed (in pasted text it is just text) unless it follows a letter or digit (`name@`: an address is typed as it is); it looks at the character before the caret, so it also works after a full stop or a bracket, and in the middle of a text
                key.char == '@' && !pasted && input.text.getOrNull(input.caretAt - 1).let { before -> before == null || !before.isLetterOrDigit() } -> { openNotePick(); true }
                // a backslash right before the caret turns Enter into a line break: works in every terminal (Alt+Enter too, where Option sends Esc)
                key == Key.Enter && endsWithBackslash(input) -> { input.onKey(Key.Backspace); input.onKey(Key.PastedNewline); true }
                key == Key.Enter -> { send(); true }
                // Backspace on an empty message takes back the last attachment.
                key == Key.Backspace && input.text.isEmpty() && chat.attachments.removeLast() -> true
                // ...and then the newest queued message (typed while the model worked, not sent yet): dismissed
                key == Key.Backspace && input.text.isEmpty() && chat.dismissQueued() -> { toast("Queued message removed."); true }
                else -> chat.attachments.edit(key)
            }
        }
    }

    if (attachments.browsing) {
        AttachBrowser(attachments)
        return
    }
    Stack {
        when (mode) {
            ChatMode.Save -> SaveDialog(saveTitle, request?.lastAnswerOnly == true, chat.messages.size, app.config.outputFolder)
            ChatMode.Leave -> LeaveDialog(chat.title, chat.messages.size - chat.savedMessages)
            ChatMode.ConfirmClear -> ConfirmClearDialog(chat.title, chat.messages.size)
            ChatMode.Traces -> TracesView(chat, tracesView, app.config.plainGlyphs)
            ChatMode.Context -> if (inspector.reading) ContextPartView(inspector.part(chat.lastContext), inspector.output) else {
                val vault = app.openVault().getOrNull()
                ContextInspectorView(
                    chat.lastContext, inspector.index, app.config.plainGlyphs, app.config.autoCompactPercent,
                    memoryFile = vault?.let { com.arcana.brain.core.Layout.tilde(it.memoryFile()) } ?: "ARCANA.md",
                    skillsFolder = vault?.let { com.arcana.brain.core.Layout.skillsShown(it.root, app.skillsFolder()) } ?: "the skills folder",
                    editedPrompts = app.config.promptOverrides.filterValues { it.isNotBlank() }.keys,
                    ownSystemPrompt = app.config.systemPrompt != com.arcana.brain.core.AppConfig().systemPrompt,
                )
            }
            ChatMode.Artifacts -> ArtifactsDialog(chat.artifacts.toList(), app.openVault().getOrNull()?.root, artifactsDialog.index, app.config.plainGlyphs)
            ChatMode.Skills -> SkillsDialog(skillsFound, app.skillsFolder(), skillsDialog.index, app.config.skillsEnabled, app.config.toolsEnabled)
            ChatMode.ConfirmMemory -> ConfirmMemoryDialog(memoryAudit)
            ChatMode.ConfirmCancel -> ConfirmCancelDialog(chat.title, gen.state == GenState.Running)
            ChatMode.ConfirmReplace -> ConfirmReplaceDialog(replaceTarget, overwriting == null || overwriting?.lastAnswerOnly == true)
            ChatMode.History -> HistoryDialog(past, historyPicker, chat.id)
            ChatMode.Sampling -> SamplingPanel(app, sampling)
            ChatMode.Mcp -> McpPanel(app, mcp)
            ChatMode.Model -> ModelPickerView(modelPicker, app.config.model, app.config.ollamaUrl, bodyRows(extra = 4))
            ChatMode.Think -> {
                ScreenHeader("Reasoning effort", "${app.config.model}: what Ollama lists · Enter next message only · d Settings value")
                VGap()
                Panel("Thinking & effort") {
                    Picker(
                        thinkChoices, thinkPicker,
                        label = { it.label },
                        rows = bodyRows(extra = 4),
                        icon = { if (it.value == chat.thinkNext) "●" else "»" },
                        // each choice in its level's colour, calm to hot (the first row, the Settings value, in the colour of what that is)
                        iconColor = { thinkColor(it.value.ifEmpty { app.config.thinking }.let { v -> if (v in thinkOptions(app.thinkingValues)) v else "default" }, thinkOptions(app.thinkingValues), thinkDefaultWord(app.thinkingDefault)) },
                        meta = { it.note },
                    )
                }
                // what the choice means, as the other pickers explain themselves under their table: the levels are the model's own, thinking and effort are one setting
                val picked = thinkPicker.selected(thinkChoices) { it.label }
                Hint(
                    "The choices are what ${app.config.model} lists in Ollama (/api/show), so they differ per model. Thinking and effort are one setting: Off = no thinking at all, a level = thinking at that effort, " +
                        "Model default = nothing is sent and the model decides. Enter uses the highlighted choice for your next message only; d makes it the Settings value for every message." +
                        (picked?.takeIf { it.value.isNotEmpty() }?.let { "\n${it.label}: ${thinkEffect(it.value, thinkOptions(app.thinkingValues), thinkDefaultWord(app.thinkingDefault))}" }.orEmpty()) +
                        (picked?.takeIf { it.value.isEmpty() }?.let { "\nUse the Settings value: ${it.note.removePrefix("now: ")}." }.orEmpty()),
                )
            }
            ChatMode.PickNote, ChatMode.PickTarget -> {
                ScreenHeader(
                    if (mode == ChatMode.PickNote) "Attach a note" else if (overwriting != null) "Overwrite a note" else "${target.verb} a note",
                    if (mode == ChatMode.PickNote) "Its text goes to the model with your next message" else if (overwriting != null) "The text of the note you choose is replaced by ${if (overwriting?.lastAnswerOnly == true) "the last answer" else "this whole chat"} (the old text is kept in .trash)" else if (target == Target.Append) "The last answer is added to the end of the note you choose" else "The text of the note you choose is replaced by the last answer (the old text is kept in .trash)",
                )
                VGap()
                Panel("Notes") {
                    Picker(noteChoices(), notePicker, label = { it.path }, rows = bodyRows(extra = 4), icon = { "▤" }, iconColor = { Palette.Accent }, meta = { relativeTime(it.modified) }, placeholder = "Type to search your notes")
                }
            }
            ChatMode.Chat, ChatMode.Status, ChatMode.Files -> {
                // read again after every message, so an edit of the file shows up
                val memoryChars = remember(chat.messages.size, app.config.memoryEnabled, mode) { if (app.config.memoryEnabled) app.openVault().getOrNull()?.memoryLength() ?: 0 else 0 }
                val count = chat.messages.size
                // no header: the tab bar says where you are; the chat's own facts ride on the conversation's frame
                val conversationTitle = "Conversation · ${chat.title}" + (if (count > 0) " · $count messages" else "") + (if (count > 0 && !app.config.keepChats) " · not kept" else "") + (if (chat.unsaved && count > 0) " · not in vault (Ctrl+S)" else "")
                // the status bar sits under the message field (above the buttons): one row more in the count below
                // the status bar wraps instead of dropping facts: reserve as many rows as it needs at this width
                // the files stay current while the model works on them
                androidx.compose.runtime.LaunchedEffect(mode, chat.changesTick, gen.state) { if (mode == ChatMode.Files) files.reload(chat.changeJournal.changes()) }
                val showFiles = mode == ChatMode.Files
                val statusSegments = chatStatus(app, chat, app.config.plainGlyphs, memoryChars, LocalContentWidth.current)
                val statusRows = statusRowCount(statusSegments, LocalContentWidth.current)
                // the footer's own line above the status bar is the gap now (it shows no hints in the Chat: the Chat has its own above the field)
                val bottomGap = 0
                // Everything under the conversation is counted exactly, so it fills the rest of the height.
                // the reasoning-effort control shares the message field's first row (nothing in a small window, or while a dialog has the screen)
                val effort = if (question == null && approval == null && !rememberDensity().tiny && !rememberDensity().inline) effortView(app, gen.thinking, LocalContentWidth.current - 4) else null
                val inputRows = wrapRows(input.text, (LocalContentWidth.current - 4 - (effort?.width ?: 0)).coerceAtLeast(10)).size.coerceIn(1, maxInputRows())
                val qRows = if (question != null) questionRows(question, if (Docks.anyStrip(app.config)) DIALOG_STRIP_MAX else 0) else 0
                val qLines = if (question != null) questionLines(question, panelWidth(), qRows) else emptyList()
                // the buttons of a dialog sit inside it, at the bottom; the message field keeps its buttons under the status bar
                val panelActions = if (question != null) questionActions(question) else if (approval != null) approvalActions(approval) else null
                val panelActionRows = panelActions?.let { breakIntoLines(it, panelWidth()).size + (if (rememberDensity().tiny) 0 else 1) } ?: 0
                val pendingRow = chat.attachments.rows
                // the reply line (compacting, running, failed…) and, when /reindex runs, one more line with its progress
                val statusRow = (if (chat.compacting || gen.state == GenState.Running || gen.state == GenState.Failed || gen.state == GenState.Cancelled || chat.consulting != null) 1 else 0) + (if (chat.semantic.indexing != null) 1 else 0)
                // what sits under the conversation: the message field, or the change waiting for an answer
                val typeRows = if (question != null) (if (question.typing) wrapRows(question.field.text, (panelWidth() - 6).coerceAtLeast(10)).size.coerceIn(1, 3) else 1) else 0
                // while a dialog is open the docked panes stay (a short strip, or their column): the dialog gives up a few lines for a strip instead of pushing it out
                val dialogOpen = question != null || approval != null
                val paneReserve = if (dialogOpen && Docks.anyStrip(app.config)) DIALOG_STRIP_MAX else 0
                val fileActionRows = if (showFiles && question == null && approval == null) breakIntoLines(files.actions(app.config.plainGlyphs), LocalContentWidth.current).size else 0
                val below = fileActionRows + (if (question != null) qLines.size + typeRows + 3 else if (approval != null) approvalLines(approval, approvalMax(paneReserve)).size + 3 else inputRows + pendingRow.coerceAtLeast(1) + slashMatches.size + (if (slashUsage.isEmpty()) 0 else 1)) + statusRows + panelActionRows
                // the docked panes (thinking, status, trace): columns beside the conversation at its full height, strips above and below it, tabs where panes share a slot (see Docks)
                val freeRows = outputRows(fixed = 2 + statusRow + below + bottomGap)
                val blockRows = freeRows + statusRow + 2
                val plan = Docks.plan(app.config, LocalContentWidth.current, blockRows, LocalContentHeight.current, app.paneTabs, stripMax = if (dialogOpen) DIALOG_STRIP_MAX else Int.MAX_VALUE)
                app.shownPlan = plan
                // queued messages are listed inside the conversation box, so queuing one never moves the field or the panes
                // a blank row and a heading above the messages
                val queuedRows = if (!showFiles && question == null && approval == null && chat.queued.isNotEmpty()) chat.queued.size.coerceAtMost(QUEUE_SHOWN + 1) + 2 else 0
                val scrollRows = (plan.mainHeight - statusRow - queuedRows - 2).coerceAtLeast(3)
                val conversation: @Composable () -> Unit = {
                    Panel(if (showFiles) files.title() else conversationTitle + if (app.config.projectFolder.isNotBlank()) " · Tab ▸ files" else "") {
                        val width = outputWidth()
                        val lines = buildList {
                            if (chat.messages.isEmpty() && gen.text.isEmpty()) {
                                add(Line(Shortcuts.label("› Press Enter to start typing. Ask your second brain anything. @ attaches a note, Ctrl+O a file or picture, Ctrl+V a picture from the clipboard, /vault makes answers come from your notes."), Palette.Hint))
                                add(Line(Shortcuts.label("› Ctrl+P lists every action. Esc leaves the field to scroll and copy."), Palette.Hint))
                                if (!app.config.toolsEnabled) add(Line("› Tools are off: type /tools so the model can read and write your notes and files (it asks before changing anything).", Palette.Hint))
                            }
                            var next = 0
                            // a running tool is shown under its call: the last reply drawn holds the calls still unanswered, the first of them the one under way
                            val busy = chat.runningTool
                            // read so the time and the mark move while the tool works
                            @Suppress("UNUSED_VARIABLE") val redraw = runningTick
                            val last = drawn.lastOrNull()
                            val running = busy?.let { runningLine((System.currentTimeMillis() - it.since) / 1000, System.currentTimeMillis(), if (it.name == "run_command") chat.jobs.liveLine else "", app.config.plainGlyphs, width - 4) }
                            // the opinion nobody has answered yet says how to use it
                            val openOpinion = if (Oracul.hasOpenOpinion(shownMessages)) shownMessages.last { Oracul.isReview(it) } else null
                            drawn.forEachIndexed { at, d ->
                                val m = d.message
                                val changeShown = drawn.getOrNull(at + 1)?.message?.diff?.isNotEmpty() == true
                                addAll(messageLines(app, m, next, width, applyHint = m === openOpinion, expandTools = expandTools, continued = d.continued, running = running.takeIf { d === last }, changeShown = changeShown))
                                next += entriesOf(m, hideSystem).size
                            }
                        }
                        output.copyPlain = app.config.copyAs == "plain"
                        if (showFiles) FilesBody(files, (plan.mainHeight - statusRow - 2).coerceAtLeast(3), panelWidth(), app.config.plainGlyphs)
                        else ScrollView(lines, scrollRows, output)
                        ReplyStatus(app, gen, compactingSince = chat.compactingSince.takeIf { chat.compacting }, compactingAuto = chat.compactingAuto, compactingPart = chat.compactingPart, consulting = chat.consulting, consultingSince = chat.consultingSince, consultingStage = chat.consultingStage)
                        chat.semantic.indexing?.let { Label((if (app.config.plainGlyphs) "" else "◌ ") + it, color = Palette.Blue) }
                        if (queuedRows > 0) QueuedMessages(chat.queued, width, app.config.plainGlyphs)
                    }
                }
                if (plan.boxes.isEmpty()) conversation()
                else DockedPanes(
                    plan, blockRows,
                    title = { PaneId.of(it)?.tab ?: it },
                    hint = Shortcuts.label("Ctrl+T"),
                    window = { id, w, h ->
                        when (PaneId.of(id)) {
                            PaneId.Thinking -> ThinkingPane(app, gen, chat, h - 2, app.config.model, Modifier.height(h))
                            PaneId.Status -> StatusPane(app, chat, paneEditor, mode == ChatMode.Status, h)
                            PaneId.Trace -> TracePane(app, chat, h)
                            PaneId.Context -> ContextPane(app, chat, h)
                            PaneId.Changes -> ChangesPane(app, chat, h)
                            null -> {}
                        }
                    },
                    main = { _, _ -> conversation() },
                )
                if (question != null) {
                    val qLines = questionLines(question, panelWidth(), qRows)
                    Panel("Question", accent = Palette.Cta) {
                        Label(if (question.fromArcana) "? Arcana asks" else "? ${app.config.model} asks", color = Palette.Cta, textStyle = com.jakewharton.mosaic.ui.TextStyle.Bold)
                        qLines.forEach { l -> Label(l, color = if (l.startsWith("▸")) Palette.Cta else if (l.contains("[x]")) Palette.Green else Palette.Text) }
                        // the last row: "type my own answer", which becomes a text field right here when it is selected
                        Row {
                            Label(if (question.typing) "▸ ✎  " else "  ✎  ", color = if (question.typing) Palette.Cta else Palette.Muted)
                            if (question.typing) com.jakewharton.mosaic.ui.Box(com.jakewharton.mosaic.modifier.Modifier.weight(1f)) { TextValue(question.field, true, "Type your answer", 3) }
                            else Label("Type my own answer", color = Palette.Muted)
                        }
                        ActionBar(questionActions(question), panelWidth(), ActionStyle.Button)
                    }
                    StatusBar(statusSegments)
                } else if (approval != null) {
                    Panel(approval.heading, accent = Palette.Warn) {
                        Label("${approval.icon} ${approval.title.replace('\n', ' ')}", color = Palette.Warn, textStyle = com.jakewharton.mosaic.ui.TextStyle.Bold)
                        approvalLines(approval, approvalMax(paneReserve)).forEach { l ->
                            Label(l, color = when { l.startsWith("+ ") -> Palette.Green; l.startsWith("- ") -> Palette.Red; l.startsWith("@@") -> Palette.Blue; l.startsWith("…") -> Palette.Muted; else -> Palette.Text })
                        }
                        ActionBar(approvalActions(approval), panelWidth(), ActionStyle.Button)
                    }
                    StatusBar(statusSegments)
                } else {
                    // the menu of commands and tools, just above the message field
                    slashMatches.forEachIndexed { i, item ->
                        val selected = i == slashIndex.coerceIn(0, slashMatches.size - 1)
                        val bg = if (selected) Palette.SurfaceHigh else com.jakewharton.mosaic.ui.Color.Unspecified
                        Row {
                            Label(if (selected) "▸ " else "  ", color = Palette.Cta, background = bg)
                            Label(fit(item.kind.glyph + (item.label ?: item.name), 24), color = item.kind.color, background = bg, textStyle = com.jakewharton.mosaic.ui.TextStyle.Bold)
                            val state = if (item.tool || item.skill) null else slashState(item.name, app.config, app.tools)
                            Label(" " + fit(item.hint, (LocalContentWidth.current - 30 - 12 - SlashCategory.WIDTH - 3).coerceAtLeast(10)), color = if (selected) Palette.Text else Palette.Muted, background = bg)
                            // what the entry IS, in its own column so the kinds line up: COMMAND, SKILL or TOOL
                            val category = item.kind.category
                            Label(category.badge, color = Palette.Ink, background = category.color, textStyle = com.jakewharton.mosaic.ui.TextStyle.Bold)
                            // then, for a command that is a setting, whether it is on right now; for a tool, what it can do (READ, WRITE, SHELL, WEB…)
                            if (state != null) Label(" ${state.first} ", color = Palette.Ink, background = state.second, textStyle = com.jakewharton.mosaic.ui.TextStyle.Bold)
                            else if (item.tool) item.kind.badge?.let { badge -> Label(" $badge ", color = Palette.Ink, background = item.kind.color, textStyle = com.jakewharton.mosaic.ui.TextStyle.Bold) }
                        }
                        // how to type it, under the highlighted entry and lined up with the descriptions
                        if (selected && slashUsage.isNotEmpty()) Row {
                            Label("  " + " ".repeat(24), color = Palette.Muted)
                            Label(" " + fit(slashUsage, (LocalContentWidth.current - 30).coerceAtLeast(10)), color = Palette.Hint)
                        }
                    }
                    // one row between the panes and the field: empty, or what is attached to the next message
                    if (chat.attachments.rows > 0) AttachmentLine(chat.attachments) else VGap()
                    MessageField(input, !browsing && !showFiles, if (showFiles) "Tab back to the chat to type" else if (browsing) "Press Enter to type" else "Ask, think, or give an instruction…", maxInputRows(), effort?.let { v -> { EffortInline(v) } })
                    StatusBar(statusSegments)
                    if (showFiles) ActionBar(files.actions(app.config.plainGlyphs), LocalContentWidth.current)
                }
                // one empty row under the whole screen, so the last row does not touch the footer (counted in the conversation's height above)
                if (bottomGap > 0) Label(" ")
            }
        }
    }
}

/** Messages waiting for the model, set apart under the reply line: a blank row, a heading that says how to remove one, then a clock and the text of each. */
@Composable
private fun QueuedMessages(queued: List<ChatSession.Queued>, width: Int, plain: Boolean) {
    val rule = if (plain) "-" else "┄"
    val icon = if (plain) "  ~ " else "  ◷ "
    val title = "$rule queued (${queued.size}) "
    val hint = if (plain) " Backspace on an empty field removes the newest" else " ⌫ on an empty field removes the newest"
    Label(" ")
    Label(title + rule.repeat((width - title.length - hint.length).coerceAtLeast(2)) + hint, color = Palette.Muted)
    queued.take(QUEUE_SHOWN).forEach { q ->
        // what it carries comes first, so a long text never cuts it off; with no text, the names say what goes
        val badge = queuedBadge(q.sent, plain)
        val line = markPlaceholders(q.text.replace('\n', ' '), plain).ifEmpty { sanitizeForTerminal((q.sent.pictures.map { it.name } + q.sent.files.map { it.name }).joinToString(", ")) }
        Row {
            Label(icon, color = Palette.Blue)
            if (badge.isNotEmpty()) Label("$badge  ", color = Palette.Accent)
            val used = icon.length + if (badge.isEmpty()) 0 else badge.length + 2
            Label(fit(line, (width - used).coerceAtLeast(10)).trimEnd(), color = Palette.Text)
        }
    }
    if (queued.size > QUEUE_SHOWN) Label(icon + "… and ${queued.size - QUEUE_SHOWN} more queued", color = Palette.Muted)
}

/** The kinds and numbers of attachments a queued message carries, such as `▣ 2  ❐ 1`; empty without any. */
internal fun queuedBadge(sent: SentAttachments, plain: Boolean): String = listOfNotNull(
    sent.pictures.size.takeIf { it > 0 }?.let { if (plain) "[img $it]" else "▣ $it" },
    sent.files.size.takeIf { it > 0 }?.let { if (plain) "[file $it]" else "❐ $it" },
).joinToString("  ")

/** A request to save the chat: what to save, and where to go afterwards (when it came from the leave question). */
internal data class SaveRequest(val after: Screen?, val lastAnswerOnly: Boolean = false)

/** The message field without a title line, so the conversation gets the row: its placeholder says what it is. [trailing] sits at the right end of its first row. */
@Composable
private fun MessageField(field: TextFieldState, focused: Boolean, placeholder: String, maxRows: Int, trailing: (@Composable () -> Unit)?) {
    com.jakewharton.mosaic.ui.Box(com.jakewharton.mosaic.modifier.Modifier.fillMaxWidth().background(if (focused) Palette.Focus else Palette.SurfaceHigh).padding(horizontal = 1)) {
        if (trailing == null) TextValue(field, focused, placeholder, maxRows) else Row { com.jakewharton.mosaic.ui.Box(com.jakewharton.mosaic.modifier.Modifier.weight(1f)) { TextValue(field, focused, placeholder, maxRows) }; trailing() }
    }
}

/** Tells pasted keys from typed ones: a terminal hands a paste over key by key, far faster than anyone types. */
internal class KeyPace(private val now: () -> Long = System::nanoTime) {
    private var last: Long? = null

    /** Call once for each key: true when it came right on the heels of the one before. */
    fun next(): Boolean {
        val time = now()
        val fast = last?.let { time - it < PASTE_GAP_NANOS } == true
        last = time
        return fast
    }

    private companion object { const val PASTE_GAP_NANOS = 30_000_000L }
}
