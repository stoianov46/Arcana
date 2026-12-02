package com.arcana.brain.app.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.arcana.brain.app.AppContext
import com.arcana.brain.app.EvalSession
import com.arcana.brain.app.StepTally
import com.arcana.brain.app.design.*
import com.arcana.brain.app.navigation.Hints
import com.arcana.brain.core.UsageStats
import com.arcana.brain.core.eval.EvalCatalog
import com.arcana.brain.core.eval.EvalRun
import kotlinx.coroutines.delay
import com.arcana.brain.core.eval.EvalSetup
import com.arcana.brain.core.eval.EvalStats
import com.idea.ink.chart.Chart
import com.idea.ink.input.Key
import com.idea.ink.theme.*
import com.idea.ink.ui.*
import com.jakewharton.mosaic.layout.fillMaxWidth
import com.jakewharton.mosaic.modifier.Modifier
import com.jakewharton.mosaic.ui.Box
import com.jakewharton.mosaic.ui.Color
import com.jakewharton.mosaic.ui.Row
import com.jakewharton.mosaic.ui.TextStyle

// The Evals screen: every saved eval run put side by side, so models and changes can be compared at a glance (proposal 0010). The pages are lines of coloured runs built by the pure
// functions below, so the tables are tested; the screen only scrolls them.

/** The (suite, model) runs in order: every model (or the chat model, when none is chosen) through every suite that needs a chat model, then the suites that only search, once. */
internal fun runSteps(suites: List<String>, models: List<String>, needsModel: (String) -> Boolean): List<Pair<String, String?>> =
    runSteps(suites, models, listOf(null), needsModel).map { it.suite to it.model }

/** One run of a sequence: a suite, the model that runs it (null: the chat model, or none because the suite only searches) and the reasoning (null: as the Chat). */
internal data class PlannedStep(val suite: String, val model: String?, val thinking: String?)

/**
 * The runs of a sequence in order: every model, at every reasoning level in [levels], through every suite that needs a chat model (model by model, and level by level within a model),
 * then the suites that only search, once (reasoning means nothing to them).
 */
internal fun runSteps(suites: List<String>, models: List<String>, levels: List<String?>, needsModel: (String) -> Boolean): List<PlannedStep> {
    val chat = suites.filter(needsModel)
    val free = suites - chat.toSet()
    val lv = levels.ifEmpty { listOf(null) }
    return (models.ifEmpty { listOf(null) }).flatMap { m -> lv.flatMap { t -> chat.map { PlannedStep(it, m, t) } } } + free.map { PlannedStep(it, null, null) }
}

/**
 * One run of a sequence. Its label always says the model and the reasoning it runs with (`qwen3:8b · off › basic`; [shownModel] and [shownLevel] are the chat's when the step
 * leaves them to it), because reasoning changes the score; a suite that only searches is `search only › retrieval`.
 */
private class Step(val suite: String, val model: String?, val thinking: String?, val needsModel: Boolean, val shownModel: String, val shownLevel: String) {
    fun label() = if (needsModel) "$shownModel · $shownLevel › $suite" else "search only › $suite"
}

/**
 * What is being run: the [suites] (a case alone, or one level of them), the [models] each is run with in turn (empty = the chat model), the reasoning chosen for them and whether the next
 * run [auto]matically starts when one is saved. [at] is the step under way or ready. A suite that only searches is run once, not once per model.
 */
internal class RunPlan(val suites: List<String>, val caseId: String?, val level: String?, val models: List<String>, /** The reasoning levels, each model is run at every one (null: as the Chat). */ val thinkings: List<String?>, val auto: Boolean, val at: Int = 0, val tallies: List<StepTally> = emptyList(), /** Runs per case chosen for this plan (0 = as in Settings) and cases at once. */ val repeat: Int = 0, val parallel: Int = 1, /** Every run of a sequence is saved with this id ([EvalRun.sequence]), so Results shows them together; blank for a single run. */ val sequenceId: String = "")

/** The run under way (and the plan it belongs to), kept by the app: leaving the Evals screen does not cancel it, and the tab bar shows it. */
class EvalRunHolder {
    var session by mutableStateOf<EvalSession?>(null)
    internal var plan by mutableStateOf<RunPlan?>(null)

    /** A short badge for the tab bar, or null when nothing is under way. */
    fun badge(): String? = session?.let { s ->
        when (s.phase) {
            EvalSession.Phase.Running -> "▶ ${s.results.size}/${s.cases.size}"
            EvalSession.Phase.Paused -> "⏸ ${s.results.size}/${s.cases.size}"
            EvalSession.Phase.Done -> if (s.unsaved) "● NOT SAVED" else null
            else -> null
        }
    }
}

/** The run setup popup: the installed models (Space ticks, each ticked one is run in turn), the reasoning (`t`) and whether the next run starts by itself (`a`). */
private class SetupDialog(val models: List<String>, val ticked: SnapshotStateList<String>, val picker: PickerState, thinking: Int, auto: Boolean, repeat: Int = 0, parallel: Int = 1) {
    /** The index in [EvalSetup.THINKING]; state, so the screen redraws when `t` changes it. */
    var thinking by mutableIntStateOf(thinking)
    /** The reasoning levels ticked with `l` (indexes in [EvalSetup.THINKING]): each model is run at every one. None ticked = the one under [thinking]. */
    val levels = mutableStateListOf<Int>()
    /** The levels Enter uses, in the order of [EvalSetup.THINKING]. */
    fun chosenLevels(): List<String?> = (if (levels.isEmpty()) listOf(thinking) else levels.sorted()).map { EvalSetup.THINKING[it].ifEmpty { null } }
    var auto by mutableStateOf(auto)
    /** Runs per case for this run: 0 = as set in Settings → Evals, else at least that many (`r`). */
    var repeat by mutableIntStateOf(repeat)
    /** Cases asked at the same time (`c`): 1 = one after another. */
    var parallel by mutableIntStateOf(parallel)
}

/** The row of the Run page that runs everything. */
private const val ALL_SUITES = "all suites"

private enum class EvalsPage(val title: String, val about: String) {
    Run("Run", "Pick a suite and run it here: you watch it, and pause, skip, stop or cancel it."),
    Results("Results", "Every saved run, newest first, a sequence as a tree of its runs: pick one for its setup, its cases and what failed."),
    Compare("Compare", "Models ranked: pick one to see how it did, suite by suite, case by case, in depth."),
    Overview("Overview", "Each model over the latest run of every suite, the suite by model matrix, speed and search quality."),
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

/** `78–96%`: the range the true pass rate probably lies in, counted by case; wide when there are few cases. */
internal fun rangeText(s: EvalStats.ModelSummary): String = s.range.let { (lo, hi) -> "${Math.round(lo * 100)}–${Math.round(hi * 100)}%" }
/** ` · 42 tokens/s` (tokens written per second of generating), or nothing when the run did not measure it. */
internal fun tpsText(tps: Double): String = if (tps < 0.5) "" else " · ${"%.0f".format(java.util.Locale.ROOT, tps)} tokens/s"
internal fun tokensText(n: Long): String = if (n >= 10_000) "${n / 1000}k" else if (n >= 1000) "%.1fk".format(java.util.Locale.ROOT, n / 1000.0) else "$n"

private fun pct(rate: Double) = "${Math.round(rate * 100)}%".padStart(4)
private fun clock(millis: Long): String { val s = millis / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }
internal fun modelLabel(model: String) = if (model == EvalStats.SEARCH_ONLY) "search only" else model

/** A compared entry always names its reasoning (`qwen3:8b · off`, `qwen3:8b · default`), so two entries of one model never look the same. */
internal fun variantLabel(model: String) = when {
    model == EvalStats.SEARCH_ONLY -> "search only"
    " · " in model -> model
    else -> "$model · default"
}
/** The model of a compared entry and its reasoning, apart (for a table whose columns are too narrow for both). */
internal fun variantParts(model: String): Pair<String, String> = variantLabel(model).let { if (" · " in it) it.substringBefore(" · ") to it.substringAfter(" · ") else it to "" }
/** [variantLabel] cut to [w] columns, cutting the model's name and keeping the reasoning whole. */
internal fun variantShort(model: String, w: Int): String {
    val full = variantLabel(model); if (full.length <= w) return full
    val (name, level) = variantParts(model); if (level.isEmpty()) return full.take(w)
    val room = w - level.length - 4
    return if (room < 3) full.take(w) else name.take(room) + "… · " + level
}

private fun heading(text: String) = listOf(run(text, Palette.Accent))
private fun blank() = emptyList<Run>()
private fun note(text: String) = listOf(run(text, Palette.Dim))

internal fun emptyEvalsLines(): List<List<Run>> = listOf(
    heading("No eval runs yet"), blank(),
    listOf(run("Press n to run a suite (or arcana --eval tools-core --model <name>). Every saved run lands here, so models and changes can be compared. The Help page (→) explains the rest.", Palette.Muted)),
    listOf(run("Runs are kept in <vault>/.arcana/evals/runs.", Palette.Dim)),
)

/** Where the time went: a bar per item scaled to the longest, its clock, its share of the total and the time per case; the total at the end. [items] are (label, millis, cases). */
internal fun timeBlock(title: String, items: List<Triple<String, Long, Int>>, labelW: Int, barW: Int, withTotal: Boolean = true): List<List<Run>> {
    val out = ArrayList<List<Run>>()
    val timed = items.filter { it.second > 0 }.sortedByDescending { it.second }
    if (timed.isEmpty()) return out
    out += heading(title)
    val longest = timed.first().second; val total = timed.sumOf { it.second }
    timed.forEach { (label, ms, cases) ->
        out += listOf(run("  ${label.take(labelW).padEnd(labelW)} ", Palette.Text)) + rateBar(ms.toDouble() / longest, barW, Palette.ChartA) +
            listOf(run("  ${clock(ms).padStart(7)}", Palette.Text), run("  ${(ms * 100 / total).toString().padStart(3)}%", Palette.Muted), run(if (cases > 0) "  ${"%.1f".format(java.util.Locale.ROOT, ms / 1000.0 / cases)}s per case · $cases cases" else "", Palette.Dim))
    }
    if (withTotal) out += listOf(run("  ${"all together".padEnd(labelW)} ", Palette.Muted), run("${" ".repeat(barW)}  ${clock(total).padStart(7)}", Palette.Text), run("  (run them again and expect about this long)", Palette.Dim))
    out += blank()
    return out
}

/** The Compare page: a row per model (pass rate bar, cases, mean score, time), the split by level, speed, and the suite by model matrix. */
internal fun compareLines(runs: List<EvalRun>, sizes: Map<String, Int>, width: Int): List<List<Run>> {
    val models = EvalStats.models(runs)
    val out = ArrayList<List<Run>>()
    if (models.isEmpty() && runs.isEmpty()) return emptyEvalsLines()
    val nameW = (models.map { variantLabel(it).length } + (if (runs.any { it.model == EvalStats.SEARCH_ONLY }) listOf(modelLabel(EvalStats.SEARCH_ONLY).length) else emptyList()) + 10).max().coerceIn(10, 28)
    val barW = (width - nameW - 66).coerceIn(8, 30)
    val summaries = models.map { EvalStats.summary(runs, it) }
    out += heading("Models: the latest run of each suite, summed")
    out += listOf(run("   ${"model".padEnd(nameW)} ${"passed".padEnd(barW + 7)}${"95% range".padEnd(11)}${"cases".padEnd(9)}${"mean".padStart(4)}${"time".padStart(9)}${"per case".padStart(10)}", Palette.Dim))
    summaries.forEachIndexed { i, s ->
        out += listOf(run("${(i + 1).toString().padStart(2)} ${variantShort(s.model, nameW).padEnd(nameW)} ", if (i == 0) Palette.Text else Palette.Muted)) + rateBar(s.rate, barW) +
            listOf(run(" ${pct(s.rate)}  ", passColor(s.rate)), run(rangeText(s).padEnd(11), Palette.Dim), run("${s.passed}/${s.cases}".padEnd(9), Palette.Text), run("%.2f".format(java.util.Locale.ROOT, s.score).padStart(4), Palette.Muted), run(clock(s.millis).padStart(9), Palette.Muted), run("${s.perCaseMillis / 1000}s".padStart(10), Palette.Dim))
    }
    if (summaries.isEmpty()) out += note("  Only search-only runs so far: run a suite that needs a chat model to compare models.")
    EvalStats.changedSuites(runs).takeIf { it.isNotEmpty() }?.let { out += listOf(run("  ⚠ not like for like: the cases of ${it.sorted().joinToString()} changed between the models' latest runs; run them again to compare fairly.", Palette.Orange)) }
    EvalStats.latest(runs).values.filter { it.cpuPercent > 0 }.map { it.model }.distinct().takeIf { it.isNotEmpty() }?.let { out += listOf(run("  ⚠ partly on the CPU: ${it.joinToString()} did not fit in the graphics memory in some runs, so their times are slower than they could be.", Palette.Orange)) }
    if (runs.any { it.suite in EvalStats.ONLINE_SUITES }) out += note("  ${EvalStats.ONLINE_SUITES.joinToString()} is not in these totals: it uses services on the internet, so it moves with the network (its own row is in the matrix below).")
    if (runs.any { it.baseModel.isNotEmpty() }) out += note("  A model run at a chosen reasoning level is its own row (qwen3:8b · high); the plain name is the model's default.")
    out += blank()
    // by level
    val levels = listOf("retrieval", "tools", "answer")
    if (summaries.isNotEmpty()) {
        out += heading("By kind of case (passed / cases run; n/a = no such cases run yet, e.g. a sequence still in progress)")
        out += listOf(run("  ${"model".padEnd(nameW)} " + levels.joinToString("") { it.padEnd(26) }, Palette.Dim))
        summaries.forEach { s ->
            out += listOf(run("  ${s.model.take(nameW).padEnd(nameW)} ", Palette.Muted)) + levels.flatMap { l ->
                val v = s.byLevel[l]
                if (v == null || v.second == 0) listOf(run("n/a".padEnd(26), Palette.Dim)) else rateBar(v.first.toDouble() / v.second, 8) + listOf(run(" ${pct(v.first.toDouble() / v.second)} ", passColor(v.first.toDouble() / v.second)), run("${v.first}/${v.second}".padEnd(9), Palette.Muted))
            }
        }
        out += blank()
        // speed
        out += heading("Speed: seconds per case (shorter is faster)")
        val slowest = summaries.maxOf { it.perCaseMillis }.coerceAtLeast(1)
        summaries.sortedBy { it.perCaseMillis }.forEach { s ->
            out += listOf(run("  ${s.model.take(nameW).padEnd(nameW)} ", Palette.Muted)) + rateBar(s.perCaseMillis.toDouble() / slowest, barW, Palette.ChartA) + listOf(run("  ${s.perCaseMillis / 1000.0}s".let { "  %.1fs".format(java.util.Locale.ROOT, s.perCaseMillis / 1000.0) }, Palette.Text), run("   ${"%.1f".format(java.util.Locale.ROOT, if (s.millis == 0L) 0.0 else s.passed * 60000.0 / s.millis)} correct cases per minute${if (s.tokens > 0) " · ${tokensText(s.tokensPerCase)} tokens per case" else ""}${tpsText(s.tokensPerSecond)}", Palette.Dim))
        }
        out += blank()
    }
    // where the time goes
    run {
        val timeCells = EvalStats.cells(runs, sizes).filter { it.model != EvalStats.SEARCH_ONLY }
        out += timeBlock("Time by suite: average over the models (latest runs)", timeCells.groupBy { it.suite }.map { (suite, c) -> Triple(suite, c.sumOf { it.millis } / c.size, c.sumOf { it.ran } / c.size) }, 14, barW)
        out += timeBlock("Time by model: all the suites it ran (a full run of them again takes about this long)", timeCells.groupBy { it.model }.map { (m, c) -> Triple(m, c.sumOf { it.millis }, c.sumOf { it.ran }) }.filter { it.second > 0 }, nameW, barW, withTotal = false)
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
        out += listOf(run("  ${variantShort(m, nameW).padEnd(nameW)} ", Palette.Muted)) + suites.map { s ->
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

/** A compact suite by model table for the narrow column of Compare: a row per suite, a short column per model (the first letters of its name), the cells coloured by how much passed. */
internal fun miniMatrixLines(runs: List<EvalRun>, sizes: Map<String, Int>, models: List<String>, width: Int): List<List<Run>> {
    val cells = EvalStats.cells(runs.filter { it.model != EvalStats.SEARCH_ONLY }, sizes)
    val suites = cells.map { it.suite }.distinct().sorted()
    if (suites.isEmpty() || models.isEmpty()) return emptyList()
    val colW = ((width - 14) / models.size).coerceIn(6, 12)
    val out = ArrayList<List<Run>>()
    // the model on the first header row, its reasoning on the second: a narrow column must never hide which reasoning it is
    out += listOf(run(" ${"suite".padEnd(13)}" + models.joinToString("") { variantParts(it).first.take(colW - 1).padEnd(colW) }, Palette.Dim))
    out += listOf(run(" ${"".padEnd(13)}" + models.joinToString("") { variantParts(it).second.take(colW - 1).padEnd(colW) }, Palette.Dim))
    suites.forEach { s ->
        out += listOf(run(" ${s.take(12).padEnd(13)}", Palette.Text)) + models.map { m ->
            val c = cells.firstOrNull { it.suite == s && it.model == m }
            if (c == null) run("–".padEnd(colW), Palette.Dim) else run("${c.passed}/${c.ran}${if (c.partial) "*" else ""}".padEnd(colW), passColor(c.rate))
        }
    }
    return out
}

/** The right pane of Compare: one [model] in depth: its totals, each suite with the change since the run before, kinds of case, how it stands against the others, what fails, the slowest cases and its history. */
internal fun modelDetailLines(runs: List<EvalRun>, sizes: Map<String, Int>, model: String, width: Int): List<List<Run>> {
    val models = EvalStats.models(runs)
    val rank = models.indexOf(model) + 1
    if (rank == 0) return emptyEvalsLines()
    val w = (width - 4).coerceAtLeast(30)
    val s = EvalStats.summary(runs, model)
    val mine = EvalStats.latest(runs).filterKeys { it.second == model }.values.sortedBy { it.suite }
    val out = ArrayList<List<Run>>()
    fun f2(x: Double) = "%.2f".format(java.util.Locale.ROOT, x)
    out += heading("${variantLabel(model)} · rank $rank of ${models.size}")
    out += listOf(run("  passed  ", Palette.Dim)) + rateBar(s.rate, 16) + listOf(run(" ${pct(s.rate)}  ", passColor(s.rate)), run("${s.passed}/${s.cases} cases", Palette.Text))
    out += note("  95% range ${rangeText(s)}, from ${s.cases} cases (${s.trials} runs) · mean score ${f2(s.score)}")
    out += note("  ${clock(s.millis)} in all · ${"%.1f".format(java.util.Locale.ROOT, s.perCaseMillis / 1000.0)}s per case" + (if (s.tokens > 0) " · ${tokensText(s.tokensPerCase)} tokens per case" else "") + tpsText(s.tokensPerSecond) + " · latest run ${s.latestAt.replace('T', ' ')}")
    val setups = mine.map { it.setup }.filter { it.isNotBlank() }.distinct()
    val levels = mine.map { EvalSetup.reasoning(it.setup) }.filter { it.isNotBlank() }.distinct()
    out += listOf(run("  reasoning  ", Palette.Dim), run(levels.joinToString(" / ") + if (levels.size > 1) "  (the runs differ: compare with care)" else "", if (levels.size > 1) Palette.Orange else Palette.Accent))
    out += listOf(run(if (setups.size > 1) "  setup: differs between suites (${setups.size} setups): compare with care" else "  setup: ${setups.firstOrNull().orEmpty()}", if (setups.size > 1) Palette.Orange else Palette.Dim))
    out += blank()
    // by suite, with the change since the run before
    out += heading("By suite (latest run, and the change since the run before)")
    mine.forEach { r ->
        val ran = r.results.count { !it.skipped }
        val rate = if (ran == 0) 0.0 else r.passed.toDouble() / ran
        val t = EvalStats.trend(runs, r.suite, model)
        val change = (if (t.size < 2) "first run" else Math.round((t.last().rate - t[t.size - 2].rate) * 100).toInt().let { d -> if (d > 0) "▲ +$d points" else if (d < 0) "▼ $d points" else "= same as before" }) +
            (if (t.size >= 2 && t.last().suiteHash != t[t.size - 2].suiteHash) "  (its cases changed since)" else "") + (if (r.cpuPercent > 0) "  · ${r.cpuPercent}% on CPU" else "")
        val partial = sizes[r.suite]?.let { ran < it } == true
        out += listOf(run("  ${r.suite.padEnd(13)}", Palette.Text), run("${r.passed}/$ran${if (partial) "*" else ""}".padEnd(8), passColor(rate))) + rateBar(rate, 8) +
            listOf(run(" ${pct(rate)}  ", passColor(rate)), run("${f2(r.score)}  ${clock(r.millis).padStart(7)}  ", Palette.Muted), run(change, if (change.startsWith("▼")) Palette.Orange else Palette.Dim))
    }
    out += blank()
    out += timeBlock("Time by suite (latest runs)", mine.map { Triple(it.suite, it.millis, it.results.count { r -> !r.skipped }) }, 13, 16)
    mine.sumOf { it.judgeMillis }.takeIf { it > 0 }?.let { j -> if (out.isNotEmpty() && out.last().isEmpty()) { out.removeAt(out.size - 1); out += note("  of which the judge grading answers: ${clock(j)} (${100 * j / mine.sumOf { it.millis }.coerceAtLeast(1)}% of the time)"); out += blank() } }
    // by kind
    val kinds = listOf("retrieval", "tools", "answer").mapNotNull { l -> s.byLevel[l]?.takeIf { it.second > 0 }?.let { l to it } }
    if (kinds.isNotEmpty()) {
        out += heading("By kind of case")
        kinds.forEach { (l, v) -> val rt = v.first.toDouble() / v.second; out += listOf(run("  ${l.padEnd(10)}", Palette.Text)) + rateBar(rt, 10) + listOf(run(" ${pct(rt)}  ", passColor(rt)), run("${v.first}/${v.second}", Palette.Muted)) }
        out += blank()
    }
    // against the others
    val others = models.filter { it != model }
    if (others.isNotEmpty()) {
        out += heading("Head to head: ${variantShort(model, 30)} against each other model")
        out += note("  Only cases both models ran. \"we\" = ${variantShort(model, 30)}, \"they\" = the other model.")
        val rows = mine.flatMap { r -> EvalStats.caseTable(runs.filter { it.model != EvalStats.SEARCH_ONLY }, r.suite).map { r.suite to it } }
        val nameW = (others.maxOf { variantLabel(it).length }).coerceIn(10, 26)
        out += listOf(run("  ${"against".padEnd(nameW)}  ${"cases".padStart(5)}  ${"both pass".padStart(9)}  ${"both fail".padStart(9)}  ${"only we pass".padStart(12)}  ${"only they pass".padStart(14)}  result", Palette.Dim))
        others.forEach { o ->
            var both = 0; var neither = 0; var better = 0; var worse = 0
            rows.forEach { (_, c) -> val a = c.perModel[model]; val b = c.perModel[o]; if (a != null && b != null && !a.skipped && !b.skipped) { if (a.passed && b.passed) both++ else if (!a.passed && !b.passed) neither++ else if (a.passed) better++ else worse++ } }
            val net = better - worse
            val p = EvalStats.mcnemar(better, worse)
            val verdict = (if (net > 0) "we win by $net" else if (net < 0) "they win by ${-net}" else if (better == 0) "same results" else "level") + if (net != 0) (if (p < 0.05) " (clear)" else " (could be chance)") else ""
            out += listOf(run("  ${variantShort(o, nameW).padEnd(nameW)}  ", Palette.Text), run("${both + neither + better + worse}".padStart(5) + "  ", Palette.Muted), run("$both".padStart(9) + "  ", Palette.Muted), run("$neither".padStart(9) + "  ", Palette.Muted),
                run("$better".padStart(12) + "  ", if (better > 0) Palette.Green else Palette.Dim), run("$worse".padStart(14) + "  ", if (worse > 0) Palette.Orange else Palette.Dim), run(verdict, if (net > 0) Palette.Green else if (net < 0) Palette.Orange else Palette.Muted))
            val theirs = EvalStats.latest(runs).filterKeys { it.second == o }.values.map { it.setup }.filter { it.isNotBlank() }.distinct()
            if (setups.size == 1 && theirs.size == 1 && setups[0] != theirs[0]) out += listOf(run("    ⚠ not like for like: ${o.take(22)} ran with ${theirs[0]}", Palette.Orange))
        }
        val only = rows.filter { (_, c) -> c.perModel[model]?.let { it.passed && !it.skipped } == true && c.perModel.filterKeys { it != model }.let { o -> o.isNotEmpty() && o.values.none { it.passed } } }
        val lacks = rows.filter { (_, c) -> c.perModel[model]?.let { !it.passed && !it.skipped } == true && c.perModel.filterKeys { it != model }.let { o -> o.isNotEmpty() && o.values.all { it.passed } } }
        fun cases(title: String, color: Color, list: List<Pair<String, EvalStats.CaseRow>>) {
            if (list.isEmpty()) return
            out += blank()
            out += listOf(run("  $title (${list.size})", color))
            list.take(6).forEach { out += listOf(run("    ${it.first} › ${it.second.id}", Palette.Muted)) }
            if (list.size > 6) out += note("    … and ${list.size - 6} more (the Cases page lists them all)")
        }
        cases("Passed only by this model: every other model fails them", Palette.Green, only)
        cases("Failed only by this model: every other model passes them", Palette.Orange, lacks)
        out += blank()
    }
    // what fails
    val failed = mine.flatMap { r -> r.results.filter { !it.passed && !it.skipped }.map { r.suite to it } }
    out += heading(if (failed.isEmpty()) "What fails: nothing in the latest runs" else "What fails (${failed.size})")
    if (failed.isNotEmpty()) {
        out += listOf(run("  " + s.failures.entries.sortedByDescending { it.value }.joinToString(" · ") { "${it.key} ${it.value}" }, Palette.Orange))
        failed.take(8).forEach { (suite, c) ->
            wrapText("✕ $suite › ${c.id}: ${c.detail}", w, "    ").take(3).forEachIndexed { i, l -> out += listOf(run("  $l", if (i == 0) Palette.Text else Palette.Muted)) }
        }
        if (failed.size > 8) out += note("  … and ${failed.size - 8} more (Why it fails lists them all)")
    }
    out += blank()
    // the slowest
    val slow = mine.flatMap { r -> r.results.filter { !it.skipped }.map { r.suite to it } }.sortedByDescending { it.second.millis }.take(5)
    if (slow.isNotEmpty()) {
        out += heading("Slowest cases")
        slow.forEach { (suite, c) -> out += listOf(run("  ${clock(c.millis).padStart(7)}  ", Palette.Muted), run("$suite › ${c.id}", Palette.Text), run(if (c.tokens > 0) "  ${tokensText(c.tokens)} tokens" else "", Palette.Dim)) }
        out += blank()
    }
    // over time
    val moving = mine.map { it.suite }.filter { EvalStats.trend(runs, it, model).size > 1 }
    if (moving.isNotEmpty()) {
        out += heading("Over time (pass rate per run, oldest left, 0% to 100%)")
        moving.forEach { suite -> val t = EvalStats.trend(runs, suite, model); out += listOf(run("  ${suite.padEnd(13)}", Palette.Text), run(trail(t.map { it.rate }.takeLast(14)).padEnd(16), Palette.ChartA), run("${pct(t.first().rate).trim()} → ${pct(t.last().rate).trim()}  (${t.size} runs)", Palette.Muted)) }
    }
    return out
}

/** A row of the Results tree: a sequence ([run] null: its node) or one run (inside its sequence, or on its own). */
internal class ResultRow(val group: EvalStats.RunGroup, val run: EvalRun?) {
    val key: String get() = run?.let { "${it.at} ${it.model} ${it.suite}" } ?: "sequence ${group.id}"
    val inside: Boolean get() = run != null && group.sequence
}

/** The Results tree: the groups newest first; a sequence is a node, followed by its runs in the order they ran when it is in [open]; a run on its own is a row of its own. */
internal fun resultRows(groups: List<EvalStats.RunGroup>, open: Collection<String>): List<ResultRow> = groups.flatMap { g ->
    if (!g.sequence) listOf(ResultRow(g, g.runs.first())) else listOf(ResultRow(g, null)) + (if (g.id in open) g.runs.map { ResultRow(g, it) } else emptyList())
}

private fun shortTime(at: String) = at.substring(5, 10) + " " + at.substring(11, 16).replace('-', ':')
private fun fullTime(at: String) = at.take(10) + " " + at.drop(11).take(5).replace('-', ':')
/** A run inside a sequence: its suite, with the model only when the sequence tried several. */
private fun runInGroup(g: EvalStats.RunGroup, r: EvalRun) = if (g.models.size > 1 || r.model == EvalStats.SEARCH_ONLY) "${if (r.model == EvalStats.SEARCH_ONLY) "search only" else modelLabel(r.model)} › ${r.suite}" else r.suite

/** The right pane of Results for a sequence: when and how long, the totals, each model, and every run in the order they ran with the cases that failed. */
internal fun sequenceDetailLines(group: EvalStats.RunGroup, width: Int): List<List<Run>> {
    val out = ArrayList<List<Run>>()
    val judged = group.passed + group.failed
    val rate = if (judged == 0) 0.0 else group.passed.toDouble() / judged
    out += heading("A sequence of ${group.runs.size} runs · ${group.models.size} model${if (group.models.size == 1) "" else "s"}")
    out += note("  ${fullTime(group.runs.first().at)} to ${group.runs.last().at.drop(11).take(5).replace('-', ':')} · ${clock(group.millis)} of cases in all")
    out += listOf(run("  passed  ", Palette.Dim)) + rateBar(rate, 16) + listOf(run(" ${pct(rate)}  ", passColor(rate)), run("${group.passed} passed · ${group.failed} failed", Palette.Text))
    out += blank()
    if (group.models.isNotEmpty()) {
        out += heading("By model")
        val nameW = group.models.maxOf { modelLabel(it).length }.coerceAtMost(28)
        group.models.forEach { m ->
            val rs = group.runs.filter { it.model == m }
            val p = rs.sumOf { it.passed }; val f = rs.sumOf { it.failed }
            val r = if (p + f == 0) 0.0 else p.toDouble() / (p + f)
            out += listOf(run("  ${modelLabel(m).take(nameW).padEnd(nameW)}  ", Palette.Text)) + rateBar(r, 12) + listOf(run(" ${pct(r)}  ", passColor(r)), run("$p passed · $f failed · ${rs.size} runs · thinking ${EvalSetup.reasoning(rs.first().setup).ifBlank { "—" }}", Palette.Dim))
        }
        out += blank()
    }
    out += heading("Every run, in the order it ran (↓ picks one for its cases)")
    val labels = group.runs.map { runInGroup(group, it) }
    val labelW = labels.maxOf { it.length }.coerceAtMost(40)
    group.runs.forEachIndexed { i, r ->
        val ok = r.failed == 0
        out += listOf(run("  ${if (ok) "✓" else "✕"} ${labels[i].take(labelW).padEnd(labelW)}  ", if (ok) Palette.Green else Palette.Text), run("${r.tally()} of ${r.results.size}  ", if (ok) Palette.Muted else Palette.Orange), run(clock(r.millis), Palette.Dim))
        val failedIds = r.results.filter { !it.passed && !it.skipped }.map { it.id }
        if (failedIds.isNotEmpty()) wrapText("✕ " + failedIds.joinToString(", "), (width - 10).coerceAtLeast(30), "  ").forEach { out += listOf(run("      $it", Palette.Orange)) }
    }
    return out
}

/** The right pane of Results: one saved [run] in full: how it set up, the totals, the change since the run before, what failed and why, and every case that passed. */
internal fun runDetailLines(runs: List<EvalRun>, run: EvalRun, width: Int): List<List<Run>> {
    val w = (width - 4).coerceAtLeast(30)
    val out = ArrayList<List<Run>>()
    fun f2(x: Double) = "%.2f".format(java.util.Locale.ROOT, x)
    val ran = run.results.filter { !it.skipped }
    val rate = if (ran.isEmpty()) 0.0 else ran.count { it.passed }.toDouble() / ran.size
    out += heading("${run.suite} · ${modelLabel(run.model)}")
    out += note("  ${run.at.replace('T', ' ')} · ${clock(run.millis)} in all" + (if (run.judgeMillis > 0) " · ${clock(run.judgeMillis)} of it the judge grading" else ""))
    out += listOf(run("  passed  ", Palette.Dim)) + rateBar(rate, 16) + listOf(run(" ${pct(rate)}  ", passColor(rate)), run("${ran.count { it.passed }}/${ran.size} cases · mean score ${f2(run.score)}${run.results.count { it.skipped }.let { if (it > 0) " · $it skipped" else "" }}", Palette.Text))
    val tokens = run.results.sumOf { it.tokens }
    val trials = ran.sumOf { it.runs.coerceAtLeast(1) }
    EvalStats.wilson(ran.count { it.passed }, ran.size).let { (lo, hi) -> out += note("  95% range ${Math.round(lo * 100)}–${Math.round(hi * 100)}% from ${ran.size} cases ($trials runs)${if (tokens > 0) " · ${tokensText(if (ran.isEmpty()) 0 else tokens / ran.size)} tokens per case" else ""}${run.results.filter { it.genMillis > 0 }.let { g -> tpsText(if (g.isEmpty()) 0.0 else g.sumOf { it.genTokens } * 1000.0 / g.sumOf { it.genMillis }) }}") }
    if (run.setup.isNotBlank()) out += listOf(run("  reasoning  ", Palette.Dim), run(EvalSetup.reasoning(run.setup), Palette.Accent))
    if (run.judge.isNotBlank()) out += listOf(run("  judge      ", Palette.Dim), run(run.judge, Palette.Muted))
    if (run.cpuPercent > 0) out += listOf(run("  ⚠ ${run.cpuPercent}% of the model ran on the CPU (it did not fit in the graphics memory): its times are slower than they could be.", Palette.Orange))
    out += listOf(run("  cases      ", Palette.Dim), run("fingerprint ${run.suiteHash}", Palette.Dim))
    out += note(if (run.setup.isNotBlank()) "  setup: ${run.setup}" else "  setup: search only, no model")
    val before = runs.filter { it.suite == run.suite && it.model == run.model && it.at < run.at }.maxByOrNull { it.at }
    out += listOf(run(if (before == null) "  the first saved run of this suite on this model" else "  the run before (${before.at.replace('T', ' ')}): ${before.passed}/${before.results.size} → ${run.passed}/${run.results.size}", Palette.Dim))
    out += blank()
    val failed = run.results.filter { !it.passed && !it.skipped }
    out += heading(if (failed.isEmpty()) "Every case passed" else "Failed (${failed.size})")
    failed.forEach { c ->
        out += listOf(run("  ✕ ${c.id}", Palette.Orange), run("  ${f2(c.score)}${if (c.runs > 1) " · ${c.passes}/${c.runs} runs" else ""} · ${clock(c.millis)}", Palette.Dim))
        wrapText(c.detail, w, "    ").forEach { out += listOf(run("    $it", Palette.Muted)) }
        if (c.trace.isNotBlank()) out += listOf(run("    the whole conversation: ", Palette.Dim), run(c.trace, Palette.Accent))
    }
    val passed = run.results.filter { it.passed }
    if (passed.isNotEmpty()) {
        out += blank()
        out += heading("Passed (${passed.size})")
        passed.forEach { c -> out += listOf(run("  ✓ ${c.id.padEnd(30)}", Palette.Green), run("${f2(c.score)}  ${if (c.runs > 1) "${c.passes}/${c.runs} runs" else "1 run"}  ${clock(c.millis)}", Palette.Dim)) }
    }
    val skipped = run.results.filter { it.skipped }
    if (skipped.isNotEmpty()) { out += blank(); out += heading("Skipped by you (${skipped.size})"); skipped.forEach { out += note("  ↷ ${it.id}") } }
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
    out += listOf(run("   ${"case".padEnd(idW)} " + models.joinToString("") { variantShort(it, colW - 2).padEnd(colW) } + " mean", Palette.Dim))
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
        out += listOf(run("  ${suite.padEnd(12)} ${variantShort(model, 24).padEnd(24)} ", Palette.Text), run("█".repeat(filled), passColor(last.rate)), run("░".repeat(10 - filled) + "  ", Palette.Dim),
            run(trail(t.map { it.rate }.takeLast(12)).padEnd(14), Palette.ChartA), run("${t.size} run${if (t.size == 1) " " else "s"} · now ${pct(last.rate)}", passColor(last.rate)),
            run(if (t.size > 1) "  (${if (last.rate > t.first().rate) "+" else ""}${Math.round((last.rate - t.first().rate) * 100)} points since the first)" else "", Palette.Dim))
    }
    out += blank()
    out += heading("Latest runs")
    out += listOf(run("  ${"when".padEnd(19)} ${"suite".padEnd(12)} ${"model".padEnd(24)} passed       mean   time", Palette.Dim))
    runs.sortedByDescending { it.at }.take(20).forEach { r ->
        val rate = if (r.results.isEmpty()) 0.0 else r.passed.toDouble() / r.results.size
        out += listOf(run("  ${r.at.replace('T', ' ').padEnd(19)} ${r.suite.padEnd(12)} ${variantShort(r.model, 24).padEnd(24)} ", Palette.Muted), run(r.tally().padEnd(28), passColor(rate)), run("${"%.2f".format(java.util.Locale.ROOT, r.score)}   ", Palette.Muted), run(clock(r.millis), Palette.Dim))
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
    para("On the Run page (n) pick a suite and press Enter (or /eval <suite> in Chat; Settings → Evals does the same). The Ready screen says what will be asked of which model and which model judges. Nothing starts until you press Enter. Then you watch every round and tool call, and can pause (p), skip the case (s), stop after the case (x) or cancel (Esc). At the end you save the run or throw it away.")
    para("To compare models, run the same suite once per model (change the model in Settings → Ollama, or use arcana --eval <suite> --model <name>).", Palette.Muted)
    title("2. Compare")
    para("Results lists every saved run, newest first: the runs of a sequence sit inside it (Enter opens or closes one), in the order they ran; a sequence picked shows its totals, each model and every run with what failed, a run picked is shown in full (x deletes it). Compare lists the models best first; the one you pick (↑↓) is shown in depth on the right: its suites, how it stands against the others, what fails, the slowest cases. Space ticks a model: once any are ticked, Compare, Overview, Cases, Why it fails and History show only the ticked models (their ranks, matrix and head to head among them); Esc shows all again. Overview has the suite by model matrix, speed and search quality. Cases shows one suite case by case (≠ marks where models disagree). Why it fails counts the kinds of failure. History shows how a suite changed over time. s switches the suite on Cases.")
    title("3. Fix what fails")
    para("Settings → Evals → the suite → Enter shows each case's exact prompt and what it checks. Decide whether the case or the model is wrong: a case that no model passes is usually the case. K keeps the cases that failed as the regressions suite, so a fixed problem stays checked.")
    title("Reading the numbers")
    para("passed: cases passed in the latest run of each suite. mean: the average score, 0 to 1 (a half-passed case counts half).")
    para("Head to head: \"clear\" when the cases where two models disagree lean one way more than chance would (exact McNemar test, p < 0.05); \"could be chance\" otherwise.")
    para("95% range: where the true pass rate probably lies, counted by case (the repeats of one case are not independent). Few runs make it wide; two models whose ranges overlap are not clearly different. Settings → Evals → Runs per case raises the runs.")
    para("n/a: the suite checks search, not a chat model. – : that model has no run of the suite. * : the run covered only part of the suite.")
    para("Search: first / top 5 / top 10 is the share of questions whose right note came that high. MRR is 1 when it is always first. nDCG@10 is like MRR with a gentler fall for a lower place.")
    para("Setup: reasoning, sampling and context change what a model does; every run keeps them (Details shows them, and warns when two models were set up differently). m on the Ready screen sets the model(s) and reasoning for one run; ticking several models runs them one after another, each started by you.")
    para("Judge: answer cases are graded by the Eval judge model (Settings → Evals), which must quote its evidence; a model is not its own judge unless no other is set, and the Ready screen says so.")
    title("The suites that ship")
    para("basic (a small first check), retrieval (search only), tools-core (how a model uses the tools), answers (graded answers), safety (hidden instructions, unanswerable questions), conversation (several messages), long-context (one fact in a long log), mcp-open (real MCP servers, needs internet).")
    title("Your own cases")
    para("Your own suites are JSON files in <vault>/.arcana/evals (Settings → Evals → e opens the folder). arcana --eval-generate makes search questions from your notes.")
    title("From a terminal")
    para("arcana --eval <suite> --model <name> [--judge <name>] [--repeat n] [--compare] · arcana --eval-keep-failures · arcana --eval-generate [name]", Palette.Muted)
    return out
}

@Composable
fun EvalsScreen(app: AppContext) {
    val navigator = com.arcana.brain.app.navigation.LocalNavigator.current
    val vaultRoot = remember(app.config.vaultPath) { app.openVault().getOrNull()?.root }
    var tick by remember { mutableIntStateOf(0) }
    // a model run at a chosen reasoning level is compared as its own entry (EvalStats.byVariant)
    val allRuns = remember(tick, vaultRoot) { EvalStats.byVariant(EvalCatalog.store(vaultRoot)?.all().orEmpty()) }
    // the models ticked on Compare (Space): when any are, every analysis page (Compare, Overview, Cases, Why it fails, History) shows only them; Esc shows all again.
    // Kept while the screen is open, not saved. Search-only runs stay: they are not a model.
    val ticked = remember { mutableStateListOf<String>() }
    val runs = remember(allRuns, ticked.toList()) { if (ticked.isEmpty()) allRuns else allRuns.filter { it.model in ticked || it.model == EvalStats.SEARCH_ONLY } }
    val infos = remember(tick, vaultRoot) { EvalCatalog.overview(vaultRoot) }
    val sizes = remember(infos) { infos.associate { it.name to it.cases.size } }
    // "all suites" runs every suite that ships with Arcana (and your regressions); your other suites are run one by one
    val allNames = remember(infos) { infos.filter { it.error == null && it.cases.isNotEmpty() && (it.name in EvalCatalog.BUILT_IN || it.name == EvalCatalog.REGRESSIONS) }.map { it.name } }
    val allRow = remember(allNames, infos) { EvalCatalog.SuiteInfo(ALL_SUITES, true, null, infos.filter { it.name in allNames }.flatMap { it.cases }, null, null) }
    val listItems = remember(infos, allRow) { listOf(allRow) + infos }
    // the Run page is first; with saved runs the screen opens on Compare
    var page by remember { mutableIntStateOf(if (allRuns.isEmpty()) 0 else EvalsPage.Compare.ordinal) }
    var suiteAt by remember { mutableIntStateOf(0) }
    val output = remember { OutputState().also { it.showTop() } }
    val picker = remember { PickerState() }
    val casePicker = remember { PickerState() }
    val modelPicker = remember { PickerState() }
    val runPicker = remember { PickerState() }
    var deleting by remember { mutableStateOf<EvalRun?>(null) }
    var casesOf by remember { mutableStateOf<String?>(null) }
    val holder = app.evalRun
    var session by holder::session
    // what is being run and what follows it: a sequence of models runs one after another, each started by the user
    var plan by holder::plan
    var dialog by remember { mutableStateOf<SetupDialog?>(null) }
    val pages = EvalsPage.entries
    val current = pages[page]
    val suites = runs.map { it.suite }.distinct().sorted()
    val suite = suites.getOrNull(suiteAt.coerceIn(0, (suites.size - 1).coerceAtLeast(0)))
    val width = outputWidth()
    // a run belongs to the app (EvalRunHolder): leaving this screen does not cancel it; c cancels it, and asks first
    var confirmDiscard by remember { mutableStateOf(false) }
    // runs not saved yet (Arcana closed, the run cancelled): their journals, to continue them or save them as they are
    val unfinished = remember(tick, vaultRoot, session) { EvalCatalog.journal(vaultRoot)?.all().orEmpty().filter { e -> e.file != session?.journalFile } }
    var confirmDropJournal by remember { mutableStateOf(false) }

    /** The runs of a plan in order: every model through every suite that needs a chat model, then the suites that only search, once. */
    fun stepsOf(p: RunPlan): List<Step> {
        val needs = { n: String -> infos.firstOrNull { it.name == n }?.needsModel != false }
        return runSteps(p.suites, p.models, p.thinkings, needs).map {
            Step(it.suite, it.model, it.thinking, needs(it.suite), it.model ?: app.config.model, (it.thinking ?: app.config.thinking).ifBlank { "default" })
        }
    }
    /** Gets step [at] of a plan ready (not started). */
    fun prepare(suites: List<String>, caseId: String?, level: String?, models: List<String> = emptyList(), thinkings: List<String?> = listOf("default"), auto: Boolean = false, at: Int = 0, tallies: List<StepTally> = emptyList(), repeat: Int = 0, parallel: Int = 1, sequenceId: String = "") {
        val p0 = RunPlan(suites, caseId, level, models, thinkings, auto, at, tallies, repeat, parallel, sequenceId)
        val p = if (sequenceId.isEmpty() && stepsOf(p0).size > 1) RunPlan(suites, caseId, level, models, thinkings, auto, at, tallies, repeat, parallel, com.arcana.brain.core.eval.EvalStore.now()) else p0
        val steps = stepsOf(p)
        val step = steps.getOrNull(at) ?: return
        val loaded = runCatching { EvalCatalog.load(step.suite, vaultRoot) }.getOrElse { navigator.showToast(it.message ?: "Cannot read the suite.", true); return }
        val chosen = if (caseId == null) loaded else loaded.copy(cases = loaded.cases.filter { it.id == caseId })
        if (chosen.cases.none { level == null || it.level == level }) { navigator.showToast("${step.suite} has no case to run${level?.let { " at the $it level" } ?: ""}.", true); return }
        plan = p
        session = EvalSession(
            app, chosen, level, vaultRoot, save = caseId == null && level == null, modelOverride = step.model, thinkingOverride = step.thinking, upNext = steps.drop(at + 1).map { it.label() },
            upNextRuns = steps.drop(at + 1).map { com.arcana.brain.app.NextRun(it.suite, it.model, it.thinking, it.needsModel) },
            stepPlan = if (steps.size > 1) steps.map { st -> StepTally(st.label(), infos.firstOrNull { it.name == st.suite }?.cases?.size ?: 0) } else emptyList(), finished = tallies,
            casesBefore = if (steps.size > 1) steps.take(at).sumOf { st -> infos.firstOrNull { it.name == st.suite }?.cases?.size ?: 0 } else 0,
            casesAll = if (steps.size > 1) steps.sumOf { st -> infos.firstOrNull { it.name == st.suite }?.cases?.size ?: 0 } else 0,
            sequence = if (steps.size > 1) "run ${at + 1} of ${steps.size} · ${step.label()}" else null, sequenceAuto = auto && steps.size > 1,
            repeatOverride = repeat.takeIf { it > 0 }, parallel = parallel, sequenceId = p.sequenceId,
        )
    }
    fun runOne(name: String, caseId: String? = null, level: String? = null) = prepare(listOf(name), caseId, level)
    /** Gets an unfinished run ready to go on: the cases it finished are kept, the ones that could not run and the ones never reached are asked. */
    fun continueRun(e: com.arcana.brain.core.eval.EvalJournal.Entry) {
        val loaded = runCatching { EvalCatalog.load(e.head.suite, vaultRoot) }.getOrElse { navigator.showToast(it.message ?: "Cannot read the suite.", true); return }
        val kept = e.results.filter { r -> !r.error && loaded.cases.any { it.id == r.id } }
        val model = e.head.model.takeIf { it != "none" }
        plan = RunPlan(listOf(e.head.suite), null, null, listOfNotNull(model), listOf(e.head.thinking), false)
        session = EvalSession(app, loaded, null, vaultRoot, save = true, modelOverride = model, thinkingOverride = e.head.thinking, resume = kept, resumeFile = e.file)
    }
    /** After a run: the next step of the sequence, ready (not started), or the end of it. */
    fun afterRun(saved: String?) {
        val p = plan; val steps = p?.let { stepsOf(it) }.orEmpty()
        if (p != null && p.at < steps.size - 1) { navigator.showToast((saved ?: "") + " Next: ${steps[p.at + 1].label()}. Press Enter to start it."); prepare(p.suites, p.caseId, p.level, p.models, p.thinkings, p.auto, p.at + 1, repeat = p.repeat, parallel = p.parallel, tallies = p.tallies + session!!.tally(steps[p.at].label()), sequenceId = p.sequenceId) }
        else {
            val many = p?.let { steps.size > 1 } == true
            if (many) { navigator.showToast("The whole sequence is finished: ${steps.size} runs, all saved. Here is the comparison.", false); page = EvalsPage.Compare.ordinal }
            else if (saved != null) navigator.showToast(saved)
            session = null; plan = null
        }
    }
    // a sequence that was started with "the next run starts by itself": when a run is done it is saved and the next one starts, in front of the user, who can cancel at any time
    val phaseNow = session?.phase
    LaunchedEffect(session, phaseNow) {
        val s = session; val p = plan
        if (s != null && p != null && p.auto && phaseNow == EvalSession.Phase.Done && s.stoppedEarly == null && p.at < stepsOf(p).size - 1) {
            delay(2000)
            if (session === s) {
                val ok = s.saveRun(); tick++
                val next = stepsOf(p)[p.at + 1]
                navigator.showToast((if (ok) "Saved. " else "") + "Starting ${next.label()}.")
                prepare(p.suites, p.caseId, p.level, p.models, p.thinkings, true, p.at + 1, p.tallies + s.tally(stepsOf(p)[p.at].label()), p.repeat, p.parallel, p.sequenceId)
                session?.start()
            }
        }
    }
    fun openSetup(s: EvalSession) {
        val installed = when (val c = app.connection) { is com.arcana.brain.app.Connection.Online -> c.models; is com.arcana.brain.app.Connection.ModelMissing -> c.models; else -> emptyList() }.filter { !it.lowercase().contains("embed") }
        if (installed.isEmpty()) { navigator.showToast("Ollama lists no models: is it running? (Settings → Ollama)", true); return }
        val ticked = mutableStateListOf<String>().also { t -> (plan?.models?.ifEmpty { null } ?: listOf(s.model)).forEach { m -> if (m in installed) t += m } }
        val levels = plan?.thinkings.orEmpty().map { EvalSetup.THINKING.indexOf(it ?: "").coerceAtLeast(0) }
        dialog = SetupDialog(installed, ticked, PickerState(), levels.firstOrNull() ?: EvalSetup.THINKING.indexOf("default"), plan?.auto ?: true, plan?.repeat ?: 0, plan?.parallel ?: 1)
            .also { d -> if (levels.size > 1) d.levels += levels }
    }

    // /eval from Chat: the suite is shown ready here; it starts only when the user presses Enter
    val asked = app.evalRequest
    LaunchedEffect(asked) {
        if (asked != null) { app.evalRequest = null; page = 0; casesOf = null; if (asked.suite.isNotEmpty()) runOne(asked.suite, asked.caseId, asked.level) }
    }

    // the list on Compare keeps every model (to tick and untick them); the pages compare the ticked ones
    val models = remember(allRuns) { EvalStats.models(allRuns) }
    remember(models) { ticked.retainAll(models.toSet()); true }
    val compared = if (ticked.isEmpty()) models else models.filter { it in ticked }
    val chosenModel = modelPicker.selected(models) { it }
    // the chosen model in depth, against the ticked ones (a model not ticked is still shown, against them)
    val detailRuns = if (chosenModel == null || ticked.isEmpty() || chosenModel in ticked) runs else runs + allRuns.filter { it.model == chosenModel }
    // Results is a tree: a sequence is a node with its runs inside (the newest sequence starts open; Enter or Space opens and closes one)
    val groups = remember(allRuns) { EvalStats.groups(allRuns) }
    val openSequences = remember { mutableStateListOf<String>().also { l -> groups.firstOrNull { it.sequence }?.let { l += it.id } } }
    val resultRows = resultRows(groups, openSequences)
    val chosenRow = runPicker.selected(resultRows) { it.key }
    val chosenRun = chosenRow?.run
    val chosenGroup = chosenRow?.takeIf { it.run == null }?.group
    // the split Compare view: the models on the left, the chosen one in depth on the right (stacked when the window is narrow)
    val split = LocalContentWidth.current >= 100
    val listPercent = app.config.evalsListPercent.coerceIn(LIBRARY_LIST_MIN, LIBRARY_LIST_MAX)
    val detailWidth = if (split) (LocalContentWidth.current * (100 - listPercent) / 100 - 7).coerceAtLeast(40) else width
    fun resizeList(delta: Int) {
        if (!split) return navigator.showToast("The models and the details share the window only when it is at least 100 columns wide.", false)
        val next = (listPercent + delta).coerceIn(LIBRARY_LIST_MIN, LIBRARY_LIST_MAX)
        if (next == listPercent) return navigator.showToast("The models list is already at its ${if (delta < 0) "narrowest" else "widest"}: $listPercent %.", false)
        app.update(app.config.copy(evalsListPercent = next))
        navigator.showToast("Models $next %, details ${100 - next} % ([ narrower, ] wider; Settings → Evals → Compare list width sets it too).", false)
    }
    // a new choice shows its details from the top in the same frame (an effect would run after the frame, so the new text was first drawn at the old scroll position)
    remember(chosenModel, chosenRow?.key, page) { output.showTop(); true }
    val lines = remember(runs, detailRuns, sizes, page, suite, width, chosenModel, detailWidth, chosenRun, chosenGroup) {
        when (current) {
            EvalsPage.Run -> emptyList()
            EvalsPage.Results -> if (chosenGroup != null) sequenceDetailLines(chosenGroup, detailWidth) else if (chosenRun == null) emptyEvalsLines() else runDetailLines(allRuns, chosenRun, detailWidth)
            EvalsPage.Compare -> if (chosenModel == null) compareLines(runs, sizes, width) else modelDetailLines(detailRuns, sizes, chosenModel, detailWidth)
            EvalsPage.Overview -> compareLines(runs, sizes, width)
            EvalsPage.Cases -> casesLines(runs, suite, width)
            EvalsPage.Failures -> failureLines(runs, width)
            EvalsPage.History -> historyLines(runs, width)
            EvalsPage.Help -> helpLines(width)
        }.map { rs -> Line(rs.joinToString("") { it.text }, runs = rs) }
    }
    val ses = session
    val casesInfo = casesOf?.let { n -> infos.firstOrNull { it.name == n } }
    com.arcana.brain.app.navigation.KeyHelp(when {
        ses != null && dialog != null -> evalSetupHelp()
        ses != null -> when (ses.phase) {
            EvalSession.Phase.Ready -> evalReadyHelp()
            EvalSession.Phase.Running -> evalRunningHelp(false)
            EvalSession.Phase.Paused -> evalRunningHelp(true)
            EvalSession.Phase.Done -> evalDoneHelp(ses.save)
            else -> null
        }
        current == EvalsPage.Run && casesInfo != null -> evalCasesHelp()
        current == EvalsPage.Run -> evalRunPageHelp()
        current == EvalsPage.Compare && chosenModel != null -> evalCompareHelp()
        current == EvalsPage.Results && chosenRow != null -> evalResultsHelp()
        else -> evalsScreenHelp()
    })
    when {
        ses != null -> when (ses.phase) {
            EvalSession.Phase.Ready -> if (dialog != null) Hints("↑↓  move", "Space  tick a model", "t T  reasoning", "l  tick a level", "a  next runs", "r  runs per case", "c  cases at once", "Enter  use this", "Esc  cancel") else Hints("Enter  start the run", "m  model and reasoning", "Esc  back, nothing runs")
            EvalSession.Phase.Running -> if (ses.confirmCancel) Hints("y  cancel the run", "any other key  keep going") else Hints("p  pause", if (ses.parallel > 1) "s  (off: cases at once)" else "s  skip this case", "x  stop after this case", "c  cancel (asks first)")
            EvalSession.Phase.Paused -> if (ses.confirmCancel) Hints("y  cancel the run", "any other key  keep going") else Hints("p  resume", if (ses.parallel > 1) "s  (off: cases at once)" else "s  skip this case", "x  stop after this case", "c  cancel (asks first)")
            EvalSession.Phase.Done -> if (confirmDiscard) Hints("y  discard it for good", "any other key  keep it") else Hints(if (ses.save) "Enter  SAVE this run" else "Enter  leave", "d  discard it (asks first)")
            else -> Hints("Esc  back")
        }
        current == EvalsPage.Run && casesInfo != null -> Hints("↑↓  choose a case", "Enter  run this case alone", "a  run the whole suite", "Esc  back to the suites")
        current == EvalsPage.Run -> Hints("↑↓  choose a suite", "Enter  get it ready to run", "c  its cases and exact prompts", "←→  page", "K  keep failed cases")
        current == EvalsPage.Results && chosenRow != null -> if (deleting != null) Hints("y  delete this run", "any other key  keep it") else if (chosenGroup != null) Hints("↑↓  choose", "Enter  ${if (chosenGroup.id in openSequences) "close" else "open"} the sequence", "[ ]  list width", "PgUp PgDn  scroll the details", "←→  page") else Hints("↑↓  choose a run", "[ ]  list width", "PgUp PgDn  scroll the details", "x  delete it", "←→  page", "n  run a suite")
        current == EvalsPage.Compare && chosenModel != null -> Hints("↑↓  choose a model", "Space  tick to compare", *(if (ticked.isNotEmpty()) arrayOf("Esc  show all") else emptyArray()), "[ ]  list width", "PgUp PgDn  scroll the details", "←→  page", "n  run a suite", "K  keep failed cases", "r  reload the runs")
        else -> Hints("←→  page", "↑↓  scroll", *(if (ticked.isNotEmpty() && current != EvalsPage.Run && current != EvalsPage.Results && current != EvalsPage.Help) arrayOf("Esc  show all models") else emptyArray()), "n  run a suite", "s  next suite", "K  keep failed cases", "r  reload the runs")
    }
    fun listKey(key: Key): Boolean {
        val row = picker.selected(listItems) { it.name }
        return when {
            picker.handle(key, listItems) { it.name } -> true
            key == Key.Enter && row === allRow -> { if (allNames.isEmpty()) navigator.showToast("No suite can be read.", true) else prepare(allNames, null, null, emptyList(), listOf("default"), auto = true); true }
            key == Key.Enter && row != null -> { if (row.cases.isEmpty()) navigator.showToast("${row.name} cannot be read: ${row.error ?: "it has no cases"}", true) else runOne(row.name); true }
            key.char == 'c' && row === allRow -> { navigator.showToast("Pick one suite to see its cases.", false); true }
            key.char == 'c' && row != null -> { if (row.cases.isEmpty()) navigator.showToast("${row.name} cannot be read: ${row.error ?: "it has no cases"}", true) else { casePicker.reset(); casesOf = row.name }; true }
            else -> false
        }
    }
    KeyHandler { key ->
        val s = session
        val d = dialog
        when {
            deleting != null -> { val r = deleting; if (key.char == 'y' && r != null) { val gone = EvalCatalog.store(vaultRoot)?.delete(r) == true; tick++; navigator.showToast(if (gone) "Deleted: that run is gone from the vault." else "Could not delete it.", !gone) }; deleting = null; true }
            d != null -> when {
                key.char == ' ' && !d.picker.filtering -> { d.picker.selected(d.models) { it }?.let { m -> if (m in d.ticked) d.ticked.remove(m) else d.ticked.add(m) }; true }
                key.char == 't' && !d.picker.filtering -> { d.thinking = (d.thinking + 1) % EvalSetup.THINKING.size; true }
                key.char == 'a' && !d.picker.filtering -> { d.auto = !d.auto; true }
                key.char == 'l' && !d.picker.filtering -> { if (!d.levels.remove(d.thinking)) d.levels += d.thinking; true }
                key.char == 'r' && !d.picker.filtering -> { d.repeat = (d.repeat + 1) % 4; true }
                key.char == 'c' && !d.picker.filtering -> { d.parallel = d.parallel % 4 + 1; true }
                key.char == 'T' && !d.picker.filtering -> { d.thinking = (d.thinking - 1).mod(EvalSetup.THINKING.size); true }
                d.picker.handle(key, d.models) { it } -> true
                key == Key.Enter -> {
                    val chosen = d.models.filter { it in d.ticked }.ifEmpty { listOfNotNull(d.picker.selected(d.models) { it }) }
                    val p = plan
                    dialog = null
                    if (p != null && chosen.isNotEmpty()) prepare(p.suites, p.caseId, p.level, chosen, d.chosenLevels(), d.auto, repeat = d.repeat, parallel = d.parallel)
                    true
                }
                key == Key.Escape -> { dialog = null; true }
                else -> true
            }
            // a run under way or ready: its own keys, as on the Settings page
            s != null -> when (s.phase) {
                EvalSession.Phase.Ready -> when { key == Key.Enter -> { s.start(); true }; key.char == 'm' -> { openSetup(s); true }; key == Key.Escape -> { session = null; plan = null; true }; else -> false }
                EvalSession.Phase.Running, EvalSession.Phase.Paused -> when {
                    s.confirmCancel -> { if (key.char == 'y') { s.cancel(); s.confirmCancel = false } else s.confirmCancel = false; true }
                    key.char == 'p' -> { s.togglePause(); true }
                    key.char == 's' -> { s.skipCase(); true }
                    key.char == 'x' -> { s.stopAfterCase(); true }
                    key.char == 'c' -> { s.confirmCancel = true; true }
                    else -> false
                }
                EvalSession.Phase.Done -> when {
                    confirmDiscard -> {
                        confirmDiscard = false
                        if (key.char == 'y') { s.discard(); tick++; navigator.showToast("Discarded: this run was not saved." + if (plan?.let { stepsOf(it).size - it.at > 1 } == true) " The rest of the sequence was dropped." else ""); session = null; plan = null }
                        true
                    }
                    key == Key.Enter || key.char == 's' -> {
                        val ok = s.saveRun()
                        tick++
                        afterRun(if (ok) "Saved: it is on Compare and History now." else if (!s.save) "A single case is not saved as a run." else "Nothing was saved (no vault is chosen).")
                        true
                    }
                    key.char == 'd' -> { confirmDiscard = s.save; if (!s.save) { s.discard(); tick++; session = null; plan = null }; true }
                    else -> false
                }
                else -> if (key == Key.Escape || key == Key.Enter) {
                    if (s.journalFile != null && s.results.any { !it.error }) navigator.showToast("The ${s.results.count { !it.error }} finished cases are kept: the Run page offers to continue this run (u) or save it as it is (U).")
                    tick++; session = null; plan = null; true
                } else false
            }
            current == EvalsPage.Run && casesInfo != null -> {
                val row = casePicker.selected(casesInfo.cases) { it.id }
                when {
                    casePicker.handle(key, casesInfo.cases) { it.id } -> true
                    key == Key.Escape -> { casesOf = null; true }
                    (key == Key.Enter || key.char == 'r') && row != null -> { runOne(casesInfo.name, row.id); true }
                    key.char == 'a' -> { runOne(casesInfo.name); true }
                    else -> false
                }
            }
            current == EvalsPage.Run && confirmDropJournal -> { confirmDropJournal = false; val e = unfinished.firstOrNull(); if (key.char == 'y' && e != null) { EvalCatalog.journal(vaultRoot)?.delete(e.file); tick++; navigator.showToast("Thrown away: that unfinished run is gone.") }; true }
            current == EvalsPage.Run && unfinished.isNotEmpty() && key.char == 'u' -> { continueRun(unfinished.first()); true }
            current == EvalsPage.Run && unfinished.isNotEmpty() && key.char == 'U' -> {
                val e = unfinished.first(); val j = EvalCatalog.journal(vaultRoot)
                if (e.results.isEmpty()) navigator.showToast("Nothing finished in that run: there is nothing to save.", true)
                else { EvalCatalog.store(vaultRoot)?.save(j!!.asRun(e)); j!!.delete(e.file); tick++; navigator.showToast("Saved as it is: ${e.results.size} cases of ${e.head.suite} (marked * as a part of the suite).") }
                true
            }
            current == EvalsPage.Run && unfinished.isNotEmpty() && key.char == 'X' -> { confirmDropJournal = true; true }
            current == EvalsPage.Run && listKey(key) -> true
            current == EvalsPage.Results && chosenGroup != null && (key == Key.Enter || key.char == ' ') -> { if (!openSequences.remove(chosenGroup.id)) openSequences += chosenGroup.id; true }
            current == EvalsPage.Results && resultRows.isNotEmpty() && (key.char == '[' || key.char == ']') -> { resizeList(if (key.char == ']') 5 else -5); true }
            current == EvalsPage.Results && resultRows.isNotEmpty() && (key == Key.PageUp || key == Key.PageDown || key == Key.Home || key == Key.End) -> { output.handle(key, emptyList(), letters = false); true }
            current == EvalsPage.Results && chosenRun != null && key.char == 'x' -> { deleting = chosenRun; true }
            current == EvalsPage.Results && resultRows.isNotEmpty() && runPicker.handle(key, resultRows) { it.key } -> true
            current == EvalsPage.Compare && models.isNotEmpty() && (key.char == '[' || key.char == ']') -> { resizeList(if (key.char == ']') 5 else -5); true }
            // paging keys scroll the details only: the list takes the arrows, so the two never move together
            current == EvalsPage.Compare && models.isNotEmpty() && (key == Key.PageUp || key == Key.PageDown || key == Key.Home || key == Key.End) -> { output.handle(key, emptyList(), letters = false); true }
            current == EvalsPage.Compare && chosenModel != null && key.char == ' ' -> {
                if (!ticked.remove(chosenModel)) ticked += chosenModel
                navigator.showToast(if (ticked.isEmpty()) "All models are compared again." else "Comparing ${ticked.size} of ${models.size}: ${ticked.joinToString { variantLabel(it) }}. Esc shows all.", false)
                true
            }
            ticked.isNotEmpty() && key == Key.Escape && current in setOf(EvalsPage.Compare, EvalsPage.Overview, EvalsPage.Cases, EvalsPage.Failures, EvalsPage.History) -> { ticked.clear(); navigator.showToast("All models are compared again.", false); true }
            current == EvalsPage.Compare && models.isNotEmpty() && modelPicker.handle(key, models) { it } -> true
            output.handle(key, emptyList(), letters = false) -> true
            key == Key.Right || key == Key.Tab -> { page = (page + 1).mod(pages.size); output.showTop(); true }
            key == Key.Left || key == Key.BackTab -> { page = (page - 1).mod(pages.size); output.showTop(); true }
            key.char == 's' && suites.isNotEmpty() -> { suiteAt = (suiteAt + 1).mod(suites.size); output.showTop(); true }
            key.char == 'r' -> { tick++; output.showTop(); true }
            key.char == 'n' -> { page = 0; casesOf = null; true }
            key.char == 'K' -> { val (text, bad) = EvalCatalog.keepFailuresMessage(vaultRoot); navigator.showToast(text, bad); true }
            else -> false
        }
    }
    val dlg = dialog
    if (ses != null && dlg != null) {
        Stack {
            ScreenHeader("Evals › Run setup", "Choose the models and the reasoning for this run only (the chat model and the Chat settings stay as they are).")
            VGap()
            Panel("Models · Space ticks; each ticked model is run in turn, one after the other") {
                Picker(
                    dlg.models, dlg.picker, label = { it }, rows = dlg.models.size.coerceIn(3, bodyRows(extra = 14)),
                    icon = { if (it in dlg.ticked) "☑" else "☐" }, iconColor = { if (it in dlg.ticked) Palette.Green else Palette.Dim },
                    labelColor = { if (it in dlg.ticked) Palette.Green else Palette.Text },
                    meta = { if (it == app.config.model) "current chat model" else "" },
                )
            }
            Panel("Next runs · a changes it") {
                Row {
                    Label(" ")
                    if (dlg.auto) Label(" ◉ start by themselves (saved, then the next after 2 s) ", color = Palette.Ink, background = Palette.Cta, textStyle = TextStyle.Bold) else Label(" ○ start by themselves ", color = Palette.Dim)
                    Label(" ")
                    if (!dlg.auto) Label(" ◉ ask me before each run ", color = Palette.Ink, background = Palette.Cta, textStyle = TextStyle.Bold) else Label(" ○ ask me before each run ", color = Palette.Dim)
                }
                Label("Only matters when more than one run follows (several models or suites). Either way you see each run and can cancel the whole sequence with Esc.", color = Palette.Dim, wrap = true)
            }
            Panel("Runs per case · r changes it      Cases at once · c changes it") {
                Row {
                    Label(" ")
                    listOf(0, 1, 2, 3).forEach { v ->
                        val text = if (v == 0) "as set (${app.config.evalRepeats.coerceAtLeast(1)})" else "at least $v"
                        if (v == dlg.repeat) Label(" ◉ $text ", color = Palette.Ink, background = Palette.Cta, textStyle = TextStyle.Bold) else Label(" ○ $text ", color = Palette.Dim)
                        Label(" ")
                    }
                    Label("   ")
                    (1..4).forEach { v ->
                        val text = if (v == 1) "one at a time" else "$v at once"
                        if (v == dlg.parallel) Label(" ◉ $text ", color = Palette.Ink, background = Palette.Cta, textStyle = TextStyle.Bold) else Label(" ○ $text ", color = Palette.Dim)
                        Label(" ")
                    }
                }
                Label("More runs per case make a score steadier (a model varies, and the answers suite asks once by default) but take that many times as long. Several cases at once are faster only when Ollama allows it (OLLAMA_NUM_PARALLEL); their times per case are then not comparable, the run says so, and a single case cannot be skipped.", color = Palette.Dim, wrap = true)
            }
            Panel("Reasoning · t next, T back · l ticks a level: each model runs at every ticked one") {
                // the chosen option is a filled, bold chip; the others are dim, so a change is seen at once
                Row {
                    Label(" ")
                    EvalSetup.THINKING.withIndex().forEach { (i, v) ->
                        val text = if (v.isEmpty()) "as Chat (${app.config.thinking.ifBlank { "default" }})" else if (v == "default") "model default" else v
                        // with levels ticked: each ticked one is a filled chip with ✓, and the cursor (t T) is lit; with none, the cursor is the one level used
                        val on = if (dlg.levels.isEmpty()) i == dlg.thinking else i in dlg.levels
                        val mark = if (dlg.levels.isEmpty()) (if (on) "◉" else "○") else (if (on) "✓" else "○")
                        if (on) Label(" $mark $text ", color = Palette.Ink, background = if (i == dlg.thinking && dlg.levels.isNotEmpty()) Palette.Accent else Palette.Cta, textStyle = TextStyle.Bold)
                        else Label(" $mark $text ", color = if (i == dlg.thinking) Palette.Accent else Palette.Dim, textStyle = if (i == dlg.thinking) TextStyle.Bold else TextStyle.Unspecified)
                        Label(" ")
                    }
                }
                Label("Reasoning changes what a model does, so the run keeps it and the screens show it. A level a model does not list (low, medium, high) is not sent: the model decides. Sampling and context come from Settings → Ollama.", color = Palette.Dim, wrap = true)
                val nLevels = dlg.chosenLevels().size
                Label("${dlg.ticked.size} model${if (dlg.ticked.size == 1) "" else "s"} ticked" + (if (nLevels > 1) " × $nLevels reasoning levels (${dlg.chosenLevels().joinToString { it ?: "as Chat" }}): each model runs at each level, and Compare shows every pair as its own entry" else "") + ". Enter uses them: the first run is then ready, and it starts when you press Enter on its Ready screen.", color = Palette.Muted, wrap = true)
            }
        }
        return
    }
    if (ses != null) {
        Stack {
            EvalRunView(ses, "Evals")
            if (confirmDiscard) Warning("Discard this finished run for good? Its results are lost.   y discard · any other key keep it")
        }
        return
    }
    Stack {
        ScreenHeader("Evals", "${allRuns.size} saved run${if (allRuns.size == 1) "" else "s"} · ${if (ticked.isEmpty()) "${models.size} model${if (models.size == 1) "" else "s"}" else "comparing ${ticked.size} of ${models.size} models (Esc shows all)"} · ${current.about}")
        VGap()
        TabBar(pages.map { it.title }, page)
        VGap()
        if (current == EvalsPage.Run) {
            if (casesInfo == null && unfinished.isNotEmpty()) {
                Panel("Not saved yet · u continues the first · U saves it as it is · X throws it away") {
                    unfinished.take(3).forEachIndexed { i, e ->
                        val total = infos.firstOrNull { it.name == e.head.suite }?.cases?.size ?: 0
                        val ok = e.results.count { !it.error }
                        Label("${if (i == 0) "▶" else " "} ${e.head.suite} · ${modelLabel(e.head.model)}${e.head.thinking?.let { " · reasoning $it" } ?: ""} · started ${e.head.at.replace('T', ' ')} · $ok of $total cases finished" + (e.results.count { it.error }.let { if (it > 0) " · $it could not run (asked again)" else "" }), color = if (i == 0) Palette.Cta else Palette.Muted)
                    }
                    if (unfinished.size > 3) Label("  and ${unfinished.size - 3} more (the keys act on the first)", color = Palette.Dim)
                    if (confirmDropJournal) Label("Throw the first one away for good?  y yes · any other key no", color = Palette.Orange)
                }
            }
            if (casesInfo == null) {
                Panel("Suites · pick one, Enter gets it ready (nothing starts yet)") {
                    Picker(
                        listItems, picker, label = { it.name }, rows = listItems.size.coerceIn(3, bodyRows(extra = 24)),
                        icon = { if (it === allRow) "▶" else suiteMark(it) }, iconColor = { if (it === allRow) Palette.Cta else suiteColor(it) },
                        labelColor = { if (it === allRow) Palette.Cta else Palette.Text },
                        meta = { i -> if (i === allRow) "${allNames.size} suites · ${allRow.cases.size} cases · one after another" else (if (i.error != null) "cannot be read" else "${i.cases.size} cases · ${suiteNeeds(i)}") + " · " + (i.last?.let { r -> "${r.tally()} · ${"%.2f".format(java.util.Locale.ROOT, r.score)} · ${r.model}" } ?: "never run") },
                    )
                }
                val picked = picker.selected(listItems) { it.name }
                if (picked === allRow) {
                    Panel("Details · all suites") {
                        Label("Runs every suite that ships with Arcana${if (EvalCatalog.REGRESSIONS in allNames) " and your regressions" else ""}: ${allNames.joinToString(", ")}.", color = Palette.Text, wrap = true)
                        Label("Enter gets the whole set ready. m then picks the model(s) and the reasoning: with several models each goes through every suite in turn (a suite that only searches is run once). Every run is saved, and the next starts by itself after 2 seconds; you watch each one and can pause, skip, stop or cancel (c cancels the whole sequence).", color = Palette.Muted, wrap = true)
                        Label("mcp-open needs the internet. Counting each case's repeats, the set is about ${allNames.sumOf { n -> infos.first { it.name == n }.repeats }} runs per model: it takes a long time on a large model, so start with a small one.", color = Palette.Dim, wrap = true)
                    }
                } else EvalDetails(picked, onRunPage = true)
            } else {
                val cases = casesInfo.cases
                Panel("Cases of ${casesInfo.name} · each asked of ${app.config.model} exactly as written") {
                    Picker(
                        cases, casePicker, label = { c -> "${cases.indexOf(c) + 1}. ${c.id}" }, rows = cases.size.coerceIn(3, bodyRows(extra = 26)),
                        icon = { c -> val r = casesInfo.last?.results?.firstOrNull { it.id == c.id }; if (r == null) "○" else if (r.passed) "✓" else "✕" },
                        iconColor = { c -> val r = casesInfo.last?.results?.firstOrNull { it.id == c.id }; if (r == null) Palette.Dim else if (r.passed) Palette.Green else Palette.Orange },
                        meta = { c -> "${c.level}${if (c.repeat > 1) " ×${c.repeat}" else ""} · " + c.prompt.replace(Regex("\\s+"), " ").take(60) },
                    )
                }
                val chosen = casePicker.selected(cases) { it.id }
                EvalCaseDetails(chosen, casesInfo.last?.results?.firstOrNull { it.id == chosen?.id })
            }
        } else if (current == EvalsPage.Results && chosenRow != null) {
            // run names are long (date, suite, model): this list is never narrower than 40 %
            val rPercent = listPercent.coerceAtLeast(40)
            val rowsOf = outputRows(fixed = if (split) 8 else 8 + 12 + 5, notice = null) - (if (deleting != null) 3 else 0)
            val listPanel: @Composable () -> Unit = {
                Panel("Saved runs · newest first") {
                    fun rate(p: Int, f: Int) = if (p + f == 0) 0.0 else p.toDouble() / (p + f)
                    Picker(
                        resultRows, runPicker, rows = (if (split) bodyRows(extra = 14) else 8).coerceIn(3, 24), total = allRuns.size,
                        label = { row ->
                            val r = row.run
                            when {
                                r == null -> "${shortTime(row.group.startedAt)} " + (row.group.models.singleOrNull()?.let { modelLabel(it) } ?: "${row.group.models.size} models")
                                row.inside -> runInGroup(row.group, r)
                                else -> "${shortTime(r.at)} ${r.suite}"
                            }
                        },
                        indent = { row -> if (row.inside) 1 else 0 },
                        icon = { row -> val r = row.run; if (r == null) (if (row.group.id in openSequences) "▾" else "▸") else if (r.failed == 0) "●" else "◐" },
                        iconColor = { row -> val r = row.run; if (r == null) passColor(rate(row.group.passed, row.group.failed)) else passColor(rate(r.passed, r.failed)) },
                        labelColor = { row -> if (row.run == null) Palette.Accent else Palette.Text },
                        meta = { row ->
                            val r = row.run
                            when {
                                r == null -> "${row.group.runs.size} runs · ${row.group.passed} passed · ${row.group.failed} failed"
                                row.inside -> "${shortTime(r.at).substring(6)} · ${r.tally()}"
                                else -> "${modelLabel(r.model).take(16)} · thinking ${EvalSetup.reasoning(r.setup).ifBlank { "?" }} · ${r.tally()}"
                            }
                        },
                    )
                }
            }
            val runPanel: @Composable () -> Unit = {
                Panel(if (chosenRun == null) "Sequence · ${chosenGroup?.runs?.size} runs" else "Run · ${chosenRun.suite} · ${modelLabel(chosenRun.model)}") {
                    if (deleting != null) Warning("Delete this saved run for good? It disappears from every page.   y delete · any other key keep it")
                    ScrollView(lines, rowsOf, output)
                }
            }
            if (split) {
                val total = LocalContentWidth.current
                Row(Modifier.fillMaxWidth()) {
                    Box(Modifier.weight(rPercent.toFloat())) { CompositionLocalProvider(LocalContentWidth provides (total * rPercent / 100 - 1).coerceAtLeast(20)) { listPanel() } }
                    HGap()
                    Box(Modifier.weight((100 - rPercent).toFloat())) { CompositionLocalProvider(LocalContentWidth provides (total * (100 - rPercent) / 100 - 1).coerceAtLeast(20)) { runPanel() } }
                }
            } else { listPanel(); runPanel() }
        } else if (current == EvalsPage.Compare && chosenModel != null) {
            val rowsOf = outputRows(fixed = if (split) 8 else 8 + models.size + 5)
            val matrix = miniMatrixLines(runs, sizes, compared, LocalContentWidth.current * listPercent / 100 - 6)
            val modelPanel: @Composable () -> Unit = {
                if (split && matrix.isNotEmpty()) Stack {
                    Panel(if (ticked.isEmpty()) "Models · best first · Space ticks to compare" else "Models · ✓ ${ticked.size} compared · Esc all") {
                        Picker(
                            models, modelPicker, label = { variantLabel(it) }, rows = models.size.coerceIn(2, 12),
                            icon = { m -> if (m in ticked) "✓" else "${models.indexOf(m) + 1}" }, iconColor = { m -> if (m in ticked) Palette.Accent else Palette.Muted },
                            meta = { m -> EvalStats.summary(allRuns, m).let { sm -> "${Math.round(sm.rate * 100)}%" } },
                            metaColor = { m -> passColor(EvalStats.summary(allRuns, m).rate) },
                        )
                    }
                    Panel("Suite by model") { matrix.forEach { rs -> Row { rs.forEach { r -> Label(r.text, color = r.color) } } } }
                } else Panel(if (ticked.isEmpty()) "Models · best first · Space ticks to compare" else "Models · ✓ ${ticked.size} compared · Esc all") {
                    Picker(
                        models, modelPicker, label = { variantLabel(it) }, rows = models.size.coerceIn(2, 12),
                        icon = { m -> if (m in ticked) "✓" else "${models.indexOf(m) + 1}" }, iconColor = { m -> if (m in ticked) Palette.Accent else Palette.Muted },
                        meta = { m -> EvalStats.summary(allRuns, m).let { sm -> "${Math.round(sm.rate * 100)}%" } },
                        metaColor = { m -> passColor(EvalStats.summary(allRuns, m).rate) },
                    )
                }
            }
            val detailPanel: @Composable () -> Unit = { Panel("Details · ${variantLabel(chosenModel)}") { ScrollView(lines, rowsOf, output) } }
            if (split) {
                val total = LocalContentWidth.current
                Row(Modifier.fillMaxWidth()) {
                    Box(Modifier.weight(listPercent.toFloat())) { CompositionLocalProvider(LocalContentWidth provides (total * listPercent / 100 - 1).coerceAtLeast(20)) { modelPanel() } }
                    HGap()
                    Box(Modifier.weight((100 - listPercent).toFloat())) { CompositionLocalProvider(LocalContentWidth provides (total * (100 - listPercent) / 100 - 1).coerceAtLeast(20)) { detailPanel() } }
                }
            } else { modelPanel(); detailPanel() }
        } else Panel(current.title) {
            ScrollView(lines, outputRows(fixed = 8), output)
        }
    }
}
