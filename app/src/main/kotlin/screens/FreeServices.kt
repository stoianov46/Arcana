package com.arcana.brain.app.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.arcana.brain.app.SystemOpen
import com.arcana.brain.app.design.*
import com.arcana.brain.core.ApiWiki
import com.idea.ink.input.Key
import com.idea.ink.theme.*
import com.idea.ink.ui.*
import com.idea.ink.ui.TextFieldState
import com.idea.ink.ui.char
import com.jakewharton.mosaic.ui.Color
import java.nio.file.Path
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Settings → Tools → Free services: the list the `apis_wiki` tool searches. Everything the user changes goes to their own `apis.json` ([ApiWiki]), so an app update
 * keeps it. A built-in service is switched off or copied and changed, never deleted.
 */
class FreeServices(private val file: Path = ApiWiki.userFile()) {
    /** The fields of the add / edit form; [previous] is the service being edited, null for a new one. */
    class Form(val previous: ApiWiki.Api?) {
        val labels = listOf("Name", "Category", "Description", "Address", "Search words")
        val fields = listOf(previous?.name, previous?.category, previous?.about, previous?.call, previous?.keywords).map { v -> TextFieldState().also { it.set(v.orEmpty()) } }
        var at by mutableIntStateOf(0)
    }

    val picker = PickerState()
    var form by mutableStateOf<Form?>(null)
    var deleting by mutableStateOf<ApiWiki.Entry?>(null)
    var notice by mutableStateOf<Notice?>(null)
    var tick by mutableIntStateOf(0)

    /** The last test of each service in this visit: whether it answered, and the start of the answer. */
    val tests = mutableStateMapOf<String, Pair<Boolean, String>>()

    /** A field or a filter is being typed: the number keys and letters must not move around the app. */
    val typing: Boolean get() = form != null || deleting != null || picker.filtering

    fun entries(): Pair<List<ApiWiki.Entry>, String?> = ApiWiki.entries(file).let { (all, problem) ->
        all.sortedWith(compareBy<ApiWiki.Entry> { it.api.category.lowercase() }.thenBy { it.api.name.lowercase() }) to problem
    }

    /** What `/` filters: the category and the name. */
    fun label(e: ApiWiki.Entry) = "${e.api.category.take(11).padEnd(12)}${e.api.name}"

    private fun change(done: String, action: () -> Unit) {
        notice = try { action(); tick++; Notice(done) } catch (e: Exception) { Notice(e.message ?: "It did not work", isError = true) }
    }

    fun open() { picker.reset(); form = null; deleting = null; notice = null; tests.clear() }

    fun handle(key: Key, scope: CoroutineScope, close: () -> Unit): Boolean {
        form?.let { f ->
            when (key) {
                Key.Escape -> { form = null; notice = null }
                Key.Enter -> save(f)
                Key.Down, Key.Tab -> f.at = (f.at + 1) % f.fields.size
                Key.Up, Key.BackTab -> f.at = (f.at - 1 + f.fields.size) % f.fields.size
                else -> return f.fields[f.at].onKey(key)
            }
            return true
        }
        deleting?.let { e ->
            if (key.char == 'y') change("Deleted ${e.api.name}") { ApiWiki.remove(file, e.api.name) }
            deleting = null
            return true
        }
        val rows = entries().first
        val row = picker.selected(rows) { label(it) }
        when {
            // Enter ends the typing and keeps what was found, so that the other keys act on it
            picker.filtering && key == Key.Enter -> picker.keepFilter()
            picker.handle(key, rows) { label(it) } -> return true
            key == Key.Escape && picker.filter.isNotEmpty() -> picker.reset()
            key == Key.Escape -> close()
            key.char == 'a' -> { form = Form(null); notice = null }
            key.char == 'o' -> notice = if (runCatching { SystemOpen.open(ApiWiki.ensureFile(file).toString()) }.getOrDefault(false)) Notice("Your file is open in your editor. Changes are read when you save it.") else Notice("Could not open it. Edit $file yourself.", isError = true)
            row == null -> return false
            key == Key.Enter || key.char == 'e' -> { form = Form(row.api); notice = null }
            key.char == ' ' -> change(if (row.off) "${row.api.name} is on again" else "${row.api.name} is off: the model is not offered it") { ApiWiki.setOff(file, row.api.name, !row.off) }
            key.char == 't' -> {
                notice = Notice("Calling ${row.api.name}…")
                scope.launch(Dispatchers.IO) {
                    val result = ApiWiki.test(row.api)
                    tests[row.api.name] = result
                    notice = if (result.first) Notice("${row.api.name} answers. That does not show the data is right.") else Notice("${row.api.name} did not answer", isError = true)
                }
            }
            key.char == 'x' || key == Key.Delete || key == Key.Backspace ->
                if (row.mine) deleting = row else notice = Notice("A built-in service cannot be deleted: Space switches it off.")
            else -> return false
        }
        return true
    }

    private fun save(f: Form) {
        val (name, category, about, call, words) = f.fields.map { it.text.trim() }
        val old = f.previous
        // a changed address is no longer the one that was checked
        val trust = if (old != null && old.call == call) old.trust else "yours"
        val api = ApiWiki.Api(name, category, about, call, words, trust, old?.limit.orEmpty())
        try { ApiWiki.save(file, api, old?.name); form = null; tick++; notice = Notice("Saved $name") } catch (e: Exception) { notice = Notice(e.message ?: "It did not work", isError = true) }
    }
}

private fun trustLabel(trust: String) = when (trust) { "established" -> "established"; "yours" -> "your own"; else -> "unchecked" }

@Composable
fun FreeServicesPanel(s: FreeServices, webOn: Boolean) {
    val tick = s.tick
    val (rows, problem) = remember(tick) { s.entries() }
    val off = rows.count { it.off }
    ScreenHeader("Settings › Free services", "${rows.size - off} offered to the model" + (if (off > 0) " · $off off" else "") + " · web addresses that need no key, searched by apis_wiki" + if (webOn) "" else " · web is OFF, so the tool is not offered")
    VGap()
    val form = s.form
    if (form != null) {
        Panel(form.previous?.let { "Edit ${it.name}" } ?: "Add a service") {
            form.labels.forEachIndexed { i, label -> TextInput(label, form.fields[i], i == form.at) }
            VGap()
            Hint("Saved in your own apis.json. The address is what the model opens: put real example values in it, and no API key.")
            NoticeLine(s.notice)
        }
        ActionBar(listOf(ActionItem("Enter", "Save", accent = Palette.Cta), ActionItem("Tab", "Next field"), ActionItem("Esc", "Cancel")), style = ActionStyle.Button)
        return
    }
    if (problem != null) Label("⚠ $problem", color = Palette.Orange, wrap = true)
    val selected = s.picker.selected(rows) { s.label(it) }
    Panel("Services") {
        Picker(
            rows, s.picker, label = { s.label(it) }, rows = bodyRows(extra = 16),
            icon = { if (it.off) "☐" else "☑" },
            iconColor = { if (it.off) Palette.Muted else if (s.tests[it.api.name]?.first == false) Palette.Orange else Palette.Green },
            meta = { e -> listOfNotNull("off".takeIf { e.off }, if (e.mine && e.builtIn) "changed by you" else trustLabel(e.api.trust), s.tests[e.api.name]?.let { if (it.first) "✓ answers" else "⚠ no answer" }).joinToString(" · ") },
        )
        NoticeLine(s.notice)
    }
    selected?.let { e ->
        Panel(e.api.name) {
            Label(e.api.about + if (e.api.limit.isNotBlank()) " · limit ${e.api.limit}" else "", color = Palette.Text, wrap = true)
            Label(e.api.call, color = Palette.Dim, wrap = true)
            s.tests[e.api.name]?.let { (ok, text) -> Label(text.take(200), color = if (ok) Palette.Muted else Palette.Orange, wrap = true) }
        }
    }
    if (s.picker.filtering) {
        ActionBar(listOf(ActionItem("Enter", "Keep the result", accent = Palette.Cta), ActionItem("Esc", "Clear")), style = ActionStyle.Button)
    } else ActionBar(
        listOfNotNull(
            ActionItem("Space", "On / off", accent = Palette.Cta), ActionItem("t", "Test"), ActionItem("e", "Edit"), ActionItem("a", "Add"),
            ActionItem("x", "Delete", accent = Palette.Orange).takeIf { selected?.mine == true },
            ActionItem("/", "Filter"), ActionItem("o", "Open file"), ActionItem("Esc", "Done"),
        ),
        style = ActionStyle.Button,
    )
    s.deleting?.let { e ->
        AlertDialog(
            "Delete ${e.api.name}?", listOf(ActionItem("y", "Delete it"), ActionItem("any other key", "Keep it")), style = DialogStyle.Danger,
            message = if (e.builtIn) "Your changed copy goes; the built-in one is back." else "It is removed from your apis.json.",
        )
    }
}
