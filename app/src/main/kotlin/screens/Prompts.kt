package com.arcana.brain.app.screens

import com.arcana.brain.app.startNew
import com.idea.ink.text.sanitizeForTerminal

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.arcana.brain.app.AppContext
import kotlinx.coroutines.launch
import com.arcana.brain.app.design.*
import com.idea.ink.ui.*
import com.idea.ink.theme.*
import com.idea.ink.input.Key
import com.idea.ink.ui.KeyHandler
import com.idea.ink.ui.TextFieldState
import com.idea.ink.ui.char
import com.arcana.brain.app.navigation.FocusMode
import com.arcana.brain.app.navigation.Hints
import com.arcana.brain.app.navigation.LocalNavigator
import com.arcana.brain.app.navigation.Screen
import com.arcana.brain.core.PromptTemplate
import com.arcana.brain.core.Layout
import com.arcana.brain.core.PromptTemplates
import com.arcana.brain.core.Skill
import com.arcana.brain.core.Skills
import com.arcana.brain.core.Vault
import com.jakewharton.mosaic.layout.fillMaxWidth
import com.jakewharton.mosaic.layout.height
import com.jakewharton.mosaic.modifier.Modifier
import com.jakewharton.mosaic.ui.Box
import com.jakewharton.mosaic.ui.Row

/** What the Prompts screen is doing. */
internal enum class PromptMode { List, Fill, Confirm, NewName, Edit, ConfirmDiscard, ConfirmDelete, PickAttach, PickBlank }

/** One line of the attach picker: [kind] `x` = remove the skill and notes, `s` = a skill, `n` = a note; [name] is what is shown, [detail] a short description. */
/** A run waiting for the user's yes: the template, the finished prompt, the answers and the chosen model and effort. */
private data class PendingRun(val t: PromptTemplate, val text: String, val values: Map<String, String>, val model: String, val effort: String, val folder: String = "")

/** Where a chosen model and effort apply: this chat only, or also as the default (Settings). */
private data class ScopeChoice(val saveAsDefault: Boolean, val name: String, val note: String)

/** One fact of the Run this? screen: a quiet name and its value in a colour, bold, so what matters (model, effort, folder, attachments) stands out. */
@Composable
private fun Fact(name: String, value: String, color: com.jakewharton.mosaic.ui.Color, note: String = "") {
    com.jakewharton.mosaic.ui.Row {
        Label(name.padEnd(9), color = Palette.FieldLabel)
        Label(value, color = color, textStyle = com.jakewharton.mosaic.ui.TextStyle.Bold)
        if (note.isNotEmpty()) Label("   $note", color = Palette.Muted)
    }
}

private data class FillChoice(val value: String, val note: String = "")

private data class AttachChoice(val kind: Char, val name: String, val detail: String = "", val path: String = "")

/**
 * The Templates tab (`Screen.Prompts`): the templates in Arcana's templates folder (`~/.config/arcana/templates`, [PromptTemplates.dir]), picked and run. Enter starts a NEW chat with the prompt and sends it (the blanks, `{{like this}}`,
 * are asked first, one by one); `u` puts it in the message field of the current chat instead, unsent. `s` attaches a skill (the template then runs with it attached). `n` writes a new template, `e` edits one, `d` trashes it.
 */
@Composable
fun PromptsScreen(app: AppContext) {
    val navigator = LocalNavigator.current
    val vault = remember(app.config.vaultPath) { app.openVault() }
    var version by remember { mutableIntStateOf(0) }
    /** Where the templates are: Arcana's own folder, not the vault (an older vault's `Prompts/` until `arcana --migrate`). Notes to attach still come from the vault. */
    val templatesDir = remember(vault) { PromptTemplates.dir(vault.getOrNull()?.root) }
    val templates = remember(templatesDir, version, app.brain.revision) { runCatching { PromptTemplates.list(templatesDir) }.getOrDefault(emptyList()) }
    val picker = remember { PickerState() }
    val attachPicker = remember { PickerState() }
    /** Where the attach picker returns: the list (it changes the note on disk) or the editor (it changes the text being edited, saved with Ctrl+S). */
    var attachFrom by remember { mutableStateOf(PromptMode.List) }
    /** What was picked with `@` / Ctrl+O while the blanks of a run are filled in: attached to the new chat together with the template's own skill and notes. */
    val fillExtra = remember { mutableStateListOf<AttachChoice>() }
    /** The skills of the vault, for `s` and for attaching when a template runs (none while skills are switched off). */
    val skills = remember(vault, app.config.skillsEnabled, app.config.skillsFolder, version) {
        val v = vault.getOrNull()
        if (v == null || !app.config.skillsEnabled) emptyList() else runCatching { Skills.discoverAll(v, app.skillsFolder()) }.getOrDefault(emptyList())
    }
    var mode by remember { mutableStateOf(PromptMode.List) }

    val nameField = remember { TextFieldState() }
    val editField = remember { TextFieldState(multiline = true, max = 200_000) }
    var editOriginal by remember { mutableStateOf("") }
    /** The note being edited; null while a new template is being written (the note is made on the first save). */
    var editing by remember { mutableStateOf<PromptTemplate?>(null) }
    var newName by remember { mutableStateOf("") }

    val fillField = remember { TextFieldState() }
    var filling by remember { mutableStateOf<PromptTemplate?>(null) }
    var fillIndex by remember { mutableIntStateOf(0) }
    val fillValues = remember { mutableMapOf<String, String>() }
    /** The list a blank is picked from: the installed models for `{{model}}`, the levels that model offers for `{{effort}}`; empty = a blank typed as text. */
    var fillChoices by remember { mutableStateOf(emptyList<FillChoice>()) }
    val fillPicker = remember { PickerState() }
    var pending by remember { mutableStateOf<PendingRun?>(null) }
    val scopePicker = remember { PickerState() }
    val scopeChoices = listOf(
        ScopeChoice(false, "Only for this chat", "model comes back after this chat"),
        ScopeChoice(true, "Also save as the default", "Settings keep model, effort and sampling"),
    )

    val current = picker.selected(templates) { it.name }
    val wide = LocalContentWidth.current >= 90

    FocusMode(mode == PromptMode.Fill || mode == PromptMode.NewName || mode == PromptMode.Edit || ((mode == PromptMode.List && picker.filtering) || (mode == PromptMode.PickAttach && attachPicker.filtering)))
    when (mode) {
        PromptMode.List -> if (picker.filtering) Hints("↑↓  move", "Enter  run", "Esc  clear filter") else Hints("↑↓  move", "Enter  run in a new chat", "u  use in this chat", "s  skill / notes", "n  new", "e  edit", "d  trash", "[ ]  list width", "/  filter")
        PromptMode.Fill -> Hints("Enter  next", "@ / Ctrl+O  attach a skill or note", "Esc  cancel")
        PromptMode.NewName -> Hints("Enter  write the prompt", "Ctrl+O or @  write it and attach", "Esc  cancel")
        PromptMode.Edit -> Hints("Ctrl+S  save", "Ctrl+O or @  attach a skill or note", "Ctrl+G  insert model / effort", "Esc  leave")
        PromptMode.PickBlank -> Hints("↑↓  move", "Enter  insert", "Esc  cancel")
        PromptMode.ConfirmDiscard -> Hints("y  discard", "any other key  keep editing")
        PromptMode.Confirm -> Hints("↑↓  this chat or default", "Enter  run it", "Esc  cancel")
        PromptMode.ConfirmDelete -> Hints("y  move to trash", "any other key  keep")
        PromptMode.PickAttach -> Hints("↑↓  move", "Enter  attach", "/  filter (skills and notes)", "Esc  cancel")
    }

    /** Puts the template's skill and notes on the chat as attachments (like `/name` and `@` in the Chat); one that is gone is said, and the prompt runs without it. */
    fun attachAll(skill: String, notes: List<String>) {
        val extra = fillExtra.toList(); fillExtra.clear()
        val skill = skill.ifBlank { extra.firstOrNull { it.kind == 's' }?.name.orEmpty() }
        val notes = notes + extra.filter { it.kind == 'n' }.map { it.path }
        if (skill.isNotBlank()) {
            val found = Skills.find(skills, skill)
            if (found == null) navigator.showToast("Skill “$skill” is not in ${app.skillsShown()} (or skills are off): the prompt runs without it.", true)
            else if (found.path !in app.chat.attachments.notes) app.chat.attachments.notes += found.path
        }
        val v = vault.getOrNull()
        for (n in notes) {
            if (v == null || !v.noteExists(n)) { navigator.showToast("Note “$n” is not in the vault any more: the prompt runs without it.", true); continue }
            if (n !in app.chat.attachments.notes) app.chat.attachments.notes += n
        }
    }

    /** The temperature that names the run: the template's own, else the one custom sampling in Settings sends; null when the model's own sampling applies (the name stays as before). */
    fun tempOf(t: PromptTemplate): Double? = t.sampling["temperature"] ?: app.config.temperature.takeIf { app.config.samplingMode == com.arcana.brain.core.Sampling.CUSTOM }

    /** A new chat with [text] in the message field, sent at once. */
    fun runNow(text: String, t: PromptTemplate? = null, model: String = "", effort: String = "", saveAsDefault: Boolean = false, folder: String = "") {
        app.scope.launch {
            app.chat.startNew()   // first: it puts back the model an earlier "this chat only" run switched
            // the chosen model becomes the chat model first (and Ollama says what it can do), so the reasoning level is checked against its own list
            if (model.isNotBlank() && model != app.config.model) {
                val before = app.config.model
                app.update(app.config.copy(model = model)); app.refreshConnection()
                if (!saveAsDefault) { app.chat.restoreModel = before; navigator.showToast("Chat model $model for this chat only; $before comes back when it ends.") }
            }
            if (saveAsDefault && effort.isNotBlank() && effort != app.config.thinking) app.update(app.config.copy(thinking = effort))
            // the template's sampling: custom sampling with exactly its options, for this chat only unless "also save as the default"
            if (t != null && t.sampling.isNotEmpty()) {
                val before = app.config
                app.update(com.arcana.brain.core.Sampling.forTemplate(app.config, app.modelParameters, t.sampling))
                if (!saveAsDefault) app.chat.restoreSampling = before
                navigator.showToast("Sampling for this chat: " + t.sampling.entries.joinToString(" ") { (k, v) -> com.arcana.brain.core.Sampling.param(k).let { p -> p.short + p.format(v) } } + if (saveAsDefault) "" else "; yours come back when it ends.")
            }
            if (t != null && t.samplingProblems.isNotEmpty()) navigator.showToast("“${t.name}”: ${t.samplingProblems.joinToString("; ")} (left out).", true)
            if (t != null) attachAll(t.skill, t.notes)
            app.chat.input.set(text)
            if (effort.isNotBlank()) app.chat.thinkNext = effort
            if (folder.isNotBlank()) runCatching { app.chat.resolveFence(folder) }.onSuccess { app.chat.fence = it.toString() }.onFailure { navigator.showToast("Could not fence the chat to “$folder”: ${it.message}", true) }
            app.chat.autoSend = true
            navigator.navigate(Screen.Chat)
        }
    }

    /** Prepares the blank [fillIndex]: a picker for `model` and `effort`, a text field for the others. */
    fun enterBlank() {
        val name = filling?.asked?.getOrNull(fillIndex) ?: return
        fillChoices = emptyList(); fillPicker.reset(); fillPicker.startFiltering()
        when {
            PromptTemplates.options(name).isNotEmpty() -> fillChoices = PromptTemplates.options(name).map { FillChoice(it) }
            name == PromptTemplates.MODEL -> app.scope.launch {
                val details = runCatching { app.client.modelDetails() }.getOrElse { return@launch navigator.showToast("Could not list the models: ${it.message}. Is Ollama running at ${app.config.ollamaUrl}?", true) }
                fillChoices = details.map { FillChoice(it.name, (if (it.name == app.config.model) "current · " else "") + it.summary()) }
                fillPicker.index = details.indexOfFirst { it.name == app.config.model }.coerceAtLeast(0)
            }
            name == PromptTemplates.EFFORT -> app.scope.launch {
                val model = fillValues[PromptTemplates.MODEL] ?: app.config.model
                ModelDefaults.learn(app, listOf(model))
                val values = ModelDefaults.values[model].orEmpty()
                if (values.isEmpty()) navigator.showToast("$model lists no reasoning levels (or Ollama did not answer): only “default” is offered.")
                fillChoices = com.arcana.brain.core.thinkOptions(values).map { FillChoice(it, if (it == "default") defaultLevel(model) else "") }
            }
        }
    }

    fun run(t: PromptTemplate) {
        if (t.body.isBlank()) return navigator.showToast("“${t.name}” is empty: press e to write it.", true)
        if (t.asked.isEmpty()) { pending = PendingRun(t, PromptTemplates.fillRun(t.body, emptyMap(), tempOf(t)), emptyMap(), "", "", PromptTemplates.fillRun(t.folder, emptyMap(), tempOf(t))); mode = PromptMode.Confirm; scopePicker.reset(); return }
        filling = t; fillIndex = 0; fillValues.clear(); fillField.clear(); fillExtra.clear(); mode = PromptMode.Fill
        enterBlank()
    }

    fun useHere(t: PromptTemplate) {
        if (t.body.isBlank()) return navigator.showToast("“${t.name}” is empty: press e to write it.", true)
        val blanks = t.placeholders
        val text = t.body
        app.chat.input.set(if (app.chat.input.text.isBlank()) text else app.chat.input.text + "\n\n" + text)
        attachAll(t.skill, t.notes)
        navigator.navigate(Screen.Chat)
        if (blanks.isNotEmpty()) navigator.showToast("Fill in " + blanks.joinToString(", ") { "{{$it}}" } + " before you send it.")
    }

    /** `[` / `]`: the list takes one step ([sizeStep]) less / more of a wide Templates tab (`promptsListPercent`, 20 to 60, like the Library's list). */
    fun resizeList(dir: Int) {
        if (!wide) return navigator.showToast("The list and the preview share the window only when it is at least 90 columns wide.")
        val now = app.config.promptsListPercent.coerceIn(LIBRARY_LIST_MIN, LIBRARY_LIST_MAX)
        val next = sizeStep(now, dir).coerceIn(LIBRARY_LIST_MIN, LIBRARY_LIST_MAX)
        if (next == now) return navigator.showToast("The list is already at its ${if (dir < 0) "narrowest" else "widest"}: $now %.")
        app.update(app.config.copy(promptsListPercent = next))
        navigator.showToast("List $next %, preview ${100 - next} % ([ narrower, ] wider).")
    }

    fun answerBlank() {
        val t = filling ?: return
        val name = t.asked.getOrNull(fillIndex) ?: return
        val picked = PromptTemplates.isPicked(name)
        val value = if (picked) fillPicker.selected(fillChoices) { it.value }?.value.orEmpty() else fillField.text.trim()
        if (value.isEmpty()) return navigator.showToast(if (picked) "Wait for the list, then pick a value (Esc cancels)." else "Type a value for ${PromptTemplates.label(name)} (Esc cancels).", true)
        fillValues[name] = value
        fillField.clear()
        if (fillIndex + 1 < t.asked.size) { fillIndex++; enterBlank() } else {
            filling = null
            pending = PendingRun(t, PromptTemplates.fillRun(t.body, fillValues.toMap(), tempOf(t)), fillValues.toMap(), fillValues[PromptTemplates.MODEL].orEmpty(), fillValues[PromptTemplates.EFFORT].orEmpty(), PromptTemplates.fillRun(t.folder, fillValues.toMap(), tempOf(t)))
            mode = PromptMode.Confirm; scopePicker.reset()
        }
    }

    /** What Ctrl+G inserts into a template being written: a blank that is asked (picked) each time it runs. */
    val blankChoices = listOf(
        "Model: pick an installed model, the chat switches to it" to "{{model}}",
        "Effort: pick how hard it thinks" to "{{effort}}",
        "Run name: model_effort, for a results folder" to "{{run}}",
        "A blank of your own (asked as text, name it after the braces)" to "{{}}",
    )
    val blankPicker = remember { PickerState() }

    fun openAttach(from: PromptMode) {
        attachFrom = from
        attachPicker.reset()
        attachPicker.startFiltering()
        mode = PromptMode.PickAttach
    }

    /** The picker's choices: nothing (removes), the skills, then the notes of the vault, newest first (the templates and the skills' own notes are left out of the notes). */
    fun attachChoices(): List<AttachChoice> {
        val notes = (app.brain.index?.notes?.sortedByDescending { it.modified }?.map { it.path } ?: vault.getOrNull()?.notes()?.map { it.path }.orEmpty())
            .filter { !it.startsWith("${PromptTemplates.FOLDER}/") && !Skills.isEntry(it) }
        return listOf(AttachChoice('x', "(remove the skill and the notes)")) +
            skills.map { AttachChoice('s', it.name, it.description.substringBefore(". ").take(60), it.path) } +
            notes.map { AttachChoice('n', it.removeSuffix(".md"), "", it) }
    }

    /** Applies a choice: to the note on disk (from the list) or to the text in the editor (not saved until Ctrl+S). */
    fun applyAttach(c: AttachChoice) {
        val v = vault.getOrNull()
        if (attachFrom == PromptMode.Fill) {
            if (c.kind == 'x') fillExtra.clear() else if (fillExtra.none { it.path == c.path }) fillExtra += c
            navigator.showToast(if (c.kind == 'x') "Extra skill and notes removed." else "${if (c.kind == 's') "Skill" else "Note"} ${c.name} will be attached to the chat when the prompt runs.")
            return
        }
        if (attachFrom == PromptMode.Edit) {
            editField.set(when (c.kind) { 'x' -> PromptTemplates.withoutAttachments(editField.text); 's' -> PromptTemplates.withSkill(editField.text, c.name); else -> PromptTemplates.withNote(editField.text, c.path) })
            navigator.showToast(when (c.kind) { 'x' -> "Skill and notes removed from the text."; 's' -> "Skill ${c.name} added to the properties."; else -> "Note ${c.name} added to the properties." } + " Ctrl+S saves.")
            return
        }
        val t = current ?: return
        runCatching { when (c.kind) { 'x' -> PromptTemplates.clearAttachments(t.path); 's' -> PromptTemplates.setSkill(t.path, c.name); else -> PromptTemplates.addNote(t.path, c.path) } }
            .onSuccess { app.brain.changed(); version++; navigator.showToast(when (c.kind) { 'x' -> "“${t.name}” runs without a skill or notes."; 's' -> "“${t.name}” now runs with the skill ${c.name}."; else -> "“${t.name}” now also attaches ${c.name}." }) }
            .onFailure { navigator.showToast(it.message ?: "Could not save.", true) }
    }

    fun startEdit(t: PromptTemplate) {
        runCatching { PromptTemplates.read(t.path) }
            .onSuccess { text -> editing = t; newName = ""; editField.set(text); editOriginal = text; mode = PromptMode.Edit }
            .onFailure { navigator.showToast(it.message ?: "Could not read the template.", true) }
    }

    fun startNew() {
        val name = nameField.text.trim()
        if (name.isEmpty()) return navigator.showToast("Give the template a name.", true)
        editing = null; newName = name
        val starter = PromptTemplates.noteText("", "") + "\n"
        editField.set(starter); editOriginal = starter; mode = PromptMode.Edit
    }

    fun save() {
        if (editField.text == editOriginal) return navigator.showToast("Nothing changed.")
        val target = editing
        runCatching {
            if (target == null) {
                val path = PromptTemplates.create(templatesDir, newName)
                PromptTemplates.write(path, editField.text)
                path
            } else {
                if (PromptTemplates.read(target.path) != editOriginal) error("The template changed on disk while you edited it. Copy your text, press Esc and open it again.")
                PromptTemplates.write(target.path, editField.text)
                target.path
            }
        }.onSuccess { path ->
            app.brain.changed(); version++
            editOriginal = editField.text
            editing = PromptTemplates.parse(path, editField.text); newName = ""
            navigator.showToast("Saved ${Layout.tilde(java.nio.file.Path.of(path))}")
        }.onFailure { navigator.showToast(it.message ?: "Could not save.", true) }
    }

    fun trash(t: PromptTemplate) {
        runCatching { PromptTemplates.trash(templatesDir, t.path) }
            .onSuccess { to -> app.brain.changed(); version++; navigator.showToast("Moved “${t.name}” to ${Layout.tilde(to.parent)}") }
            .onFailure { navigator.showToast(it.message ?: "Could not delete.", true) }
    }

    KeyHandler { key ->
        when (mode) {
            PromptMode.Fill -> when {
                fillChoices.isNotEmpty() && key == Key.Escape && fillPicker.filtering -> { fillPicker.reset(); true }
                key == Key.Escape -> { mode = PromptMode.List; filling = null; true }
                fillChoices.isNotEmpty() && fillPicker.handle(key, fillChoices) { it.value } -> true
                !PromptTemplates.isPicked(filling?.asked?.getOrNull(fillIndex).orEmpty()) && (key == Key.Browse || key.char == '@' && fillField.text.getOrNull(fillField.caretAt - 1).let { b -> b == null || !b.isLetterOrDigit() }) -> { if (vault.isSuccess) openAttach(PromptMode.Fill); true }
                key == Key.Enter -> { answerBlank(); true }
                filling?.asked?.getOrNull(fillIndex)?.let { PromptTemplates.isPicked(it) } == true -> true
                else -> fillField.onKey(key)
            }
            PromptMode.NewName -> when {
                key == Key.Escape -> { mode = PromptMode.List; true }
                key == Key.Enter -> { startNew(); true }
                key == Key.Browse || key.char == '@' -> { if (nameField.text.isBlank()) navigator.showToast("Type a name first: then Ctrl+O or @ opens the editor and the skill / note picker.", true) else { startNew(); if (mode == PromptMode.Edit && vault.isSuccess) openAttach(PromptMode.Edit) }; true }
                else -> nameField.onKey(key)
            }
            PromptMode.Edit -> when {
                key == Key.Save -> { save(); true }
                key == Key.Browse -> { if (vault.isSuccess) openAttach(PromptMode.Edit); true }
                key.char == '@' && editField.text.getOrNull(editField.caretAt - 1).let { b -> b == null || !b.isLetterOrDigit() } -> { if (vault.isSuccess) openAttach(PromptMode.Edit); true }
                key == Key.Effort -> { blankPicker.reset(); mode = PromptMode.PickBlank; true }
                key == Key.Escape -> { mode = if (editField.text == editOriginal) PromptMode.List else PromptMode.ConfirmDiscard; true }
                key == Key.Enter -> editField.onKey(Key.PastedNewline)
                else -> editField.onKey(key)
            }
            PromptMode.PickBlank -> {
                val label = { c: Pair<String, String> -> c.first }
                when {
                    key == Key.Escape -> { mode = PromptMode.Edit; true }
                    blankPicker.handle(key, blankChoices, label = label) -> true
                    key == Key.Enter -> { blankPicker.selected(blankChoices, label)?.let { c -> c.second.forEach { editField.onKey(Key.Text(it)) } }; mode = PromptMode.Edit; true }
                    else -> true
                }
            }
            PromptMode.ConfirmDiscard -> { mode = if (key.char == 'y' || key.char == 'Y') PromptMode.List else PromptMode.Edit; true }
            PromptMode.Confirm -> when (key) {
                Key.Escape -> { pending = null; mode = PromptMode.List; true }
                Key.Enter -> { pending?.let { runNow(it.text, it.t, it.model, it.effort, scopePicker.index == 1, it.folder) }; pending = null; mode = PromptMode.List; true }
                else -> { if (pending?.model?.isNotBlank() == true) scopePicker.handle(key, scopeChoices) { it.name }; true }
            }
            PromptMode.ConfirmDelete -> { if (key.char == 'y' || key.char == 'Y') current?.let { trash(it) }; mode = PromptMode.List; true }
            PromptMode.PickAttach -> {
                val options = attachChoices()
                val label = { c: AttachChoice -> c.name }
                when {
                    key == Key.Escape && !attachPicker.filtering -> { mode = attachFrom; true }
                    key == Key.Escape -> { attachPicker.reset(); true }
                    attachPicker.handle(key, options, label = label) -> true
                    key == Key.Enter -> { attachPicker.selected(options, label)?.let { applyAttach(it) }; mode = attachFrom; true }
                    else -> true
                }
            }
            PromptMode.List -> when {
                picker.handle(key, templates, label = { it.name }) -> true
                !picker.filtering && (key.char == '[' || key.char == ']') -> { resizeList(if (key.char == ']') 1 else -1); true }
                key == Key.Enter -> { current?.let { run(it) }; true }
                key.char == 'u' -> { current?.let { useHere(it) }; true }
                key.char == 's' -> { if (current != null) openAttach(PromptMode.List); true }
                key.char == 'n' -> { nameField.clear(); mode = PromptMode.NewName; true }
                key.char == 'e' -> { current?.let { startEdit(it) }; true }
                key.char == 'd' || key == Key.Delete -> { if (current != null) mode = PromptMode.ConfirmDelete; true }
                else -> false
            }
        }
    }

    val actions = when (mode) {
        PromptMode.List -> listOf(
            ActionItem("Enter", "Run in a new chat", current != null, Palette.Cta),
            ActionItem("u", "Use in this chat", current != null),
            ActionItem("s", "Skill / notes", current != null),
            ActionItem("n", "New"),
            ActionItem("e", "Edit", current != null),
            ActionItem("d", "Trash", current != null, Palette.Red),
            *(if (wide) arrayOf(ActionItem("[ ]", "List width")) else emptyArray()),
            ActionItem("/", "Filter"),
        )
        PromptMode.Fill -> listOf(ActionItem("Enter", "Next", accent = Palette.Cta), ActionItem("@", "Attach skill or note"), ActionItem("Esc", "Cancel"))
        PromptMode.NewName -> listOf(ActionItem("Enter", "Write the prompt", accent = Palette.Cta), ActionItem("Esc", "Cancel"))
        PromptMode.Edit -> listOf(ActionItem("Ctrl+S", "Save", accent = Palette.Cta), ActionItem("Ctrl+O", "Attach skill or note"), ActionItem("Ctrl+G", "Insert model / effort"), ActionItem("Esc", "Leave"))
        PromptMode.PickBlank -> listOf(ActionItem("Enter", "Insert", accent = Palette.Cta), ActionItem("Esc", "Cancel"))
        PromptMode.ConfirmDiscard -> listOf(ActionItem("y", "Discard the changes", accent = Palette.Red), ActionItem("any other key", "Keep editing", accent = Palette.Cta))
        PromptMode.Confirm -> listOf(ActionItem("↑↓", "This chat / default"), ActionItem("Enter", "Run it", accent = Palette.Cta), ActionItem("Esc", "Cancel"))
        PromptMode.ConfirmDelete -> listOf(ActionItem("y", "Move to trash", accent = Palette.Red), ActionItem("any other key", "Keep", accent = Palette.Cta))
        PromptMode.PickAttach -> listOf(ActionItem("Enter", "Attach", accent = Palette.Cta), ActionItem("/", "Filter"), ActionItem("Esc", "Cancel"))
    }
    val listRows = outputRows(fixed = 3 + 2 + 1, actions = actions)
    val width = LocalContentWidth.current

    Stack {
        when {
            mode == PromptMode.Fill && filling != null -> {
                val t = filling!!
                val name = t.asked.getOrElse(fillIndex) { "" }
                val picked = PromptTemplates.isPicked(name)
                Panel("Fill in · ${t.name}", accent = Palette.Cta) {
                    Label("${fillIndex + 1} of ${t.asked.size}", color = Palette.Muted)
                    if (!picked) TextInput(name, fillField, true, "Type the value for {{$name}}")
                    else {
                        Label(if (name == PromptTemplates.MODEL) "Model: the chat switches to it (Settings → Ollama → Model)" else if (name == PromptTemplates.EFFORT) "Effort: the reasoning level this chat is sent with (the levels ${fillValues[PromptTemplates.MODEL] ?: app.config.model} offers)" else "Pick a value for ${PromptTemplates.label(name)}", color = Palette.Muted)
                        Picker(
                            items = fillChoices, state = fillPicker, label = { c -> if (name == PromptTemplates.EFFORT && c.note.isNotEmpty()) (if (c.note.startsWith(c.value)) c.note else "${c.value} (${c.note})") else c.value },
                            rows = (listRows - 6).coerceAtLeast(3), icon = { "◆" }, iconColor = { Palette.Accent },
                            meta = { c -> if (name == PromptTemplates.EFFORT) "" else c.note }, placeholder = "Type to filter", emptyText = "Loading…",
                        )
                    }
                    Hint("When the last blank is answered, a new chat starts and sends the prompt.")
                }
            }
            mode == PromptMode.NewName -> Panel("New prompt template", accent = Palette.Cta) {
                TextInput("Name", nameField, true, "For example: Weekly review")
                Hint("It becomes a file in ${Layout.tilde(templatesDir)} (Arcana's templates, not a note of the vault). Next you write the prompt: put {{name}} where a value is asked each time you run it. In the editor Ctrl+G inserts {{model}} / {{effort}} (picked from lists) and Ctrl+O attaches a skill or a note.")
            }
            (mode == PromptMode.Edit || mode == PromptMode.ConfirmDiscard) -> Panel("Edit · ${Layout.tilde(java.nio.file.Path.of(editing?.path ?: templatesDir.resolve("$newName.md").toString()))}${if (editField.text != editOriginal) "  ·  unsaved" else ""}", accent = if (mode == PromptMode.ConfirmDiscard) Palette.Red else Palette.Cta) {
                if (mode == PromptMode.ConfirmDiscard) Warning("Discard what you changed? Nothing has been saved.")
                TextValue(editField, mode == PromptMode.Edit, "", maxRows = (listRows - 2 - (if (mode == PromptMode.ConfirmDiscard) 1 else 0)).coerceAtLeast(3))
            }
            mode == PromptMode.PickBlank -> Panel("Insert a blank", accent = Palette.Cta) {
                Hint("It is asked each time the template runs; {{model}} and {{effort}} are picked from lists and also set the chat's model and effort.")
                Picker(items = blankChoices, state = blankPicker, label = { c -> c.first }, rows = (listRows - 3).coerceAtLeast(3), icon = { "◆" }, iconColor = { Palette.Accent }, placeholder = "", emptyText = "")
            }
            mode == PromptMode.PickAttach -> {
                val options = attachChoices()
                val target = if (attachFrom == PromptMode.Edit) (editing?.name ?: newName.ifBlank { "the new template" }) else current?.name.orEmpty()
                val now = (if (attachFrom == PromptMode.Edit) PromptTemplates.parse("x.md", editField.text) else current)
                Panel("Attach to · $target", accent = Palette.Cta) {
                    Hint(if (now == null || (now.skill.isBlank() && now.notes.isEmpty())) "Nothing is attached. A skill or a note you choose is attached to the chat every time the template runs." else "Now: " + listOfNotNull(now.skill.takeIf { it.isNotBlank() }?.let { "◆ $it" }, now.notes.takeIf { it.isNotEmpty() }?.let { "▤ ${it.size} note${if (it.size == 1) "" else "s"}" }).joinToString("  ") + ". A skill replaces the skill; a note is added.")
                    Picker(
                        items = options, state = attachPicker, label = { c -> c.name },
                        rows = (listRows - 3).coerceAtLeast(3), icon = { c -> when (c.kind) { 'x' -> "○"; 's' -> "◆"; else -> "▤" } }, iconColor = { c -> if (c.kind == 'x') Palette.Dim else if (c.kind == 's') Palette.Accent else Palette.Muted },
                        meta = { c -> c.detail },
                        placeholder = "Type to filter skills and notes", emptyText = "No skills or notes found.",
                    )
                }
            }
            mode == PromptMode.Confirm && pending != null -> {
                val r = pending!!
                val folder = if (r.model.isNotBlank()) PromptTemplates.runName(r.model, r.effort, tempOf(r.t)) else ""
                Panel("Run this? · ${r.t.name}", accent = Palette.Cta) {
                    if (r.model.isNotBlank()) {
                        Fact("Model", r.model, Palette.Accent, if (r.model != app.config.model) "(the chat switches from ${app.config.model})" else "(already the chat model)")
                        Fact("Effort", if (r.effort.isBlank()) "Settings value" else r.effort, Palette.Orange)
                        if (r.t.sampling.isNotEmpty()) Fact("Sampling", r.t.sampling.entries.joinToString(" ") { (k, v) -> com.arcana.brain.core.Sampling.param(k).let { p -> p.short + p.format(v) } }, Palette.Orange, "(the other options: the model's own)")
                        Fact("Folder", "ArcanaRuns/$folder", Palette.Blue)
                    }
                    for ((k, v) in r.values) if (k != PromptTemplates.MODEL && k != PromptTemplates.EFFORT) Fact(PromptTemplates.label(k), v, Palette.Cta)
                    if (r.folder.isNotBlank()) Fact("Fence", r.folder, Palette.Blue, "(files and shell stay inside)")
                    if (r.t.skill.isNotBlank()) Fact("Skill", r.t.skill, Palette.Accent)
                    if (r.t.notes.isNotEmpty()) r.t.notes.forEachIndexed { i, n -> Fact(if (i == 0) "Notes" else "", n, Palette.Green) }
                    VGap()
                    Label("The prompt, as it will be sent in a NEW chat:", color = Palette.Muted)
                    Label(r.text.lines().take((listRows - 12).coerceAtLeast(3)).joinToString("\n"), color = Palette.Text, wrap = true)
                    if (r.model.isNotBlank()) {
                        VGap()
                        Label("Keep the model and effort:", color = Palette.Muted)
                        Picker(items = scopeChoices, state = scopePicker, label = { c -> c.name }, rows = 2, icon = { "◆" }, iconColor = { Palette.Accent }, meta = { c -> c.note }, placeholder = "", emptyText = "")
                    }
                    Hint(if (r.model.isNotBlank()) "↑↓ choose where it applies · Enter runs it · Esc cancels." else "Enter runs it, Esc cancels.")
                }
            }
            mode == PromptMode.ConfirmDelete -> Panel("Move to trash?", accent = Palette.Red) {
                Warning("“${current?.name}” is moved to ${Layout.tilde(PromptTemplates.trashDir(templatesDir))}. You can restore it from there.")
            }
            wide -> {
                val percent = app.config.promptsListPercent.coerceIn(LIBRARY_LIST_MIN, LIBRARY_LIST_MAX)
                val left = ((width - 1) * percent / 100).coerceAtLeast(28)
                val right = (width - 1 - left).coerceAtLeast(30)
                Row(Modifier.fillMaxWidth()) {
                    Box(Modifier.weight(percent / 100f)) {
                        CompositionLocalProvider(LocalContentWidth provides left) {
                            Panel("Prompt templates · ${templates.size}", Modifier.height(listRows + 3)) { TemplateList(templates, picker, listRows, showMeta = false, skills, templatesDir) }
                        }
                    }
                    HGap()
                    Box(Modifier.weight((100 - percent) / 100f)) {
                        CompositionLocalProvider(LocalContentWidth provides right) {
                            Panel(current?.name ?: "Preview", Modifier.height(listRows + 3), accent = Palette.Dim) { TemplatePreview(current, listRows, skills) }
                        }
                    }
                }
            }
            else -> Panel("Prompt templates · ${templates.size}") { TemplateList(templates, picker, listRows, showMeta = true, skills, templatesDir) }
        }
        ActionBar(actions)
    }
}

@Composable
private fun TemplateList(templates: List<PromptTemplate>, picker: PickerState, rows: Int, showMeta: Boolean, skills: List<Skill>, templatesDir: java.nio.file.Path) {
    Picker(
        items = templates, state = picker, label = { t -> t.name },
        rows = rows, icon = { "❯" }, iconColor = { Palette.Accent },
        meta = { t -> (if (t.skill.isNotBlank()) "◆ ${t.skill}  " else "") + (if (t.notes.isNotEmpty()) "▤ ${t.notes.size}  " else "") + (if (showMeta) t.description else t.asked.size.let { if (it == 0) "" else "$it blank${if (it == 1) "" else "s"}" }) },
        placeholder = "Press / to filter prompts",
        emptyText = "No templates yet. Press n to write one: it becomes a file in ${Layout.tilde(templatesDir)}.",
    )
}

@Composable
private fun TemplatePreview(t: PromptTemplate?, rows: Int, skills: List<Skill>) {
    if (t == null) return Hint("Choose a prompt to see what it says.")
    if (t.notes.isNotEmpty()) Label("▤ notes: " + t.notes.joinToString(", ") { it.removeSuffix(".md").substringAfterLast('/') } + " (attached when it runs)", color = Palette.Accent)
    if (t.skill.isNotBlank()) {
        val there = Skills.find(skills, t.skill) != null
        Label("◆ skill ${t.skill}" + if (there) " (attached when it runs)" else " (not found: runs without it)", color = if (there) Palette.Accent else Palette.Orange)
    }
    if (t.description.isNotBlank() && !t.body.startsWith(t.description)) Label(t.description, color = Palette.Muted)
    if (t.asked.isNotEmpty()) Label("Asks for: " + t.asked.joinToString(", "), color = Palette.Orange)
    val lines = wrapWords(sanitizeForTerminal(t.body), LocalContentWidth.current - 4)
    val room = (rows - 1 - (if (t.notes.isEmpty()) 0 else 1) - (if (t.skill.isBlank()) 0 else 1) - (if (t.asked.isEmpty()) 0 else 1) - (if (t.description.isNotBlank() && !t.body.startsWith(t.description)) 1 else 0)).coerceAtLeast(1)
    lines.take(room).forEach { Label(it) }
    if (lines.size > room) Label("… ${lines.size - room} more lines (e edits it)", color = Palette.Muted)
}
