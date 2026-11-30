package com.arcana.brain.app.screens

import androidx.compose.runtime.Composable
import com.arcana.brain.app.AppContext
import com.arcana.brain.app.design.*
import com.arcana.brain.core.UsageStats
import com.arcana.brain.core.eval.EvalCatalog
import com.arcana.brain.core.eval.EvalStore
import com.arcana.brain.core.mcp.McpRegistry
import com.arcana.brain.core.mcp.McpServerConfig
import com.arcana.brain.core.mcp.McpSetup
import com.arcana.brain.core.mcp.McpToolState
import com.idea.ink.theme.*
import com.idea.ink.ui.*
import com.jakewharton.mosaic.ui.Color
import com.jakewharton.mosaic.ui.Column
import com.jakewharton.mosaic.ui.Row

// Extra panels of the Settings pages for MCP servers and evals: they show what is known about the highlighted item when the window has room for it.

private fun home(path: String) = path.replace(System.getProperty("user.home"), "~")

/** A bar of [width] cells filled in proportion to [part] of [whole]. */
internal fun shareBar(part: Int, whole: Int, width: Int = 12): String {
    val filled = if (whole <= 0) 0 else Math.round(width * part.toDouble() / whole).toInt().coerceIn(if (part > 0) 1 else 0, width)
    return "█".repeat(filled) + "░".repeat(width - filled)
}

/** True when the window is tall enough for an extra panel of about [rows] rows beside what is already there. */
@Composable
internal fun roomFor(rows: Int, used: Int): Boolean = LocalContentHeight.current - used >= rows

@Composable
private fun Fact(key: String, value: String, color: Color = Palette.Text) {
    Row {
        Label(key.padEnd(14), color = Palette.Dim)
        Label(value, color = color, wrap = true)
    }
}

/** The highlighted MCP server in full: how it starts, how it is doing, what it offers and costs, what runs without asking, and where to look when it fails. */
@Composable
internal fun McpDetails(app: AppContext, server: McpServerConfig?, totalTokens: Int) {
    Panel(if (server == null) "Details" else "Details · ${server.name}") {
        if (server == null) {
            Label("Pick a server to see how it starts, what it offers and what it costs. a adds one, v shows mcp.json, e edits it in your editor.", color = Palette.Muted, wrap = true)
            return@Panel
        }
        val st = McpRegistry.shared.status(listOf(server)).single()
        Fact("Starts", if (server.remote) "over HTTP · ${server.url}" else "a program · ${server.commandLine}")
        Fact("Status", when {
            !server.enabled -> "off (not offered, not running)"
            st.error != null -> "⚠ ${st.error}"
            st.running -> "connected${if (st.info.isNotBlank()) " · ${st.info}" else ""}"
            else -> "not connected yet: press c"
        }, if (st.error != null && server.enabled) Palette.Orange else if (st.running) Palette.Green else Palette.Muted)
        if (server.headers.isNotEmpty()) Fact("Headers", server.headers.keys.joinToString(", ") + "  (values hidden)", Palette.Muted)
        if (server.env.isNotEmpty()) Fact("Environment", server.env.keys.joinToString(", ") + "  (values hidden)", Palette.Muted)
        if (st.running) {
            Fact("Offers", "${st.tools.size} of ${st.listed.size} tools · ~${UsageStats.compact(st.tokens.toLong())} tokens on every request")
            Row {
                Label("Share of MCP".padEnd(14), color = Palette.Dim)
                Label(shareBar(st.tokens, totalTokens) + "  ${if (totalTokens > 0) st.tokens * 100 / totalTokens else 0}% of all MCP tools' cost", color = Palette.Accent)
            }
        }
        if (server.allow.isNotEmpty()) Fact("Runs unasked", server.allow.joinToString(", "), Palette.Orange)
        if (server.off.isNotEmpty()) Fact("Hidden", server.off.joinToString(", "), Palette.Muted)
        if (!server.remote) McpRegistry.shared.logFileFor(server.name)?.let { Fact("Log", home(it.toString()) + "  (its own messages)", Palette.Muted) }
        if (st.listed.isNotEmpty()) {
            VGap()
            st.listed.take(6).forEach { t ->
                val state = McpSetup.stateOf(server, t.name)
                val color = when (state) { McpToolState.Allow -> Palette.Orange; McpToolState.Off -> Palette.Muted; else -> Palette.Green }
                Label("  ${when (state) { McpToolState.Allow -> "▶"; McpToolState.Off -> "☐"; else -> "?" }} ${t.name.take(34).padEnd(34)} ~${com.arcana.brain.core.mcp.McpTools.tokens(server, t).toString().padStart(4)} tokens · ${state.about}", color = color)
            }
            if (st.listed.size > 6) Label("  … and ${st.listed.size - 6} more (t lists them all)", color = Palette.Dim)
        }
    }
}

/** The one-line-per-server overview of MCP, shown under the settings rows when there is room: the total cost in context and each server's state. */
@Composable
internal fun McpOverview(app: AppContext) {
    val servers = app.config.mcpServers
    val status = McpRegistry.shared.status(servers)
    val total = status.sumOf { it.tokens }
    Panel("MCP now") {
        if (servers.isEmpty()) {
            Label("No server yet. Open MCP servers and press a: type  name command arguments…  or  name https://address.  Tools of a server cost context on every request, so only what you use should be on.", color = Palette.Muted, wrap = true)
            return@Panel
        }
        Label(if (app.config.mcpEnabled) "On: ~${UsageStats.compact(total.toLong())} tokens of tool definitions go with every request." else "MCP tools are OFF: no tool is offered and no server runs (the servers keep their settings).", color = if (app.config.mcpEnabled) Palette.Text else Palette.Orange, wrap = true)
        status.forEach { s ->
            val color = if (!s.enabled) Palette.Muted else if (s.error != null) Palette.Orange else if (s.running) Palette.Green else Palette.Dim
            Label("  ${if (!s.enabled) "☐" else "☑"} ${s.name.padEnd(14)} ${shareBar(s.tokens, total)} ${(if (s.running) "~${UsageStats.compact(s.tokens.toLong())} tokens · ${s.tools.size} tools" else if (s.error != null) "⚠ ${s.error!!.take(60)}" else if (!s.enabled) "off" else "not connected yet").take(70)}", color = color)
        }
        Label("mcp.json: ${home(app.mcpFile.toString())}", color = Palette.Dim)
    }
}

private fun when4(info: EvalCatalog.SuiteInfo) = info.last?.let { r -> "${r.passed}/${r.results.size} · ${"%.2f".format(java.util.Locale.ROOT, r.score)} · ${r.model} · ${r.at.substringBefore('T')}" } ?: "never run"

/** What a suite needs, in a few words: a model, an embedding model, the internet. */
internal fun suiteNeeds(info: EvalCatalog.SuiteInfo): String = listOfNotNull("chat model".takeIf { info.needsModel }, "embedding model".takeIf { info.needsEmbedding }, "internet".takeIf { info.needsInternet }).joinToString(", ").ifEmpty { "nothing: runs offline" }

internal fun suiteColor(info: EvalCatalog.SuiteInfo): Color {
    val last = info.last
    return when {
        info.error != null -> Palette.Orange
        last == null -> Palette.Dim
        last.passed == last.results.size -> Palette.Green
        else -> Palette.Orange
    }
}

/** The mark of a suite: not run (○), every case passed (●), some failed (◐), cannot be read (⚠). */
internal fun suiteMark(info: EvalCatalog.SuiteInfo): String {
    val last = info.last
    return if (info.error != null) "⚠" else if (last == null) "○" else if (last.passed == last.results.size) "●" else "◐"
}

/** Every suite with its last result, one row each (under the Evals settings when there is room). */
@Composable
internal fun EvalOverview(infos: List<EvalCatalog.SuiteInfo>, running: String?) {
    Panel("Eval suites") {
        if (running != null) Label("⠴ running ${running}", color = Palette.Accent)
        infos.forEach { i ->
            Label("  ${suiteMark(i)} ${i.name.padEnd(12)} ${(if (i.error != null) "cannot be read" else "${i.cases.size} cases").padEnd(15)} ${when4(i)}${if (i.builtIn) "" else "  (yours)"}", color = suiteColor(i))
        }
        Label("Open Eval suites and runs to run one (r), or type /eval in Chat. Runs are kept in the vault's .arcana/evals/runs.", color = Palette.Dim, wrap = true)
    }
}

/** One suite in full: its cases by level, what it needs, how it went last time, what failed and what changed since the run before. */
@Composable
internal fun EvalDetails(info: EvalCatalog.SuiteInfo?) {
    Panel(if (info == null) "Details" else "Details · ${info.name}") {
        if (info == null) { Label("Pick a suite.", color = Palette.Muted); return@Panel }
        if (info.error != null) { Label("⚠ ${info.error}", color = Palette.Orange, wrap = true); return@Panel }
        Fact("Cases", "${info.cases.size} (" + info.levels.entries.joinToString(", ") { "${it.value} ${it.key}" } + ") · ${info.repeats} runs with repeats")
        Fact("Needs", suiteNeeds(info))
        val last = info.last
        if (last == null) { Fact("Last run", "never: press r to run it on the chat model", Palette.Dim); return@Panel }
        Fact("Last run", "${last.passed}/${last.results.size} passed${if (last.results.size < info.cases.size) " (${last.results.size} of ${info.cases.size} cases: one level was run)" else ""} · mean ${"%.2f".format(java.util.Locale.ROOT, last.score)} · ${last.model} · ${last.at.replace('T', ' ')} · ${last.millis / 1000}s", suiteColor(info))
        info.before?.let { b -> Fact("Since before", "${b.passed}/${b.results.size} → ${last.passed}/${last.results.size}; mean ${"%.2f".format(java.util.Locale.ROOT, b.score)} → ${"%.2f".format(java.util.Locale.ROOT, last.score)}", Palette.Dim) }
        val failing = last.results.filter { !it.passed }
        if (failing.isNotEmpty()) {
            VGap()
            failing.take(5).forEach { f -> Label("  ✕ ${f.id}: ${f.detail}".take(LocalContentWidth.current - 6), color = Palette.Orange) }
            if (failing.size > 5) Label("  … and ${failing.size - 5} more (arcana --eval ${info.name} --compare shows every case)", color = Palette.Dim)
        } else Label("  every case passed", color = Palette.Green)
    }
}
