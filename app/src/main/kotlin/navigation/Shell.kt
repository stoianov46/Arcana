package com.arcana.brain.app.navigation

import com.arcana.brain.app.design.LogoText
import com.arcana.brain.core.mcp.McpRegistry
import com.arcana.brain.core.mcp.McpSignIn
import com.arcana.brain.app.SystemOpen
import kotlinx.coroutines.launch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import com.arcana.brain.app.AppContext
import com.arcana.brain.app.CellSize
import com.arcana.brain.app.Connection
import com.arcana.brain.app.ResizeSignalGuard
import com.arcana.brain.app.TerminalSize
import com.idea.ink.ui.Dimens
import com.idea.ink.ui.AlertDialog
import com.idea.ink.ui.ActionItem
import com.idea.ink.ui.DialogStyle
import com.idea.ink.ui.HGap
import com.arcana.brain.app.design.Shortcuts
import com.arcana.brain.core.UsageStats
import com.idea.ink.ui.Label
import com.idea.ink.ui.wrapText
import com.idea.ink.ui.LocalContentHeight
import com.idea.ink.ui.LocalContentWidth
import com.idea.ink.ui.LocalPlainGlyphs
import com.idea.ink.ui.LocalUiScale
import com.idea.ink.ui.Palette
import com.idea.ink.ui.Panel
import com.idea.ink.ui.StatusPart
import com.idea.ink.ui.StatusSegment
import com.idea.ink.ui.statusSegment
import com.idea.ink.ui.Stack
import com.idea.ink.ui.VGap
import com.idea.ink.ui.wrapSegments
import com.idea.ink.input.Clipboard
import com.idea.ink.input.Key
import com.idea.ink.input.KeyDispatcher
import com.idea.ink.ui.LocalKeyDispatcher
import com.idea.ink.ui.char
import com.idea.ink.ui.toKey
import com.jakewharton.mosaic.LocalTerminalState
import com.jakewharton.mosaic.layout.KeyEvent
import com.jakewharton.mosaic.layout.background
import com.jakewharton.mosaic.layout.drawBehind
import com.jakewharton.mosaic.layout.fillMaxHeight
import com.jakewharton.mosaic.layout.fillMaxWidth
import com.jakewharton.mosaic.layout.onKeyEvent
import com.jakewharton.mosaic.layout.padding
import com.jakewharton.mosaic.layout.size
import com.jakewharton.mosaic.layout.width
import com.jakewharton.mosaic.modifier.Modifier
import com.jakewharton.mosaic.ui.Box
import com.jakewharton.mosaic.ui.Color
import com.jakewharton.mosaic.ui.Column
import com.jakewharton.mosaic.ui.Row
import com.jakewharton.mosaic.ui.RowScope
import com.jakewharton.mosaic.ui.Text
import com.jakewharton.mosaic.ui.TextStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * The frame around every screen: a sidebar with the screens and their shortcut keys, the screen itself, and a footer bar
 * with the connection state, the editing marker and the key hints the screen published.
 */
@Composable
fun Shell(app: AppContext, navigator: Navigator, onQuit: () -> Unit, screen: @Composable (Screen) -> Unit) {
    val mosaicSize = LocalTerminalState.current.size
    // Replace Mosaic's crashing native resize handler once it has been installed (see ResizeSignalGuard).
    LaunchedEffect(Unit) {
        delay(300)
        ResizeSignalGuard.install()
    }
    // Trust the OS over the terminal emulator: poll the real size (also catches window resizes).
    val probed by produceState<CellSize?>(null) {
        while (true) {
            value = withContext(Dispatchers.IO) { TerminalSize.probe() }
            delay(500)
        }
    }
    val size = probed ?: CellSize(mosaicSize.columns, mosaicSize.rows)
    // Mosaic draws inline, and a frame as tall as the terminal makes it scroll by one line: keep the last row free.
    val reserved = remember { (System.getenv("ARCANA_RESERVED_ROWS")?.toIntOrNull() ?: Dimens.ReservedRows).coerceAtLeast(0) }
    val viewRows = size.rows - reserved

    LaunchedEffect(navigator.quitPending) {
        if (navigator.quitPending) {
            delay(2_500)
            navigator.quitPending = false
        }
    }

    // an MCP server waiting for a browser sign-in is asked about on every screen
    var signIn by remember { mutableStateOf<McpSignIn.Prompt?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            signIn = McpSignIn.shared.current()
            McpSignIn.shared.takeCompleted().forEach { name ->
                navigator.showToast("Signed in to $name.")
                val servers = app.config.mcpServers.takeIf { app.config.mcpEnabled } ?: emptyList()
                val web = app.config.toolWeb
                app.scope.launch(Dispatchers.IO) {
                    McpRegistry.shared.retryFailed()
                    runCatching { McpRegistry.shared.tools(servers, web = web) }
                }
            }
            delay(300)
        }
    }

    // Quitting for real also closes the session file.
    val quit = onQuit
    // The overlays (key map, command palette, capture) take every key while one is open.
    val latestCommands by rememberUpdatedState(paletteCommands(app, navigator, quit))
    val dispatcher = remember {
        KeyDispatcher(
            globalHandler = { handleGlobalKey(it, navigator) },
            overlay = { overlayKey(it, app, navigator, latestCommands) },
            clipboard = { Clipboard.readText() },
        )
    }
    LaunchedEffect(navigator.toast) {
        if (navigator.toast != null) {
            delay(3_500)
            navigator.toast = null
        }
    }
    val onKey: (KeyEvent) -> Boolean = { e ->
        when {
            e.ctrl && e.key.equals("c", ignoreCase = true) -> {
                // The first press asks; the second quits (main() then cancels Mosaic and exits).
                if (navigator.quitPending) quit() else navigator.quitPending = true
                true
            }
            e.ctrl && e.key.equals("b", ignoreCase = true) -> {
                navigator.quitPending = false
                if (app.config.navPosition == "top") navigator.showToast("The top bar has nothing to fold. Switch the navigation in Settings → Appearance.") else app.update(app.config.copy(sidebarCollapsed = !app.config.sidebarCollapsed))
                true
            }
            // *Work in …?* takes every key until it is answered: y works there, n or Esc starts without a Working folder
            folderQuestion(app) -> {
                navigator.quitPending = false
                when (e.key.lowercase()) {
                    "y" -> app.answerFolder(true)
                    "n", "escape" -> app.answerFolder(false)
                }
                true
            }
            // a sign-in takes every key until it is answered or cancelled
            signIn != null && !app.splashOpen && !app.setupOpen -> {
                navigator.quitPending = false
                signInKey(e.key.lowercase(), signIn!!, navigator)
                signIn = McpSignIn.shared.current()
                true
            }
            else -> {
                navigator.quitPending = false // any other key takes the question back
                e.toKey()?.let(dispatcher::dispatch) ?: false
            }
        }
    }

    if (size.columns < Dimens.MinColumns || viewRows < Dimens.MinRows) {
        Column(Modifier.onKeyEvent(onKey)) {
            Text("Terminal too small: ${size.columns}x${size.rows}", color = Palette.Orange, textStyle = TextStyle.Bold)
            Text("Need at least ${Dimens.MinColumns}x${Dimens.MinRows + reserved}. Enlarge the window, Ctrl+C to quit.")
        }
        return
    }

    // On a narrow terminal the sidebar folds to icons by itself, so the content keeps its room.
    val collapsed = app.config.sidebarCollapsed || size.columns < 90
    val nav = app.config.navPosition
    val topBar = nav == "top"
    val sidebarWidth = if (topBar) 0 else if (collapsed) 7 else (size.columns / 5).coerceIn(18, Dimens.SidebarWidth)
    val health = remember(app.brain.index, app.config.staleDays) { app.brain.index?.health(app.config.staleDays) }
    // what the Chat tab says while it waits for you: pulsing, so it is seen from any other screen
    val waitingFor = if (app.chat.approval != null) "!" else if (app.chat.question != null) "?" else null
    var pulse by remember { mutableStateOf(false) }
    LaunchedEffect(waitingFor) {
        pulse = false
        while (waitingFor != null) { kotlinx.coroutines.delay(500); pulse = !pulse }
    }
    // sounds for what happens in Chat (all off until chosen in Settings → Sounds): a dialog waits for you, a reply finishes or fails
    LaunchedEffect(Unit) {
        var waiting = false
        var last = app.chat.gen.state
        androidx.compose.runtime.snapshotFlow { Triple(app.chat.approval != null || app.chat.question != null, app.chat.gen.state, navigator.current == Screen.Chat) }.collect { (attention, state, onChat) ->
            if (attention && !waiting) com.arcana.brain.core.Sounds.notify(app.config, com.arcana.brain.core.ChatSoundEvent.Attention, onChat)
            waiting = attention
            if (state != last) {
                if (last == com.arcana.brain.app.GenState.Running && state == com.arcana.brain.app.GenState.Done) com.arcana.brain.core.Sounds.notify(app.config, com.arcana.brain.core.ChatSoundEvent.Done, onChat)
                if (last == com.arcana.brain.app.GenState.Running && state == com.arcana.brain.app.GenState.Failed) com.arcana.brain.core.Sounds.notify(app.config, com.arcana.brain.core.ChatSoundEvent.Failed, onChat)
                last = state
            }
        }
    }
    val badge: (Screen) -> Pair<String, Color>? = { screen ->
        when (screen) {
            // a dialog the model is waiting on (an approval, a question) must be seen from every screen: the reply cannot go on without an answer
            Screen.Chat -> when {
                waitingFor != null -> waitingFor to (if (pulse) Palette.Orange else Palette.Warn)
                app.chat.gen.state == com.arcana.brain.app.GenState.Running -> "…" to Palette.Accent
                else -> null
            }
            Screen.Evals -> app.evalRun.badge()?.let { it to if (app.evalRun.session?.unsaved == true) Palette.Red else Palette.Accent }
            else -> null
        }
    }
    // With an action bar on screen the footer keeps only what the bar does not show: the key map and quitting.
    val hint = when {
        navigator.quitPending -> quitPrompt(size.columns - 4, app.evalRun.session)
        folderQuestion(app) -> Shortcuts.label("y  work here   n  not here   Esc  not here")
        signIn != null -> Shortcuts.label(signInActions(signIn!!.state).joinToString("   ") { "${it.first}  ${it.second.lowercase()}" })
        navigator.overlayOpen -> overlayHint(navigator)
        navigator.actionBars > 0 -> Shortcuts.label("Ctrl+P  commands   Ctrl+N  capture   ?  keys")
        // the two global keys come first, so they are always seen
        else -> Shortcuts.label("Ctrl+P  commands   Ctrl+N  capture   ") + navigator.hint
    }
    val vPad = if (viewRows < 24) 0 else 1

    CompositionLocalProvider(
        LocalNavigator provides navigator,
        LocalKeyDispatcher provides dispatcher,
        LocalUiScale provides app.config.uiScale,
        LocalPlainGlyphs provides app.config.plainGlyphs,
    ) {
        // the start screen is a screen of its own before the main window: nothing of the shell (tabs, sidebar, footer) is drawn around it
        if (app.splashOpen) {
            Column(Modifier.size(size.columns, viewRows).background(Palette.Background).onKeyEvent(onKey)) {
                CompositionLocalProvider(LocalContentHeight provides viewRows, LocalContentWidth provides size.columns) {
                    com.arcana.brain.app.screens.SplashScreen(app)
                }
            }
            return@CompositionLocalProvider
        }
        // the logo sweeps while any model works: a reply, a helper model, or an eval run (a paused run holds it still)
        val logoBusy = app.config.animateLogo && (app.busy > 0 || app.evalRun.session?.phase == com.arcana.brain.app.EvalSession.Phase.Running)
        Column(Modifier.size(size.columns, viewRows).background(Palette.Background).onKeyEvent(onKey)) {
            if (topBar) TopBar(navigator, size.columns, busy = logoBusy, badge = badge)
            Row(Modifier.weight(1f).fillMaxWidth()) {
                if (nav == "left") Sidebar(navigator, sidebarWidth, collapsed, viewRows, busy = logoBusy, badge = badge)
                // Breathing room above the content, but none below it: the last row belongs to the content, right above the footer.
                Box(Modifier.weight(1f).fillMaxHeight().padding(left = Dimens.ContentPadding, top = vPad, right = Dimens.ContentPadding, bottom = 0)) {
                    CompositionLocalProvider(
                        LocalContentHeight provides viewRows - FOOTER_ROWS - vPad - (if (topBar) 1 else 0),
                        LocalContentWidth provides size.columns - sidebarWidth - 2 * Dimens.ContentPadding,
                    ) {
                        // The screen stays on while an overlay is open (so it keeps its state); the overlay hides it.
                        screen(navigator.current)
                        if (folderQuestion(app)) app.askFolder?.let { folder ->
                            val rows = LocalContentHeight.current
                            Box(Modifier.fillMaxWidth().fillMaxHeight().drawBehind { for (row in 0 until rows) drawText(row, 0, " ".repeat(width), Palette.Background, Palette.Background) }) {
                                FolderQuestion(folder)
                            }
                        } else if (signIn != null) signIn?.let { prompt ->
                            val rows = LocalContentHeight.current
                            Box(Modifier.fillMaxWidth().fillMaxHeight().drawBehind { for (row in 0 until rows) drawText(row, 0, " ".repeat(width), Palette.Background, Palette.Background) }) {
                                SignInDialog(prompt)
                            }
                        } else if (navigator.overlayOpen) {
                            val rows = LocalContentHeight.current
                            Box(Modifier.fillMaxWidth().fillMaxHeight().drawBehind { for (row in 0 until rows) drawText(row, 0, " ".repeat(width), Palette.Background, Palette.Background) }) {
                                when {
                                    navigator.helpOpen -> KeyMap(navigator.current.title, navigator.helpHint, navigator.helpSections ?: if (navigator.current == Screen.Chat) com.arcana.brain.app.screens.chatKeySections() else null)
                                    navigator.paletteOpen -> PaletteOverlay(navigator, latestCommands)
                                    navigator.captureOpen -> CaptureOverlay(app, navigator)
                                }
                            }
                        }
                    }
                }
                if (nav == "right") Sidebar(navigator, sidebarWidth, collapsed, viewRows, busy = logoBusy, badge = badge)
            }
            Footer(app, navigator, hint, size.columns)
        }
    }
}

private fun signInActions(state: McpSignIn.State): List<Pair<String, String>> = when (state) {
    McpSignIn.State.Asking -> listOf("y" to "Open the browser", "c" to "Copy the link", "n" to "Not now")
    McpSignIn.State.Waiting -> listOf("y" to "Open again", "c" to "Copy the link", "n" to "Cancel")
    McpSignIn.State.Failed -> listOf("y" to "Try again", "n" to "Close")
}

private fun signInKey(key: String, prompt: McpSignIn.Prompt, navigator: Navigator) {
    when {
        key == "y" -> McpSignIn.shared.start(prompt.server)?.let { if (!SystemOpen.open(it)) navigator.showToast("No browser could be opened: press c to copy the link.", false) }
        key == "c" && prompt.state != McpSignIn.State.Failed -> McpSignIn.shared.start(prompt.server)?.let { navigator.showToast(if (Clipboard.writeText(it)) "Link copied: open it in a browser on this computer." else "Could not reach the clipboard.", false) }
        key == "n" || key == "escape" -> McpSignIn.shared.cancel(prompt.server)
    }
}

@Composable
private fun SignInDialog(prompt: McpSignIn.Prompt) {
    val actions = signInActions(prompt.state).map { ActionItem(it.first, it.second) }
    val title = "MCP · ${prompt.server}"
    val host = runCatching { java.net.URI(prompt.address.trim()).authority }.getOrNull() ?: prompt.address
    val where = "⚙ 8 Settings → Tools → MCP servers"
    when (prompt.state) {
        McpSignIn.State.Asking -> AlertDialog("$title · sign in?", actions, style = DialogStyle.Warning, message = "⚠ Chat has no ${prompt.server} tools until you sign in\n↗ $host (opens the browser)\n$where")
        McpSignIn.State.Waiting -> AlertDialog("$title · waiting for browser…", actions, style = DialogStyle.Warning, message = "⚠ Chat has no ${prompt.server} tools until you finish\n↗ Sign in to $host\n$where")
        McpSignIn.State.Failed -> AlertDialog("$title · sign-in failed", actions, style = DialogStyle.Danger, message = "✕ ${com.arcana.brain.app.screens.dialogRows(listOf(prompt.error.toString()), 8).joinToString("\n")}\n$where → e edit")
    }
}

/** *Work in …?* is showing: Arcana was started in a folder not asked about before, and the start screen and the setup are closed. */
private fun folderQuestion(app: AppContext): Boolean = app.askFolder != null && !app.splashOpen && !app.setupOpen

/** Asks once whether to work in the folder Arcana was started in ([com.arcana.brain.core.LaunchFolder]). */
@Composable
private fun FolderQuestion(folder: java.nio.file.Path) {
    val home = System.getProperty("user.home")
    val shown = folder.toString().let { if (it.startsWith("$home/")) "~" + it.removePrefix(home) else it }
    AlertDialog(
        "Work in $shown?",
        listOf(ActionItem("y", "Work here"), ActionItem("n", "Not here")),
        style = DialogStyle.Warning,
        message = "Arcana was started in this folder. Yes makes it the Working folder for this session: the model can read and change its files and run commands in it, and coding mode is on. Asked once: next time it opens here at once. No starts without a Working folder. Settings are not changed.",
    )
}

/**
 * Shortcuts that work on every screen once the screen itself has declined a key: the key map overlay swallows the next
 * key, `?` opens it, 1-6 switch screens and Esc goes back Home. A text field consumes every printable key first, so
 * typing a digit never switches screens.
 */
private fun handleGlobalKey(key: Key, navigator: Navigator): Boolean {
    val ch = key.char
    if (ch == '?') {
        navigator.helpHint = navigator.hint
        navigator.helpPage = 0
        navigator.helpOpen = true
        return true
    }
    if (key == Key.Palette) {
        navigator.openPalette()
        return true
    }
    if (key == Key.Capture) {
        navigator.openCapture()
        return true
    }
    if (key == Key.Escape) return goHome(navigator)
    val index = ch?.let { SHORTCUT_KEYS.indexOf(it) } ?: -1
    return index >= 0 && Screen.sidebar.getOrNull(index)?.also(navigator::navigate) != null
}

private fun goHome(navigator: Navigator): Boolean {
    if (navigator.current == Screen.Home) return false
    navigator.navigate(Screen.Home)
    return true
}

/**
 * Navigation as one row across the top: the logo, then every screen as `number title`, the current one lit, with its badge.
 * When the titles do not fit, the other tabs shrink to `number icon` (the current one keeps its title).
 */
@Composable
private fun TopBar(navigator: Navigator, columns: Int, busy: Boolean, badge: (Screen) -> Pair<String, Color>?) {
    val items = Screen.sidebar
    fun badgeText(s: Screen) = badge(s)?.first?.let { " $it" } ?: ""
    fun full(i: Int, s: Screen) = " ${SHORTCUT_KEYS.getOrElse(i) { ' ' }} ${s.title}${badgeText(s)} "
    val logoWidth = 10
    val fits = logoWidth + items.withIndex().sumOf { (i, s) -> full(i, s).length + 1 } <= columns
    Row(Modifier.fillMaxWidth().background(Palette.Surface)) {
        Label(" ", background = Palette.Surface)
        Logo("⟐ arcana", busy)
        Label("  ", background = Palette.Surface)
        items.forEachIndexed { i, s ->
            val on = s == navigator.current
            val b = badge(s)
            val text = if (fits || on) full(i, s) else " ${SHORTCUT_KEYS.getOrElse(i) { ' ' }} ${s.icon}${if (b != null) "•" else ""} "
            Label(
                text,
                color = if (on) Palette.Text else if (b != null && !fits) b.second else Palette.Muted,
                background = if (on) Palette.TabOnAccent else Palette.Surface,
                textStyle = if (on) TextStyle.Bold else TextStyle.Unspecified,
            )
            Label(" ", background = Palette.Surface)
        }
        Label("", Modifier.weight(1f), background = Palette.Surface, fill = true)
    }
}

@Composable
private fun Sidebar(navigator: Navigator, width: Int, collapsed: Boolean, rows: Int, busy: Boolean, badge: (Screen) -> Pair<String, Color>?) {
    val items = Screen.sidebar
    val roomy = rows >= 24
    Column(Modifier.width(width).fillMaxHeight().background(Palette.Surface).padding(horizontal = 1, vertical = if (roomy) 1 else 0)) {
        Stack(Modifier.weight(1f)) {
            Logo(if (collapsed) " ⟐" else " ⟐ arcana", busy)
            if (roomy) VGap()
            items.forEachIndexed { i, s ->
                if (!collapsed && roomy && s.group != items.getOrNull(i - 1)?.group) {
                    if (i > 0) VGap()
                    Label(s.group.heading, color = Palette.Muted, textStyle = TextStyle.Bold)
                }
                val on = s == navigator.current
                val bg = if (on) Palette.Selected else Color.Unspecified
                val b = badge(s)
                // a screen can show what is waiting in it: a count, or a dot (also on the icon-only rail)
                Row(Modifier.fillMaxWidth().background(bg)) {
                    Label(
                        if (collapsed) "${SHORTCUT_KEYS.getOrElse(i) { ' ' }} ${s.icon}" else " ${SHORTCUT_KEYS.getOrElse(i) { ' ' }}  ${s.title}",
                        modifier = Modifier.weight(1f),
                        color = if (on) Palette.Text else Palette.Muted,
                        textStyle = if (on) TextStyle.Bold else TextStyle.Unspecified,
                        fill = true,
                    )
                    if (b != null) {
                        if (collapsed) Label("●", color = b.second) else Label(" ${b.first} ", color = Palette.Ink, background = b.second, textStyle = TextStyle.Bold)
                    }
                }
            }
            if (roomy) VGap()
            Row(Modifier.fillMaxWidth()) {
                Label(if (collapsed) "^B" else " ${Shortcuts.label("Ctrl+B")} ", color = Palette.Ink, background = Palette.Cta, textStyle = TextStyle.Bold)
                if (!collapsed) Label(" ‹ Fold", Modifier.weight(1f), color = Palette.Text, background = Palette.SurfaceHigh, fill = true)
            }
        }
    }
}

/**
 * The app name in the brand colour. While [busy] (a reply is being generated) the emerald-gold logo colours flow along it (see [LogoText]).
 */
@Composable
private fun Logo(text: String, busy: Boolean) = LogoText(text, busy, Palette.Accent)

/**
 * What the bottom bar says, as plain coloured text (no blocks of colour): the model and its connection, the Oracul, the tokens used since Arcana started, then everything about the
 * machine: whether the model is loaded and what all models take, the processor, a wait or a compaction, and the warnings.
 */
private class FooterFacts(val segments: List<StatusSegment>, val shorts: Map<StatusSegment, StatusSegment>)

private fun footerSegments(app: AppContext, navigator: Navigator): FooterFacts {
    val plain = app.config.plainGlyphs
    // a narrower spelling of a fact (icons instead of words), used before any fact is dropped
    val shorts = java.util.IdentityHashMap<StatusSegment, StatusSegment>()
    fun StatusSegment.shortened(short: StatusSegment?): StatusSegment { if (short != null) shorts[this] = short; return this }
    val model = when (val c = app.connection) {
        Connection.Checking -> statusSegment("", "○ checking", Palette.Muted)
        is Connection.Online -> statusSegment("", "● ${app.config.model}", Palette.Green, bold = true)
        is Connection.ModelMissing -> statusSegment("", "● model missing", Palette.Warn, bold = true)
        is Connection.Offline -> statusSegment("", "○ Ollama offline", Palette.Red, bold = true)
    }
    val oracul = oraculBadge(app, navigator.current == Screen.Chat)?.let { statusSegment("", it.first.trim(), it.second, bold = true) }
    val asking = app.chat.consulting != null && oracul != null
    val segments = buildList {
        // the model that works now comes first: the worker, or the Oracul (orange) while it is being asked
        // while an eval runs, the model it tests is the one working (first, in the call-to-action colour); the chat model is shown dimmed after it
        val evalModel = app.evalRun.session?.takeIf { it.phase == com.arcana.brain.app.EvalSession.Phase.Running && it.needsModel }
        if (evalModel != null) { add(statusSegment("", "${if (plain) "eval" else "▶ eval"} ${evalModel.runLabel}", Palette.Cta, 10, bold = true)); add(StatusSegment(listOf(StatusPart(model.parts.joinToString("") { it.text }, Palette.Muted)))) }
        else if (asking) { add(oracul!!); add(StatusSegment(listOf(StatusPart(model.parts.joinToString("") { it.text }, Palette.Muted)))) }
        else { add(model.keep(9)); oracul?.let { add(it.keep(6)) } }
        // what the chat model can take in, as Ollama reports it: pictures, sound, and a mixture of experts (only the experts it needs run per token); left out while an eval runs another model
        if (app.config.showModelTraits && app.connection is Connection.Online && evalModel == null) modelTraits(app, plain)?.let { add(it.keep(4).shortened(modelTraitsShort(app, plain))) }
        // tokens used since Arcana started: grows after every reply; the Usage screen has the full picture
        if (app.sessionTokens > 0) add(statusSegment("", "⚡ ${UsageStats.compact(app.sessionTokens)} tok", Palette.Blue, 2).shortened(statusSegment("", "⚡${UsageStats.compact(app.sessionTokens)}", Palette.Blue, 2)))
        // the machine: where the model sits and what all loaded models take, the processor, the memory file
        com.arcana.brain.app.screens.modelStateSegment(app, plain)?.let { add(it.keep(6).shortened(com.arcana.brain.app.screens.modelStateSegment(app, plain, compact = true)?.keep(6))) }
        com.arcana.brain.app.screens.embedSegment(app, plain)?.let { add(it.keep(3).shortened(com.arcana.brain.app.screens.embedSegment(app, plain, compact = true)?.keep(3))) }
        com.arcana.brain.app.screens.memoryMeter(app, plain)?.let { add(it.keep(5).shortened(com.arcana.brain.app.screens.memoryMeter(app, plain, compact = true)?.keep(5))) }
        app.cpuPercent?.let { val c = if (it >= 85) Palette.Red else if (it >= 60) Palette.Orange else Palette.Green; add(statusSegment("cpu", "$it%", c, 1).shortened(statusSegment(if (plain) "c" else "▣", "$it%", c, 1))) }
        // the graphics processor: where Ollama runs a model on a Mac, so this is the real load of a reply or a run (busy is good here: it is working, not short of anything)
        app.gpu?.let { g -> add(statusSegment("gpu", "${g.percent}%" + if (g.memoryBytes > 0) " · ${"%.1f".format(java.util.Locale.ROOT, g.memoryBytes / 1e9)} GB" else "", if (g.percent >= 5) Palette.Green else Palette.Muted, 1).shortened(statusSegment(if (plain) "g" else "▦", "${g.percent}%", if (g.percent >= 5) Palette.Green else Palette.Muted, 1))) }
        if (app.chat.compacting) add(statusSegment("", if (plain) "compacting" else "◌ compacting…", Palette.Blue, 7))
        com.arcana.brain.app.screens.hardwareWarnings(app, plain).forEach { (text, color) -> add(statusSegment("", text, color, 8, bold = true)) }
        if (app.searxDown) add(statusSegment("", if (plain) "SearXNG offline" else "⚠ SearXNG offline", Palette.Warn, 8, bold = true))
        if (navigator.focusMode) add(statusSegment("", "✎ EDITING  Esc", Palette.Cta, 10, bold = true))
    }
    return FooterFacts(segments, shorts)
}

/** `vision · thinking · tools  ♪ audio  MoE 128` (or `dense`): what the chat model supports, from `/api/show`; null when it supports none of these or Ollama did not say. */
private fun modelTraits(app: AppContext, plain: Boolean): StatusSegment? {
    val abilities = listOfNotNull("vision".takeIf { app.vision == true }, "thinking".takeIf { app.thinking == true }, "tools".takeIf { app.tools == true })
    val traits = buildList {
        if (abilities.isNotEmpty()) add(abilities.joinToString(if (plain) " / " else " · "))
        if (app.audio == true) add(if (plain) "audio" else "♪ audio")
        if (app.experts > 1) add("MoE ${app.experts}") else if (app.dense) add("dense")
    }
    return if (traits.isEmpty()) null else statusSegment("", traits.joinToString("  "), Palette.Blue, 4)
}

/** The same traits in short words (an icon says nothing): `vis think tools MoE128` (vision, thinking, tools, audio as `aud`, MoE experts, or `dense`). */
private fun modelTraitsShort(app: AppContext, plain: Boolean): StatusSegment? {
    val icons = buildList {
        if (app.vision == true) add("vis")
        if (app.thinking == true) add("think")
        if (app.tools == true) add("tools")
        if (app.audio == true) add("aud")
        if (app.experts > 1) add("MoE${app.experts}") else if (app.dense) add("dense")
    }
    return if (icons.isEmpty()) null else statusSegment("", icons.joinToString(" "), Palette.Blue, 4)
}

/** The footer's facts laid out in rows that fit [columns] (it wraps like the status bars, nothing is hidden); the hints share the last row. */
private fun footerRows(app: AppContext, navigator: Navigator, columns: Int): List<List<StatusSegment>> =
    footerSegments(app, navigator).let { listOf(oneRow(it.segments, columns - 2, 3, it.shorts)) }

/** The same facts with another [StatusSegment.priority]. */
internal fun StatusSegment.keep(priority: Int) = StatusSegment(parts, priority, second)

/**
 * The status bar is one line, always: when the facts do not fit, the least important go first (the processor, tokens, the embedding model; then the memory meter, the Oracul; warnings and the model last).
 * Among equals the one furthest right goes first. Everything dropped is still on its own screen (Usage, Settings → Console).
 */
internal fun oneRow(segments: List<StatusSegment>, width: Int, gap: Int, shorts: Map<StatusSegment, StatusSegment> = emptyMap()): List<StatusSegment> {
    val kept = segments.toMutableList()
    fun total() = kept.sumOf { it.width } + gap * (kept.size - 1).coerceAtLeast(0)
    // first the words become icons (the least important fact first, then the next), only then does a fact go
    for (i in kept.indices.sortedWith(compareBy({ kept[it].priority }, { -it }))) {
        if (total() <= width) break
        shorts[kept[i]]?.let { kept[i] = it }
    }
    while (kept.size > 1 && total() > width) {
        val lowest = kept.minOf { it.priority }
        kept.removeAt(kept.indexOfLast { it.priority == lowest })
    }
    return kept
}

private fun rowWidth(row: List<StatusSegment>): Int = row.sumOf { it.width } + 3 * (row.size - 1).coerceAtLeast(0) + 1

@Composable
private fun Footer(app: AppContext, navigator: Navigator, hint: String, columns: Int) {
    androidx.compose.runtime.LaunchedEffect(Unit) {
        var tick = 0
        while (true) {
            app.cpuPercent = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.arcana.brain.core.SystemCpu.percent() }
            app.usedMemory = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.arcana.brain.core.SystemMemory.usedBytes() }
            app.gpu = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.arcana.brain.core.SystemGpu.read() }
            // the models in memory (/api/ps): every 2 seconds while something works (a reply, an eval run: a run loads its model and its judge, which a chat reply never
            // learns about), every 10 seconds otherwise, so the loaded state and the ram meter are never stale
            val working = app.busy > 0 || app.evalRun.session?.phase == com.arcana.brain.app.EvalSession.Phase.Running
            if ((working || tick % 5 == 0) && app.connection is Connection.Online) runCatching { app.refreshLoadedContext() }
            tick++
            kotlinx.coroutines.delay(2_000)
        }
    }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        while (true) {
            val c = app.config
            app.searxDown = c.toolWeb && c.searchBackend == "searxng" &&
                !kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.arcana.brain.core.WebSearch.searxReachable(c.searchUrl) }
            kotlinx.coroutines.delay(15_000)
        }
    }
    val row = footerRows(app, navigator, columns).first()
    val separator = if (app.config.plainGlyphs) " | " else " │ "
    Column(Modifier.fillMaxWidth()) {
        // the hints (or a message) have their own line above the status bar, as in the Chat above its field
        Row(Modifier.fillMaxWidth()) {
            val room = columns - 3
            val toast = navigator.toast
            if (toast != null && !navigator.quitPending) {
                Label(" ${if (toast.isError) "✕" else "✓"} ${toast.text}".take(room.coerceAtLeast(10)), color = if (toast.isError) Palette.Red else Palette.Green, textStyle = TextStyle.Bold)
            } else if (navigator.quitPending || navigator.current != Screen.Chat) {
                FooterHints(if (navigator.quitPending) hint else fitHints(hint, room), badges = !navigator.quitPending)
            } else {
                // the Chat shows its own hints above its field; this line stays empty so the two never repeat each other (it is also the gap above the status bar)
                Label(" ")
            }
        }
        Row(Modifier.fillMaxWidth().background(Palette.SurfaceHigh)) {
            Label(" ", background = Palette.SurfaceHigh)
            row.forEachIndexed { i, segment ->
                if (i > 0) Label(separator, color = Palette.Dim, background = Palette.SurfaceHigh)
                segment.parts.forEach { part -> Label(part.text, color = part.color, background = Palette.SurfaceHigh, textStyle = if (part.bold) TextStyle.Bold else TextStyle.Unspecified) }
            }
            Label("", Modifier.weight(1f), background = Palette.SurfaceHigh, fill = true)
        }
    }
}

/** The second-press question, shortened when the footer is narrow so it never runs off the edge. */
private fun quitPrompt(room: Int, eval: com.arcana.brain.app.EvalSession? = null): String {
    // an eval run takes long to make again: quitting says what it would lose
    val (full, short) = when {
        eval?.unsaved == true -> "An eval run is NOT SAVED: Ctrl+C again quits and loses it (any other key cancels, then Enter on Evals saves it)" to "Eval run NOT SAVED: Ctrl+C again loses it"
        eval?.running == true -> "An eval run is under way: Ctrl+C again quits and stops it (its finished cases are kept)" to "Eval run under way: Ctrl+C again stops it"
        else -> "Press Ctrl+C again to quit (any other key cancels)" to "Press Ctrl+C again to quit"
    }
    return if (full.length <= room) full else short.take(room.coerceAtLeast(0))
}

/**
 * The Oracul's badge for the bottom bar: its model, the judge (`⚖`, when it is another model) and when it speaks (`auto` after problems, `always`, or `manual` = only on /oracul), orange while
 * it is being asked; collapsed to the glyphs (`Ψ ⚖`) in Chat. Null when no Oracul model is set, so a user who does not use it sees nothing.
 */
private fun oraculBadge(app: AppContext, collapsed: Boolean = false): Pair<String, Color>? {
    val oracul = com.arcana.brain.core.Oracul
    val model = oracul.model(app.config).ifEmpty { return null }
    // in Chat the status bar under the field already names the models: only the glyphs stay, to show that the Oracul (and a judge) is on
    if (collapsed) {
        val judge = oracul.judge(app.config).takeIf { it != model }
        val asking = app.chat.consulting
        if (asking != null) return " ${if (asking == judge) "⚖" else oracul.GLYPH}… " to Palette.Orange
        return " ${oracul.GLYPH}${if (judge != null) " ⚖" else ""} " to Palette.Accent
    }
    // while the judge is the one working it says so with its own glyph
    app.chat.consulting?.let { return " ${if (it == oracul.judge(app.config) && it != model) "⚖" else oracul.GLYPH} $it… " to Palette.Orange }
    return " ${oracul.statusText(app.config)} " to Palette.Accent
}

/** The footer is two rows: the hints (or a message), then the status bar. */
private const val FOOTER_ROWS = 2

/** Only the hints that fit, whole; the rest are one "?" away. */
/** What the footer says while an overlay is open. */
private fun overlayHint(navigator: Navigator): String = when {
    navigator.paletteOpen -> "↑↓  choose   Enter  run   Esc  close"
    navigator.captureOpen -> Shortcuts.label("Enter  save the thought   Tab  choose where   Ctrl+O  attach a file   Ctrl+V  paste   Esc  cancel")
    else -> "any key  close"
}

private fun fitHints(hint: String, width: Int): String {
    val parts = hint.split("   ").filter { it.isNotBlank() }
    val kept = mutableListOf<String>()
    var used = 0
    for (part in parts) {
        val key = part.substringBefore("  ")
        val w = key.length + 3 + part.substringAfter("  ", "").trim().length + if (kept.isEmpty()) 0 else 2
        if (used + w > width) break
        kept += part
        used += w
    }
    return kept.joinToString("   ")
}

/** The hints line above the status bar: keys are coloured, the explanation is plain text. */
@Composable
private fun RowScope.FooterHints(line: String, badges: Boolean) {
    Label(" ")
    if (!badges) {
        Label(line, color = Palette.Warn, textStyle = TextStyle.Bold)
        return
    }
    line.split("   ").filter { it.isNotBlank() }.forEachIndexed { i, part ->
        if (i > 0) Label("  ")
        val key = part.substringBefore("  ", "")
        if (key.isEmpty()) {
            Label(part, color = Palette.Muted)
        } else {
            Label(key, color = Palette.Accent, textStyle = TextStyle.Bold)
            Label(" ${part.substringAfter("  ").trim()}", color = Palette.Muted)
        }
    }
}

/** A titled group of keys in a screen's key map: each row is the key and what it does. */
class KeySection(val title: String, val rows: List<Pair<String, String>>)

/**
 * The key map of the screen on display plus the keys that work everywhere, laid over the content. Any key closes it. A screen that
 * passes [sections] gets them in two columns (the last ones are left out when the window is too low for them); otherwise the map is
 * the keys the screen shows at the bottom right now.
 */
@Composable
private fun KeyMap(title: String, screenHint: String, sections: List<KeySection>? = null) {
    val rows = LocalContentHeight.current
    val width = LocalContentWidth.current
    val own = screenHint.split("   ").filter { it.isNotBlank() }.map { it.substringBefore("  ", "") to it.substringAfter("  ", it).trim() }
    val everywhere = listOf(
        "1-${Screen.sidebar.size}" to "switch screen",
        Shortcuts.label("Ctrl+P") to "command palette",
        Shortcuts.label("Ctrl+N") to "capture a note",
        Shortcuts.label("Ctrl+B") to "fold the sidebar",
        "Ctrl+C ×2" to "quit (the second press confirms)",
        "?" to "this key map",
        "Esc" to "leave editing, then back to Home",
    )
    Box(Modifier.fillMaxWidth().fillMaxHeight().drawBehind { for (row in 0 until rows) drawText(row, 0, " ".repeat(width), Palette.Background, Palette.Background) }) {
        if (sections != null) {
            val navigator = LocalNavigator.current
            val two = width >= 112
            val all = sections + KeySection("Everywhere", everywhere)
            // a long text wraps under its own column (hanging indent), so a row is as tall as its wrapped lines
            val colWidth = if (two) (width - 8) / 2 else width - 6
            val keyCols = all.maxOf { g -> g.rows.maxOf { it.first.length } }
            fun lines(r: Pair<String, String>) = wrapText(r.second, (colWidth - (if (r.first.isEmpty()) 0 else keyCols + 3) - 1).coerceAtLeast(12)).size
            val room = (rows - 6).coerceAtLeast(6)
            // fill the columns one after the other; what does not fit goes to the next column, then to the next page (nothing is dropped)
            val pages = ArrayList<List<List<HelpBlock>>>()
            var cols = ArrayList<List<HelpBlock>>()
            var blocks = ArrayList<HelpBlock>()
            var used = 0
            fun closeColumn() {
                if (blocks.isNotEmpty()) cols.add(blocks)
                blocks = ArrayList(); used = 0
                if (cols.size == (if (two) 2 else 1)) { pages.add(cols); cols = ArrayList() }
            }
            for (g in all) {
                var block: HelpBlock? = null
                for (r in g.rows) {
                    val h = lines(r)
                    val head = if (block == null) (if (blocks.isEmpty()) 1 else 2) else 0
                    if (used + head + h > room && blocks.isNotEmpty()) {
                        closeColumn(); block = null
                    }
                    if (block == null) {
                        val cont = g.rows.indexOf(r) > 0
                        block = HelpBlock(if (cont) g.title + " (continued)" else g.title)
                        used += (if (blocks.isEmpty()) 0 else 1) + 1
                        blocks.add(block)
                    }
                    block.rows.add(r); used += h
                }
            }
            closeColumn()
            if (cols.isNotEmpty()) pages.add(cols)
            SideEffect { navigator.helpPages = pages.size }
            val page = navigator.helpPage.coerceIn(0, pages.size - 1)
            Panel("Keys · $title", Modifier.fillMaxWidth(), accent = Palette.Cta, background = Palette.Background) {
                Label(if (pages.size > 1) "Page ${page + 1} of ${pages.size}  ·  ← → or Space: other pages  ·  any other key closes" else "Any key closes this map", color = Palette.Muted)
                VGap()
                Row(Modifier.fillMaxWidth()) {
                    for ((i, group) in pages[page].withIndex()) {
                        Stack(Modifier.weight(1f)) {
                            val keyWidth = group.maxOfOrNull { b -> b.rows.maxOfOrNull { it.first.length } ?: 0 } ?: 0
                            group.forEachIndexed { n, b ->
                                if (n > 0) VGap()
                                Label(b.title, color = Palette.Muted, textStyle = TextStyle.Bold)
                                b.rows.forEach { (key, text) -> KeyRow(key, text, keyWidth, if (b.title.startsWith("Everywhere")) Palette.Cta else Palette.Accent) }
                            }
                        }
                        if (two && i == 0 && pages[page].size > 1) HGap()
                    }
                }
            }
            return@Box
        }
        val keyWidth = own.maxOfOrNull { it.first.length } ?: 0
        val globalWidth = everywhere.maxOf { it.first.length }
        Panel("Keys · $title", Modifier.fillMaxWidth(), accent = Palette.Cta, background = Palette.Background) {
            Label("Any key closes this map", color = Palette.Muted)
            VGap()
            own.forEach { (key, text) -> KeyRow(key, text, keyWidth) }
            VGap()
            Label("Everywhere", color = Palette.Muted, textStyle = TextStyle.Bold)
            everywhere.forEach { (key, text) -> KeyRow(key, text, globalWidth, Palette.Cta) }
        }
    }
}

private class HelpBlock(val title: String, val rows: MutableList<Pair<String, String>> = ArrayList())

@Composable
private fun KeyRow(key: String, text: String, keyWidth: Int, accent: Color = Palette.Accent) {
    if (key.isEmpty()) {
        Label(text, color = Palette.Muted, wrap = true)
    } else {
        Row {
            Label(" ${key.padEnd(keyWidth)} ", color = Palette.Ink, background = accent, textStyle = TextStyle.Bold)
            Label(" $text", color = Palette.Text, modifier = Modifier.weight(1f), wrap = true)
        }
    }
}
