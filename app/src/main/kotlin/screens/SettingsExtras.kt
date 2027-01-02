package com.arcana.brain.app.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import com.jakewharton.mosaic.ui.TextStyle
import com.idea.ink.ui.ActionItem
import com.idea.ink.ui.AlertDialog
import com.idea.ink.ui.DialogStyle
import androidx.compose.runtime.setValue
import com.arcana.brain.app.EvalSession
import kotlinx.coroutines.delay
import com.arcana.brain.app.AppContext
import com.arcana.brain.app.design.*
import com.arcana.brain.core.UsageStats
import com.arcana.brain.core.eval.EvalCatalog
import com.arcana.brain.core.eval.EvalStore
import com.arcana.brain.core.eval.EvalSetup
import com.jakewharton.mosaic.layout.width
import com.arcana.brain.core.mcp.McpRegistry
import com.arcana.brain.core.mcp.McpServerConfig
import com.arcana.brain.core.mcp.McpSetup
import com.arcana.brain.core.mcp.McpToolState
import com.idea.ink.theme.*
import com.idea.ink.ui.*
import com.jakewharton.mosaic.ui.Color
import com.jakewharton.mosaic.ui.Column
import com.jakewharton.mosaic.ui.Box
import com.jakewharton.mosaic.modifier.Modifier
import com.jakewharton.mosaic.layout.height
import com.jakewharton.mosaic.ui.Row

// Extra panels of the Settings pages for MCP servers and evals: they show what is known about the highlighted item when the window has room for it.

private fun home(path: String) = path.replace(System.getProperty("user.home"), "~")

/** A bar of [width] cells filled in proportion to [part] of [whole]. */
internal fun shareBar(part: Int, whole: Int, width: Int = 12): String {
    val filled = if (whole <= 0) 0 else Math.round(width * part.toDouble() / whole).toInt().coerceIn(if (part > 0) 1 else 0, width)
    return "█".repeat(filled) + "░".repeat(width - filled)
}

/** A bar of [width] cells, `▰▰▰▱▱▱`: [fraction] of it filled (a started share shows at least one cell, an unfinished one never a full bar). */
internal fun cellBar(fraction: Double, width: Int = 20): String {
    val f = fraction.coerceIn(0.0, 1.0)
    val filled = Math.round(width * f).toInt().coerceIn(if (f > 0) 1 else 0, if (f < 1.0) width - 1 else width)
    return "▰".repeat(filled) + "▱".repeat(width - filled)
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

/** The colours of the progress bars: the Okabe–Ito set, chosen to stay apart for the common kinds of colour blindness (and by lightness too); the meaning is never in the colour alone, every bar has its numbers. */
/** One colour per tier wherever the two figures sit side by side (⛨ guard, ✪ headline), never a status colour, so they are told apart without reading the glyph. */
internal object TierColors {
    val guard: Color get() = Palette.Blue
    val headline: Color get() = Palette.Purple
}

internal object BarColors {
    private val start = Color(70, 130, 220)    // blue: just begun
    private val middle = Color(30, 170, 190)    // teal: under way
    private val late = Color(46, 140, 90)    // dark green: nearly there
    private val done = Color(30, 165, 100)     // deeper green: complete
    /** The colour of a filled bar by how far it is, one scale for every bar, so colour means progress and nothing else on screen. */
    fun at(fraction: Double): Color = when { fraction >= 1.0 -> done; fraction >= 0.67 -> late; fraction >= 0.34 -> middle; else -> start }
    /** A budget that is being used up (steps): quiet until four fifths are gone. */
    val spent = Color(213, 94, 0)
}

/** A bar and the words after it: the filled cells in the progress colour, the empty ones dim, the words neutral. */
@Composable
internal fun BarText(bar: String, fill: Color, text: String = "", textColor: Color = Palette.Text) {
    val on = bar.count { it == '▰' }
    Row { Label(bar.take(on), color = fill); Label(bar.drop(on), color = Palette.Dim); if (text.isNotEmpty()) Label(text, color = textColor) }
}

/** One case of the run under way as a line: its mark, id and (when it has run) score, repeats, time and why it failed; [indent] nests it under its run in the tree. */
@Composable
private fun CaseLine(session: EvalSession, i: Int, indent: String) {
    val c = session.cases[i]
    val now = if (session.judgingNow != null) c.id == session.current?.id else if (session.parallel > 1) c.id in session.inFlight else i == session.caseIndex
    // a case that could not run is asked once more at the end of the run: while it is, it is the case under way (▶ and its live bars), not its first try's ⚠
    val retrying = session.running && now && session.judgingNow == null && session.results.firstOrNull { it.id == c.id }?.error == true
    val r = if (retrying) null else session.results.firstOrNull { it.id == c.id }
    // more attempts for a saved run: the case's own progress in new attempts (the saved result is only replaced when all are done)
    val more = session.topUp != null && session.running
    val need = if (more) session.topUpNeed(c) else 0
    val got = if (more) session.topUpNew[c.id] ?: 0 else 0
    if (more) {
        val (mk, col) = when { need == 0 -> "✓" to Palette.Dim; got >= need -> "✓" to Palette.Green; now -> "▶" to Palette.Cta; else -> "○" to Palette.Dim }
        val txt = if (need == 0) "  has its ${session.topUpTarget} attempts already" else "  $got of $need new attempts done" + (if (now) " · asking attempt ${session.runNo} of ${session.runsOfCase}" else "")
        if (now && session.parallel <= 1 && session.judgingNow == null) LiveBars(session, c, "$indent$mk ${c.id}", col, got to need)
        else NameAndNote("$indent$mk ${c.id}", txt, col, if (got >= need && need > 0 || need == 0) Palette.Dim else col)
        return
    }
    val (mark, color) = when { r == null && session.running && now -> "▶" to Palette.Cta; r == null && c.id in session.awaitingJudge -> "◐" to Palette.Muted; r == null -> "○" to Palette.Dim; r.error -> "⚠" to Palette.Warn; r.skipped -> "↷" to Palette.Dim; r.passed -> "✓" to Palette.Green; else -> "✕" to Palette.Orange }
    // a finished case: what it cost in steps and calls (read from its detail), so a pass says how it went without opening it
    val spent = r?.takeIf { it.passed && !it.skipped }?.let { x -> Regex("(\\d+) steps?, (\\d+) calls?").find(x.detail)?.let { (it.groupValues[1].toInt().let { n -> "  $n step${if (n == 1) "" else "s"}" } + if (it.groupValues[2] == "0") " · answered directly, no tools used" else " · ${it.groupValues[2]} call${if (it.groupValues[2] == "1") "" else "s"}") } }.orEmpty()
    val tail = if (r == null) (if (c.id in session.awaitingJudge && !(session.running && now)) "  asked · the judge grades it at the end" else "") else "  ${"%.2f".format(java.util.Locale.ROOT, r.score)}${if (r.runs > 1) "  ${r.passes}/${r.runs} runs" else ""}$spent  ${clock(r.millis)}" + if (r.error) "  ${r.detail}" else if (!r.passed && !r.skipped) "  ${r.detail}" else ""
    val head = "$indent$mark ${c.id}$tail" + (if (retrying) "  · asked once more (it could not run the first time)" else "") + (if (c.level == com.arcana.brain.core.eval.EvalLevel.RETRIEVAL && r != null) "  · search only, no model" else if (c.level == com.arcana.brain.core.eval.EvalLevel.RETRIEVAL && i == session.caseIndex) "  · search only" else "")
    val live = r == null && session.running && now && session.parallel <= 1 && session.judgingNow == null && c.level != com.arcana.brain.core.eval.EvalLevel.RETRIEVAL
    if (!live) { NameAndNote("$indent$mark ${c.id}", head.removePrefix("$indent$mark ${c.id}"), color, if (r != null && r.passed) Palette.Dim else color); return }
    LiveBars(session, c, head, color)
}

/** A case line: the name in the colour of its state, the short summary after it quieter, so the colour marks the case and not every word. */
@Composable
private fun NameAndNote(name: String, note: String, nameColor: Color, noteColor: Color) {
    val room = LocalContentWidth.current - 6
    Row { Label(name.take(room), color = nameColor); if (note.isNotEmpty() && name.length < room) Label(note.take(room - name.length), color = noteColor) }
}

/** The case being asked: its attempts, steps and calls as small bars (the "at most" and "at least" in words), the last of them dropped first when the line is too long. */
@Composable
private fun LiveBars(session: EvalSession, c: com.arcana.brain.core.eval.EvalCase, head: String, color: Color, newAttempts: Pair<Int, Int>? = null) {
    val room = LocalContentWidth.current - 6
    val shown = head.padEnd(32)
    data class Part(val text: String, val bar: String, val rest: String, val color: Color)
    val parts = ArrayList<Part>()
    newAttempts?.let { (got, need) -> parts += Part("new ", cellBar(got.toDouble() / need.coerceAtLeast(1), need.coerceIn(1, 10)), " $got/$need", BarColors.at(got.toDouble() / need.coerceAtLeast(1))) }
    if (session.runsOfCase > 1) parts += Part("att ", cellBar(session.runNo.toDouble() / session.runsOfCase, session.runsOfCase.coerceAtMost(10)), " ${session.runNo}/${session.runsOfCase}" + (newAttempts?.let { (_, need) -> (session.runsOfCase - need).takeIf { it > 0 }?.let { " ($it kept)" } }.orEmpty()), BarColors.at(session.runNo.toDouble() / session.runsOfCase))
    val maxSteps = c.expect.maxRounds.coerceAtLeast(1)
    parts += Part("step ", cellBar(session.round.toDouble() / maxSteps, maxSteps.coerceAtMost(10)), " ${session.round} (max $maxSteps)", if (session.round * 5 >= maxSteps * 4) BarColors.spent else Palette.Muted)
    if (c.minCalls > 0) parts += Part("calls ", cellBar(session.callsNow.toDouble() / c.minCalls, c.minCalls.coerceAtMost(10)), " ${session.callsNow} (needs ${c.minCalls})", BarColors.at(session.callsNow.toDouble() / c.minCalls))
    fun width(l: List<Part>) = shown.length + l.sumOf { it.text.length + it.bar.length + it.rest.length + 2 }
    var use = parts.toList()
    if (width(use) > room) use = use.filter { it.text != "calls " }   // the calls bar goes first
    if (width(use) > room) use = use.filter { it.text != "att " }     // then the attempts
    if (width(use) > room) use = use.filter { it.text != "step " }    // then the steps, the new attempts stay last
    Row {
        Label(shown, color = color)
        use.forEach { pt -> Label(pt.text, color = Palette.Dim); BarText(pt.bar, pt.color, pt.rest + "  ", Palette.Muted) }
    }
}

/** The totals of a sequence so far: passed, failed, pass rate over every run (the one under way counts live). */
private const val RUN_USES_WIDTH = 28

/** What the run under way was set up with, as label/value rows: the model, the reasoning effort and the sampling (the context only when it was set). */
private fun runUses(session: EvalSession): List<Pair<String, String>> = buildList {
    add("model" to session.model)
    EvalSetup.reasoning(session.setup).ifEmpty { null }?.let { add("effort" to it) }
    // the real numbers, not only a label: chosen values as they were sent, or the model's own from its Modelfile (one short line each; a model that sets none runs on Ollama's general values)
    val chosen = EvalSetup.samplingTag(session.setup)
    val known = ModelDefaults.sampling[session.model.substringBefore(" · ")]   // null = the model's profile was not read yet
    val own = known.orEmpty()
    // a model that sets none runs on Ollama's own defaults: those are the real numbers then
    val shownOwn = if (known != null && own.isEmpty()) com.arcana.brain.core.Sampling.OLLAMA_DEFAULTS else own
    val numbers = chosen?.split(' ') ?: com.arcana.brain.core.Sampling.params.mapNotNull { p -> shownOwn[p.key]?.let { v -> p.short + v } }
    fun fold(items: List<String>) = items.fold(listOf<String>()) { lines, t -> if (lines.isNotEmpty() && lines.last().length + 1 + t.length <= 17) lines.dropLast(1) + (lines.last() + " " + t) else lines + t }
    add("sampling" to (if (chosen != null) "chosen" else if (known != null && own.isEmpty()) "Ollama's default" else "model's own"))
    fold(numbers).forEach { add("" to it) }
    if (chosen == null && known == null) add("" to "(not read yet)")
    // the values that were not chosen are still in force: the model's own (its Modelfile) or Ollama's, so they are shown too, not only the one that was changed
    if (chosen != null) {
        val set = chosen.split(' ').map { t -> t.takeWhile { !it.isDigit() && it != '-' && it != '.' } }.toSet()
        val rest = com.arcana.brain.core.Sampling.params.filter { it.short !in set }.mapNotNull { p -> shownOwn[p.key]?.let { v -> p.short + v } }
        if (known == null) add("rest" to "(not read yet)")
        else if (rest.isNotEmpty()) { add("rest" to if (own.isEmpty()) "Ollama's default" else "model's own"); fold(rest).forEach { add("" to it) } }
    }
    session.setup.split(" · ").firstOrNull { it.startsWith("context ") }?.removePrefix("context ")?.takeIf { it != "model default" }?.let { c -> add("context" to (c.removeSuffix(" tokens").toIntOrNull()?.let { n -> "${n / 1024}k" } ?: c)) }
}

@Composable
private fun SequenceTotals(session: EvalSession) {
    val plan = session.stepPlan
    val at = session.finished.size
    val rows = plan.indices.map { i -> if (i < at) session.finished[i] else if (i == at) session.tally(plan[at].label) else plan[i] }
    val passed = rows.sumOf { it.passed }; val failed = rows.sumOf { it.failed }
    VGap()
    Row {
        Label("Passed so far ", color = Palette.Dim); Label("$passed", color = Palette.Green)
        Label("  failed ", color = Palette.Dim); Label("$failed", color = if (failed > 0) Palette.Orange else Palette.Dim)
        val judged = passed + failed
        if (judged > 0) Label("  pass rate ${100 * passed / judged}%", color = Palette.Muted)
    }
}

/**
 * A run of a sequence as one tree row: the suite first (it is what tells the runs apart, since a sequence mostly runs one model), then the model and its reasoning.
 * A label is `model · reasoning › suite`; with no suite (search only has one) it is shown as it is. A row that is too long loses the end of the model, never the suite.
 */
internal fun treeLabel(label: String, suiteW: Int): String {
    val suite = label.substringAfter(" › ", "")
    if (suite.isEmpty()) return label
    return suite.take(suiteW).padEnd(suiteW) + "  " + label.substringBefore(" › ")
}

/**
 * A real tree of a sequence: every run is a node with a bar (green passed, orange failed, grey to come) and its counts; the run under way is open and lists its own cases, a finished run
 * names the cases that failed, a waiting one says how many cases it will ask. A window of [budget] lines follows the run under way when the tree does not fit.
 */
@Composable
private fun RunTree(session: EvalSession, budget: Int) {
    val plan = session.stepPlan
    val at = session.finished.size
    // the name takes what it needs (a model with its reasoning is long: `qwen4:35b-a3b-iq3_xxs · default (model decides)`), the bar takes what is left, and the counts keep a fixed share
    val avail = LocalContentWidth.current - 6
    val countsW = 34
    val suiteW = plan.maxOf { it.label.substringAfter(" › ", "").length }.coerceAtMost(18)
    val labelW = plan.maxOf { treeLabel(it.label, suiteW).length }.coerceIn(10, (avail - 5 - 1 - 14 - 2 - countsW).coerceAtLeast(20))
    val cells = (avail - 5 - labelW - 1 - 2 - countsW).coerceIn(14, 30)
    val caseRows = session.cases.size.coerceAtMost((budget / 2).coerceAtLeast(3))
    val firstCase = if (session.cases.size > caseRows) (session.caseIndex - caseRows / 2).coerceIn(0, session.cases.size - caseRows) else 0
    val items = ArrayList<@Composable () -> Unit>()
    var openAt = 0
    plan.indices.forEach { i ->
        val r = if (i < at) session.finished[i] else if (i == at) session.tally(plan[at].label) else plan[i]
        val g = if (r.total > 0) Math.round(cells * r.passed.toDouble() / r.total).toInt().coerceIn(if (r.passed > 0) 1 else 0, cells) else 0
        val f = if (r.total > 0) Math.round(cells * r.failed.toDouble() / r.total).toInt().coerceIn(if (r.failed > 0) 1.coerceAtMost(cells - g) else 0, cells - g) else 0
        // the cases that could not run or were skipped: a quiet hatched part of the bar, so the bar never looks unfinished without saying why
        val gone = r.notRun.size + r.skippedIds.size
        val n = if (r.total > 0 && i <= at) Math.round(cells * gone.toDouble() / r.total).toInt().coerceIn(if (gone > 0) 1.coerceAtMost(cells - g - f) else 0, cells - g - f) else 0
        val mark = if (i < at) "▸" else if (i == at) "▾" else "▸"
        val state = if (i < at) (if (r.failed > 0) "✕" else "✓") else if (i == at) "▶" else "○"
        if (i == at) openAt = items.size
        items += {
            Row {
                Label("$mark $state ${treeLabel(r.label, suiteW).let { t -> if (t.length > labelW) t.take(labelW - 1) + "…" else t.padEnd(labelW) }} ", color = if (i == at) Palette.Cta else if (i < at) Palette.Text else Palette.Dim)
                Label("█".repeat(g), color = Palette.Green)
                Label("█".repeat(f), color = Palette.Orange)
                Label("▒".repeat(n), color = Palette.Muted)
                Label("░".repeat(cells - g - f - n), color = Palette.Dim)
                Label("  " + if (i > at) "waiting · ${r.total} cases" else "${r.passed} passed" + (if (r.failed > 0) " · ${r.failed} failed" else "") +
                    (if (r.notRun.isNotEmpty()) " · ${r.notRun.size} could not run" else "") + (if (r.skippedIds.isNotEmpty()) " · ${r.skippedIds.size} skipped" else "") + " of ${r.total}",
                    color = if (r.failed > 0) Palette.Orange else if (r.notRun.isNotEmpty()) Palette.Warn else Palette.Muted)
            }
        }
        if (i < at && r.failedIds.isNotEmpty()) items += { Label("      ✕ failed: ${r.failedIds.joinToString(", ")}".take(LocalContentWidth.current - 6), color = Palette.Orange) }
        // not the model's fault and not counted, but the score is then over fewer cases than the other models': say which and why
        if (i < at) r.notRun.forEach { (id, why) -> items += { Label("      ⚠ could not run, not counted: $id: ${why.replace("twice: ", "asked twice: ")}".take(LocalContentWidth.current - 6), color = Palette.Warn) } }
        if (i < at && r.skippedIds.isNotEmpty()) items += { Label("      ↷ skipped: ${r.skippedIds.joinToString(", ")}".take(LocalContentWidth.current - 6), color = Palette.Muted) }
        if (i == at) {
            if (firstCase > 0) items += { Label("      … ${firstCase} earlier cases", color = Palette.Dim) }
            (firstCase until firstCase + caseRows).forEach { ci -> items += { CaseLine(session, ci, "      ") } }
            if (session.cases.size > firstCase + caseRows) items += { Label("      … ${session.cases.size - firstCase - caseRows} more cases", color = Palette.Dim) }
        }
    }
    val start = if (items.size > budget) (openAt - budget / 4).coerceIn(0, items.size - budget) else 0
    if (start > 0) Label("  … ${start} lines above (the window follows the run under way)", color = Palette.Dim)
    items.drop(start).take(budget).forEach { it() }
    if (start + budget < items.size) Label("  … ${items.size - start - budget} lines below", color = Palette.Dim)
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
        if (server.about.isNotBlank()) Fact("About", server.about)
        if (server.tags.isNotEmpty()) Fact("Tags", server.tags.joinToString(" ") { "#$it" }, Palette.Accent)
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

private fun when4(info: EvalCatalog.SuiteInfo) = info.last?.let { r -> "${r.tally()} · ${"%.2f".format(java.util.Locale.ROOT, r.score)} · ${runVariant(r)} · ${r.at.substringBefore('T')}" } ?: "never run"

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
internal fun EvalOverview(infos: List<EvalCatalog.SuiteInfo>) {
    Panel("Eval suites") {
        infos.forEach { i ->
            Label("  ${suiteMark(i)} ${i.name.padEnd(12)} ${(if (i.error != null) "cannot be read" else "${i.cases.size} cases").padEnd(15)} ${when4(i)}${if (i.builtIn) "" else "  (yours)"}", color = suiteColor(i))
        }
        Label("Open Eval suites and runs to see every case and its exact prompt, and to start a run yourself (nothing runs by itself). Runs are kept in the vault's .arcana/evals/runs.", color = Palette.Dim, wrap = true)
    }
}

/** One case in full: the exact prompt, the vault it runs in, what it checks in plain words, and how it went in the last run of its suite. */
@Composable
internal fun EvalCaseDetails(case: com.arcana.brain.core.eval.EvalCase?, last: com.arcana.brain.core.eval.CaseResult?) {
    Panel(if (case == null) "Case" else "Case · ${case.id}") {
        if (case == null) { Label("Pick a case.", color = Palette.Muted); return@Panel }
        Fact("Kind", com.arcana.brain.core.eval.EvalExplain.kind(case), Palette.Muted)
        Label("Prompt", color = Palette.Dim)
        Label("  ${case.prompt}", color = Palette.Text, wrap = true)
        Fact("Vault", com.arcana.brain.core.eval.EvalExplain.vault(case), Palette.Muted)
        VGap()
        Label("It passes when:", color = Palette.Dim)
        com.arcana.brain.core.eval.EvalExplain.expectations(case).forEach { Label("  • $it", color = Palette.Text, wrap = true) }
        VGap()
        if (last == null) Label("Last result: not run yet (r prepares this case alone; a single case is not saved as a run)", color = Palette.Dim, wrap = true)
        else Label("Last result: ${if (last.passed) "✓ passed" else "✕ failed"} · ${"%.2f".format(java.util.Locale.ROOT, last.score)}${if (last.runs > 1) " · ${last.passes}/${last.runs} runs" else ""} · ${last.detail}", color = if (last.passed) Palette.Green else Palette.Orange, wrap = true)
        if (case.level != com.arcana.brain.core.eval.EvalLevel.RETRIEVAL) Label("The prompt goes to the model as the user's message, with Arcana's usual tool prompt and the tools of that vault.", color = Palette.Dim, wrap = true)
    }
}

/** One suite in full: its cases by level, what it needs, how it went last time, what failed and what changed since the run before. */
@Composable
internal fun EvalDetails(info: EvalCatalog.SuiteInfo?, onRunPage: Boolean = false, modifier: Modifier = Modifier, rows: Int? = null) {
    Panel(if (info == null) "Details" else "Details · ${info.name}", modifier) {
        if (info == null) { Label("Pick a suite.", color = Palette.Muted); return@Panel }
        if (info.error != null) { Label("⚠ ${info.error}", color = Palette.Orange, wrap = true); return@Panel }
        Fact("Cases", "${info.cases.size} (" + info.levels.entries.joinToString(", ") { "${it.value} ${it.key}" } + ") · ${info.repeats} runs with repeats")
        Fact("Needs", suiteNeeds(info))
        // [rows] = the room inside the panel when it has a height of its own: every case is listed when they fit, else as many as fit (at least 3) and the "…" line
        val lastRun = info.last
        val failedNow = lastRun?.results?.filter { !it.passed }.orEmpty()
        val below = (if (lastRun == null) 1 else 2) + (if (info.before != null) 1 else 0) + (if (failedNow.isNotEmpty()) 2 + minOf(failedNow.size, 5) + (if (failedNow.size > 5) 1 else 0) else 1)
        val room = rows?.let { it - 2 - below }
        val shown = if (room == null) 3 else if (room >= info.cases.size) info.cases.size else (room - 1).coerceAtLeast(3)
        info.cases.take(shown).forEach { c -> Label("  • ${com.arcana.brain.core.eval.EvalExplain.title(c, LocalContentWidth.current - 10 - c.id.length)}".take(LocalContentWidth.current - 6), color = Palette.Muted) }
        if (info.cases.size > shown) Label(if (onRunPage) "  … → opens the suite: every case with its exact prompt and what it checks" else "  … Enter shows every case with its exact prompt and what it checks", color = Palette.Dim)
        val last = info.last
        if (last == null) { Fact("Last run", if (onRunPage) "never: Enter gets a run ready on the chat model (it starts only when you press Enter again)" else "never: r sets up a run on the Evals screen (the models and reasoning; it starts only when you press Enter)", Palette.Dim); return@Panel }
        Fact("Last run", "${last.tally()} of ${last.results.size}${if (last.results.size < info.cases.size) " (${last.results.size} of ${info.cases.size} cases: one level was run)" else ""} · mean ${"%.2f".format(java.util.Locale.ROOT, last.score)} · ${runVariant(last)} · ${last.at.replace('T', ' ')} · ${last.millis / 1000}s", suiteColor(info))
        info.before?.let { b -> Fact("Since before", "${b.passed} → ${last.passed} passed of ${b.results.size} → ${last.results.size}; mean ${"%.2f".format(java.util.Locale.ROOT, b.score)} → ${"%.2f".format(java.util.Locale.ROOT, last.score)}", Palette.Dim) }
        val failing = last.results.filter { !it.passed }
        if (failing.isNotEmpty()) {
            VGap()
            failing.take(5).forEach { f -> Label("  ✕ ${f.id}: ${f.detail}".take(LocalContentWidth.current - 6), color = Palette.Orange) }
            if (failing.size > 5) Label("  … and ${failing.size - 5} more (arcana --eval ${info.name} --compare shows every case)", color = Palette.Dim)
        } else Label("  every case passed", color = Palette.Green)
    }
}

private fun clock(millis: Long): String = TraceClock.format(millis)

private object TraceClock {
    fun format(millis: Long): String { val s = millis / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }
}

/**
 * An eval run in the foreground: ready (what will be asked, of which model, and nothing started), running (progress, the case being asked, what the model and the tools are doing step by
 * step, the results so far; the keys to pause, skip, stop or cancel are in the hints), and finished (what happened, and the choice to save or discard). Closing the page cancels it.
 */
@Composable
internal fun EvalRunView(session: EvalSession, crumb: String = "Settings › Eval suites") {
    // the time now, updated once a second while the run goes; only the parts that read it (the header, the progress, the case under way) are redrawn by it, not the whole view
    val now = remember { mutableLongStateOf(System.currentTimeMillis()) }
    // the clocks show whole seconds, so the time moves once a second, on the second: no redraw that would show the same text
    LaunchedEffect(session.phase) { while (session.running) { delay(1000 - System.currentTimeMillis() % 1000); now.longValue = System.currentTimeMillis() } }
    val name = session.suite.name + (if (session.suite.cases.size == 1 && session.cases.size == 1) " › ${session.cases.first().id}" else "")
    val phase = session.phase
    val whole = session.stepPlan
    // with a sequence: how long the whole of it has gone, from its start to now (or to the end of this run), next to this run's own time
    fun total(to: Long): String = session.sequenceStartedAt?.takeIf { whole.isNotEmpty() }?.let { " · ${clock((to - it).coerceAtLeast(0))} since the batch started" } ?: ""
    @Composable fun header() {
    // the model and its reasoning beside the suite: two runs of one model at different levels must never look the same
    ScreenHeader((if (whole.isEmpty()) "$crumb › $name" else "$crumb › the whole batch (${whole.size} runs, ${session.casesAll} cases) › step ${session.finished.size + 1}: $name") + " · ${session.runLabel}", when (phase) {
        EvalSession.Phase.Ready -> "Ready: nothing has started. Enter starts it, Esc goes back."
        EvalSession.Phase.Running -> (session.judgingNow?.let { "⚖ the judge grades the answers · $it" } ?: "⠴ running · case ${session.caseIndex + 1} of ${session.cases.size}") + " · ${clock(now.longValue - session.startedAt)}" + (if (whole.isEmpty()) "" else " this run") + total(now.longValue)
        EvalSession.Phase.Paused -> "‖ PAUSED at the next step · case ${session.caseIndex + 1} of ${session.cases.size} · p resumes" + total(System.currentTimeMillis())
        EvalSession.Phase.Done -> (session.stoppedEarly?.let { "STOPPED EARLY: $it. " } ?: "") + "Finished in ${clock(session.finishedAt - session.startedAt)}${total(session.finishedAt)}: ${session.results.count { it.passed }} of ${session.results.size} cases passed" + (if (session.autoNext) " · saving, the next run starts in a moment" else if (session.save) " · NOT SAVED: Enter saves" else "") + session.results.count { it.skipped }.let { if (it > 0) " ($it skipped by you)" else "" }
        EvalSession.Phase.Cancelled -> "Cancelled after ${clock(session.finishedAt - session.startedAt)}: not saved" + session.results.count { !it.error }.let { n -> if (n > 0 && session.journalFile != null) "; the $n finished cases are kept: in Evals press u to continue it or U to save it as it is" else "" }
        EvalSession.Phase.Failed -> "The run failed: ${session.error}"
    })
    }
    header()
    VGap()
    // a question or a notice that needs an answer stands at the top as a dialog with its buttons, never as a hint at the bottom
    if (session.confirmCancel) AlertDialog("Cancel this run?", listOf(ActionItem("y", "Cancel the run", accent = Palette.Orange), ActionItem("any other key", "Keep going")), style = DialogStyle.Warning, message = "The model request is interrupted and the run is not saved. Cases that already finished stay kept where the run keeps a journal: in Evals press u to continue it later.")
    if (session.confirmDiscard) AlertDialog("Throw this finished run away for good?", listOf(ActionItem("y", "Throw it away"), ActionItem("any other key", "Keep it")), style = DialogStyle.Danger, message = "It is not saved, and running it again takes as long.")
    if (phase == EvalSession.Phase.Cancelled) AlertDialog("The run was cancelled", listOf(ActionItem("Esc", "Back")), style = DialogStyle.Info, message = "It is not saved." + session.results.count { !it.error }.let { n -> if (n > 0 && session.journalFile != null) " The $n finished case${if (n == 1) "" else "s"} are kept: in Evals press u to continue the run or U to save it as it is." else "" })
    if (phase == EvalSession.Phase.Failed) AlertDialog("The run failed", listOf(ActionItem("Esc", "Back")), style = DialogStyle.Danger, message = dialogRows(listOf(session.error ?: ""), 8).joinToString("\n"))
    if (session.autoNext) Panel("Next: ${session.upNext.first()}") {
        Label("This run is saved by itself and the next one starts in about 2 seconds.", color = Palette.Dim, wrap = true)
    }
    else if (phase == EvalSession.Phase.Done && session.save) AlertDialog(
        if (session.stoppedEarly != null) "STOPPED EARLY · NOT SAVED: you decide" else "NOT SAVED: press Enter to save this run",
        listOfNotNull(
            ActionItem("Enter", "Save this run in the vault"),
            ActionItem("d", "Throw it away (asks first)"),
            if (crumb == "Evals" && session.upNext.isNotEmpty()) ActionItem("n", "NEXT run (saves what finished first)", accent = Palette.Orange) else null,
        ),
        style = DialogStyle.Warning,
        message =
            (if (session.stoppedEarly != null) "This run stopped early (${session.stoppedEarly}), so it is not saved by itself and the rest of the batch (${session.upNext.size} run${if (session.upNext.size == 1) "" else "s"}) waits: Enter saves what finished (${session.results.count { !it.skipped && !it.error }} case${if (session.results.count { !it.skipped && !it.error } == 1) "" else "s"} counted) and waits, n saves it and starts the next run, d throws it away. " +
                (if (session.results.any { it.detail.contains("requires", true) && it.detail.contains("GiB") || it.detail.contains("HTTP 500") }) "The cases could not run because Ollama had no room for the model: unload other models (ollama ps, then ollama stop <model>) or pick a smaller one, then run it again. " else "")
            else if (session.sequenceAuto && session.upNext.isNotEmpty()) "This batch saves each run by itself after 2 seconds and starts the next one. " else "") +
                (if (crumb == "Evals") "Until it is saved the result exists only in memory: leaving this screen keeps it waiting (the Evals tab shows ● NOT SAVED in red), but closing Arcana loses it (Ctrl+C warns first)." else "Until it is saved the result exists only in memory: Esc asks to throw it away, and closing Arcana loses it (Ctrl+C warns first).")
    )
    if (phase == EvalSession.Phase.Ready) {
        if (whole.isNotEmpty()) Panel("The whole batch · ${whole.size} runs · ${session.casesAll} cases · one after another") {
            val room = (LocalContentHeight.current - 30).coerceIn(3, 16)
            val at = session.finished.size
            val first = if (whole.size > room) (at - room / 2).coerceIn(0, whole.size - room) else 0
            whole.drop(first).take(room).forEachIndexed { k, st ->
                val i = first + k
                Label("  ${if (i < at) "✓" else if (i == at) "▶" else "○"} ${i + 1}. ${st.label}  ·  ${st.total} cases", color = if (i == at) Palette.Cta else if (i < at) Palette.Green else Palette.Muted)
            }
            if (whole.size > room) Label("  … ${whole.size - room} more runs", color = Palette.Dim)
            Label("Only the first run is shown below; the others start by themselves once the one before is saved (c cancels the whole batch).", color = Palette.Dim, wrap = true)
        }
        Panel(if (whole.isEmpty()) "Ready to run" else "Run ${session.finished.size + 1} of ${whole.size} · ready") {
            session.sequence?.let { Fact("Batch", it, Palette.Cta) }
            Fact("Suite", name + (if (session.save) "" else "  (a part of a suite: the result is not saved as a run)"))
            if (session.resume.isNotEmpty()) Fact("Continues", "an unfinished run: ${session.resume.size} case${if (session.resume.size == 1) "" else "s"} finished before ${if (session.resume.size == 1) "is" else "are"} kept, the other ${session.cases.size - session.resume.size} are asked now", Palette.Cta)
            Fact("Asks", "${session.cases.size} case${if (session.cases.size == 1) "" else "s"}, ${session.runCount} run${if (session.runCount == 1) "" else "s"} in all (a case with repeats is asked several times)")
            if (session.needsModel) {
                Fact("Chat model", "${session.runLabel}: every run is 2 to 8 requests to it, and a small model takes seconds for each" + if (session.modelChosen) "  (chosen for this run)" else "")
                Fact("Setup", session.setup, Palette.Muted)
                if (session.cases.any { it.level == com.arcana.brain.core.eval.EvalLevel.ANSWER }) Fact("Judge", session.judgeLabel + "  (" + session.judgeNote.first + ")", if (session.judgeNote.second) Palette.Orange else Palette.Text)
            } else Fact("Chat model", "not used: these cases only search", Palette.Muted)
            if (session.upNext.isNotEmpty()) Fact("Then", session.upNext.take(3).joinToString(", ") + (if (session.upNext.size > 3) " … and ${session.upNext.size - 3} more" else "") + if (session.sequenceAuto) ": each starts by itself once the one before is saved (c cancels the whole batch)" else ": each starts only when you press Enter", Palette.Muted)
            if (session.cases.any { it.level == com.arcana.brain.core.eval.EvalLevel.RETRIEVAL && it.mode != "keywords" }) Fact("Embedding", session.embeddingModel.ifEmpty { "none set: meaning cases will fail with a message (Settings → Search)" })
            Fact("Your notes", "never touched: every case runs in its own temporary vault", Palette.Muted)
            session.lastRunNote?.let { Fact("Last time", it, Palette.Muted) }
            VGap()
            Label("Nothing has started. Enter starts the run; you will see every step and can pause it, skip a case, stop after the case, or cancel. " + (if (crumb == "Evals") "You can visit other screens while it runs; the Evals tab shows its progress." else "Leaving this page cancels it."), color = Palette.Text, wrap = true)
        }
        Panel(if (whole.isEmpty()) "What will be asked" else "What run ${session.finished.size + 1} will ask") {
            val askRows = (LocalContentHeight.current - 22 - (if (whole.isEmpty()) 0 else whole.size.coerceAtMost((LocalContentHeight.current - 30).coerceIn(3, 16)) + 4)).coerceIn(3, 40)
            session.cases.take(askRows).forEachIndexed { i, c -> Label("${(i + 1).toString().padStart(2)}. ${c.id}  ${c.prompt.replace(Regex("\\s+"), " ")}".take(LocalContentWidth.current - 6), color = Palette.Muted) }
            if (session.cases.size > askRows) Label("    … and ${session.cases.size - askRows} more", color = Palette.Dim)
        }
        return
    }
    val carried = session.carried   // a rerun carries cases over: they are not asked, so they are not progress
    val done = (session.doneHere - carried).coerceAtLeast(0)
    val asked = session.cases.size - carried
    // the three parts of a run that is under way; wide windows put the log beside the rest, narrow ones stack them
    fun etaText(t: Long): String? = if (session.topUpTotal > 0) session.topUpRemainingMillis(t)?.let { "Time left: about ${clock(it)} for the ${session.topUpTotal - session.topUpDone} attempt${if (session.topUpTotal - session.topUpDone == 1) "" else "s"} to go, from how long this run took per attempt" } else session.remainingMillis(t)?.let { left ->
        val (next, unknown) = if (session.upNext.isEmpty()) 0L to 0 else session.upNextEstimate
        "Time left: about ${clock(left)} for this suite" + (if (session.upNext.isNotEmpty()) " · about ${clock(left + next)} for the whole batch" + (if (unknown > 0) " (+ $unknown run${if (unknown == 1) "" else "s"} never run before)" else "") else "") + ", from the last run of this model at this reasoning"
    }
    // the rows the progress bars need (the panel height), and the model panel's: the taller of the two sets both, so the blocks end on the same line
    fun barRows() = (if (session.sequence != null) 1 else 0) + (if (session.topUpTotal > 0) 1 else 3) + (if (session.stepPlan.isNotEmpty()) 2 else 0) + (if (session.running && session.topUpTotal == 0 && session.lastRunNote != null) 2 else 0) + (if (session.running && session.hasEstimate) (if (session.upNext.isNotEmpty()) 3 else 2) else 0)
    @Composable fun progressPart(h: Int? = null, askH: Int? = null) {
        val uses = runUses(session)
        // two blocks side by side: the progress, and the model with what changes a score (effort, sampling numbers, context); a narrow window gets the settings as one line instead
        val beside = LocalContentWidth.current >= 70
        val blockH = if (beside) h ?: (2 + maxOf(barRows(), uses.size)) else h
        @Composable fun bars() {
            val paused = phase == EvalSession.Phase.Paused
            val tail = (if (session.stopRequested && session.running) "  · will stop after this case" else "") + (if (paused) "  · PAUSED" else "")
            // one line per level, always the same three (a run on its own is its own model and batch): suite, model, whole batch; each bar is 20 cells, the name of what it counts at the right
            @Composable fun line(label: String, fraction: Double, text: String) = Row {
                Label(label.padEnd(13), color = Palette.Dim); BarText(cellBar(fraction), if (paused) Palette.Orange else BarColors.at(fraction), "  $text", if (paused) Palette.Orange else Palette.Text)
            }
            if (session.topUpTotal > 0) {
                line("this case", session.topUpDone.toDouble() / session.topUpTotal, "${session.topUpDone} of ${session.topUpTotal} attempts (${session.cases.size} case${if (session.cases.size == 1) "" else "s"})$tail")
            } else {
                val runFrac = if (asked <= 0) 0.0 else done.toDouble() / asked
                line("this suite", runFrac, "$done of $asked cases" + (if (carried > 0) " ($carried carried over)" else "") + (session.stepPlan.takeIf { it.isNotEmpty() }?.let { "  " + session.finished.size.let { n -> session.stepPlan.getOrNull(n)?.label?.substringAfter("› ", "") ?: "" } } ?: "") + tail)
                val modelFrac = (session.modelSuiteAt + runFrac) / session.modelSuites
                line("this model", modelFrac, "${session.modelSuiteAt + (if (done >= asked && asked > 0) 1 else 0)} of ${session.modelSuites} suites  ${session.modelName}")
                val all = (if (session.casesAll > 0) session.casesBefore else 0) + done
                val whole = if (session.casesAll > 0) session.casesAll else asked
                line("whole batch", if (whole == 0) 0.0 else all.toDouble() / whole, "$all of $whole cases  ${if (whole == 0) 0 else 100 * all / whole}%")
            }
            if (session.stepPlan.isNotEmpty()) SequenceTotals(session)
        }
        @Composable fun progressBody() {
            session.sequence?.let { Label("Batch: $it" + (if (session.upNext.isNotEmpty()) " · then ${session.upNext.first()}" else " · the last one"), color = Palette.Cta) }
            bars()
            if (session.running) etaText(now.longValue)?.let { Label(it, color = Palette.Cta, wrap = true) }
            if (session.running && session.topUpTotal == 0) session.lastRunNote?.let { Label("For comparison: $it.", color = Palette.Dim, wrap = true) }
        }
        if (beside) {
            val total = LocalContentWidth.current
            Row {
                Box(Modifier.weight(60f)) { CompositionLocalProvider(LocalContentWidth provides (total * 60 / 100 - 1).coerceAtLeast(20)) {
                    Panel("Progress", if (blockH != null) Modifier.height(blockH) else Modifier) { progressBody() }
                } }
                Box(Modifier.weight(40f)) { CompositionLocalProvider(LocalContentWidth provides (total * 40 / 100 - 1).coerceAtLeast(20)) {
                    val room = (LocalContentWidth.current - 6).coerceAtLeast(12)
                    Panel("Model", if (blockH != null) Modifier.height(blockH) else Modifier) {
                        uses.forEach { (k, v) -> Row { Label(k.padEnd(9), color = Palette.Dim); Label(v.take((room - 9).coerceAtLeast(6)), color = if (k == "effort") Palette.Accent else Palette.Text, textStyle = TextStyle.Bold) } }
                    }
                } }
            }
        } else Panel("Progress", if (h != null) Modifier.height(h) else Modifier) {
            progressBody()
            Label(uses.fold(listOf<Pair<String, String>>()) { acc, (k, v) -> if (k.isEmpty() && acc.isNotEmpty()) acc.dropLast(1) + (acc.last().first to acc.last().second + " " + v) else acc + (k to v) }.joinToString("  ·  ") { (k, v) -> if (k == "model") v else "$k $v" }, color = Palette.Muted)
        }
    if (session.running) {
        val c = session.current
        Panel("Asking now", if (askH != null) Modifier.height(askH) else Modifier) {
            if (session.parallel > 1) {
                Label("${session.inFlight.size} of up to ${session.parallel} cases at once · their steps are not shown one by one; each line on the right is a case that finished", color = Palette.Muted, wrap = true)
                Label(session.inFlight.joinToString("  ·  ").ifEmpty { "starting…" }, color = Palette.Text, wrap = true)
            } else {
                // every line is always there (an empty one says what it will show), so the panel never grows or shrinks between rounds
                val w = (LocalContentWidth.current - 6).coerceAtLeast(20)
                Label((c?.let { "${it.id} · ${it.level}" } ?: "starting…").take(w), color = Palette.Dim)
                Label((if (c == null) " " else (if (session.judgingNow != null) "the answer is final, only the judge grades it now · " else "attempt ${session.runNo} of ${session.runsOfCase} · ${if (session.round > 0) "step ${session.round}" else "no step yet"} · ") + "${clock(now.longValue - session.caseStartedAt)} on this case").take(w), color = Palette.Dim)
                val prompt = wrapText(c?.prompt?.replace(Regex("\\s+"), " ").orEmpty(), w)
                repeat(2) { i -> Label((prompt.getOrNull(i)?.let { if (i == 1 && prompt.size > 2) it.take(w - 1) + "…" else it } ?: " ").take(w), color = Palette.Text) }
                ModelNow(session, now.longValue, w)
            }
        }
    }
    }
    // the window is used: a status line for every case (the ones around the case under way when they do not all fit), and a log that takes what is left
    val chartRows = if (session.stepPlan.isEmpty()) 0 else 3
    val avail = (LocalContentHeight.current - 14 - chartRows).coerceAtLeast(8)
    val showCases = session.running || phase == EvalSession.Phase.Done
    val caseRows = if (!showCases) 0 else session.cases.size.coerceAtMost((avail / 2 - 2).coerceAtLeast(3))
    @Composable fun casesPart(caseRows: Int, h: Int? = null) {
    Panel("Cases · ✓ passed ✕ failed ▶ asking now ◐ awaits the judge ○ waiting", if (h != null) Modifier.height(h) else Modifier) {
        val first = if (session.cases.size > caseRows) (session.caseIndex - caseRows / 2).coerceIn(0, session.cases.size - caseRows) else 0
        // the run that holds these cases, so the list is a tree: the run, then its cases under it
        val holder = session.suite.name + (if (session.needsModel) " · ${session.model} · ${EvalSetup.reasoning(session.setup).ifBlank { "default" }}" else " · search only")
        Label("▾ ${holder}".take(LocalContentWidth.current - 6), color = Palette.Accent)
        (first until first + caseRows.coerceAtMost(session.cases.size)).forEach { i -> CaseLine(session, i, "    ") }
        if (session.cases.size > caseRows) Label("  … ${session.cases.size - caseRows} more cases (the window follows the one asked now)", color = Palette.Dim)
    }
    }
    @Composable fun logPart(rows: Int, h: Int? = null) {
    Panel("What is happening", if (h != null) Modifier.height(h) else Modifier) {
        // a long line is wrapped, not cut (the conditions of the run: weights, sampling, context, are what the reader looks for); a tool call stays one cut line
        val room = (LocalContentWidth.current - 6).coerceAtLeast(20)
        val lines = session.log.toList().takeLast(rows).flatMap { l ->
            if (l.length <= room || l.contains("→")) listOf(l)
            else { val indent = " ".repeat(l.length - l.trimStart().length + 2); val first = l.take(room); listOf(first) + l.drop(room).chunked(room - indent.length).map { indent + it } }
        }.takeLast(rows)
        lines.forEach { l ->
            val color = when { l.startsWith("✓") || l.startsWith("  ✓") -> Palette.Green; l.startsWith("✕") || l.startsWith("  ✕") -> Palette.Orange; l.startsWith("■") -> Palette.Accent; l.contains("→") -> Palette.Muted; else -> Palette.Dim }
            Label(l.take(room), color = color)
        }
        if (lines.isEmpty()) Label("waiting for the first request…", color = Palette.Dim)
        // the panel takes the rest of the window, so nothing is left empty below it
        repeat((rows - lines.size.coerceAtLeast(1)).coerceAtLeast(0)) { Label(" ", color = Palette.Dim) }
    }
    }
    val rows = (avail - caseRows - (if (showCases) 3 else 0) - 3).coerceIn(4, 60)
    @Composable fun treePart(budget: Int, h: Int? = null) {
        Panel("Runs ▸ cases · ▾ open · ✓ passed ✕ failed ▶ asking now ◐ awaits the judge ○ waiting", if (h != null) Modifier.height(h) else Modifier) { RunTree(session, budget.coerceAtLeast(6)) }
    }
    val wide = showCases && LocalContentWidth.current >= 140
    if (wide) {
        val total = LocalContentWidth.current
        // both columns end on the same line: the window height less the header, the left column is the progress and the question at their own height and the tree takes the rest
        val tot = (LocalContentHeight.current - 3 - (if (phase == EvalSession.Phase.Done) 16 else 0)).coerceAtLeast(16)
        val progH = 2 + maxOf(barRows(), runUses(session).size)
        val askH = if (session.running) 11 else 0
        val treeH = (tot - progH - askH).coerceAtLeast(8)
        Row {
            Box(Modifier.weight(55f)) { CompositionLocalProvider(LocalContentWidth provides (total * 55 / 100 - 1).coerceAtLeast(20)) { Column {
                progressPart(progH, if (session.running) askH else null)
                if (session.stepPlan.isEmpty()) casesPart(treeH - 3, treeH) else treePart(treeH - 4, treeH)
            } } }
            Box(Modifier.weight(45f)) { CompositionLocalProvider(LocalContentWidth provides (total * 45 / 100 - 1).coerceAtLeast(20)) { logPart(tot - 2, tot) } }
        }
    } else {
        progressPart()
        if (showCases) { if (session.stepPlan.isEmpty()) casesPart(caseRows) else treePart(avail - 8) }
        logPart(rows)
    }
    if (phase == EvalSession.Phase.Done) {
        val run = session.runResult
        Panel("Result") {
            if (run != null) {
                Label("${run.passed} of ${run.results.size} cases passed · mean score ${"%.2f".format(java.util.Locale.ROOT, run.score)}${session.results.count { it.skipped }.let { if (it > 0) " · $it skipped" else "" }}", color = if (run.passed == run.results.size) Palette.Green else Palette.Orange)
                session.before()?.let { b -> Label("The run before on ${session.runLabel}: ${b.tally()}, mean ${"%.2f".format(java.util.Locale.ROOT, b.score)}", color = Palette.Dim) }
                run.results.filter { !it.passed && !it.skipped }.take((LocalContentHeight.current - 20).coerceIn(5, 30)).forEach { f -> Label("  ✕ ${f.id}: ${f.detail}".take(LocalContentWidth.current - 6), color = Palette.Orange) }
            }
            VGap()
            if (!session.autoNext) Label(if (session.save) "Enter saves this run in the vault (arcana --eval ${session.suite.name} --compare compares runs); d discards it" + (if (crumb == "Evals") " (asks first). Esc only leaves: the result keeps waiting." else ", and so does Esc.") else "A single case is not saved as a run. Enter leaves.", color = Palette.Text, wrap = true)
        }
    }
}


/**
 * What the model is doing in the round under way, as the chat's line under a reply says it, on five lines that are always there (between rounds they
 * show dashes, so the panel keeps its height): the state and its time, the pieces and speed, the context gauge, this round and the last one.
 * Silent for a minute turns the second line orange (it may be stuck).
 */
@Composable
private fun ModelNow(session: EvalSession, t: Long, w: Int) {
    val started = session.roundStartedAt
    // the tested model is done with every case: what runs now is the judge, which answers in one piece (nothing to watch, so nothing can be "stuck" here)
    if (session.judgingNow != null) {
        Label("⚖ judge ${session.judge} grading ${session.judgingNow} ${clock(t - session.caseStartedAt)}".take(w), color = Palette.Accent)
        Label("no live tokens: the judge answers in one piece".take(w), color = Palette.Dim)
    }
    val inRound = session.round > 0 && started > 0
    val quiet = t - (if (session.lastChunkAt > 0) session.lastChunkAt else started)
    val stuck = inRound && quiet > 60_000
    val state = when {
        !inRound -> "waiting for the next request…"
        session.phase == EvalSession.Phase.Paused -> "paused (a request already out goes on)"
        session.lastChunkAt == 0L -> "reading the prompt…"
        session.answerChars == 0 -> "thinking…"
        else -> "writing…"
    }
    if (session.judgingNow == null) Label("${session.model} $state${if (inRound) " " + clock(t - started) else ""}".take(w), color = if (stuck) Palette.Orange else Palette.Accent)
    val speed = com.arcana.brain.app.liveSpeed(session.pieces, session.firstPieceAt, t)?.let { "%.0f".format(it) }
    val live = inRound && session.pieces > 0
    if (session.judgingNow == null) Segments(w,
        "↓ " to Palette.Dim, (if (live) "${session.pieces}" else "–") to Palette.Text, " tokens · " to Palette.Dim,
        (speed ?: "–") to (if (speed != null) Palette.Green else Palette.Dim), " tok/s · " to Palette.Dim,
        "last piece " to Palette.Dim, (if (inRound && session.lastChunkAt > 0) "${quiet / 1000}s ago" else "–") to (if (stuck) Palette.Orange else Palette.Muted),
        (if (stuck) " · silent for ${clock(quiet)}: may be stuck" else "") to Palette.Orange,
    )
    if (session.contextLimit > 0 && session.ctxUsed > 0) {
        val share = (session.ctxUsed * 100.0 / session.contextLimit).coerceIn(0.0, 100.0)
        val filled = (share / 12.5).toInt().coerceIn(0, 8).let { if (it == 0) 1 else it }
        val gauge = if (share >= 80) Palette.Orange else if (share >= 50) Palette.Accent else Palette.Green
        Segments(w,
            "ctx " to Palette.Dim, ("▰".repeat(filled)) to gauge, ("▱".repeat(8 - filled)) to Palette.Dim, (" ${"%.0f".format(share)}%") to gauge,
            (" ${com.arcana.brain.core.UsageStats.compact(session.ctxUsed.toLong())}/${com.arcana.brain.core.UsageStats.contextSize(session.contextLimit.toLong())}") to Palette.Muted,
            (if (share >= 80) " ⚠ nearly full" else "") to Palette.Orange,
        )
    } else Segments(w, "ctx " to Palette.Dim, (if (session.contextLimit > 0) "${com.arcana.brain.core.UsageStats.contextSize(session.contextLimit.toLong())} · use not known yet" else "– (not known yet)") to Palette.Muted)
    if (inRound) Segments(w, "this step: " to Palette.Dim, "${session.thoughtChars}" to Palette.Muted, " chars thought, " to Palette.Dim, "${session.answerChars}" to Palette.Text, " written" to Palette.Dim)
    else Segments(w, "this step: –" to Palette.Dim)
    if (session.lastSpeed > 0) Segments(w, "last step: " to Palette.Dim, "${session.lastRoundTokens}" to Palette.Muted, " tokens · " to Palette.Dim, "%.0f".format(session.lastSpeed) to Palette.Green, " tok/s" to Palette.Dim)
    else Segments(w, "last step: –" to Palette.Dim)
}

/** One line made of coloured pieces (dim words, softer numbers), cut at [width] characters in all. The pieces are worked out before anything is drawn, so the row never changes shape while it is composed. */
@Composable
private fun Segments(width: Int, vararg parts: Pair<String, Color>) {
    val shown = ArrayList<Pair<String, Color>>(parts.size)
    var left = width
    for ((text, color) in parts) {
        if (left <= 0) break
        if (text.isEmpty()) continue
        val t = text.take(left)
        left -= t.length
        shown += t to color
    }
    if (shown.isEmpty()) shown += " " to Palette.Dim
    Row { shown.forEachIndexed { i, (t, c) -> key(i) { Label(t, color = c) } } }
}
