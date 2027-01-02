package com.arcana.brain.app.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.arcana.brain.app.AppContext
import com.arcana.brain.app.design.*
import com.arcana.brain.core.UsageStats
import com.arcana.brain.core.mcp.McpRegistry
import com.arcana.brain.core.mcp.McpServerConfig
import com.arcana.brain.core.mcp.McpSetup
import com.arcana.brain.core.mcp.McpTool
import com.arcana.brain.core.mcp.McpToolState
import com.arcana.brain.core.mcp.McpTools
import com.idea.ink.input.Key
import com.idea.ink.theme.*
import com.idea.ink.ui.*
import com.idea.ink.ui.char
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The Chat panel for MCP servers (`/mcp`): the switches used often, without leaving the conversation. The servers (on / off, connect), and for one of them its tools
 * (asks → allowed → hidden) with what each costs in context. Changes are saved at once, as in Settings, and used for the next message.
 */
class McpDialog {
    /** The server whose tools are shown; null = the list of servers. */
    var server by mutableStateOf<String?>(null)
    var notice by mutableStateOf<Notice?>(null)
    /** What the registry last said, read off the UI thread: it waits while a server is starting. */
    var statuses by mutableStateOf<Map<String, McpRegistry.Status>>(emptyMap())
    val servers = PickerState()
    val tools = PickerState()

    fun open() { server = null; notice = null; servers.reset(); tools.reset() }

    fun listed(name: String): List<McpTool> = statuses[name]?.listed.orEmpty()

    /** What [s]'s offered tools cost in every request (estimated tokens); 0 when it is off or not connected. */
    fun cost(s: McpServerConfig): Int = if (!s.enabled) 0 else listed(s.name).filter { it.name !in s.off }.sumOf { McpTools.tokens(s, it) }

    private fun connect(app: AppContext) {
        if (!app.config.mcpEnabled) { notice = Notice("All MCP is off: press a to turn it on first.", isError = true); return }
        val servers = app.config.mcpServers
        val web = app.config.toolWeb
        notice = Notice("Connecting…")
        app.scope.launch(Dispatchers.IO) {
            McpRegistry.shared.retryFailed()
            runCatching { McpRegistry.shared.tools(servers, web = web) }
            val failed = McpRegistry.shared.status(servers).filter { it.enabled && it.error != null }
            notice = if (failed.isEmpty()) null else Notice(failed.joinToString("; ") { "${it.name}: ${it.error}" }, isError = true)
        }
    }

    private fun change(app: AppContext, name: String, to: (McpServerConfig) -> McpServerConfig) =
        app.update(app.config.copy(mcpServers = app.config.mcpServers.map { if (it.name == name) to(it) else it }))

    /** What a key does; [edit] opens `mcp.json`, [close] leaves the panel. */
    fun handle(key: Key, app: AppContext, edit: () -> Unit, close: () -> Unit) {
        val open = app.config.mcpServers.firstOrNull { it.name == server }
        if (open == null) {
            val all = app.config.mcpServers
            val row = servers.selected(all) { it.name }
            when {
                servers.handle(key, all) { it.name } -> notice = null
                key == Key.Escape -> close()
                key.char == ' ' && row != null -> change(app, row.name) { it.copy(enabled = !it.enabled) }
                key == Key.Enter && row != null -> { server = row.name; notice = null; tools.reset() }
                key.char == 'a' -> app.update(app.config.copy(mcpEnabled = !app.config.mcpEnabled))
                key.char == 'c' -> connect(app)
                key.char == 's' && row != null && McpRegistry.shared.signedIn(row) -> {
                    McpRegistry.shared.signOut(row.name)
                    notice = Notice("Signed out of ${row.name}. c signs in again: you can choose another account.")
                }
                key.char == 'e' -> edit()
            }
            return
        }
        val all = listed(open.name)
        val row = tools.selected(all) { it.name }
        when {
            tools.handle(key, all) { it.name } -> notice = null
            key == Key.Escape -> { server = null; notice = null }
            (key.char == ' ' || key == Key.Enter) && row != null -> change(app, open.name) { McpSetup.withState(it, row.name, McpSetup.stateOf(it, row.name).next()) }
            key.char == 'c' -> connect(app)
            // every tool the server says writes: hidden at once, or back to asking when they all are
            key.char == 'w' -> {
                val writing = all.filter { it.readOnlyHint == false || it.destructiveHint == true }.map { it.name }
                if (writing.isEmpty()) notice = Notice("The server marks no tool as writing.")
                else {
                    val hide = !open.off.containsAll(writing)
                    change(app, open.name) { s -> writing.fold(s) { acc, t -> McpSetup.withState(acc, t, if (hide) McpToolState.Off else McpToolState.Ask) } }
                    notice = Notice(if (hide) "${writing.size} writing tools hidden." else "${writing.size} writing tools ask again.")
                }
            }
        }
    }

    fun hints(): Array<String> = if (server == null) arrayOf("↑↓  move", "Space  on/off", "Enter  tools", "c  connect", "s  sign out", "a  all on/off", "e  mcp.json", "Esc  back")
    else arrayOf("↑↓  move", "Space  asks → allowed → hidden", "w  hide/show writing tools", "/  filter", "Esc  servers")
}

private fun tokens(n: Int): String = "~${UsageStats.compact(n.toLong())} tokens"

@Composable
fun McpPanel(app: AppContext, d: McpDialog) {
    LaunchedEffect(Unit) {
        while (true) {
            val servers = app.config.mcpServers
            d.statuses = withContext(Dispatchers.IO) { McpRegistry.shared.status(servers) }.associateBy { it.name }
            delay(700)
        }
    }
    val all = app.config.mcpServers
    val on = app.config.mcpEnabled
    val open = all.firstOrNull { it.name == d.server }
    val total = if (on) all.sumOf { d.cost(it) } else 0
    if (open == null) {
        ScreenHeader("MCP servers", "${if (on) "on" else "all off (a)"} · ${tokens(total)} in every request")
        VGap()
        Panel("Servers") {
            Picker(
                all, d.servers, label = { it.name }, rows = bodyRows(extra = 12),
                icon = { s -> if (on && s.enabled) "●" else "○" },
                iconColor = { s -> if (!on || !s.enabled) Palette.Muted else if (d.statuses[s.name]?.error != null) Palette.Red else McpColor },
                meta = { s ->
                    val st = d.statuses[s.name]
                    val account = if (s.oauth.clientId.isBlank()) "" else if (McpRegistry.shared.signedIn(s)) "✓ signed in · " else "signed out · "
                    (if (s.note.isBlank()) "" else "${s.note.take(60)} · ") + account + when {
                        !s.enabled -> "off"
                        st?.error != null -> "⚠ ${st.error}"
                        st?.running != true -> "not connected · c"
                        else -> "${st.listed.count { it.name !in s.off }} of ${st.listed.size} tools · ${tokens(d.cost(s))}"
                    }
                },
            )
            NoticeLine(d.notice)
        }
        val signedIn = d.servers.selected(all) { it.name }?.let { McpRegistry.shared.signedIn(it) } == true
        ActionBar(
            listOfNotNull(
                ActionItem("Space", "On / off", accent = Palette.Cta), ActionItem("Enter", "Tools"), ActionItem("c", "Connect"),
                ActionItem("s", "Sign out", accent = Palette.Orange).takeIf { signedIn },
                ActionItem("a", if (on) "All off" else "All on"), ActionItem("e", "mcp.json"), ActionItem("Esc", "Back to chat"),
            ),
            style = ActionStyle.Button,
        )
    } else {
        ScreenHeader("MCP servers › ${open.name}", "${tokens(d.cost(open))} · asks: each call waits for you · allowed: runs · hidden: costs nothing")
        VGap()
        Panel("Tools") {
            val listed = d.listed(open.name)
            if (listed.isEmpty()) Hint(if (!open.enabled) "This server is off: Esc, then Space turns it on." else "Not connected: c connects and lists its tools.")
            else Picker(
                listed, d.tools, label = { it.name }, rows = bodyRows(extra = 12),
                icon = { t -> when (McpSetup.stateOf(open, t.name)) { McpToolState.Allow -> "▶"; McpToolState.Off -> "☐"; McpToolState.Ask -> "?" } },
                iconColor = { t -> when (McpSetup.stateOf(open, t.name)) { McpToolState.Allow -> Palette.Orange; McpToolState.Off -> Palette.Muted; McpToolState.Ask -> Palette.Green } },
                meta = { t ->
                    val does = if (t.destructiveHint == true || t.readOnlyHint == false) "✎ write · " else if (t.readOnlyHint == true) "◎ read · " else ""
                    "$does${McpSetup.stateOf(open, t.name).label} · ${tokens(McpTools.tokens(open, t))}"
                },
            )
            NoticeLine(d.notice)
        }
        ActionBar(
            listOf(
                ActionItem("Space", "Asks → allowed → hidden", accent = Palette.Cta), ActionItem("w", "Hide / show writing tools"),
                ActionItem("/", "Filter"), ActionItem("c", "Connect"), ActionItem("Esc", "Servers"),
            ),
            style = ActionStyle.Button,
        )
    }
}
