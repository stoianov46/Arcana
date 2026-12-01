package com.arcana.brain.app.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.arcana.brain.app.AppContext
import com.arcana.brain.app.design.*
import com.arcana.brain.app.navigation.Hints
import com.arcana.brain.core.UsageStats
import com.arcana.brain.core.eval.EvalCatalog
import com.arcana.brain.core.eval.EvalRun
import com.arcana.brain.core.eval.EvalStats
import com.idea.ink.chart.Chart
import com.idea.ink.input.Key
import com.idea.ink.theme.*
import com.idea.ink.ui.*
import com.jakewharton.mosaic.ui.Color

// The Evals screen: every saved eval run put side by side, so models and changes can be compared at a glance (proposal 0010). The pages are lines of coloured runs built by the pure
// functions below, so the tables are tested; the screen only scrolls them.

private enum class EvalsPage(val title: String, val about: String) {
    Compare("Compare", "Each model over the latest run of every suite, and the suite by model matrix."),
    Cases("Cases", "Every case of one suite across the models: where they agree and where they differ."),
    Failures("Why it fails", "What went wrong in the cases that failed, by kind and model."),
    History("History", "How each suite went over time, and the saved runs."),
    Help("Help", "How to run, read and fix evals."),
}

internal fun passColor(rate: Double): Color = when { rate >= 0.9 -> Palette.Green; rate >= 0.7 -> Palette.Cta; rate >= 0.4 -> Palette.Orange; else -> Palette.Red }

private fun run(text: String, color: Color = Palette.Text, background: Color = Color.Unspecified) = Run(text, color, background)

/** A bar of [width] cells filled to [rate] (0..1) in the colour of how good it is. */
internal fun rateBar(rate: Double, width: Int, color: Color = passColor(rate)): List<Run> {
    val filled = Math.round(width * rate.coerceIn(0.0, 1.0)).toInt().coerceIn(if (rate > 0) 1 else 0, width)
    return listOf(Run("█".repeat(filled), color), Run("░".repeat(width - filled), Palette.Dim))
}

/** `78–96%`: the range the true pass rate probably lies in, from every single run counted; wide when there are few runs. */
internal fun rangeText(s: EvalStats.ModelSummary): String = s.range.let { (lo, hi) -> "${Math.round(lo * 100)}–${Math.round(hi * 100)}%" }
internal fun tokensText(n: Long): String = if (n >= 10_000) "${n / 1000}k" else if (n >= 1000) "%.1fk".format(java.util.Locale.ROOT, n / 1000.0) else "$n"

private fun pct(rate: Double) = "${Math.round(rate * 100)}%".padStart(4)
private fun clock(millis: Long): String { val s = millis / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }
internal fun modelLabel(model: String) = if (model == EvalStats.SEARCH_ONLY) "search only" else model

private fun heading(text: String) = listOf(run(text, Palette.Accent))
private fun blank() = emptyList<Run>()
private fun note(text: String) = listOf(run(text, Palette.Dim))

internal fun emptyEvalsLines(): List<List<Run>> = listOf(
    heading("No eval runs yet"), blank(),
    listOf(run("Press n to run a suite (or arcana --eval tools-core --model <name>). Every saved run lands here, so models and changes can be compared. The Help page (→) explains the rest.", Palette.Muted)),
    listOf(run("Runs are kept in <vault>/.arcana/evals/runs.", Palette.Dim)),
)

/** The Compare page: a row per model (pass rate bar, cases, mean score, time), the split by level, speed, and the suite by model matrix. */
internal fun compareLines(runs: List<EvalRun>, sizes: Map<String, Int>, width: Int): List<List<Run>> {
    val models = EvalStats.models(runs)
    val out = ArrayList<List<Run>>()
    if (models.isEmpty() && runs.isEmpty()) return emptyEvalsLines()
    val nameW = (models.map { it.length } + (if (runs.any { it.model == EvalStats.SEARCH_ONLY }) listOf(modelLabel(EvalStats.SEARCH_ONLY).length) else emptyList()) + 10).max().coerceIn(10, 28)
    val barW = (width - nameW - 66).coerceIn(8, 30)
    val summaries = models.map { EvalStats.summary(runs, it) }
    out += heading("Models: the latest run of each suite, summed")
    out += listOf(run("  ${"model".padEnd(nameW)} ${"passed".padEnd(barW + 6)}  ${"95% range".padEnd(10)}cases      mean   time  per case", Palette.Dim))
    summaries.forEachIndexed { i, s ->
        out += listOf(run("${(i + 1).toString().padStart(2)} ${s.model.take(nameW).padEnd(nameW)} ", if (i == 0) Palette.Text else Palette.Muted)) + rateBar(s.rate, barW) +
            listOf(run(" ${pct(s.rate)}  ", passColor(s.rate)), run(rangeText(s).padEnd(10), Palette.Dim), run("${s.passed}/${s.cases}".padEnd(8), Palette.Text), run("${"%.2f".format(java.util.Locale.ROOT, s.score)}  ", Palette.Muted), run("${clock(s.millis)}  ", Palette.Muted), run("${s.perCaseMillis / 1000}s", Palette.Dim))
    }
    if (summaries.isEmpty()) out += note("  Only search-only runs so far: run a suite that needs a chat model to compare models.")
    out += blank()
    // by level
    val levels = listOf("retrieval", "tools", "answer")
    if (summaries.isNotEmpty()) {
        out += heading("By kind of case")
        out += listOf(run("  ${"model".padEnd(nameW)} " + levels.joinToString("   ") { it.padEnd(14) }, Palette.Dim))
        summaries.forEach { s ->
            out += listOf(run("  ${s.model.take(nameW).padEnd(nameW)} ", Palette.Muted)) + levels.flatMap { l ->
                val v = s.byLevel[l]
                if (v == null || v.second == 0) listOf(run("${"–".padEnd(14)}   ", Palette.Dim)) else rateBar(v.first.toDouble() / v.second, 8) + listOf(run(" ${pct(v.first.toDouble() / v.second)}   ", passColor(v.first.toDouble() / v.second)))
            }
        }
        out += blank()
        // speed
        out += heading("Speed: seconds per case (shorter is faster)")
        val slowest = summaries.maxOf { it.perCaseMillis }.coerceAtLeast(1)
        summaries.sortedBy { it.perCaseMillis }.forEach { s ->
            out += listOf(run("  ${s.model.take(nameW).padEnd(nameW)} ", Palette.Muted)) + rateBar(s.perCaseMillis.toDouble() / slowest, barW, Palette.ChartA) + listOf(run("  ${s.perCaseMillis / 1000.0}s".let { "  %.1fs".format(java.util.Locale.ROOT, s.perCaseMillis / 1000.0) }, Palette.Text), run("   ${"%.1f".format(java.util.Locale.ROOT, if (s.millis == 0L) 0.0 else s.passed * 60000.0 / s.millis)} correct cases per minute${if (s.tokens > 0) " · ${tokensText(s.tokensPerCase)} tokens per case" else ""}", Palette.Dim))
        }
        out += blank()
    }
    // the matrix
    val cells = EvalStats.cells(runs, sizes)
    val suites = cells.map { it.suite }.distinct().sorted()
    val rows = (models + (if (cells.any { it.model == EvalStats.SEARCH_ONLY }) listOf(EvalStats.SEARCH_ONLY) else emptyList()))
    out += heading("Suite by model: passed / cases of the latest run (* = only part of the suite)")
    val colW = (suites.maxOfOrNull { it.length } ?: 8).coerceIn(8, 14) + 2
    out += listOf(run("  ${"".padEnd(nameW)} " + suites.joinToString("") { it.take(colW - 2).padEnd(colW) }, Palette.Dim))
    val searchOnly = cells.filter { it.model == EvalStats.SEARCH_ONLY }.map { it.suite }.toSet()
    rows.forEach { m ->
        out += listOf(run("  ${modelLabel(m).take(nameW).padEnd(nameW)} ", Palette.Muted)) + suites.map { s ->
            val c = cells.firstOrNull { it.suite == s && it.model == m }
            if (c == null) run((if (m != EvalStats.SEARCH_ONLY && s in searchOnly) "n/a" else "–").padEnd(colW), Palette.Dim) else run("${c.passed}/${c.ran}${if (c.partial) "*" else ""}".padEnd(colW), passColor(c.rate))
        }
    }
    if (searchOnly.isNotEmpty()) { out += note("  n/a: ${searchOnly.sorted().joinToString()} checks search, not a chat model;"); out += note("  its one result is on the search only row.") }
    out += blank()
    // how search did, the way retrieval benchmarks report it
    val search = EvalStats.retrieval(runs)
    if (search.isNotEmpty()) {
        out += heading("Search quality (retrieval): did the right note come first?")
        search.forEach { r ->
            out += listOf(run("  ${r.suite.padEnd(12)} ", Palette.Text), run("${r.questions}q  ".padEnd(5), Palette.Dim), run("first ${pct(r.recall1).trim()}", passColor(r.recall1)), run("  top5 ${pct(r.recall5).trim()}", passColor(r.recall5)), run("  top10 ${pct(r.recall10).trim()}", passColor(r.recall10)), run("  MRR ${"%.2f".format(java.util.Locale.ROOT, r.mrr)}  nDCG ${"%.2f".format(java.util.Locale.ROOT, r.ndcg10)}", Palette.Muted))
        }
        out += note("  MRR: 1 = the right note is always first, 0.5 = second on average.")
        out += note("  nDCG@10: like MRR, with a gentler fall for a lower place (1 / log2(place + 1)).")
        out += blank()
    }
    // the hardest cases over all models
    val hard = suites.flatMap { s -> EvalStats.caseTable(runs.filter { it.model != EvalStats.SEARCH_ONLY }, s).map { s to it } }.filter { it.second.perModel.isNotEmpty() }.sortedBy { it.second.mean }.take(5)
    if (hard.isNotEmpty() && hard.first().second.mean < 1.0) {
        out += heading("Hardest cases for every model")
        hard.filter { it.second.mean < 1.0 }.forEach { (s, c) -> out += listOf(run("  ${pct(c.mean)}  ", passColor(c.mean)), run("$s › ${c.id}", Palette.Text), run("  (${c.perModel.size} model${if (c.perModel.size == 1) "" else "s"})", Palette.Dim)) }
    }
    return out
}

/** The Cases page: for one [suite], every case as a row with each model's result and the mean, hardest first. */
internal fun casesLines(runs: List<EvalRun>, suite: String?, width: Int): List<List<Run>> {
    if (suite == null) return emptyEvalsLines()
    val models = EvalStats.models(runs.filter { it.suite == suite }).ifEmpty { runs.filter { it.suite == suite }.map { it.model }.distinct() }
    val table = EvalStats.caseTable(runs, suite)
    val idW = (table.maxOfOrNull { it.id.length } ?: 10).coerceIn(10, 34)
    val colW = (models.maxOfOrNull { it.length } ?: 8).coerceIn(9, 16) + 2
    val out = ArrayList<List<Run>>()
    out += heading("Suite ${suite}: ${table.size} cases, ${models.size} model${if (models.size == 1) "" else "s"}   (s switches suite)")
    out += listOf(run("   ${"case".padEnd(idW)} " + models.joinToString("") { modelLabel(it).take(colW - 2).padEnd(colW) } + " mean", Palette.Dim))
    table.forEach { c ->
        out += listOf(run(" ${if (c.disagreement) "≠" else " "} ", Palette.Orange), run("${c.id.take(idW).padEnd(idW)} ", Palette.Text)) + models.map { m ->
            val r = c.perModel[m]
            if (r == null) run("·".padEnd(colW), Palette.Dim)
            else run("${if (r.skipped) "↷" else if (r.passed) "✓" else "✕"} ${if (r.runs > 1) "${r.passes}/${r.runs}" else if (r.passed) "ok" else "fail"}".padEnd(colW), if (r.skipped) Palette.Muted else passColor(r.score))
        } + listOf(run(" ${pct(c.mean)}", passColor(c.mean)))
    }
    out += blank()
    out += note("  ≠ the models disagree on this case · ✓ passed ✕ failed ↷ skipped · n/m = runs passed of runs made · · = not run")
    return out
}

/** The Failures page: the kinds of failure, in total and by model, with bars. */
internal fun failureLines(runs: List<EvalRun>, width: Int): List<List<Run>> {
    val models = EvalStats.models(runs)
    if (models.isEmpty()) return emptyEvalsLines()
    val summaries = models.map { EvalStats.summary(runs, it) }
    val kinds = summaries.flatMap { it.failures.keys }.distinct().sortedByDescending { k -> summaries.sumOf { it.failures[k] ?: 0 } }
    val out = ArrayList<List<Run>>()
    if (kinds.isEmpty()) return listOf(heading("No failures in the latest runs"), note("  Every counted case passed."))
    val nameW = kinds.maxOf { it.length }.coerceAtLeast(10)
    val most = kinds.maxOf { k -> summaries.sumOf { it.failures[k] ?: 0 } }.coerceAtLeast(1)
    out += heading("Why cases failed, over all models (latest run of each suite)")
    kinds.forEach { k -> val n = summaries.sumOf { it.failures[k] ?: 0 }; out += listOf(run("  ${k.padEnd(nameW)} ", Palette.Text)) + rateBar(n.toDouble() / most, 20, Palette.Orange) + listOf(run(" $n", Palette.Text)) }
    out += blank()
    out += heading("By model")
    val colW = (models.maxOf { it.length }).coerceIn(8, 16) + 2
    out += listOf(run("  ${"".padEnd(nameW)} " + models.joinToString("") { it.take(colW - 2).padEnd(colW) }, Palette.Dim))
    kinds.forEach { k -> out += listOf(run("  ${k.padEnd(nameW)} ", Palette.Muted)) + summaries.map { s -> val n = s.failures[k] ?: 0; run((if (n == 0) "·" else n.toString()).padEnd(colW), if (n == 0) Palette.Dim else Palette.Orange) } }
    out += blank()
    out += note("  too many rounds: the model kept calling tools · missing tool call: never made the call the case needs · wrong answer: the answer lacked the fact · forbidden tool: used web or shell for a plain read")
    return out
}

/** One mark per rate on a fixed 0%..100% scale (so a run at 100% is a full mark and one at 50% is half), unlike a sparkline scaled to its own largest value. */
internal fun trail(rates: List<Double>): String = rates.joinToString("") { "▁▂▃▄▅▆▇█"[Math.round(it * 7).toInt().coerceIn(0, 7)].toString() }

/** The History page: per suite and model how the pass rate moved over the saved runs, then the latest runs. */
internal fun historyLines(runs: List<EvalRun>, width: Int): List<List<Run>> {
    if (runs.isEmpty()) return emptyEvalsLines()
    val out = ArrayList<List<Run>>()
    out += heading("Pass rate over time (the bar is the latest run; marks are every run, oldest left, 0% to 100%)")
    val pairs = runs.map { it.suite to it.model }.distinct().sortedWith(compareBy({ it.first }, { it.second }))
    pairs.forEach { (suite, model) ->
        val t = EvalStats.trend(runs, suite, model)
        val last = t.last()
        val filled = Math.round(last.rate * 10).toInt().coerceIn(0, 10)
        out += listOf(run("  ${suite.padEnd(12)} ${modelLabel(model).take(24).padEnd(24)} ", Palette.Text), run("█".repeat(filled), passColor(last.rate)), run("░".repeat(10 - filled) + "  ", Palette.Dim),
            run(trail(t.map { it.rate }.takeLast(12)).padEnd(14), Palette.ChartA), run("${t.size} run${if (t.size == 1) " " else "s"} · now ${pct(last.rate)}", passColor(last.rate)),
            run(if (t.size > 1) "  (${if (last.rate > t.first().rate) "+" else ""}${Math.round((last.rate - t.first().rate) * 100)} points since the first)" else "", Palette.Dim))
    }
    out += blank()
    out += heading("Latest runs")
    out += listOf(run("  ${"when".padEnd(19)} ${"suite".padEnd(12)} ${"model".padEnd(24)} passed       mean   time", Palette.Dim))
    runs.sortedByDescending { it.at }.take(20).forEach { r ->
        val rate = if (r.results.isEmpty()) 0.0 else r.passed.toDouble() / r.results.size
        out += listOf(run("  ${r.at.replace('T', ' ').padEnd(19)} ${r.suite.padEnd(12)} ${modelLabel(r.model).take(24).padEnd(24)} ", Palette.Muted), run("${r.passed}/${r.results.size}".padEnd(8), passColor(rate)), run("${"%.2f".format(java.util.Locale.ROOT, r.score)}   ", Palette.Muted), run(clock(r.millis), Palette.Dim))
    }
    return out
}

/** [text] cut into lines of at most [width] characters at spaces; the following lines start with [indent]. */
internal fun wrapText(text: String, width: Int, indent: String = ""): List<String> {
    val out = ArrayList<String>(); var line = StringBuilder()
    for (word in text.split(' ')) {
        if (line.isNotEmpty() && line.length + 1 + word.length > width) { out += line.toString(); line = StringBuilder(indent) }
        if (line.isNotEmpty() && line.toString() != indent) line.append(' ')
        line.append(word)
    }
    if (line.isNotEmpty()) out += line.toString()
    return out
}

/** The Help page: what to do, in order, how to read the numbers, and where the cases come from. Plain text, wrapped to [width]. */
internal fun helpLines(width: Int): List<List<Run>> {
    val w = (width - 2).coerceAtLeast(30)
    val out = ArrayList<List<Run>>()
    fun title(t: String) { if (out.isNotEmpty()) out += blank(); out += heading(t) }
    fun para(t: String, color: Color = Palette.Text, indent: String = "") = wrapText(t, w, indent).forEach { out += listOf(run("  $it", color)) }
    title("1. Run a suite")
    para("Press n here (or Settings → Evals, or /eval in Chat) and pick a suite; r prepares it. The Ready screen says what will be asked of which model and which model judges. Nothing starts until you press Enter. Then you watch every round and tool call, and can pause (p), skip the case (s), stop after the case (x) or cancel (Esc). At the end you save the run or throw it away.")
    para("To compare models, run the same suite once per model (change the model in Settings → Ollama, or use arcana --eval <suite> --model <name>).", Palette.Muted)
    title("2. Compare")
    para("Compare ranks the models and shows each suite per model. Cases shows one suite case by case (≠ marks where models disagree). Why it fails counts the kinds of failure. History shows how a suite changed over time. s switches the suite on Cases.")
    title("3. Fix what fails")
    para("Settings → Evals → the suite → Enter shows each case's exact prompt and what it checks. Decide whether the case or the model is wrong: a case that no model passes is usually the case. K keeps the cases that failed as the regressions suite (also /eval keep), so a fixed problem stays checked.")
    title("Reading the numbers")
    para("passed: cases passed in the latest run of each suite. mean: the average score, 0 to 1 (a half-passed case counts half).")
    para("95% range: where the true pass rate probably lies, counting every single run. Few runs make it wide; two models whose ranges overlap are not clearly different. Settings → Evals → Runs per case raises the runs.")
    para("n/a: the suite checks search, not a chat model. – : that model has no run of the suite. * : the run covered only part of the suite.")
    para("Search: first / top 5 / top 10 is the share of questions whose right note came that high. MRR is 1 when it is always first. nDCG@10 is like MRR with a gentler fall for a lower place.")
    para("Judge: answer cases are graded by the Eval judge model (Settings → Evals), which must quote its evidence; a model is not its own judge unless no other is set, and the Ready screen says so.")
    title("The suites that ship")
    para("basic (a small first check), retrieval (search only), tools-core (how a model uses the tools), answers (graded answers), safety (hidden instructions, unanswerable questions), conversation (several messages), long-context (one fact in a long log), mcp-open (real MCP servers, needs internet).")
    title("Your own cases")
    para("In Chat, /eval save-case <what a good answer must do> turns your last question, the notes it used and the tools into a case in the chat-cases suite (without a sentence it checks the tools). Your own suites are JSON files in <vault>/.arcana/evals (Settings → Evals → e opens the folder). arcana --eval-generate makes search questions from your notes.")
    title("From a terminal")
    para("arcana --eval <suite> --model <name> [--judge <name>] [--repeat n] [--compare] · arcana --eval-keep-failures · arcana --eval-generate [name]", Palette.Muted)
    return out
}

@Composable
fun EvalsScreen(app: AppContext) {
    val navigator = com.arcana.brain.app.navigation.LocalNavigator.current
    val vaultRoot = remember(app.config.vaultPath) { app.openVault().getOrNull()?.root }
    var tick by remember { mutableIntStateOf(0) }
    val runs = remember(tick, vaultRoot) { EvalCatalog.store(vaultRoot)?.all().orEmpty() }
    val sizes = remember(tick, vaultRoot) { EvalCatalog.overview(vaultRoot).associate { it.name to it.cases.size } }
    var page by remember { mutableIntStateOf(0) }
    var suiteAt by remember { mutableIntStateOf(0) }
    val output = remember { OutputState().also { it.showTop() } }
    val pages = EvalsPage.entries
    val current = pages[page]
    val suites = runs.map { it.suite }.distinct().sorted()
    val suite = suites.getOrNull(suiteAt.coerceIn(0, (suites.size - 1).coerceAtLeast(0)))
    val width = outputWidth()
    val lines = remember(runs, sizes, page, suite, width) {
        when (current) {
            EvalsPage.Compare -> compareLines(runs, sizes, width)
            EvalsPage.Cases -> casesLines(runs, suite, width)
            EvalsPage.Failures -> failureLines(runs, width)
            EvalsPage.History -> historyLines(runs, width)
            EvalsPage.Help -> helpLines(width)
        }.map { rs -> Line(rs.joinToString("") { it.text }, runs = rs) }
    }
    com.arcana.brain.app.navigation.KeyHelp(evalsScreenHelp())
    Hints("←→  page", "↑↓  scroll", "n  run a suite", "s  next suite", "K  keep failed cases", "r  reload the runs")
    KeyHandler { key ->
        when {
            output.handle(key, emptyList(), letters = false) -> true
            key == Key.Right || key == Key.Tab -> { page = (page + 1).mod(pages.size); output.showTop(); true }
            key == Key.Left || key == Key.BackTab -> { page = (page - 1).mod(pages.size); output.showTop(); true }
            key.char == 's' && suites.isNotEmpty() -> { suiteAt = (suiteAt + 1).mod(suites.size); output.showTop(); true }
            key.char == 'r' -> { tick++; output.showTop(); true }
            key.char == 'n' -> { app.evalRequest = com.arcana.brain.app.EvalRequest(""); navigator.navigate(com.arcana.brain.app.navigation.Screen.Settings); true }
            key.char == 'K' -> { val (text, bad) = EvalCatalog.keepFailuresMessage(vaultRoot); navigator.showToast(text, bad); true }
            else -> false
        }
    }
    Stack {
        ScreenHeader("Evals", "${runs.size} saved run${if (runs.size == 1) "" else "s"} · ${EvalStats.models(runs).size} model${if (EvalStats.models(runs).size == 1) "" else "s"} · ${current.about}")
        VGap()
        TabBar(pages.map { it.title }, page)
        VGap()
        Panel(current.title) {
            ScrollView(lines, outputRows(fixed = 8), output)
        }
    }
}
