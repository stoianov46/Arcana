package com.arcana.brain.app.navigation

import com.arcana.brain.app.design.attachmentLine

import androidx.compose.runtime.Composable
import com.arcana.brain.app.AppContext
import com.arcana.brain.app.design.*
import com.idea.ink.ui.*
import com.idea.ink.theme.*
import com.idea.ink.input.Key
import com.arcana.brain.app.screens.AttachBrowser
import com.jakewharton.mosaic.modifier.Modifier
import com.jakewharton.mosaic.ui.Row
import java.time.LocalDate

/** The commands the palette offers: those of the current screen first, then the ones that work everywhere. */
fun paletteCommands(app: AppContext, navigator: Navigator, onQuit: () -> Unit): List<Command> = buildList {
    addAll(navigator.screenCommands)
    add(Command("Capture a thought", "Brain", "Ctrl+N") { navigator.openCapture() })
    add(Command("Set up the vault: memory file, skills…", "Brain") { app.setupOpen = true })
    add(Command("Refresh the vault index", "Brain") { app.brain.changed(); navigator.showToast("Reading the vault again…") })
    LibraryFilter.entries.filter { it != LibraryFilter.Tags }.forEach { f ->
        add(Command("Library: ${f.title}", "Brain") { navigator.openLibrary(f) })
    }
    Screen.sidebar.forEach { s -> add(Command("Go to ${s.title}", "Go to", s.shortcut.toString()) { navigator.navigate(s) }) }
    Themes.all.forEach { t ->
        add(Command("Theme: ${t.name}", "Appearance", if (t.id == app.config.theme) "current" else "") { app.update(app.config.copy(theme = t.id)) })
    }
    listOf("left" to "left sidebar", "right" to "right sidebar", "top" to "top bar").forEach { (id, name) ->
        add(Command("Navigation: $name", "Appearance", if (app.config.navPosition == id) "current" else "") { app.update(app.config.copy(navPosition = id)) })
    }
    add(Command(if (app.config.sidebarCollapsed) "Unfold the sidebar" else "Fold the sidebar", "Appearance", "Ctrl+B") {
        app.update(app.config.copy(sidebarCollapsed = !app.config.sidebarCollapsed))
    })
    add(Command("Keys of this screen", "Help", "?") { navigator.helpHint = navigator.hint; navigator.helpPage = 0; navigator.helpOpen = true })
    add(Command("Quit Arcana", "Arcana", "Ctrl+C ×2") {
        onQuit()
    })
}

/**
 * Keys while an overlay is open: it takes every one of them, so nothing reaches the screen underneath.
 * Returns true when an overlay was open (the key is used up).
 */
fun overlayKey(key: Key, app: AppContext, navigator: Navigator, commands: List<Command>): Boolean {
    when {
        // a key map with several pages turns them with the arrows, Tab, Space and PageDown / PageUp; any other key closes it
        navigator.helpOpen -> when {
            navigator.helpPages > 1 && (key == Key.Right || key == Key.Down || key == Key.Tab || key.char == ' ') -> navigator.helpPage = Math.floorMod(navigator.helpPage + 1, navigator.helpPages)
            navigator.helpPages > 1 && (key == Key.Left || key == Key.Up || key == Key.BackTab) -> navigator.helpPage = Math.floorMod(navigator.helpPage - 1, navigator.helpPages)
            else -> navigator.helpOpen = false
        }
        navigator.paletteOpen -> {
            val shown = navigator.palette.visible(commands) { it.label }
            when {
                key == Key.Escape -> navigator.paletteOpen = false
                key == Key.Enter -> {
                    val chosen = navigator.palette.selected(commands) { it.label }
                    navigator.paletteOpen = false
                    if (chosen != null) {
                        if (chosen.enabled) chosen.run() else navigator.showToast("“${chosen.label}” is not available right now.", isError = true)
                    }
                }
                else -> {
                    navigator.palette.handle(key, commands) { it.label }
                    // typing always searches: Backspace on an empty search must not leave the field
                    if (!navigator.palette.filtering) navigator.palette.startFiltering()
                    if (shown.isEmpty() && key == Key.Enter) navigator.paletteOpen = false
                }
            }
        }
        navigator.captureOpen -> {
            val files = app.captureAttachments
            when {
                files.browsing -> files.handle(key)
                key == Key.Escape -> { navigator.captureOpen = false; files.clear() }
                key == Key.Tab || key == Key.BackTab -> {
                    val places = listOf("") + (app.openVault().getOrNull()?.rootFolders().orEmpty())
                    val at = places.indexOf(app.config.captureFolder).coerceAtLeast(0)
                    app.update(app.config.copy(captureFolder = places[Math.floorMod(at + if (key == Key.Tab) 1 else -1, places.size)]))
                }
                // ↑ ↓ choose what the thought is: the field is one line, so they are free
                key == Key.Up || key == Key.Down -> {
                    val kinds = CAPTURE_KINDS
                    navigator.captureKind = kinds[Math.floorMod(kinds.indexOf(navigator.captureKind) + if (key == Key.Down) 1 else -1, kinds.size)]
                }
                handleAttachmentKey(files, navigator.captureField, key) { text, error -> navigator.showToast(text, error) } -> Unit
                key == Key.Enter -> {
                    val text = captureText(navigator.captureField.text.trim(), navigator.captureKind)
                    if (text.isNotEmpty() || !files.isEmpty) {
                        app.capture(text, files.plain.toList(), captureFolderNow(app))
                            .onSuccess { path ->
                                navigator.captureField.clear()
                                navigator.captureOpen = false
                                files.clear()
                                navigator.showToast("Captured to $path")
                            }
                            .onFailure { navigator.showToast(it.message ?: "Could not capture.", isError = true) }
                    }
                }
                else -> navigator.captureField.onKey(key)
            }
        }
        else -> return false
    }
    return true
}

/** The command palette: a search box over every action, with its shortcut. */
@Composable
fun PaletteOverlay(navigator: Navigator, commands: List<Command>) {
    Stack {
        ScreenHeader("Commands", "Type to search · ↑↓ choose · Enter runs it · Esc closes")
        VGap()
        Panel("Commands", accent = Palette.Cta) {
            Picker(
                items = commands,
                state = navigator.palette,
                label = { it.label },
                rows = (LocalContentHeight.current - 7).coerceAtLeast(3),
                icon = { if (it.enabled) "›" else "×" },
                iconColor = { Palette.Cta },
                meta = { if (it.keys.isNotEmpty()) "${it.group}  ·  ${Shortcuts.label(it.keys)}" else it.group },
                metaColor = { Palette.Muted },
                placeholder = "Type to search commands",
                emptyText = "No commands.",
            )
        }
    }
}

/** The folder a thought goes to: the remembered one while it still exists at the top of the vault, else "" (today's daily note). */
/** The kinds Capture offers, in the order ↑↓ steps through them: a plain thought first (the default). */
internal val CAPTURE_KINDS = listOf(com.arcana.brain.core.WorkKind.Thought, com.arcana.brain.core.WorkKind.Question, com.arcana.brain.core.WorkKind.Research, com.arcana.brain.core.WorkKind.Todo)

/**
 * What is saved for [text] when the chosen [kind] is not a plain thought: the kind's prefix in front, which is what makes it an item (see [com.arcana.brain.core.WorkCapture]).
 * A thought that already starts with a prefix is left alone, so the kind chosen and a prefix typed never double up; the kind chosen does not override a typed one.
 */
internal fun captureText(text: String, kind: com.arcana.brain.core.WorkKind): String {
    if (text.isEmpty() || kind == com.arcana.brain.core.WorkKind.Thought || com.arcana.brain.core.WorkCapture.parse(text) != null) return text
    val prefix = when (kind) { com.arcana.brain.core.WorkKind.Question -> "question: "; com.arcana.brain.core.WorkKind.Research -> "research: "; com.arcana.brain.core.WorkKind.Todo -> "todo: "; else -> "" }
    return prefix + text
}

internal fun captureFolderNow(app: AppContext): String =
    app.config.captureFolder.takeIf { f -> f.isNotBlank() && app.openVault().getOrNull()?.rootFolders()?.contains(f) == true }.orEmpty()

/** Quick capture: a thought that becomes a timestamped bullet in today's daily note, or a note of its own in a folder of the vault (Tab chooses). */
@Composable
fun CaptureOverlay(app: AppContext, navigator: Navigator) {
    val target = app.openVault().getOrNull()?.let { app.dailyNotes(it).pathFor(LocalDate.now()) }
    if (app.captureAttachments.browsing) {
        AttachBrowser(app.captureAttachments, "(embedded in the thought)")
        return
    }
    Stack {
        ScreenHeader("Capture", "Get it out of your head now, sort it later")
        VGap()
        Panel("Capture a thought", accent = Palette.Cta) {
            TextInput("Thought", navigator.captureField, true, "e.g. Ask Anna about the Lisbon flights", maxRows = 3, above = attachmentLine(app.captureAttachments))
            VGap()
            Row {
                Label("Kind  ", color = Palette.Cta)
                CAPTURE_KINDS.forEach { k -> TabLabel(k.id.replaceFirstChar { it.uppercase() }, k == navigator.captureKind) }
                Label("  ↑↓ change", color = Palette.Dim)
            }
            VGap()
            val folder = captureFolderNow(app)
            if (target == null) {
                Warning("No vault is set. Choose your vault folder in Settings first.")
            } else {
                Label("Save to  ◂ ${if (folder.isEmpty()) "Daily note" else "$folder/"} ▸", color = Palette.Cta)
                Hint(if (folder.isEmpty()) "Enter adds it to today's daily note, “$target”, with the time. Tab saves it to a folder of your vault instead."
                else "Enter saves it as a new note in “$folder/”, named after its first line. Tab chooses another folder, or the daily note.")
                Hint("Ctrl+O attaches a file, Ctrl+V pastes a picture from the clipboard: it is copied into the vault and embedded. Esc cancels.")
                Hint("Kind: a plain thought stays a note; Question, Research and Todo also become an item of that kind (Brain, key b). You can also type “todo: ”, “question: ” or “research: ” (or “? ”) yourself.")
            }
        }
    }
}
