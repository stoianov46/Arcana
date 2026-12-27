package com.arcana.brain.app.screens

import com.arcana.brain.core.eval.attemptsFor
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
import com.arcana.brain.app.navigation.FocusMode
import com.arcana.brain.app.navigation.Hints
import com.arcana.brain.core.UsageStats
import com.arcana.brain.core.eval.CustomCompare
import com.arcana.brain.core.eval.EvalRange
import com.arcana.brain.core.eval.EvalCatalog
import com.arcana.brain.core.eval.EvalRerun
import com.arcana.brain.core.eval.EvalRun
import com.arcana.brain.core.eval.RerunItem
import kotlinx.coroutines.delay
import com.arcana.brain.core.eval.EvalSetup
import com.arcana.brain.core.eval.EvalStats
import com.arcana.brain.core.eval.EvalInsight
import com.arcana.brain.core.eval.EvalStore
import com.idea.ink.chart.Chart
import com.idea.ink.input.Key
import com.idea.ink.theme.*
import com.idea.ink.ui.*
import com.jakewharton.mosaic.layout.fillMaxWidth
import com.jakewharton.mosaic.layout.height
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
internal fun runSteps(suites: List<String>, models: List<String>, levels: List<String?>, needsModel: (String) -> Boolean, takes: (String?, String) -> Boolean = { _, _ -> true }, defaultOf: (String?) -> String = { "" }): List<PlannedStep> {
    val chat = suites.filter(needsModel)
    val free = suites - chat.toSet()
    val lv = levels.ifEmpty { listOf(null) }
    // what was chosen runs as chosen: `high` stays `high` even on a model whose default is high. Only when both `default` and that same level are ticked is it one run (the first of the two), since they would be the same run twice
    return (models.ifEmpty { listOf(null) }).flatMap { m -> lv.filter { t -> t == null || takes(m, t) }.distinctBy { t -> if (t != null && t == defaultOf(m)) "default" else t }.flatMap { t -> chat.map { PlannedStep(it, m, t) } } } + free.map { PlannedStep(it, null, null) }
}

/**
 * One run of a sequence. Its label always says the model and the reasoning it runs with (`qwen3:8b · off › basic`; [shownModel] and [shownLevel] are the chat's when the step
 * leaves them to it), because reasoning changes the score; a suite that only searches is `search only › retrieval`.
 */
private class Step(val suite: String, val model: String?, val thinking: String?, val needsModel: Boolean, val shownModel: String, val shownLevel: String, /** Which pass over the whole setup this run is (1 when the setup is run once), and how many passes there are. */ val round: Int = 1, val rounds: Int = 1, /** More than 0: a rerun of that many cases a saved run did not pass. */ val rerun: Int = 0, /** The rerun asks cases a change touched (`w`), not failed ones. */ val touched: Boolean = false) {
    /** What names this run's model and reasoning in what the setup leaves out ([omittedRun], [omittedCase]). */
    fun key() = if (needsModel) stepKeyOf(shownModel, shownLevel) else "search only"
    fun head() = if (needsModel) "$shownModel · ${levelLabel(shownModel, shownLevel)}" else "search only"
    fun label() = (if (needsModel) "$shownModel · ${levelLabel(shownModel, shownLevel)} › $suite" else "search only › $suite") + (if (rounds > 1) " · round $round of $rounds" else "") + (if (rerun > 0) " · $rerun ${if (touched) "changed" else "failed again"}" else "")
}

/**
 * What is being run: the [suites] (a case alone, or one level of them), the [models] each is run with in turn (empty = the chat model), the reasoning chosen for them and whether the next
 * run [auto]matically starts when one is saved. [at] is the step under way or ready. A suite that only searches is run once, not once per model.
 */
internal class RunPlan(val suites: List<String>, val caseIds: List<String>, val level: String?, val models: List<String>, /** The reasoning levels, each model is run at every one (null: as the Chat). */ val thinkings: List<String?>, val auto: Boolean, val at: Int = 0, val tallies: List<StepTally> = emptyList(), /** Runs per case chosen for this plan (0 = as in Settings) and cases at once. */ val repeat: Int = 0, val parallel: Int = 1, /** Every run of a sequence is saved with this id ([EvalRun.sequence]), so Results shows them together; blank for a single run. */ val sequenceId: String = "", /** The sampling and context of each model's runs ([com.arcana.brain.core.eval.EvalModelChoice]); a model not here runs with its last choice, or the defaults. */ val choices: Map<String, com.arcana.brain.core.eval.EvalModelChoice> = emptyMap(), /** Cases left out (`suite/id`): a run with any is shown, not saved as a run of the suite. */ val omit: Set<String> = emptySet(), /** How many times the whole setup is run (every run of it, again), each pass saved as it ends: 1, 2, 3, 5, 7, 10. */ val rounds: Int = 1, /** Runs to ask again for the cases they did not pass (the Results page, f): each is one step, with the setup of the saved run. Empty = an ordinary plan. */ val reruns: List<RerunItem> = emptyList())

/** The run under way (and the plan it belongs to), kept by the app: leaving the Evals screen does not cancel it, and the tab bar shows it. */
class EvalRunHolder {
    var session by mutableStateOf<EvalSession?>(null)
    internal var plan by mutableStateOf<RunPlan?>(null)
    /** The setup chosen last (models, levels, options), so the next one opens the same way; kept while Arcana runs. */
    internal var lastChoice: RunChoice? = null

    /** Cases done out of cases to ask: of the whole batch when there is one (the tab must agree with the Progress panel), else of this run. */
    private fun progressOf(s: EvalSession) = if (s.topUpTotal > 0) "${s.topUpDone}/${s.topUpTotal} att." else if (s.casesAll > 0) "${s.casesBefore + s.doneHere}/${s.casesAll}" else "${s.doneHere}/${s.cases.size}"

    /** A short badge for the tab bar, or null when nothing is under way. */
    fun badge(): String? = session?.let { s ->
        when (s.phase) {
            EvalSession.Phase.Running -> "▶ " + progressOf(s)
            EvalSession.Phase.Paused -> "⏸ " + progressOf(s)
            EvalSession.Phase.Done -> if (s.unsaved) "● NOT SAVED" else null
            else -> null
        }
    }
}


/** The row of the Run page that runs everything. */
private const val ALL_SUITES = "all suites"


/** A task waiting for y: what it will do and how long it may take, said before it starts ([make] starts it). */
/** The setup of more attempts on a saved [run]: [need] is each case with the attempts to add, up to [target] per case. */
private class MoreForm(val run: EvalRun, val model: String, val level: String, val need: List<Pair<com.arcana.brain.core.eval.EvalCase, Int>>, val target: Int, val settle: Boolean, val widened: Boolean, val minutes: Int?)

/** The more-attempts setup, already filled in: every run it will top up, the attempts and the time it may take; Enter starts it (the runs go one after the other). */
@Composable
private fun MoreFormView(first: MoreForm, all: List<MoreForm>) {
    ScreenHeader("Evals", "More attempts · ${all.size} run${if (all.size == 1) "" else "s"}")
    VGap()
    Panel("Setup · filled in from your saved runs, Enter starts it") {
        Row { Label("runs".padEnd(12), color = Palette.Dim); Label("${all.size}, one after the other", color = Palette.Text) }
        Row { Label("cases".padEnd(12), color = Palette.Dim); Label("${all.sumOf { it.need.size }}", color = Palette.Text) }
        Row { Label("attempts".padEnd(12), color = Palette.Dim); Label("${all.sumOf { m -> m.need.sumOf { it.second } }} to add" + (all.mapNotNull { it.minutes }.takeIf { it.isNotEmpty() }?.let { " · about ${it.sum()} min" } ?: ""), color = Palette.Text) }
    }
    VGap()
    Panel("Runs and cases · attempts to add") {
        all.forEach { m ->
            Label("▾ ${m.run.suite} · ${m.model} · ${m.level}   saved ${m.run.at.replace('T', ' ').take(16)}" + (m.minutes?.let { " · about $it min" } ?: ""), color = Palette.Accent)
            m.need.forEach { (c, n) -> Label("    ○ ${c.id}  +$n (to ${m.target})", color = Palette.Dim) }
        }
    }
    VGap()
    Label("The old attempts stay and the new ones are added to each saved run. When a run is done it is saved and the next one starts by itself; cancel at any time.", color = Palette.Dim, wrap = true)
}

private class PendingJob(val text: String, val yes: String = "START it", val make: () -> EvalJob?)

private enum class EvalsPage(val title: String, val about: String) {
    Run("Run", "Pick a suite and run it here: you watch it, and pause, skip, stop or cancel it."),
    Results("Results", "Every saved run, newest first, a batch as a tree of its runs: pick one for its setup, its cases and what failed."),
    Compare("Compare", "Models ranked: pick one to see how it did, suite by suite, case by case, in depth."),
    Drift("Drift", "What changed in the results when Arcana changed: which saved results still hold, what each change did against the noise, and the cheapest reruns."),
    Custom("Custom", "Your own comparison: tick models and aspects, read a verdict in words, bars per aspect and the speed."),
    Overview("Overview", "Each model over the latest run of every suite, the suite by model matrix, speed and search quality."),
    Cases("Cases", "Every case of one suite across the models: where they agree and where they differ."),
    Context("Context", "How much context every case costs every model: order it and filter it."),
    Health("Health", "What to do next, and what the saved runs say about the cases: which tell models apart, which always pass, which carry the ranking."),
    Failures("Why it fails", "What went wrong in the cases that failed, by kind and model."),
    History("History", "How each suite went over time, and the saved runs."),
    Help("Help", "How to run, read and fix evals."),
}

/** Green from 90 %, blue from 70 % (the accent cyan looked like the green), amber from 40 %, red below: four colours that stay apart in every theme. */
internal fun passColor(rate: Double): Color = when { rate >= 0.9 -> Palette.Green; rate >= 0.7 -> Palette.Blue; rate >= 0.4 -> Palette.Orange; else -> Palette.Red }

internal fun run(text: String, color: Color = Palette.Text, background: Color = Color.Unspecified) = Run(text, color, background)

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

private fun pct(rate: Double) = "${EvalStats.percent(rate)}%".padStart(4)
private fun clock(millis: Long): String { val s = millis / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }
internal fun modelLabel(model: String) = if (model == EvalStats.SEARCH_ONLY) "search only" else model

/**
 * What "default" reasoning is for each model, in the model's own word (`medium`, `on`, `off`), as Ollama's `/api/show` tells it.
 * Filled as the Evals screen meets the models; a model it has not asked about yet (or Ollama did not say) has none.
 */
internal object ModelDefaults {
    val words = androidx.compose.runtime.mutableStateMapOf<String, String>()
    /** The `think` values each model lists, from `/api/show`: what a reasoning level is checked against. */
    val values = androidx.compose.runtime.mutableStateMapOf<String, List<String>>()
    /** The sampling each model carries in its Modelfile (`temperature` 1, `top_k` 20…), from `/api/show`: what "the model's own" really is, shown beside the label. */
    val sampling = androidx.compose.runtime.mutableStateMapOf<String, Map<String, String>>()
    /** The word for a `/api/show` answer: `off` for a model that cannot think, its default level otherwise, empty when it does not say. */
    fun wordOf(show: com.arcana.brain.core.ModelShow): String =
        if (show.capabilities.isNotEmpty() && "thinking" !in show.capabilities) "off" else thinkDefaultWord(show.thinkingDefault)
    fun wordOf(p: com.arcana.brain.core.ModelProfile): String =
        if (p.capabilities.isNotEmpty() && "thinking" !in p.capabilities) "off" else thinkDefaultWord(p.thinkingDefault)
    /** Asks Ollama about the [models] it has not been asked about yet; a model it cannot show is skipped (and asked again next time). */
    suspend fun learn(app: AppContext, models: Collection<String>) {
        if (app.connection !is com.arcana.brain.app.Connection.Online) return
        models.map { it.substringBefore(" · ") }.filter { it.isNotBlank() && it != EvalStats.SEARCH_ONLY && it !in values }.distinct().forEach { m ->
            runCatching { app.client.show(m) }.getOrNull()?.takeIf { it.capabilities.isNotEmpty() || it.thinkingValues.isNotEmpty() }?.let { words[m] = wordOf(it); values[m] = it.thinkingValues; sampling[m] = it.parameters }
        }
    }
}

/** "default" with what it means for [model]: `default (medium)`; `default (model decides)` when Ollama does not say (or is not running). */
internal fun defaultLevel(model: String, words: Map<String, String> = ModelDefaults.words): String =
    words[model.substringBefore(" · ")].orEmpty().let { if (it.isEmpty()) "default (model decides)" else "default ($it)" }

/** A level as a run names it, with "default" spelled out for [model] (`default (medium)`). */
internal fun levelLabel(model: String, level: String): String = if (level.isBlank() || level == "default") defaultLevel(model) else level

/** A model's sampling and context as the tree names them when they are not the defaults (` · T1.0 P0.95 K20 · 64k`), so what will run says how; blank at the defaults. */
internal fun setupTag(c: com.arcana.brain.core.eval.EvalModelChoice): String =
    com.arcana.brain.core.eval.EvalSetup.extraTag(com.arcana.brain.core.eval.EvalSetup.describe(com.arcana.brain.core.eval.EvalProfile.config(com.arcana.brain.core.AppConfig(evalSystemPrompt = ""), "m", "default", c)))?.let { " · $it" }.orEmpty()

/** One saved run's model and reasoning, as every list names it: `qwen3:8b · default (medium)`, `qwen3:8b · off`; `search only` when no chat model was used. */
internal fun runVariant(r: EvalRun): String = when {
    r.model == EvalStats.SEARCH_ONLY -> "search only"
    " · " in r.model -> spellDefault(r.model)
    else -> "${r.model} · ${EvalSetup.reasoning(r.setup).let { if (it.isBlank()) EvalStats.NOT_RECORDED else levelLabel(r.model, it) }}" + (EvalSetup.extraTag(r.setup)?.let { " · $it" } ?: "")
}

/** A compared entry always names its reasoning (`qwen3:8b · off`, `qwen3:8b · default (medium)`), so two entries of one model never look the same. */
internal fun variantLabel(model: String) = when {
    model == EvalStats.SEARCH_ONLY -> "search only"
    " · " in model -> spellDefault(model)
    else -> "$model · ${defaultLevel(model)}"
}

/** A variant name that already has a part after the model (`m · default · T0.5`) names the model's default the same way a plain one does (`m · default (high) · T0.5`). */
internal fun spellDefault(variant: String): String = spellDefaultWith(variant, ModelDefaults.words)

internal fun spellDefaultWith(variant: String, words: Map<String, String>): String {
    val parts = variant.split(" · ")
    return if (parts.size >= 2 && parts[1] == "default") (listOf(parts[0], defaultLevel(parts[0], words)) + parts.drop(2)).joinToString(" · ") else variant
}
/** The model of a compared entry and its reasoning, apart (for a table whose columns are too narrow for both). */
internal fun variantParts(model: String): Pair<String, String> = variantLabel(model).let { if (" · " in it) it.substringBefore(" · ") to it.substringAfter(" · ") else it to "" }
/** A reasoning level in [w] columns: `default (medium)` becomes `dflt medium` (and `dflt auto` when the model decides) rather than losing what the default is. */
internal fun levelShort(level: String, w: Int): String {
    if (level.length <= w) return level
    // `default (high) · T0.5`: the default is spelled short and what follows it (the sampling) stays, so the bracket is never cut off
    val m = Regex("^default \\(([^)]*)\\)(.*)$").find(level) ?: return level.take(w)
    val word = m.groupValues[1].let { if (it == "model decides") "auto" else it }
    return "dflt $word${m.groupValues[2]}".take(w)
}
/** [variantLabel] cut to [w] columns, cutting the model's name and keeping the reasoning whole. */
internal fun variantShort(model: String, w: Int): String {
    val full = variantLabel(model); if (full.length <= w) return full
    val (name, level) = variantParts(model); if (level.isEmpty()) return full.take(w)
    // a long default (`default (model decides)`) is shortened to `dflt auto` before the name is cut to nothing
    val lv = if (w - level.length - 4 >= 6) level else levelShort(level, 11)
    if (name.length + 3 + lv.length <= w) return "$name · $lv"
    val room = w - lv.length - 4
    return if (room < 3) full.take(w) else name.take(room) + "… · " + lv
}

internal fun heading(text: String) = listOf(run(text, Palette.Accent))
internal fun blank() = emptyList<Run>()
internal fun note(text: String) = listOf(run(text, Palette.Dim))

internal fun emptyEvalsLines(): List<List<Run>> = listOf(
    heading("No eval runs yet"), blank(),
    listOf(run("Press n to run a suite (or arcana --eval tools-core --model <name>). Every saved run lands here, so models and changes can be compared. The Help page (→) explains the rest.", Palette.Muted)),
    listOf(run("Runs are kept in <data folder>/evals/runs.", Palette.Dim)),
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

/**
 * The categories beyond the three kinds of case: every suite is a category (basics, tool use, safety, conversation, long context...), shown like the kinds with a bar,
 * a model per row and a category per column. Too many columns for [width] continue in a second block below, so none is left out.
 */
internal fun categoryLines(runs: List<EvalRun>, sizes: Map<String, Int>, models: List<String>, nameW: Int, width: Int): List<List<Run>> {
    val cells = EvalStats.cells(runs.filter { it.model != EvalStats.SEARCH_ONLY }, sizes)
    val suites = cells.map { it.suite }.distinct().sortedBy { CustomCompare.aspectLabel(it) }
    if (suites.isEmpty() || models.isEmpty()) return emptyList()
    val colW = 22
    val perRow = ((width - nameW - 6) / colW).coerceAtLeast(1)
    val out = ArrayList<List<Run>>()
    suites.chunked(perRow).forEach { group ->
        out += listOf(run("  ${"model".padEnd(nameW)} " + group.joinToString("") { CustomCompare.aspectLabel(it).take(colW - 2).padEnd(colW) }, Palette.Dim))
        models.forEach { m ->
            out += listOf(run("  ${variantShort(m, nameW).padEnd(nameW)} ", Palette.Muted)) + group.flatMap { suite ->
                val c = cells.firstOrNull { it.suite == suite && it.model == m }
                if (c == null || c.ran == 0) listOf(run("–".padEnd(colW), Palette.Dim))
                else rateBar(c.rate, 6) + listOf(run(" ${pct(c.rate)} ", passColor(c.rate)), run("${c.passed}/${c.ran}${if (c.partial) "*" else ""}".padEnd(colW - 12), Palette.Muted))
            }
        }
        out += blank()
    }
    return out
}

/** The Compare page: a row per model (pass rate bar, cases, mean score, time), the split by level, speed, and the suite by model matrix. */
internal fun compareLines(runs: List<EvalRun>, sizes: Map<String, Int>, width: Int, headline: Map<String, Double> = emptyMap()): List<List<Run>> {
    val models = EvalStats.models(runs)
    val out = ArrayList<List<Run>>()
    if (models.isEmpty() && runs.isEmpty()) return emptyEvalsLines()
    val nameW = (models.map { variantLabel(it).length } + (if (runs.any { it.model == EvalStats.SEARCH_ONLY }) listOf(modelLabel(EvalStats.SEARCH_ONLY).length) else emptyList()) + 10).max().coerceIn(10, (width - 70).coerceAtLeast(40))
    val barW = (width - nameW - 66).coerceIn(8, 30)
    val summaries = models.map { EvalStats.summary(runs, it) }
    out += heading("Models: the latest run of each suite, summed (every case that was run; the headline cases alone are in the last column)")
    out += listOf(run("   ${"model".padEnd(nameW)} ${"passed".padEnd(barW + 7)}${"95% range".padEnd(11)}${"cases".padEnd(9)}${"mean".padStart(4)}${"time".padStart(9)}${"per case".padStart(10)}${if (headline.isEmpty()) "" else "  headline"}", Palette.Dim))
    summaries.forEachIndexed { i, s ->
        out += listOf(run("${(i + 1).toString().padStart(2)} ${variantShort(s.model, nameW).padEnd(nameW)} ", if (i == 0) Palette.Text else Palette.Muted)) + rateBar(s.rate, barW) +
            listOf(run(" ${pct(s.rate)}  ", passColor(s.rate)), run(rangeText(s).padEnd(11), Palette.Dim), run("${s.passed}/${s.cases}".padEnd(9), Palette.Text), run("%.2f".format(java.util.Locale.ROOT, s.score).padStart(4), Palette.Muted), run(clock(s.millis).padStart(9), Palette.Muted), run("${s.perCaseMillis / 1000}s".padStart(10), Palette.Dim)) + (headline[s.model]?.let { listOf(run("  ${pct(it)}".padEnd(10), passColor(it))) } ?: emptyList())
    }
    if (summaries.isEmpty()) out += note("  Only search-only runs so far: run a suite that needs a chat model to compare models.")
    EvalStats.changedSuites(runs).takeIf { it.isNotEmpty() }?.let { out += listOf(run("  ⚠ not like for like: the cases of ${it.sorted().joinToString()} changed between the models' latest runs; run them again to compare fairly.", Palette.Orange)) }
    EvalStats.latest(runs).values.filter { it.cpuPercent > 0 }.map { it.model }.distinct().takeIf { it.isNotEmpty() }?.let { out += listOf(run("  ⚠ partly on the CPU: ${it.joinToString()} did not fit in the graphics memory in some runs, so their times are slower than they could be.", Palette.Orange)) }
    if (runs.any { it.suite in EvalStats.ONLINE_SUITES }) out += note("  ${EvalStats.ONLINE_SUITES.joinToString()} is not in these totals: it uses services on the internet, so it moves with the network (its own row is in the matrix below).")
    if (runs.any { it.baseModel.isNotEmpty() }) out += note("  A model run at a chosen reasoning level is its own row (qwen3:8b · high); default (medium) is what the model does when no level is sent, as Ollama tells it.")
    out += blank()
    // by level
    val levels = listOf("retrieval", "tools", "answer")
    if (summaries.isNotEmpty()) {
        out += heading("By kind of case (passed / cases run; n/a = no such cases run yet, e.g. a batch still in progress)")
        out += listOf(run("  ${"model".padEnd(nameW)} " + levels.joinToString("") { it.padEnd(26) }, Palette.Dim))
        summaries.forEach { s ->
            out += listOf(run("  ${variantShort(s.model, nameW).padEnd(nameW)} ", Palette.Muted)) + levels.flatMap { l ->
                val v = s.byLevel[l]
                if (v == null || v.second == 0) listOf(run("n/a".padEnd(26), Palette.Dim)) else rateBar(v.first.toDouble() / v.second, 8) + listOf(run(" ${pct(v.first.toDouble() / v.second)} ", passColor(v.first.toDouble() / v.second)), run("${v.first}/${v.second}".padEnd(9), Palette.Muted))
            }
        }
        out += blank()
        // by category (suite): the kinds above are only three, the suites say much more
        categoryLines(runs, sizes, models, nameW, width).takeIf { it.isNotEmpty() }?.let { cat ->
            out += heading("By category: each suite (passed / cases run; – = not run; * = only part of the suite)")
            out += cat
        }
        // speed
        out += heading("Speed: seconds per case (shorter is faster)")
        val slowest = summaries.maxOf { it.perCaseMillis }.coerceAtLeast(1)
        summaries.sortedBy { it.perCaseMillis }.forEach { s ->
            out += listOf(run("  ${variantShort(s.model, nameW).padEnd(nameW)} ", Palette.Muted)) + rateBar(s.perCaseMillis.toDouble() / slowest, barW, Palette.ChartA) + listOf(run("  ${s.perCaseMillis / 1000.0}s".let { "  %.1fs".format(java.util.Locale.ROOT, s.perCaseMillis / 1000.0) }, Palette.Text), run("   ${"%.1f".format(java.util.Locale.ROOT, if (s.millis == 0L) 0.0 else s.passed * 60000.0 / s.millis)} correct cases per minute${if (s.tokens > 0) " · ${tokensText(s.tokensPerCase)} tokens per case" else ""}${tpsText(s.tokensPerSecond)}", Palette.Dim))
        }
        out += blank()
        // how fast it writes: tokens per second (longer is faster), the thinking included; a model with no measure is left out
        val writers = summaries.filter { it.tokensPerSecond >= 0.5 }.sortedByDescending { it.tokensPerSecond }
        if (writers.isNotEmpty()) {
            out += heading("Speed: tokens per second while writing (longer is faster, thinking included)")
            val fastest = writers.first().tokensPerSecond
            writers.forEach { s ->
                out += listOf(run("  ${variantShort(s.model, nameW).padEnd(nameW)} ", Palette.Muted)) + rateBar(s.tokensPerSecond / fastest, barW, Palette.ChartB) + listOf(run("  ${"%.0f".format(java.util.Locale.ROOT, s.tokensPerSecond)} tok/s", Palette.Text))
            }
            if (writers.size < summaries.size) out += note("  ${summaries.size - writers.size} model${if (summaries.size - writers.size == 1) "" else "s"} without a measured speed (no run with timing saved) left out.")
            out += blank()
        }
    }
    // where the time goes
    run {
        val timeCells = EvalStats.cells(runs, sizes).filter { it.model != EvalStats.SEARCH_ONLY }
        out += timeBlock("Time by suite: average over the models (latest runs)", timeCells.groupBy { it.suite }.map { (suite, c) -> Triple(suite, c.sumOf { it.millis } / c.size, c.sumOf { it.ran } / c.size) }, 14, barW)
        out += timeBlock("Time by model: all the suites it ran (a full run of them again takes about this long)", timeCells.groupBy { it.model }.map { (m, c) -> Triple(variantShort(m, nameW), c.sumOf { it.millis }, c.sumOf { it.ran }) }.filter { it.second > 0 }, nameW, barW, withTotal = false)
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
    val allCases = suites.flatMap { s -> EvalStats.caseTable(runs.filter { it.model != EvalStats.SEARCH_ONLY }, s).map { s to it } }.filter { it.second.perModel.isNotEmpty() }
    val suspect = allCases.filter { it.second.nobodyPasses }
    if (suspect.isNotEmpty()) {
        out += heading("Suspect cases: no model passes them (${suspect.size})")
        out += note("  Probably the case is wrong, not every model: read its trace (Settings → Evals → the suite → Enter shows what it asks and checks).")
        suspect.take(6).forEach { (s, c) -> out += listOf(run("  ‽ ", Palette.Orange), run("$s › ${c.id}", Palette.Text), run("  (${c.perModel.size} models)", Palette.Dim)) }
        if (suspect.size > 6) out += note("    … and ${suspect.size - 6} more (the Cases page lists them all)")
    }
    val hard = allCases.filter { !it.second.nobodyPasses }.sortedBy { it.second.mean }.take(5)
    if (hard.isNotEmpty() && hard.first().second.mean < 1.0) {
        out += heading("Hardest cases for every model")
        hard.filter { it.second.mean < 1.0 }.forEach { (s, c) -> out += listOf(run("  ${pct(c.mean)}  ", passColor(c.mean)), run("$s › ${c.id}", Palette.Text), run("  (${c.perModel.size} model${if (c.perModel.size == 1) "" else "s"})", Palette.Dim)) }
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
    out += listOf(run("  reasoning  ", Palette.Dim), run(levels.joinToString(" / ") { levelLabel(model, it) } + if (levels.size > 1) "  (the runs differ: compare with care)" else "", if (levels.size > 1) Palette.Orange else Palette.Accent))
    // what was really sent for the reasoning: a run saved before Arcana noted it cannot prove its label
    val noted = mine.filter { it.setup.isNotBlank() }
    val sent = noted.map { it.think }.filter { it.isNotBlank() }.distinct()
    val unverified = noted.count { it.think.isBlank() }
    if (noted.isNotEmpty()) out += listOf(run("  sent       ", Palette.Dim), run(
        (if (sent.isNotEmpty()) sent.joinToString(" / ") { EvalSetup.thinkShown(it) } else "") + (if (unverified > 0) (if (sent.isNotEmpty()) "  · " else "") + "$unverified of ${noted.size} runs saved before Arcana noted what it sent: the level was not checked" else ""),
        if (unverified > 0) Palette.Orange else Palette.Green))
    val appliedAll = noted.map { it.applied }.filter { it.isNotBlank() }.distinct()
    if (noted.isNotEmpty()) out += listOf(run("  conditions ", Palette.Dim), run(if (appliedAll.isEmpty()) "not noted: saved before Arcana noted the weights, the sampling and the context that applied" else if (appliedAll.size > 1) "differ between runs (${appliedAll.size}): compare with care · latest: ${noted.sortedBy { it.at }.last { it.applied.isNotBlank() }.applied}" else appliedAll.first(), if (appliedAll.isEmpty()) Palette.Dim else if (appliedAll.size > 1) Palette.Orange else Palette.Muted))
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
            listOf(run(" ${pct(rate)}  ", passColor(rate)), run("${f2(r.score)}  ${clock(r.costMillis).padStart(7)}  ", Palette.Muted), run(change, if (change.startsWith("▼")) Palette.Orange else Palette.Dim))
    }
    out += blank()
    out += timeBlock("Time by suite (latest runs)", mine.map { Triple(it.suite, it.costMillis, it.results.count { r -> !r.skipped }) }, 13, 16)
    mine.sumOf { it.judgeMillis }.takeIf { it > 0 }?.let { j -> if (out.isNotEmpty() && out.last().isEmpty()) { out.removeAt(out.size - 1); out += note("  of which the judge grading answers: ${clock(j)} (${100 * j / mine.sumOf { it.millis }.coerceAtLeast(1)}% of the time)"); out += blank() } }
    // by kind
    val kinds = listOf("retrieval", "tools", "answer").mapNotNull { l -> s.byLevel[l]?.takeIf { it.second > 0 }?.let { l to it } }
    if (kinds.isNotEmpty()) {
        out += heading("By kind of case")
        kinds.forEach { (l, v) -> val rt = v.first.toDouble() / v.second; out += listOf(run("  ${l.padEnd(10)}", Palette.Text)) + rateBar(rt, 10) + listOf(run(" ${pct(rt)}  ", passColor(rt)), run("${v.first}/${v.second}", Palette.Muted)) }
        out += blank()
    }
    // by category: every suite this model ran, with its own bar
    EvalStats.cells(runs.filter { it.model == model }, sizes).filter { it.ran > 0 }.sortedBy { CustomCompare.aspectLabel(it.suite) }.takeIf { it.isNotEmpty() }?.let { cs ->
        out += heading("By category (suite)")
        cs.forEach { c -> out += listOf(run("  ${CustomCompare.aspectLabel(c.suite).take(26).padEnd(28)}", Palette.Text)) + rateBar(c.rate, 10) + listOf(run(" ${pct(c.rate)}  ", passColor(c.rate)), run("${c.passed}/${c.ran}${if (c.partial) "*" else ""}", Palette.Muted)) }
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
            // paired over the cases both ran, as the share of attempts passed: a gap inside the noise is a tie, whatever the count of wins says
            val paired = EvalInsight.pairedOf(rows.mapNotNull { (_, c) -> val a = c.perModel[model]; val b = c.perModel[o]; if (a != null && b != null && !a.skipped && !b.skipped && !a.error && !b.error) EvalInsight.rate(a) - EvalInsight.rate(b) else null })
            val verdict = when (paired.call) {
                EvalInsight.Call.FIRST -> "we are better by ${Math.round(paired.mean * 100)} points (clear)"
                EvalInsight.Call.SECOND -> "they are better by ${Math.round(-paired.mean * 100)} points (clear)"
                EvalInsight.Call.TIE -> (if (net == 0 && better == 0) "same results" else "a tie: ${if (net > 0) "we win by $net" else if (net < 0) "they win by ${-net}" else "level"}, inside the noise")
                EvalInsight.Call.TOO_FEW -> if (net == 0 && better == 0) "same results" else (if (net > 0) "we win by $net" else if (net < 0) "they win by ${-net}" else "level") + " (too few cases to be sure)"
            }
            val net2 = when (paired.call) { EvalInsight.Call.FIRST -> 1; EvalInsight.Call.SECOND -> -1; else -> 0 }
            out += listOf(run("  ${variantShort(o, nameW).padEnd(nameW)}  ", Palette.Text), run("${both + neither + better + worse}".padStart(5) + "  ", Palette.Muted), run("$both".padStart(9) + "  ", Palette.Muted), run("$neither".padStart(9) + "  ", Palette.Muted),
                run("$better".padStart(12) + "  ", if (better > 0) Palette.Green else Palette.Dim), run("$worse".padStart(14) + "  ", if (worse > 0) Palette.Orange else Palette.Dim), run(verdict, if (net2 > 0) Palette.Green else if (net2 < 0) Palette.Orange else Palette.Muted))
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
    val slow = mine.flatMap { r -> r.results.filter { !it.skipped }.map { r.suite to it } }.sortedByDescending { it.second.costMillis }.take(5)
    if (slow.isNotEmpty()) {
        out += heading("Slowest cases")
        slow.forEach { (suite, c) -> out += listOf(run("  ${clock(c.costMillis).padStart(7)}  ", Palette.Muted), run("$suite › ${c.id}", Palette.Text), run(if (c.tokens > 0) "  ${tokensText(c.tokens)} tokens" else "", Palette.Dim)) }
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

/** What names a saved run in a list: when, which model (as the screens show it) and which suite. */
internal fun runKey(r: EvalRun) = "${r.at} ${r.model} ${r.suite}"

/** The right pane of Results while the reruns wait for Enter: each run with the cases that would be asked again, or why it cannot be, and the total. */
internal fun rerunLines(items: List<RerunItem>, width: Int, recheck: Boolean = false): List<List<Run>> {
    val w = (width - 10).coerceAtLeast(24)
    val out = ArrayList<List<Run>>()
    val ok = items.filter { it.ok }
    fun wrapped(text: String, indent: String, room: Int) = wrapText(text, room, indent).mapIndexed { n, l -> if (n == 0) indent + l else l }
    out += heading(if (recheck) "Check the results again under today's harness" else "Ask the failed cases again")
    if (recheck) wrapped("Each run is set up exactly as it was (model, reasoning, sampling, context), and the cases listed are asked again with Arcana as it is now. The other cases are carried over as they were, and the new run says so: the Drift page counts them as not seen under today's harness. Every recheck is saved as a new run; the old one stays.", "  ", width - 4).forEach { out += note(it) }
    else wrapped("Each run is set up exactly as it was (model, reasoning, sampling, context). The cases it passed are kept as they were; only the others are asked again. Every rerun is saved as a new run: the old one stays.", "  ", width - 4).forEach { out += note(it) }
    out += blank()
    items.forEach { i ->
        val head = "${i.model} · ${levelLabel(i.model, i.level)} › ${i.run.suite}"
        if (i.ok) {
            out += listOf(run("  ✓ ", Palette.Green), run(head, Palette.Text), run("   ${i.failed.size} of ${i.run.results.size} cases · ${if (recheck) "to check again" else i.failedWords()}", Palette.Muted))
            if (i.why.isNotEmpty()) wrapped(i.why, "      ", w).forEach { out += listOf(run(it, Palette.Accent)) }
            wrapped(i.failed.joinToString(", ") { it.id }, "      ", w).forEach { out += listOf(run(it, Palette.Dim)) }
        } else {
            out += listOf(run("  ✕ ", Palette.Orange), run(head, Palette.Text))
            wrapped("cannot be asked again: ${i.problem}", "      ", w).forEach { out += listOf(run(it, Palette.Orange)) }
        }
    }
    out += blank()
    val cases = ok.sumOf { it.failed.size }
    val took = ok.sumOf { i -> i.failed.sumOf { it.costMillis } }
    out += listOf(run("  ${ok.size} run${if (ok.size == 1) "" else "s"} · $cases case${if (cases == 1) "" else "s"} asked again", Palette.Text)) + (if (took > 0) listOf(run(" · they took ${clock(took)} last time", Palette.Dim)) else emptyList())
    if (items.size > ok.size) out += note("  ${items.size - ok.size} cannot be done (above): those stay as they are.")
    out += blank()
    out += if (ok.isEmpty()) listOf(run("  Esc  back: nothing can be asked again here", Palette.Orange)) else listOf(run("  Enter  start", Palette.Accent), run("    Esc  back, nothing runs", Palette.Dim))
    return out
}

/** A row of the Results tree: a sequence ([run] null: its node) or one run (inside its sequence, or on its own). */
internal class ResultRow(val group: EvalStats.RunGroup, val run: EvalRun?) {
    val key: String get() = run?.let { runKey(it) } ?: "batch ${group.id}"
    val inside: Boolean get() = run != null && group.sequence
}

/** The Results tree: the groups newest first; a sequence is a node, followed by its runs in the order they ran when it is in [open]; a run on its own is a row of its own. */
internal fun resultRows(groups: List<EvalStats.RunGroup>, open: Collection<String>): List<ResultRow> = groups.flatMap { g ->
    if (!g.sequence) listOf(ResultRow(g, g.runs.first())) else listOf(ResultRow(g, null)) + (if (g.id in open) g.runs.map { ResultRow(g, it) } else emptyList())
}

internal fun shortTime(at: String) = at.substring(5, 10) + " " + at.substring(11, 16).replace('-', ':')
internal fun fullTime(at: String) = at.take(10) + " " + at.drop(11).take(5).replace('-', ':')
/** A run inside a sequence: its suite, with the model only when the sequence tried several. */
private fun runInGroup(g: EvalStats.RunGroup, r: EvalRun) = if (g.runs.map { runVariant(it) }.distinct().size > 1 || r.model == EvalStats.SEARCH_ONLY) "${runVariant(r)} › ${r.suite}" else r.suite

/** The right pane of Results for a sequence: when and how long, the totals, each model, and every run in the order they ran with the cases that failed. */
internal fun sequenceDetailLines(group: EvalStats.RunGroup, width: Int): List<List<Run>> {
    val out = ArrayList<List<Run>>()
    val judged = group.passed + group.failed
    val rate = if (judged == 0) 0.0 else group.passed.toDouble() / judged
    val variants = group.runs.map { runVariant(it) }.distinct()
    val bases = group.runs.filter { it.model != EvalStats.SEARCH_ONLY }.map { it.baseModel.ifEmpty { it.model } }.distinct()
    out += heading("A batch of ${group.runs.size} runs · ${bases.size} model${if (bases.size == 1) "" else "s"}${if (variants.size > bases.size) " · ${variants.size} model and reasoning pairs" else ""}")
    out += note("  ${fullTime(group.runs.first().at)} to ${group.runs.last().at.drop(11).take(5).replace('-', ':')} · ${clock(group.millis)} of cases in all")
    out += listOf(run("  passed  ", Palette.Dim)) + rateBar(rate, 16) + listOf(run(" ${pct(rate)}  ", passColor(rate)), run("${group.passed} passed · ${group.failed} failed", Palette.Text))
    out += blank()
    if (variants.isNotEmpty()) {
        out += heading("By model and reasoning")
        val nameW = variants.maxOf { it.length }.coerceAtMost(36)
        variants.forEach { m ->
            val rs = group.runs.filter { runVariant(it) == m }
            val p = rs.sumOf { it.passed }; val f = rs.sumOf { it.failed }
            val r = if (p + f == 0) 0.0 else p.toDouble() / (p + f)
            out += listOf(run("  ${m.take(nameW).padEnd(nameW)}  ", Palette.Text)) + rateBar(r, 12) + listOf(run(" ${pct(r)}  ", passColor(r)), run("$p passed · $f failed · ${rs.size} runs", Palette.Dim))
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
    out += heading("${run.suite} · ${runVariant(run)}")
    out += note("  ${run.at.replace('T', ' ')} · ${clock(run.costMillis)} in all" + (if (run.judgeMillis > 0) " · ${clock(run.judgeMillis)} of it the judge grading" else ""))
    out += listOf(run("  passed  ", Palette.Dim)) + rateBar(rate, 16) + listOf(run(" ${pct(rate)}  ", passColor(rate)), run("${ran.count { it.passed }}/${ran.size} cases · mean score ${f2(run.score)}${run.results.count { it.skipped }.let { if (it > 0) " · $it skipped" else "" }}", Palette.Text))
    val tokens = run.results.sumOf { it.tokens }
    val trials = ran.sumOf { it.runs.coerceAtLeast(1) }
    EvalStats.wilson(ran.count { it.passed }, ran.size).let { (lo, hi) -> out += note("  95% range ${Math.round(lo * 100)}–${Math.round(hi * 100)}% from ${ran.size} cases ($trials runs)${if (tokens > 0) " · ${tokensText(if (ran.isEmpty()) 0 else tokens / ran.size)} tokens per case" else ""}${run.results.filter { it.genMillis > 0 }.let { g -> tpsText(if (g.isEmpty()) 0.0 else g.sumOf { it.genTokens } * 1000.0 / g.sumOf { it.genMillis }) }}") }
    // how reliable the run was and what it cost: pass@1 and pass^k side by side, steps and calls per attempt, minutes
    EvalStore.reliabilityLine(run)?.let { out += note("  $it") }
    com.arcana.brain.core.eval.EvalInsight.ladders(run).forEach { out += note("  ${it.line()}") }
    val flaky = ran.count { it.runs > 1 && it.passes in 1 until it.runs }
    if (flaky > 0) out += listOf(run("  $flaky flaky case${if (flaky == 1) "" else "s"}: passed some attempts, not all. Their rate is less sure than a case that always passes or always fails; more attempts (Settings → Evals, + while a run goes, arcana --eval-topup) settle it.", Palette.Orange))
    else if (trials == ran.size && ran.isNotEmpty()) out += note("  one attempt per case: a lucky or unlucky run cannot be told from the model. Attempts per case (Settings → Evals) show it.")
    if (run.setup.isNotBlank()) out += listOf(run("  reasoning  ", Palette.Dim), run(levelLabel(run.model, EvalSetup.reasoning(run.setup)), Palette.Accent))
    if (run.judge.isNotBlank()) out += listOf(run("  judge      ", Palette.Dim), run(run.judge, Palette.Muted))
    // how the commands of the run were kept apart from the machine (proposal 0019); nothing is said when no case ran commands
    when (run.isolation) {
        "os-sandbox" -> out += listOf(run("  isolation  ", Palette.Dim), run("commands ran in the operating system's sandbox: no reading or writing outside the case folder, no network", Palette.Green))
        "env-only" -> out += listOf(run("  ⚠ isolation: commands ran WITHOUT a sandbox (a fake home and a clean environment only): a model's command could have reached your files.", Palette.Orange))
    }
    if (run.cpuPercent > 0) out += listOf(run("  ⚠ ${run.cpuPercent}% of the model ran on the CPU (it did not fit in the graphics memory): its times are slower than they could be.", Palette.Orange))
    out += listOf(run("  cases      ", Palette.Dim), run("fingerprint ${run.suiteHash}", Palette.Dim))
    out += note(if (run.setup.isNotBlank()) "  setup: ${run.setup}" else "  setup: search only, no model")
    if (run.setup.isNotBlank() && run.applied.isNotBlank()) out += note("  conditions: ${run.applied}")
    if (run.setup.isNotBlank()) out += listOf(if (run.think.isNotBlank()) run("  sent to Ollama: ${EvalSetup.thinkShown(run.think)}", Palette.Green) else run("  reasoning not checked: saved before Arcana noted what it sent", Palette.Orange))
    val before = runs.filter { it.suite == run.suite && it.model == run.model && it.at < run.at }.maxByOrNull { it.at }
    out += listOf(run(if (before == null) "  the first saved run of this suite on this model" else "  the run before (${before.at.replace('T', ' ')}): ${before.passed}/${before.results.size} → ${run.passed}/${run.results.size}", Palette.Dim))
    if (run.rerunOf.isNotBlank()) out += listOf(run("  a rerun: ", Palette.Dim), run("its passed cases are carried over from the run of ${run.rerunOf.take(10)} ${run.rerunOf.drop(11).take(5).replace('-', ':')}; only the others were asked again", Palette.Accent))
    out += blank()
    val failed = run.results.filter { !it.passed && !it.skipped }
    out += heading(if (failed.isEmpty()) "Every case passed" else "Failed (${failed.size})")
    failed.forEach { c ->
        out += listOf(run("  ✕ ${c.id}", Palette.Orange), run("  ${f2(c.score)}${if (c.level == com.arcana.brain.core.eval.EvalLevel.RETRIEVAL) " · search only, no model" else ""}${if (c.runs > 1) " · ${c.passes}/${c.runs} runs (${pct(c.passes.toDouble() / c.runs).trim()})${if (c.passes > 0) " · flaky" else ""}" else ""} · ${clock(c.costMillis)}", Palette.Dim))
        wrapText(c.detail, w, "    ").forEach { out += listOf(run("    $it", Palette.Muted)) }
        if (c.trace.isNotBlank()) out += listOf(run("    the whole conversation: ", Palette.Dim), run(c.trace, Palette.Accent))
    }
    val passed = run.results.filter { it.passed }
    if (passed.isNotEmpty()) {
        out += blank()
        out += heading("Passed (${passed.size})")
        passed.forEach { c -> out += listOf(run("  ✓ ${c.id.padEnd(30)}", Palette.Green), run("${f2(c.score)}  ${if (c.level == com.arcana.brain.core.eval.EvalLevel.RETRIEVAL) "search only, no model" else if (c.runs > 1) "${c.passes}/${c.runs} runs" else "1 run"}  ${clock(c.costMillis)}", Palette.Dim)) }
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
        out += listOf(run(" ${if (c.nobodyPasses) "‽" else if (c.disagreement) "≠" else if (c.everybodyPasses) "=" else if (c.flaky) "~" else " "} ", if (c.nobodyPasses) Palette.Red else Palette.Orange), run("${c.id.take(idW).padEnd(idW)} ", Palette.Text)) + models.map { m ->
            val r = c.perModel[m]
            if (r == null) run("·".padEnd(colW), Palette.Dim)
            else run("${if (r.skipped) "↷" else if (r.passed) "✓" else "✕"} ${if (r.runs > 1) "${r.passes}/${r.runs}" else if (r.passed) "ok" else "fail"}".padEnd(colW), if (r.skipped) Palette.Muted else passColor(r.score))
        } + listOf(run(" ${pct(c.mean)}", passColor(c.mean)))
    }
    out += blank()
    out += note("  ‽ no model passes it (suspect: probably the case is wrong) · = every model passes it (no signal) · ~ flaky · ≠ the models disagree on this case · ✓ passed ✕ failed ↷ skipped · n/m = attempts passed of attempts made · · = not run")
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
    out += note("  too many steps: the model kept calling tools · missing tool call: never made the call the case needs · wrong answer: the answer lacked the fact · forbidden tool: used web or shell for a plain read")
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
    val nameW = (runs.maxOf { variantLabel(it.model).length }).coerceIn(24, (width - 90).coerceAtLeast(24))
    pairs.forEach { (suite, model) ->
        val t = EvalStats.trend(runs, suite, model)
        val last = t.last()
        val filled = Math.round(last.rate * 10).toInt().coerceIn(0, 10)
        out += listOf(run("  ${suite.padEnd(12)} ${variantShort(model, nameW).padEnd(nameW)} ", Palette.Text), run("█".repeat(filled), passColor(last.rate)), run("░".repeat(10 - filled) + "  ", Palette.Dim),
            run(trail(t.map { it.rate }.takeLast(12)).padEnd(14), Palette.ChartA), run("${t.size} run${if (t.size == 1) " " else "s"} · now ${pct(last.rate)}", passColor(last.rate)),
            run(if (t.size > 1) "  (${if (last.rate > t.first().rate) "+" else ""}${Math.round((last.rate - t.first().rate) * 100)} points since the first)" else "", Palette.Dim))
    }
    out += blank()
    out += heading("Latest runs")
    out += listOf(run("  ${"when".padEnd(19)} ${"suite".padEnd(12)} ${"model".padEnd(nameW)} passed       mean   time", Palette.Dim))
    runs.sortedByDescending { it.at }.take(20).forEach { r ->
        val rate = if (r.results.isEmpty()) 0.0 else r.passed.toDouble() / r.results.size
        out += listOf(run("  ${r.at.replace('T', ' ').padEnd(19)} ${r.suite.padEnd(12)} ${variantShort(r.model, nameW).padEnd(nameW)} ", Palette.Muted), run(r.tally().padEnd(28), passColor(rate)), run("${"%.2f".format(java.util.Locale.ROOT, r.score)}   ", Palette.Muted), run(clock(r.millis), Palette.Dim))
    }
    return out
}

/** [text] cut into lines of at most [width] characters at spaces; the following lines start with [indent]. */
internal fun wrapText(text: String, width: Int, indent: String = ""): List<String> {
    // a line break must never stay inside a row: the terminal moves down without going back to the left, and the rest is drawn over other panes
    if ('\n' in text) return text.split('\n').flatMap { wrapText(it.trimEnd('\r'), width, indent).ifEmpty { listOf("") } }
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
    title("The words used on these screens")
    para("Suite: a set of cases (basic, tools-core, answers…). Case: one question with what it checks. Kind of case: retrieval, tools or answer.")
    para("Attempt: a case asked once; some cases are asked several times (attempt 2 of 3) because a small model is lucky or unlucky. Step: one request to the model inside an attempt; after a tool answers, the model gets another step.")
    para("Run: one suite tried with one model at one reasoning level, saved as a whole (gemma4:31b · high › answers). Batch: everything one start asks, several models and suites one after another (the screen counts its models, its suites and its steps; one step is one run).")
    title("1. Run a suite")
    para("On the Run page (n) pick a suite and press Enter (c lists its cases: Space ticks several, Enter runs just those) (or /eval <suite> in Chat; Settings → Evals does the same). The Ready screen says what will be asked of which model and which model judges. Nothing starts until you press Enter. Then you watch every step and tool call, and can pause (p), skip the case (s), stop after the case (x) or cancel (Esc). At the end you save the run or throw it away.")
    para("To compare models, run the same suite once per model (change the model in Settings → Ollama, or use arcana --eval <suite> --model <name>).", Palette.Muted)
    title("2. Compare")
    para("Results lists every saved run, newest first: the runs of a batch sit inside it (Enter opens or closes one), in the order they ran; a batch picked shows its totals, each model and every run with what failed, a run picked is shown in full (x deletes it; on a batch, x deletes every run in it). Space ticks a run that has failed cases, a ticks the newest such run of every model and suite, and f asks the failed cases of the ticked (or picked) runs again, F all of them: the plan is shown first and Enter starts it; each is saved as a new run, with the passed cases carried over. Compare lists the models best first; the one you pick (↑↓) is shown in depth on the right: its suites, how it stands against the others, what fails, the slowest cases. Space ticks a model: once any are ticked, Compare, Overview, Cases, Why it fails and History show only the ticked models (their ranks, matrix and head to head among them); Esc shows all again. Overview has the suite by model matrix, speed and search quality. Cases shows one suite case by case (≠ marks where models disagree). Why it fails counts the kinds of failure. History shows how a suite changed over time. s switches the suite on Cases.")
    para("Drift answers a different question: did the results change because Arcana changed? Every run keeps the harness it was made under (the tools offered, the prompt texts, the limits, the build), so the same test can be put side by side across harnesses. It says which saved results are out of date, what each change of Arcana did to each case against the noise measured on repeated runs, and which cases to ask again (f) or verify (v), so that a run is needed rarely and only for the cases that matter.")
    title("3. Fix what fails")
    para("Settings → Evals → the suite → Enter shows each case's exact prompt and what it checks. Decide whether the case or the model is wrong: a case that no model passes is usually the case. K keeps the cases that failed as the regressions suite, so a fixed problem stays checked.")
    title("Reading the numbers")
    para("passed: cases passed in the latest run of each suite. mean: the average score, 0 to 1 (a half-passed case counts half).")
    para("Head to head: \"clear\" when the cases where two models disagree lean one way more than chance would (exact McNemar test, p < 0.05); \"could be chance\" otherwise.")
    para("95% range: where the true pass rate probably lies, counted by case (the repeats of one case are not independent). Few runs make it wide; two models whose ranges overlap are not clearly different. Settings → Evals → Attempts per case raises the attempts.")
    para("n/a: the suite checks search, not a chat model. – : that model has no run of the suite. * : the run covered only part of the suite.")
    para("Search: first / top 5 / top 10 is the share of questions whose right note came that high. MRR is 1 when it is always first. nDCG@10 is like MRR with a gentler fall for a lower place.")
    para("Setup: reasoning, sampling and context change what a model does; every run keeps them (Details shows them, and warns when two models were set up differently). They are chosen in the run setup, sampling and context for each model (the model's own and 128k unless changed, kept per model for the next run), and evals have their own system prompt (Settings → Prompts → Eval system prompt): nothing comes from the Chat's settings, so changing the chat never cuts a model off from its saved runs. Another sampling or context is a row of its own (· T1.0 …, · 64k). m on the Ready screen sets the model(s) and reasoning for one run; ticking several models runs them one after another, each started by you.")
    para("Judge: answer cases are graded by the Eval judge model (Settings → Evals), which must quote its evidence; a model is not its own judge unless no other is set, and the Ready screen says so.")
    title("The suites that ship")
    para("basic (a small first check), retrieval (search only), tools-core (how a model uses the tools), answers (graded answers), safety (hidden instructions, unanswerable questions), conversation (several messages), long-context (one fact in a long log), coding (two small Python projects that edit existing files in a project folder, scored by a hidden test command; needs python3), coding-agent (the checkable core of the owner's real benchmark prompts, one plain-JavaScript module per case, the real spec text, a visible verify the model must run and quote, a hidden check made of the slips the owner saw; needs node), empty-replies (the Octopus benchmark prompt, copied in: a failure is the model ending a round with no text and no call, even when the nudge got an answer afterwards), mcp-open (real MCP servers, needs internet).")
    title("Your own cases")
    para("Your own suites are JSON files in <data folder>/evals (Settings → Evals → e opens the folder). arcana --eval-generate makes search questions from your notes.")
    title("From a terminal")
    para("arcana --eval <suite> --model <name> [--judge <name>] [--repeat n] [--compare] · arcana --eval-keep-failures · arcana --eval-generate [name]", Palette.Muted)
    return out
}

/** A job's question as a dialog: its first sentence is the title, the rest the message. */
@Composable
internal fun JobQuestion(text: String, yes: String) {
    val i = text.indexOf(". ")
    val (title, message) = if (i in 12..160) text.substring(0, i + 1) to text.substring(i + 2) else if (text.length <= 140) text to null else text.take(110).trimEnd() + "…" to text
    AlertDialog(title, listOf(ActionItem("y", yes.lowercase().replaceFirstChar { it.uppercase() }), ActionItem("any other key", "No, leave it")), style = DialogStyle.Confirm, message = message)
}

@Composable
fun EvalsScreen(app: AppContext) {
    val navigator = com.arcana.brain.app.navigation.LocalNavigator.current
    val vaultRoot = remember(app.config.vaultPath) { app.openVault().getOrNull()?.root }
    var tick by remember { mutableIntStateOf(0) }
    // a model run at a chosen reasoning level is compared as its own entry (EvalStats.byVariant)
    val allRuns = remember(tick, vaultRoot) { EvalStats.byVariant(EvalCatalog.store(vaultRoot)?.all().orEmpty()) }
    // said once: old runs of an earlier scoring were removed when the vault was first read (EvalCatalog.sweepOld)
    val sweepNote = remember(vaultRoot) { EvalCatalog.takeSweepNote(vaultRoot) }
    // the models ticked on Compare (Space): when any are, every analysis page (Compare, Overview, Cases, Why it fails, History) shows only them; Esc shows all again.
    // Kept while the screen is open, not saved. Search-only runs stay: they are not a model.
    val ticked = remember { mutableStateListOf<String>() }
    // what "default" reasoning is for each model seen here, so no label says a bare "default" (ModelDefaults)
    val modelsSeen = remember(allRuns, app.connection) {
        allRuns.map { it.model } + when (val c = app.connection) { is com.arcana.brain.app.Connection.Online -> c.models; else -> emptyList() }.filter { !it.lowercase().contains("embed") } + app.config.model
    }
    LaunchedEffect(modelsSeen) { ModelDefaults.learn(app, modelsSeen) }
    // `r` also reads again what Ollama says about each model (a model pulled again, a changed Modelfile)
    var modelsRefresh by remember { mutableStateOf(0) }
    LaunchedEffect(modelsRefresh) { if (modelsRefresh > 0) app.syncProfiles() }
    val defaultsKnown = ModelDefaults.words.toMap()
    val runs = remember(allRuns, ticked.toList()) { if (ticked.isEmpty()) allRuns else allRuns.filter { it.model in ticked || it.model == EvalStats.SEARCH_ONLY } }
    val infos = remember(tick, vaultRoot) { EvalCatalog.overview(vaultRoot) }
    val sizes = remember(infos) { infos.associate { it.name to it.cases.size } }
    // "all suites" runs every suite that ships with Arcana (and your regressions); your other suites are run one by one
    val allNames = remember(infos) { infos.filter { it.error == null && it.cases.isNotEmpty() && (it.name in EvalCatalog.BUILT_IN || it.name == EvalCatalog.REGRESSIONS) }.map { it.name } }
    val allRow = remember(allNames, infos) { EvalCatalog.SuiteInfo(ALL_SUITES, true, null, infos.filter { it.name in allNames }.flatMap { it.cases }, null, null) }
    // the Run page is first; with saved runs the screen opens on Compare
    var page by remember { mutableIntStateOf(if (allRuns.isEmpty()) 0 else EvalsPage.Compare.ordinal) }
    var suiteAt by remember { mutableIntStateOf(0) }
    val output = remember { OutputState().also { it.showTop() } }
    val picker = remember { PickerState() }
    /** The Run tree: the suites opened to show their cases (c), and the cases ticked to run together (Space; a suite ticks all its own); none ticked means the highlighted row alone. */
    val openSuites = remember { mutableStateListOf<String>() }
    val caseTicks = remember { mutableStateListOf<String>() }
    val treeRows = suiteRows(allRow, infos, openSuites.toList())
    fun rowLabel(r: SuiteRow) = r.case?.let { c -> "${r.info.cases.indexOf(c) + 1}. ${c.id}" } ?: r.info.name
    fun metaOf(i: EvalCatalog.SuiteInfo) =
        if (i === allRow) "${allNames.size} suites · ${allRow.cases.size} cases"
        else if (i.error != null) "⚠ cannot be read"
        else "${i.cases.size} cases · " + (i.last?.let { r -> "${suiteMark(i)} ${r.passed}/${r.results.size}" } ?: "○ never run")
    val modelPicker = remember { PickerState() }
    // the Custom page: its own ticks (nothing ticked = all), the two lists and which one has the keys
    val customModels = remember { mutableStateListOf<String>() }
    val customAspects = remember { mutableStateListOf<String>() }
    val customModelPicker = remember { PickerState() }
    val customAspectPicker = remember { PickerState() }
    var customOnAspects by remember { mutableStateOf(false) }
    val context = remember { ContextState() }
    // reading mode (Enter on Custom, or on a model on Compare): the report fills the screen and ↑↓ scroll it, instead of PgUp/PgDn on a narrow panel
    var readingOn by remember { mutableStateOf(false) }
    val runPicker = remember { PickerState() }
    var deleting by remember { mutableStateOf<List<EvalRun>?>(null) }   // one run, or every run of a batch
    /** The runs ticked on Results (Space), by [runKey]: `f` asks their failed cases again. */
    val runTicks = remember { mutableStateListOf<String>() }
    /** The reruns waiting for Enter (the plan is shown in the right pane first), or null. */
    var rerunAsk by remember { mutableStateOf<List<RerunItem>?>(null) }
    /** The plan shown is a recheck for the harness of now (Drift page) and not the failed cases of a run; and the page to go back to when it is left. */
    var rerunRecheck by remember { mutableStateOf(false) }
    var rerunBack by remember { mutableStateOf<Int?>(null) }
    // what Arcana is now: read once (it builds the tools to hash them); the drift report is made again when the runs or the system prompt change
    val harnessNow = remember { com.arcana.brain.core.eval.HarnessPrint.current() }
    val driftReport = remember(allRuns, com.arcana.brain.core.eval.EvalProfile.prompt(app.config), harnessNow) { com.arcana.brain.core.eval.EvalDrift.analyse(allRuns, com.arcana.brain.core.eval.EvalDrift.nowParts(harnessNow, com.arcana.brain.core.eval.EvalProfile.prompt(app.config))) }
    /** The test the cursor is on, on the Drift page (an index into its series; -1 = none): f, v and Enter act on it alone. */
    var driftFocus by remember { mutableStateOf(-1) }
    /** Every test is listed on the Drift page (a), not only those that failed or are flaky. */
    var driftAll by remember { mutableStateOf(false) }
    /** The model (with its reasoning) on Compare whose saved runs are about to be deleted, waiting for y. */
    var deletingModel by remember { mutableStateOf<String?>(null) }
    val holder = app.evalRun
    var session by holder::session
    // what is being run and what follows it: a sequence of models runs one after another, each started by the user
    var plan by holder::plan
    // the run setup between picking a suite and the run (EvalRunForm.kt)
    var form by remember { mutableStateOf<RunForm?>(null) }
    /** Health `t` / Results `t`: the setup for more attempts on a saved run, filled in; Enter starts it (the same way Run what is missing opens the Run setup). */
    var moreForm by remember { mutableStateOf<MoreForm?>(null) }
    /** Every run the setup will top up (the one under [moreForm] first), and the ones still waiting after the one running: they start by themselves, one after the other. */
    var moreAll by remember { mutableStateOf<List<MoreForm>>(emptyList()) }
    var moreQueue by remember { mutableStateOf<List<MoreForm>>(emptyList()) }
    val pages = EvalsPage.entries
    val current = pages[page]
    val contextRows = remember(runs) { com.arcana.brain.core.eval.EvalContext.rows(runs) }
    FocusMode(current == EvalsPage.Context && context.picker.filtering)
    val suites = runs.map { it.suite }.distinct().sorted()
    val suite = suites.getOrNull(suiteAt.coerceIn(0, (suites.size - 1).coerceAtLeast(0)))
    val width = outputWidth()
    // a run belongs to the app (EvalRunHolder): leaving this screen does not cancel it; c cancels it, and asks first
    var confirmDiscard by remember { mutableStateOf(false) }
    // runs not saved yet (Arcana closed, the run cancelled): their journals, to continue them or save them as they are
    val unfinished = remember(tick, vaultRoot, session) { EvalCatalog.journal(vaultRoot)?.let { j -> j.all().filter { e -> e.file != session?.journalFile }.filter { e -> e.results.isNotEmpty().also { has -> if (!has) j.delete(e.file) } } }.orEmpty() }   // a stopped run with no finished case has nothing to continue or save: its journal goes
    // what to do next, worked out from what is saved (a person cannot know the order of run, check and top-up); the urgent ones show on every page
    val suitesMap = remember(infos) { infos.filter { it.error == null }.associate { it.name to it.cases } }
    val rawRuns = remember(tick, vaultRoot) { EvalCatalog.store(vaultRoot)?.all().orEmpty() }
    val baseline = remember(tick, vaultRoot) { com.arcana.brain.core.eval.EvalBaseline.read(vaultRoot) }
    val advice = remember(rawRuns, suitesMap, unfinished.size, baseline) { com.arcana.brain.core.eval.EvalAdvice.next(rawRuns, suitesMap, harnessNow, unfinished = unfinished.size, baseline = baseline?.models) }
    /** The task that is running or finished (more attempts, a check, cleaning up) and the keys that ask about it. */
    var job by remember { mutableStateOf<EvalJob?>(null) }
    var jobCancelAsk by remember { mutableStateOf(false) }
    var jobAsk by remember { mutableStateOf<PendingJob?>(null) }
    var healthAt by remember { mutableIntStateOf(0) }
    var healthDetails by remember { mutableStateOf(false) }
    var healthFocus by remember { mutableStateOf(false) }
    var healthScroll by remember { mutableIntStateOf(0) }
    /** How far the evidence can scroll; written when the page is drawn, read by the keys (not state: it must not cause a redraw). */
    val healthMax = remember { IntArray(1) }
    fun realModel(r: EvalRun) = r.baseModel.ifBlank { r.model }
    /** The settings as the run was made (reasoning, sampling, context): the commands add attempts only under the conditions of the saved run; the user's settings are never changed. */
    fun configOf(r: EvalRun?): com.arcana.brain.core.AppConfig = if (r == null) app.config else com.arcana.brain.core.eval.EvalSetup.restore(app.config, r.setup).copy(model = realModel(r))
    fun askJob(text: String, yes: String = "START it", make: () -> EvalJob?) { jobAsk = PendingJob(text, yes, make) }
    /** The cases to ask again after a change, per saved run (see [com.arcana.brain.core.eval.EvalTouched]); the failed ones count only when they were last seen under another harness. */
    val touchesNow = remember(allRuns, suitesMap, driftReport) {
        val stale = driftReport.series.associate { it.latestRun to it.recheck.map { o -> o.id }.toSet() }
        com.arcana.brain.core.eval.EvalTouched.of(allRuns, { suitesMap[it].orEmpty() }, { r -> stale[r].orEmpty() })
    }
    fun hasOpenCases(r: EvalRun) = com.arcana.brain.core.eval.EvalTopUp.settle(r.results, suitesMap[r.suite].orEmpty().filter { it.level != com.arcana.brain.core.eval.EvalLevel.RETRIEVAL }, 5).isNotEmpty()
    /** Why a run cannot be topped up now (null: it can): made under another setup, tools or prompts, or with other cases. */
    fun topUpBlock(r: EvalRun): String? = com.arcana.brain.core.eval.EvalTopUp.mismatch(r.copy(model = realModel(r), baseModel = ""), realModel(r), com.arcana.brain.core.eval.EvalSetup.describe(configOf(r)), com.arcana.brain.core.eval.EvalSuite.fingerprint(suitesMap[r.suite].orEmpty().filter { c -> r.results.any { it.id == c.id } }), harnessNow.encode())
    fun settleCandidates() = allRuns.filter { it.model != EvalStats.SEARCH_ONLY && it.model != "none" }.sortedByDescending { it.at }.filter { hasOpenCases(it) }
    /** The latest saved run that has cases left open by luck and may still be topped up (made under today's tools, prompts and setup): what "more attempts" on the Health page takes. */
    fun settleRun(): EvalRun? = settleCandidates().firstOrNull { topUpBlock(it) == null }
    /** A run that cannot take more attempts: what happened, why, and the way on (a fresh run of the same suite, model and setup, at the Ready screen: Enter starts it, Esc leaves). */
    fun askRerun(r: EvalRun, why: String) {
        val minutes = (r.millis / 60_000).toInt().coerceAtLeast(1)
        askJob("More attempts cannot be added to ${r.suite} · ${realModel(r)} (the run of ${r.at.take(10)}): $why. Adding them would mix two setups and the numbers would mean nothing. What works: run ${r.suite} again for ${realModel(r)} with today's setup (about $minutes min, the same reasoning and sampling as that run). Its attempts then replace that run in Compare, and more attempts work on it again.", yes = "OPEN a fresh run") {
            val loaded = runCatching { EvalCatalog.load(r.suite, vaultRoot) }.getOrElse { navigator.showToast(it.message ?: "Cannot read the suite.", true); return@askJob null }
            plan = RunPlan(listOf(r.suite), emptyList(), null, listOf(realModel(r)), listOf(configOf(r).thinking), false)
            session = EvalSession(app, loaded, null, vaultRoot, save = true, modelOverride = realModel(r), setupFrom = r.setup)
            navigator.showToast("Ready. Enter starts the run, Esc leaves it.", false)
            null
        }
    }
    /** More attempts for a saved run: `settle` asks only the cases that passed some attempts and not others (up to 5), otherwise every case with fewer than 6. */
    /** The setup of more attempts for one saved run; null (and [moreWhy] says why) when no case needs any. */
    var moreWhy = ""
    fun moreItem(r: EvalRun, settleAsked: Boolean): MoreForm? {
        // `t` asks only the cases that passed some attempts and failed others; when none is left but cases have few attempts (a guard that failed once), it goes on with them instead of stopping
        val cases = suitesMap[r.suite].orEmpty().filter { c -> c.level != com.arcana.brain.core.eval.EvalLevel.RETRIEVAL }
        val settle = settleAsked && com.arcana.brain.core.eval.EvalTopUp.settle(r.results, cases, 5).isNotEmpty()
        val widened = settleAsked && !settle && com.arcana.brain.core.eval.EvalTopUp.missing(r.results, cases, 6).isNotEmpty()
        val target = if (settle) 5 else 6
        val need = (if (settle) com.arcana.brain.core.eval.EvalTopUp.settle(r.results, cases, target) else com.arcana.brain.core.eval.EvalTopUp.missing(r.results, cases, target, passedGuards = !widened))
        if (need.isEmpty()) { moreWhy = if (settle) "No case of this run is left open by luck: none passed only some attempts (or each has $target already)." else "Every case of this run already has $target attempts or more."; return null }
        val attempts = need.sumOf { it.second }
        val per = r.results.filter { x -> need.any { it.first.id == x.id } }.mapNotNull { x -> x.modelMillis.takeIf { it > 0 && x.runs > 0 }?.let { it / x.runs } }.average().takeIf { !it.isNaN() }
        val minutes = per?.let { (it * attempts / 60_000).toInt().coerceAtLeast(1) }
        return MoreForm(r, realModel(r), com.arcana.brain.core.eval.EvalSetup.parts(r.setup)["reasoning"] ?: "default", need, target, settle, widened, minutes)
    }
    /** More attempts for a saved run: `settle` asks only the cases that passed some attempts and not others (up to 5), otherwise every case with fewer than 6. */
    fun askMoreAttempts(r: EvalRun, settleAsked: Boolean) {
        // a run made under other tools, prompts or setup cannot take more attempts (they would mix two setups): say why and offer what does work, a fresh run
        topUpBlock(r)?.let { why -> askRerun(r, why); return }
        val item = moreItem(r, settleAsked) ?: run { navigator.showToast(moreWhy, false); return }
        moreForm = item; moreAll = listOf(item)
    }
    /** Health → More attempts: every saved run that has cases left open by luck (the latest of each model, level and suite), all in one setup, one after the other. False when there is none. */
    fun askMoreAll(): Boolean {
        val items = settleCandidates().filter { topUpBlock(it) == null }.distinctBy { Triple(it.suite, realModel(it), it.setup) }.mapNotNull { moreItem(it, true) }
        if (items.isEmpty()) return false
        moreForm = items.first(); moreAll = items
        return true
    }
    /** Enter on the more-attempts setup: the same run screen as any run (attempt by attempt, pause, skip, the model's live work); it saves itself. */
    fun startMore(m: MoreForm, rest: List<MoreForm> = emptyList()) {
        val r = m.run
        val loaded = runCatching { EvalCatalog.load(r.suite, vaultRoot) }.getOrElse { navigator.showToast(it.message ?: "Cannot read the suite.", true); return }
        val inRun = loaded.copy(cases = loaded.cases.filter { c -> r.results.any { it.id == c.id } })
        plan = RunPlan(listOf(r.suite), emptyList(), null, listOf(realModel(r)), listOf(configOf(r).thinking), false)
        session = EvalSession(app, inRun, null, vaultRoot, save = true, modelOverride = realModel(r), setupFrom = r.setup, topUp = r.copy(model = realModel(r), baseModel = ""), topUpTarget = m.target, topUpSettle = m.settle, topUpOnly = m.need.map { it.first.id }.toSet()).also { it.start() }
        moreForm = null; moreQueue = rest
    }
    fun askRegrade() = askJob("Grade every saved run again with today's checks, from the attempts kept whole (the model's files and answers are not asked again). Cases that run commands or call tools cost no model time; answer cases ask the judge (${app.config.evalJudge.ifBlank { "the tested model" }}) once more. Use it after a check or a grader was fixed. Results change only where the new check disagrees with the old one.") {
        EvalJob("Grade again · saved runs", "Compare and Health now use the new grades.").start { out -> EvalJob.cli(app.config, listOf("--eval-regrade"), out) }
    }
    fun askBaseline() {
        val names = com.arcana.brain.core.eval.EvalBaseline.modelsOf(rawRuns)
        if (names.isEmpty()) { navigator.showToast("No saved run has a model yet.", false); return }
        askJob("Remember ${names.size} model${if (names.size == 1) "" else "s"} (${names.sorted().joinToString()}) as what the headline set is calibrated for. A model outside this list that passes 90% or more of the headline set is then reported as a new level. It replaces the earlier baseline; no model is run, runs and results stay.") {
            EvalJob("Set the baseline").start { out ->
                com.arcana.brain.core.eval.EvalBaseline.write(vaultRoot!!, names, java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH-mm-ss")))
                out("Baseline set: ${names.sorted().joinToString()}"); 0
            }
        }
    }
    var labelsNote by remember { mutableStateOf<String?>(null) }
    /** The time the label changes add to or take from every later run, per model, so the rule that the eval does not grow longer is checked before saying yes. */
    fun timeLine(t: com.arcana.brain.core.eval.EvalRecalibrate.TimeChange): String {
        if (t.addedMillis == 0L && t.removedMillis == 0L && t.unknown == 0) return ""
        fun m(ms: Long) = "%.0f".format(java.util.Locale.ROOT, ms / 60_000.0)
        val net = t.addedMillis - t.removedMillis
        return "Every later run, per model: +${m(t.addedMillis)} min (a headline case is asked more times than a guard), −${m(t.removedMillis)} min; " +
            (if (net > 30_000) "about ${m(net)} min longer: to keep it the same, remove a case that tells your models nothing. " else if (net < -30_000) "about ${m(-net)} min shorter. " else "about the same. ") +
            (if (t.unknown > 0) "${t.unknown} case${if (t.unknown == 1) " has" else "s have"} no saved time and ${if (t.unknown == 1) "is" else "are"} not counted. " else "")
    }
    fun askRecalibrate() {
        val base = baseline?.models ?: run { navigator.showToast("Set the baseline first (b): the rule needs to know which models it is for.", false); return }
        val p = com.arcana.brain.core.eval.EvalRecalibrate.propose(rawRuns, suitesMap, base)
        fun names(l: List<com.arcana.brain.core.eval.EvalRecalibrate.Change>) = l.take(6).joinToString { it.key } + if (l.size > 6) " and ${l.size - 6} more" else ""
        if (p.changes.isEmpty()) {
            labelsNote = "Your ${base.size} baseline model${if (base.size == 1) "" else "s"} do not give a reason to change any label." +
                (if (p.undecided.isNotEmpty()) " Not proven yet (kept as headline): ${p.undecided.take(4).joinToString()}. More attempts (t) or a harder case settle them." else "") +
                " Nothing was changed; no model was run."
            return
        }
        askJob("Change ${p.changes.size} label${if (p.changes.size == 1) "" else "s"} for your baseline models (${base.sorted().joinToString()}). " +
            (if (p.promote.isNotEmpty()) "Make headline (your models disagree on them): ${names(p.promote)}. " else "") + (if (p.demote.isNotEmpty()) "Make guard (every model passes them): ${names(p.demote)}. " else "") +
            timeLine(com.arcana.brain.core.eval.EvalRecalibrate.timeChange(p.changes, rawRuns, suitesMap, base)) +
            "Kept as they are: ${p.undecided.size} headline case${if (p.undecided.size == 1) "" else "s"} not proven yet, ${p.unchecked} case${if (p.unchecked == 1) "" else "s"} too few of your models ran. Saved in your vault over the shipped labels; runs and results stay; no model is run.") {
            EvalJob("Recalibrate the labels").start { out ->
                com.arcana.brain.core.eval.EvalRecalibrate.apply(vaultRoot!!, p.changes)
                p.changes.forEach { out("${it.key}: ${it.from} → ${it.to} (${it.reason})") }; out("Saved ${p.changes.size} label${if (p.changes.size == 1) "" else "s"}."); 0
            }
        }
    }
    fun askShippedLabels() {
        val n = com.arcana.brain.core.eval.EvalRecalibrate.read(vaultRoot).size
        if (n == 0) { navigator.showToast("You have no labels of your own: the shipped ones apply.", false); return }
        askJob("Delete your $n own label${if (n == 1) "" else "s"} so the labels that come with Arcana apply again. Runs and results stay; no model is run.") {
            EvalJob("Back to the shipped labels").start { out -> com.arcana.brain.core.eval.EvalRecalibrate.write(vaultRoot!!, emptyMap()); out("Your labels are deleted."); 0 }
        }
    }
    fun askPrune() = askJob("Delete the kept attempts that no saved run refers to (never by age). Runs and results stay.") { EvalJob("Clean up · kept attempts").start { out -> EvalJob.cli(app.config, listOf("--eval-prune"), out) } }
    fun askForgetReplies() = askJob("Forget the kept model replies. A rerun then asks the model again instead of replaying (slower, new samples). Runs and attempts stay.") { EvalJob("Clean up · kept replies").start { out -> EvalJob.cli(app.config, listOf("--eval-replay-clear"), out) } }
    /** The latest saved run that has cases left open by luck (passed some attempts, not all): what "more attempts" on the Health page takes. */
    val healthActs = remember(advice, allRuns, suitesMap, app.config.evalReference, app.config.evalJudge) {
        val newest = allRuns.filter { it.model != EvalStats.SEARCH_ONLY && it.model != "none" }
        val ref = app.config.evalReference.trim().ifEmpty { newest.maxByOrNull { it.at }?.let { it.baseModel.ifBlank { it.model } } ?: app.config.model }
        healthActions(advice, ref, settleRun()?.let { "${it.suite} · ${it.model}" }, app.config.evalJudge, baseline, com.arcana.brain.core.eval.EvalBaseline.modelsOf(rawRuns), com.arcana.brain.core.eval.EvalRecalibrate.read(vaultRoot).size, touchesNow.size)
    }
    val healthRows = remember(allRuns, suitesMap) { EvalInsight.health(allRuns, suitesMap).filter { h -> allRuns.any { it.suite == h.suite } } }
    val healthRange = remember(rawRuns, suitesMap, baseline) { EvalRange.report(rawRuns, suitesMap, baseline?.models) }
    val healthCoverage = remember(suitesMap) { EvalInsight.coverageRows(suitesMap) }
    /** The change check: the headline cases twice with the reference model, the ones that moved settled, one verdict. The setup is the one the reference model's latest run was made under. */
    fun askCheck() {
        val newest = allRuns.filter { it.model != EvalStats.SEARCH_ONLY && it.model != "none" }
        val ref = app.config.evalReference.trim().ifEmpty { newest.maxByOrNull { it.at }?.let { realModel(it) } ?: app.config.model }
        val base = newest.filter { realModel(it) == ref }.maxByOrNull { it.at }
        askJob("Check that nothing got worse: the headline cases twice with $ref${base?.let { " (reasoning ${com.arcana.brain.core.eval.EvalSetup.parts(it.setup)["reasoning"] ?: "default"})" }.orEmpty()}, then the cases that moved are asked again; replies kept from before are replayed. It can take half an hour on a slow model.") {
            EvalJob("Check · $ref", "Compare shows the new runs; the verdict is above.").start { out ->
                EvalJob.cli(configOf(base), listOf("--eval-check", "--model", ref), out)
            }
        }
    }
    /** Set below, once [openForm] exists: Health → "Run what is missing" opens the setup already filled in. */
    val openMissing = remember { arrayOf<() -> Unit>({}) }
    /** Set below, once [openForm] exists: Health and Drift → "Rerun what the change touched". */
    val openTouched = remember { arrayOf<() -> Unit>({}) }
    /** What a Health action does (Enter on it, or its letter): the letters on the list are keys, not only labels. */
    fun healthDo(id: String?) {
        when (id) {
            "run" -> openMissing[0]()
            "touched" -> openTouched[0]()
            "check" -> askCheck()
            "more" -> if (askMoreAll()) Unit else settleRun()?.let { askMoreAttempts(it, settleAsked = true) } ?: settleCandidates().firstOrNull()?.let { askRerun(it, topUpBlock(it).orEmpty()) } ?: navigator.showToast("No case of any saved run is left open by luck: every case that passed some attempts and failed others has its 5 attempts. Health → Cases lists what is still not told apart.", false)
            "regrade" -> askRegrade()
            "prune" -> askPrune()
            "baseline" -> askBaseline()
            "recalibrate" -> askRecalibrate()
            "shipped" -> askShippedLabels()
            "replies" -> askForgetReplies()
            "details" -> healthDetails = true
        }
    }
    var confirmDropJournal by remember { mutableStateOf(false) }
    /** The number of cases of each run of a sequence, worked out once when the sequence starts (by its id): a run that was saved counts as complete in *missing* mode, so working it out again for each run would shrink the total and restart the bar. */
    val frozenSizes = remember { HashMap<String, List<Int>>() }

    /** The runs of a plan in order: every model through every suite that needs a chat model, then the suites that only search, once. */
    fun stepsOf(p: RunPlan, withOmitted: Boolean = false): List<Step> {
        if (p.reruns.isNotEmpty()) return p.reruns.map { Step(it.run.suite, it.model, it.level, true, it.model, it.level, rerun = it.failed.size, touched = it.why.isNotEmpty()) }
        val needs = { n: String -> infos.firstOrNull { it.name == n }?.needsModel != false }
        return runSteps(p.suites, p.models, p.thinkings, needs, { m, level -> ModelDefaults.values[(m ?: app.config.model).substringBefore(" · ")]?.let { com.arcana.brain.core.ThinkLevels.accepts(level, it) } ?: true }) { m -> ModelDefaults.words[(m ?: app.config.model).substringBefore(" · ")].orEmpty() }.map {
            Step(it.suite, it.model, it.thinking, needs(it.suite), it.model ?: app.config.model, (it.thinking ?: app.config.thinking).ifBlank { "default" })
        }.filter { withOmitted || !omittedRun(p.omit, it.key(), it.suite) }.let { base ->
            // the whole setup again, pass after pass (so a stopped sequence still has complete passes); a suite that only searches gives the same result every time, so it is in the first pass only
            if (p.rounds <= 1) base else (1..p.rounds).flatMap { r -> base.filter { r == 1 || it.needsModel }.map { b -> Step(b.suite, b.model, b.thinking, b.needsModel, b.shownModel, b.shownLevel, r, p.rounds) } }
        }
    }
    /** The cases a run of a whole suite asks: the tier chosen in Settings → Evals (headline by default); cases ticked by hand ([caseIds]) are always run, whatever their tier. */
    fun tierCases(cases: List<com.arcana.brain.core.eval.EvalCase>, caseIds: List<String>) = if (caseIds.isNotEmpty()) cases else com.arcana.brain.core.eval.EvalTier.select(cases, app.config.evalTier)
    /** Whether the plan completes each model's set instead of asking a tier: the Run page's choice *missing*; cases ticked by hand are always asked as they are. */
    fun fillOn(caseIds: List<String>) = caseIds.isEmpty() && app.config.evalTier == com.arcana.brain.core.eval.EvalTier.MISSING
    /** For a step of a plan in *missing* mode: what that model still lacks in its saved run of the suite ([com.arcana.brain.core.eval.EvalFill]). Null for a step that needs no model's own cases. */
    fun fillFor(st: Step, level: String?, choices: Map<String, com.arcana.brain.core.eval.EvalModelChoice>): com.arcana.brain.core.eval.EvalFill.Plan {
        val all = infos.firstOrNull { it.name == st.suite }?.cases.orEmpty().filter { level == null || it.level == level }
        val noModel = !st.needsModel
        val setup = if (noModel) "" else EvalSession.setupOf(app.config, st.model, st.thinking, st.model?.let { choices[it] })
        return com.arcana.brain.core.eval.EvalFill.plan(EvalCatalog.store(vaultRoot)?.runs(st.suite).orEmpty(), st.suite, all, if (noModel) "none" else (st.model ?: app.config.model), setup, harnessNow.encode())
    }
    /** Where step [at] is in the batch, in the words of the screen: which model, which of its suites, which step of all. */
    fun batchPosition(steps: List<Step>, at: Int): String {
        val st = steps[at]
        if (!st.needsModel) return "search only › ${st.suite} · step ${at + 1} of ${steps.size}"
        val models = steps.filter { it.needsModel }.map { it.shownModel to it.shownLevel }.distinct()
        val mine = steps.withIndex().filter { it.value.needsModel && it.value.shownModel == st.shownModel && it.value.shownLevel == st.shownLevel }
        return "model ${models.indexOf(st.shownModel to st.shownLevel) + 1} of ${models.size} · suite ${mine.indexOfFirst { it.index == at } + 1} of ${mine.size} (${st.suite}) · step ${at + 1} of ${steps.size}"
    }
    /** Gets step [at] of a plan ready (not started). */
    fun prepare(suites: List<String>, caseIds: List<String>, level: String?, models: List<String> = emptyList(), thinkings: List<String?> = listOf("default"), auto: Boolean = false, at: Int = 0, tallies: List<StepTally> = emptyList(), repeat: Int = 0, parallel: Int = 1, sequenceId: String = "", choices: Map<String, com.arcana.brain.core.eval.EvalModelChoice> = emptyMap(), omit: Set<String> = emptySet(), rounds: Int = 1, reruns: List<RerunItem> = emptyList(), continuing: Pair<List<com.arcana.brain.core.eval.CaseResult>, java.nio.file.Path>? = null) {
        val p0 = RunPlan(suites, caseIds, level, models, thinkings, auto, at, tallies, repeat, parallel, sequenceId, choices, omit, rounds, reruns)
        val p = if (sequenceId.isEmpty() && stepsOf(p0).size > 1) RunPlan(suites, caseIds, level, models, thinkings, auto, at, tallies, repeat, parallel, com.arcana.brain.core.eval.EvalStore.now(), choices, omit, rounds, reruns) else p0
        val steps = stepsOf(p)
        val step = steps.getOrNull(at) ?: return
        // the cases of a step that will really be asked (the ones left out are not part of the progress)
        fun sizeOf(st: Step) = if (p.reruns.isNotEmpty()) p.reruns.getOrNull(steps.indexOf(st))?.failed?.size ?: 0 else if (fillOn(caseIds)) fillFor(st, level, choices).missing.count { !omittedCase(omit, st.key(), st.suite, it.id) } else tierCases(infos.firstOrNull { it.name == st.suite }?.cases.orEmpty(), caseIds).count { !omittedCase(omit, st.key(), st.suite, it.id) }
        val planned: List<Int> = if (p.sequenceId.isEmpty()) steps.map { sizeOf(it) } else frozenSizes.getOrPut(p.sequenceId) { steps.map { sizeOf(it) } }
        val loaded = runCatching { EvalCatalog.load(step.suite, vaultRoot) }.getOrElse { navigator.showToast(it.message ?: "Cannot read the suite.", true); return }
        val chosen = loaded.copy(cases = tierCases(loaded.cases, caseIds).filter { (caseIds.isEmpty() || it.id in caseIds) && !omittedCase(omit, step.key(), step.suite, it.id) })
        // missing mode: a model whose saved run already has every case of the suite is passed over (its set is complete)
        if (fillOn(caseIds) && p.reruns.isEmpty() && fillFor(step, level, choices).complete) {
            if (steps.size > 1 && at < steps.size - 1) { prepare(suites, caseIds, level, models, thinkings, auto, at + 1, tallies + StepTally(step.label(), 0), repeat, parallel, p.sequenceId, choices, omit, rounds, reruns); return }
            navigator.showToast(if (steps.size > 1) "Nothing is missing: every model and suite you ticked already has a result for every case (the last one checked: ${step.shownModel} · ${step.suite}). Nothing was started. To ask cases again, set Cases to run to all, or tick another model or suite." else "Nothing is missing: ${step.shownModel} already has a result for every case of ${step.suite}. Nothing was started. Pick another model or suite, or set Cases to run to all to ask them again.", false); return
        }
        // a suite with no case in the chosen tier (conversation is all guard, so a headline sequence has nothing to ask there) is passed over, not the end of the sequence
        if (chosen.cases.none { level == null || it.level == level } && steps.size > 1 && at < steps.size - 1) { prepare(suites, caseIds, level, models, thinkings, auto, at + 1, tallies + StepTally(step.label(), 0), repeat, parallel, p.sequenceId, choices, omit, rounds, reruns); return }
        if (chosen.cases.none { level == null || it.level == level }) { navigator.showToast("${step.suite} has no case to run${level?.let { " at the $it level" } ?: ""}.", true); return }
        // the steps behind are counted as they really ran and this one as it really asks; only the steps ahead use the plan's estimate (so the whole never disagrees with the step on screen)
        val sizes = planned.mapIndexed { i, n -> if (i < at) tallies.getOrNull(i)?.total ?: n else if (i == at && p.reruns.isEmpty() && fillOn(caseIds)) n else if (i == at) chosen.cases.count { level == null || it.level == level } - (p.reruns.getOrNull(at)?.kept?.count { k -> chosen.cases.any { it.id == k.id } } ?: 0) else n }
        plan = p
        val again = p.reruns.getOrNull(at)
        session = EvalSession(
            app, chosen, level, vaultRoot, save = caseIds.isEmpty() && level == null && !anyCaseOmitted(omit, step.key(), step.suite), modelOverride = step.model, thinkingOverride = step.thinking, choice = step.model?.let { choices[it] }, upNext = steps.drop(at + 1).map { it.label() },
            upNextRuns = steps.withIndex().drop(at + 1).map { (i, st) -> com.arcana.brain.app.NextRun(st.suite, st.model, st.thinking, st.needsModel, asks = if (p.reruns.isNotEmpty()) p.reruns.getOrNull(i)?.failed?.map { it.id }?.toSet().orEmpty() else if (fillOn(caseIds)) fillFor(st, level, choices).missing.filter { !omittedCase(omit, st.key(), st.suite, it.id) }.map { it.id }.toSet() else null) },
            stepPlan = if (steps.size > 1) steps.mapIndexed { i, st -> StepTally(st.label(), sizes[i]) } else emptyList(), finished = tallies,
            casesBefore = if (steps.size > 1) sizes.take(at).sum() else 0,
            casesAll = if (steps.size > 1) sizes.sum() else 0,
            modelSuites = (if (step.needsModel) steps.filter { it.needsModel && it.shownModel == step.shownModel && it.shownLevel == step.shownLevel } else steps.filter { !it.needsModel }).size.coerceAtLeast(1),
            modelSuiteAt = (if (step.needsModel) steps.filter { it.needsModel && it.shownModel == step.shownModel && it.shownLevel == step.shownLevel } else steps.filter { !it.needsModel }).indexOf(step).coerceAtLeast(0),
            modelName = if (step.needsModel) "${step.shownModel} · ${levelLabel(step.shownModel, step.shownLevel)}" else "search only",
            sequence = if (steps.size > 1) batchPosition(steps, at) else null, sequenceAuto = auto && steps.size > 1,
            repeatOverride = repeat.takeIf { it > 0 }, parallel = parallel, sequenceId = p.sequenceId,
            resume = again?.kept ?: continuing?.first.orEmpty(), resumeFile = continuing?.second, journalPlan = if (p.reruns.isEmpty()) com.arcana.brain.core.eval.JournalPlan(suites, caseIds, level, models, thinkings, auto, at, repeat, parallel, p.sequenceId, com.arcana.brain.core.eval.EvalSampling.DEFAULT, omit.toList(), rounds, choices) else null, setupFrom = again?.run?.setup, rerunOf = again?.run?.at.orEmpty(),
            fillMissing = fillOn(caseIds) && p.reruns.isEmpty(),
        )
    }
    fun runOne(name: String, caseIds: List<String> = emptyList(), level: String? = null) = prepare(listOf(name), caseIds, level)
    /** Gets an unfinished run ready to go on: the cases it finished are kept, the ones that could not run and the ones never reached are asked. */
    fun continueRun(e: com.arcana.brain.core.eval.EvalJournal.Entry) {
        val loaded = runCatching { EvalCatalog.load(e.head.suite, vaultRoot) }.getOrElse { navigator.showToast(it.message ?: "Cannot read the suite.", true); return }
        val kept = e.results.filter { r -> !r.error && loaded.cases.any { it.id == r.id } }
        val model = e.head.model.takeIf { it != "none" }
        val jp = e.head.plan
        if (jp != null) {
            // the run was a step of a sequence: go on at that step with the same models and suites, so the others follow
            val kept2 = kept
            prepare(jp.suites, jp.caseIds, jp.level, jp.models, jp.thinkings, jp.auto, jp.at, tallies = stepsOf(RunPlan(jp.suites, jp.caseIds, jp.level, jp.models, jp.thinkings, jp.auto, jp.at, rounds = jp.rounds, omit = jp.omit.toSet())).take(jp.at).map { StepTally(it.label(), 0) }, repeat = jp.repeat, parallel = jp.parallel, sequenceId = jp.sequenceId, choices = jp.choices, omit = jp.omit.toSet(), rounds = jp.rounds, continuing = kept2 to e.file)
            if (session?.journalFile == e.file) return
        }
        plan = RunPlan(listOf(e.head.suite), emptyList(), null, listOfNotNull(model), listOf(e.head.thinking), false)
        session = EvalSession(app, loaded, null, vaultRoot, save = true, modelOverride = model, thinkingOverride = e.head.thinking, resume = kept, resumeFile = e.file, setupFrom = e.head.setup.takeIf { it.isNotBlank() })
    }
    /** After a run: the next step of the sequence, ready (not started), or the end of it. */
    fun afterRun(saved: String?) {
        val p = plan; val steps = p?.let { stepsOf(it) }.orEmpty()
        if (p != null && session?.stopsHere == true && p.at < steps.size - 1) { navigator.showToast((saved ?: "") + " The batch was stopped: ${steps.size - 1 - p.at} run${if (steps.size - 1 - p.at == 1) "" else "s"} not started."); session = null; plan = null }
        else if (p != null && p.at < steps.size - 1) { navigator.showToast((saved ?: "") + " Next: ${steps[p.at + 1].label()}. Press Enter to start it."); prepare(p.suites, p.caseIds, p.level, p.models, p.thinkings, p.auto, p.at + 1, repeat = p.repeat, parallel = p.parallel, tallies = p.tallies + session!!.tally(steps[p.at].label()), sequenceId = p.sequenceId, choices = p.choices, reruns = p.reruns) }
        else {
            val many = p?.let { steps.size > 1 } == true
            if (many) { navigator.showToast("The whole batch is finished: ${steps.size} runs, all saved. Here is the comparison.", false); page = EvalsPage.Compare.ordinal }
            else if (saved != null) navigator.showToast(saved)
            session = null; plan = null
        }
    }
    /** Shows what asking the failed cases of [selected] again would do, and waits for Enter. Nothing is run until then. */
    fun askRerun(selected: List<EvalRun>) {
        if (session != null) { navigator.showToast("A run is under way: ask the failed cases again when it is saved or cancelled.", true); return }
        if (selected.none { EvalRerun.hasFailures(it) }) { navigator.showToast(if (selected.isEmpty()) "Nothing is picked." else "Nothing failed in ${if (selected.size == 1) "this run" else "these runs"}: there is nothing to ask again.", false); return }
        val installed = when (val c = app.connection) { is com.arcana.brain.app.Connection.Online -> c.models; is com.arcana.brain.app.Connection.ModelMissing -> c.models; else -> emptyList() }
        val items = EvalRerun.plan(selected.filter { EvalRerun.hasFailures(it) }, { n -> runCatching { EvalCatalog.load(n, vaultRoot) }.getOrNull() }, com.arcana.brain.core.eval.EvalProfile.prompt(app.config)).map { i ->
            if (i.ok && installed.isNotEmpty() && i.model !in installed) RerunItem(i.run, i.failed, emptyList(), "${i.model} is not installed now") else i
        }
        runTicks.clear(); runTicks += items.filter { it.ok }.map { runKey(it.run) }
        rerunRecheck = false; rerunBack = null
        rerunAsk = items
    }
    /**
     * The Drift page asks for a recheck: for every test whose newest results were not seen under the harness running now, the cases that failed or are flaky ([all] false), or every case
     * not seen under it ([all] true). Shown as a plan on the Results page, like a rerun; Enter starts it, Esc comes back to Drift.
     */
    fun askRecheck(all: Boolean, only: com.arcana.brain.core.eval.EvalDrift.Series? = null) {
        if (session != null) { navigator.showToast("A run is under way: check the results again when it is saved or cancelled.", true); return }
        val installed = when (val c = app.connection) { is com.arcana.brain.app.Connection.Online -> c.models; is com.arcana.brain.app.Connection.ModelMissing -> c.models; else -> emptyList() }
        val items = driftReport.series.filter { it.status.state != com.arcana.brain.core.eval.EvalDrift.State.CURRENT && (only == null || it === only) }.mapNotNull { s ->
            val ids = (if (all) s.stale else s.recheck).map { it.id }.toSet()
            if (ids.isEmpty()) null else EvalRerun.recheck(s.latestRun, ids) { n -> runCatching { EvalCatalog.load(n, vaultRoot) }.getOrNull() }.let { i ->
                if (i.ok && installed.isNotEmpty() && i.model !in installed) RerunItem(i.run, i.failed, emptyList(), "${i.model} is not installed now") else i
            }
        }
        if (items.isEmpty()) { navigator.showToast(if (only != null && only.status.state == com.arcana.brain.core.eval.EvalDrift.State.CURRENT) "This test was last seen under today's harness: nothing to check." else if (all) "Every case was last seen under today's harness: nothing to check." else "Nothing that is stale failed or is flaky. v verifies the cases that passed before.", false); return }
        runTicks.clear(); runTicks += items.filter { it.ok }.map { runKey(it.run) }
        rerunRecheck = true; rerunBack = page
        page = EvalsPage.Results.ordinal
        rerunAsk = items
    }
    /** Starts the reruns that can be done: one run after another, each saved as a new run (the old ones stay as they were). */
    fun startRerun(items: List<RerunItem>) {
        val ok = items.filter { it.ok }
        if (ok.isEmpty()) { navigator.showToast("None of these can be asked again: the reasons are listed. Run the suite again in full (Run page).", true); return }
        val before = session
        runTicks.clear()
        prepare(ok.map { it.run.suite }.distinct(), emptyList(), null, auto = true, reruns = ok)
        if (session !== before) { page = EvalsPage.Run.ordinal; session?.start() }
    }
    // a sequence that was started with "the next run starts by itself": when a run is done it is saved and the next one starts, in front of the user, who can cancel at any time
    val phaseNow = session?.phase
    LaunchedEffect(session, phaseNow) {
        val s = session; val p = plan
        // a finished run is saved at once, whatever comes next: hours of work must never wait for a key press (a run that stopped early, or cases left out, are the user's call)
        if (s != null && phaseNow == EvalSession.Phase.Done && s.stoppedEarly == null && s.unsaved) { if (s.saveRun()) { tick++ } }
        // more attempts for several runs: when one is done and saved, the next starts by itself (cancel it at any time)
        if (s != null && s.topUp != null && moreQueue.isNotEmpty() && phaseNow == EvalSession.Phase.Done && s.stoppedEarly == null && !s.stopsHere) {
            delay(2000)
            if (session === s) {
                val ok = s.saveRun(); tick++
                val next = moreQueue.first()
                navigator.showToast((if (ok) "Saved. " else "") + "Starting ${next.model} · ${next.run.suite} (${moreQueue.size} left).")
                startMore(next, moreQueue.drop(1))
            }
        }
        if (s != null && p != null && p.auto && phaseNow == EvalSession.Phase.Done && s.stoppedEarly == null && !s.stopsHere && p.at < stepsOf(p).size - 1) {
            delay(2000)
            if (session === s) {
                val ok = s.saveRun(); tick++
                val next = stepsOf(p)[p.at + 1]
                navigator.showToast((if (ok) "Saved. " else "") + "Starting ${next.label()}.")
                prepare(p.suites, p.caseIds, p.level, p.models, p.thinkings, true, p.at + 1, p.tallies + s.tally(stepsOf(p)[p.at].label()), p.repeat, p.parallel, p.sequenceId, p.choices, p.omit, p.rounds, p.reruns)
                // no run was left to start (the rest had nothing missing): the sequence is over, not stuck on the last finished run
                if (session === s) { navigator.showToast("The batch is finished: every run left had nothing missing. Everything is saved (Results shows the runs)."); session = null; plan = null } else session?.start()
            }
        }
    }
    /** Opens the run setup for [suites] (the ticked [caseIds], or one [level] of cases); the run starts from there with Enter. */
    fun openForm(suites: List<String>, caseIds: List<String> = emptyList(), level: String? = null, what: String = suites.singleOrNull() ?: "all suites") {
        val installed = when (val c = app.connection) { is com.arcana.brain.app.Connection.Online -> c.models; is com.arcana.brain.app.Connection.ModelMissing -> c.models; else -> emptyList() }.filter { !it.lowercase().contains("embed") }
        val usesModel = suites.any { n -> infos.firstOrNull { it.name == n }?.needsModel != false }
        if (usesModel && installed.isEmpty()) { navigator.showToast("Ollama lists no models: is it running? (Settings → Ollama)", true); return }
        val choice = holder.lastChoice ?: RunChoice(listOf(app.config.model), listOf("default"), 0, 1, true)
        form = RunForm(suites, caseIds, level, what + (if (caseIds.isEmpty()) "" else if (caseIds.size <= 2) " › ${caseIds.joinToString(", ")}" else " › ${caseIds.size} cases") + (level?.let { " · $it cases" } ?: ""), installed.sorted(), usesModel,
            if (choice.models.none { it in installed }) RunChoice(listOf(app.config.model), choice.levels, choice.repeat, choice.parallel, choice.auto, choice.choices, choice.rounds) else choice, { m -> ModelDefaults.values[m] }, app.config.evalTier, { t -> app.update(app.config.copy(evalTier = t)) }, { m -> com.arcana.brain.core.eval.EvalProfile.choice(app.config, m) })
    }
    /**
     * Health and Drift → Rerun what the change touched: a complete preset, nothing to pick. For each model's newest run of each suite, the cases that were changed, lost to a fixed bug,
     * or failed under an older harness are asked again and the rest is carried over. Shown as a plan on the Results page like a recheck; Enter starts it, Esc comes back.
     */
    openTouched[0] = {
        if (session != null) navigator.showToast("A run is under way: set this up when it is saved or cancelled.", true)
        else {
            val installed = when (val c = app.connection) { is com.arcana.brain.app.Connection.Online -> c.models; is com.arcana.brain.app.Connection.ModelMissing -> c.models; else -> emptyList() }
            val items = touchesNow.map { t ->
                val known = suitesMap[t.suite].orEmpty().map { it.id }.toSet()
                if (installed.isNotEmpty() && t.model !in installed) RerunItem(t.run, t.run.results.filter { it.id in t.ask }, emptyList(), "${t.model} is not installed now")
                else RerunItem(t.run, t.run.results.filter { it.id in t.ask }, t.run.results.filter { it.id !in t.ask && it.id in known }, null, t.why)
            }
            if (items.isEmpty()) navigator.showToast("Nothing to ask again: every saved result has the cases of today, none was lost to a fixed bug, and what failed was seen under today's harness.")
            else {
                runTicks.clear(); runTicks += items.filter { it.ok }.map { runKey(it.run) }
                rerunRecheck = true; rerunBack = page
                page = EvalsPage.Results.ordinal
                rerunAsk = items
            }
        }
    }
    /** Health → Run what is missing: every suite, the models of your saved runs at their default reasoning, only the cases they have no result for; Enter starts it. */
    openMissing[0] = {
        val installed = when (val c = app.connection) { is com.arcana.brain.app.Connection.Online -> c.models; is com.arcana.brain.app.Connection.ModelMissing -> c.models; else -> emptyList() }
        val saved = allRuns.filter { it.model != EvalStats.SEARCH_ONLY && it.model != "none" }.map { realModel(it) }.distinct().filter { it in installed }
        // complete preset, nothing to untick: a run is kept only where it completes a saved run of the same setup (the missing cases, such as the new ones); a suite a model never ran, or whose saved run was made under another setup and would be asked again in full, is left out (Drift and `w` handle the stale ones)
        val modelSuites = infos.filter { it.error == null && it.needsModel }.map { it.name }
        val leftOut = ArrayList<String>()
        saved.forEach { m -> modelSuites.forEach { su ->
            val plan = fillFor(Step(su, m, "default", true, m, "default"), null, emptyMap())
            if (!(plan.from != null && plan.missing.isNotEmpty())) leftOut += "${stepKeyOf(m, "default")}|$su"
        } }
        val kept = saved.size * modelSuites.size - leftOut.size
        // only the models and suites that have something to ask are in the setup (21 December 2026): a list of every model, most of them with nothing to run, read as if they all would run
        val busy = saved.filter { m -> modelSuites.any { su -> "${stepKeyOf(m, "default")}|$su" !in leftOut } }
        val busySuites = modelSuites.filter { su -> saved.any { m -> "${stepKeyOf(m, "default")}|$su" !in leftOut } }
        if (kept == 0) navigator.showToast("Nothing is missing: every saved run has all the cases of today. (Rerun what a change touched: w on Drift.)")
        else {
            val old = holder.lastChoice
            holder.lastChoice = RunChoice(busy, listOf("default"), old?.repeat ?: 0, old?.parallel ?: 1, true, old?.choices.orEmpty(), old?.rounds ?: 1)
            app.update(app.config.copy(evalTier = com.arcana.brain.core.eval.EvalTier.MISSING))
            page = EvalsPage.Run.ordinal
            openForm(busySuites, what = "what is missing")
            form?.omit?.addAll(leftOut.filter { k -> busy.any { k.startsWith("${stepKeyOf(it, "default")}|") } && busySuites.any { k.endsWith("|$it") } })
            navigator.showToast("$kept run${if (kept == 1) "" else "s"} with missing cases: only ${if (busy.size == 1) "the model" else "the ${busy.size} models"} and suites that have something to ask are ticked; a suite a model never ran, or whose saved run is from another setup, is left out (Tab ticks it back).")
        }
    }
    /** What the setup would run: the runs in order (as the sequence will name them), the case runs, the time the same runs took before, the judge and warnings. */
    fun formPlan(f: RunForm): FormPlan {
        val models = if (f.usesModel) f.chosenModels() else emptyList()
        val levels: List<String?> = if (f.usesModel) f.chosenLevels() else listOf(null)
        if (f.usesModel && (models.isEmpty() || levels.isEmpty())) return FormPlan(emptyList(), 0, 0, 0, null, emptyList())
        val p = RunPlan(f.suites, f.caseIds, f.level, models, levels, f.auto, repeat = f.repeat, parallel = f.parallel, omit = f.omit.toSet(), rounds = f.rounds)
        val steps = stepsOf(p)
        // every run of the setup, the ones left out too (they show unticked in the tree); one pass of them, the same whatever the number of rounds
        val everyStep = stepsOf(p, withOmitted = true).filter { it.round == 1 }
        val minRepeat = if (f.repeat > 0) f.repeat else app.config.evalRepeats
        val saved = EvalCatalog.store(vaultRoot)?.all().orEmpty()
        var known = 0L; var unknown = 0; var caseRuns = 0
        fun runKey(st: Step) = "${st.key()}|${st.suite}"
        val fills = HashMap<String, com.arcana.brain.core.eval.EvalFill.Plan>()
        everyStep.forEach { st -> if (fillOn(f.caseIds)) fills[runKey(st)] = fillFor(st, f.level, f.chosenChoices()) }
        steps.forEach { st ->
            val fill = fills[runKey(st)]
            val base = fill?.from
            val cases = (fill?.missing ?: tierCases(infos.firstOrNull { it.name == st.suite }?.cases.orEmpty(), f.caseIds)).filter { (f.caseIds.isEmpty() || it.id in f.caseIds) && (f.level == null || it.level == f.level) && !omittedCase(f.omit, st.key(), st.suite, it.id) }
            val stepRuns = cases.sumOf { c -> c.attemptsFor(minRepeat) }
            caseRuns += stepRuns
            val model = if (st.needsModel) st.shownModel else EvalStats.SEARCH_ONLY
            val last = EvalStats.sameVariant(saved, st.suite, model, if (st.needsModel) "reasoning ${st.shownLevel}" else "").lastOrNull()?.takeIf { f.caseIds.isEmpty() && f.level == null && !anyCaseOmitted(f.omit, st.key(), st.suite) }
            // completing a set: the time per case of the last run times the cases still to ask (nothing for a complete one)
            val ms = if (fill == null) last?.let { r -> r.millis * stepRuns / r.results.sumOf { x -> x.runs.coerceAtLeast(1) }.coerceAtLeast(1) } ?: 0L else if (fill.complete) -1L else if (base != null || last != null) (last ?: base)?.let { r -> r.millis * cases.size / r.results.size.coerceAtLeast(1) } ?: 0L else 0L
            if (ms < 0) Unit else if (ms > 0) known += ms else unknown++
        }
        val answers = steps.any { st -> st.needsModel && infos.firstOrNull { it.name == st.suite }?.cases.orEmpty().any { it.level == com.arcana.brain.core.eval.EvalLevel.ANSWER } }
        val judge = if (!answers) null else {
            val picks = models.map { m -> m to com.arcana.brain.core.eval.EvalJudges.pick(app.config.evalJudge, app.config.evalJudgeBackup, m) }
            // the usual judge, then who judges instead for a tested model that is the judge itself
            val main = picks.groupingBy { it.second.model }.eachCount().maxByOrNull { it.value }?.key ?: "none set"
            main + picks.filter { it.second.model != main }.joinToString("") { (m, j) -> "; for $m: ${j.model}" } +
                (picks.filter { it.second.self }.takeIf { it.isNotEmpty() }?.let { s -> " (${s.joinToString { it.first }} grades itself: set an Eval judge in Settings → Evals)" } ?: "")
        }
        val warnings = buildList {
            if (f.suites.any { it in EvalStats.ONLINE_SUITES }) add("${f.suites.filter { it in EvalStats.ONLINE_SUITES }.joinToString()} needs the internet; it is not in a model's totals.")
            models.forEach { m -> app.memoryAdvice(m, com.arcana.brain.core.ModelFit.Role.Main)?.let { add(it.removePrefix("⚠ ")) } }
            if (f.parallel > 1) add("Cases at once: times per case are not comparable with runs made one at a time.")
            if (steps.size > 20 && f.auto) add("${steps.size} runs one after another: start with a small model to see it work.")
        }
        val tierNote = if (f.caseIds.isNotEmpty()) "" else if (fillOn(f.caseIds)) "Cases: only what each model has no result for yet; a run made under another setup is asked again in full, and its line says why. ${fills.filterKeys { k -> steps.any { runKey(it) == k } }.values.count { it.complete }} of ${everyStep.count { st -> steps.any { runKey(it) == runKey(st) } }} runs have nothing missing and are skipped." else "Cases: the ${app.config.evalTier} tier (change it with Cases to run: headline tells models apart, guard is the regression check, all is both)."
        fun suffix(st: Step): String = fills[runKey(st)]?.let { fl -> when { fl.complete -> "  · complete, skipped"; fl.from != null -> "  · ${fl.missing.size} missing, added to the run of ${fl.from?.at?.take(10)}"; fl.why.isNotEmpty() -> "  · fresh run of all ${fl.missing.size} (${fl.why})"; else -> "  · no run yet: all ${fl.missing.size} cases" } }.orEmpty()
        fun shortSuffix(st: Step): String = fills[runKey(st)]?.let { fl -> when { fl.complete -> "  · complete, skipped"; fl.from != null -> "  · adds ${fl.missing.size}"; fl.why.isNotEmpty() -> "  · fresh run"; else -> "  · no run yet" } }.orEmpty()
        // the tree: every run with the cases it will ask for that model, the ones left out too
        val tree = everyStep.map { st ->
            val fl = fills[runKey(st)]
            val asked = if (fl != null) (if (fl.complete) emptyList() else fl.missing) else tierCases(infos.firstOrNull { it.name == st.suite }?.cases.orEmpty(), f.caseIds)
            PlanRun(st.key(), st.head() + (if (st.needsModel) st.model?.let { m -> setupTag(f.choiceOf(m)) }.orEmpty() else ""), st.suite, shortSuffix(st), asked.filter { (f.caseIds.isEmpty() || it.id in f.caseIds) && (f.level == null || it.level == f.level) }.map { c -> PlanCase(st.key(), st.suite, c.id, c.level, if (c.level == com.arcana.brain.core.eval.EvalLevel.RETRIEVAL) 1 else maxOf(c.repeat, minRepeat, 1), c.tests, c.tier) }, suffix(st).removePrefix("  · "))
        }
        return FormPlan(steps.map { it.label() + suffix(it) }, caseRuns, known, unknown, judge, warnings, tree, tierNote)
    }
    /** Starts what the setup says: the first run at once, the rest after it as the setup chose. */
    fun startForm(f: RunForm) {
        val models = if (f.usesModel) f.chosenModels() else emptyList()
        val levels: List<String?> = if (f.usesModel) f.chosenLevels() else listOf(null)
        if (f.usesModel && (models.isEmpty() || levels.isEmpty())) { navigator.showToast(if (models.isEmpty()) "Tick at least one model (Space)." else "Tick at least one reasoning level (Space).", true); return }
        // a model that does not fit the memory fails every case (Ollama: "model requires … but only … are available"): say so first, and start it only on a second Enter
        val tooBig = models.filter { m -> app.memoryAdvice(m, com.arcana.brain.core.ModelFit.Role.Main) != null && m !in f.acknowledged }
        if (tooBig.isNotEmpty()) {
            f.acknowledged += tooBig
            navigator.showToast("${tooBig.joinToString()} ${if (tooBig.size == 1) "does" else "do"} not fit this Mac's memory, so every case would likely fail. Untick ${if (tooBig.size == 1) "it" else "them"} (Space), or press Enter again to run anyway.", true)
            return
        }
        holder.lastChoice = f.choice()
        // each model keeps its sampling and context for the next setup (and for Run what is missing): the settings, never the chat's own
        val chosen = f.chosenChoices()
        if (chosen.isNotEmpty() && chosen.any { (m, c) -> app.config.evalModelChoices[m] != c }) app.update(app.config.copy(evalModelChoices = app.config.evalModelChoices + chosen))
        val before = session
        prepare(f.suites, f.caseIds, f.level, models, levels, f.auto, repeat = f.repeat, parallel = f.parallel, choices = chosen, omit = f.omit.toSet(), rounds = f.rounds)
        if (session !== before) { form = null; session?.start() }
    }

    // /eval from Chat: the suite is shown ready here; it starts only when the user presses Enter
    val asked = app.evalRequest
    LaunchedEffect(asked) {
        if (asked != null && asked.suite.isNotEmpty()) { app.evalRequest = null; page = 0; openForm(listOf(asked.suite), listOfNotNull(asked.caseId), asked.level) }
    }

    // the list on Compare keeps every model (to tick and untick them); the pages compare the ticked ones
    val models = remember(allRuns) { EvalStats.models(allRuns) }
    // parameters and quantization of the installed models (`56.4B · IQ2_XS`), shown next to the pass rate; a model that is no longer installed shows none
    var traits by remember { mutableStateOf(emptyMap<String, com.arcana.brain.core.ModelTraits>()) }
    LaunchedEffect(models) { traits = runCatching { app.client.modelTraits() }.getOrDefault(emptyMap()) }
    // a list row reads `model · reasoning · size · quantization`, and the pass rate alone sits at the right edge
    fun pickLabel(m: String): String {
        val (name, rest) = variantParts(m)
        val trait = traits[name]?.label()?.takeIf { it.isNotEmpty() } ?: return variantLabel(m)
        return if (rest.isEmpty()) "$name · $trait" else "$name · ${rest.substringBefore(" · ")} · $trait" + rest.substringAfter(" · ", "").let { if (it.isEmpty()) "" else " · $it" }
    }
    // the two figures of a model list row, as on Health: `−n` (n cases not run) only when the model has not run every case (a case not run is left out, never counted as failed), `⛨ —` when it ran no guard
    fun guardMeta(m: String): String {
        val row = healthRange.models.firstOrNull { it.model == m }
        if (row != null && row.guards == 0) return "⛨ —"
        return "⛨ ${EvalStats.percent(EvalStats.summary(allRuns, m).rate)}%" + if (row != null && row.allCases < healthRange.cases) " −${healthRange.cases - row.allCases}" else ""
    }
    // `−1`: one case not run (a list row has little room; Health spells it out as `14/15`)
    fun headlineTail(m: String): String = " · ✪ " + (healthRange.models.firstOrNull { it.model == m }?.let { r -> "${EvalStats.percent(r.rate)}%" + if (healthRange.complete(r)) "" else " −${healthRange.headline - r.cases}" } ?: "–")
    /** A model that has not run every headline case is dim: its ✪ is over fewer cases than the others'. */
    fun modelColor(m: String): Color = healthRange.models.firstOrNull { it.model == m }?.takeIf { !healthRange.complete(it) }?.let { Palette.Dim } ?: Palette.Text
    remember(models) { ticked.retainAll(models.toSet()); true }
    val compared = if (ticked.isEmpty()) models else models.filter { it in ticked }
    val chosenModel = modelPicker.selected(models) { it }
    val aspectList = remember(allRuns) { allRuns.filter { it.model != EvalStats.SEARCH_ONLY }.map { it.suite }.distinct().sorted() }
    remember(models, aspectList) { customModels.retainAll(models.toSet()); customAspects.retainAll(aspectList.toSet()); true }
    val customTable = remember(allRuns, customModels.toList(), customAspects.toList(), sizes, models, aspectList) {
        CustomCompare.build(allRuns, if (customModels.isEmpty()) models else models.filter { it in customModels }, if (customAspects.isEmpty()) aspectList else aspectList.filter { it in customAspects }, sizes)
    }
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
    val readingNow = readingOn && (current == EvalsPage.Custom || (current == EvalsPage.Compare && chosenModel != null))
    val detailWidth = if (split && !readingNow) (LocalContentWidth.current * (100 - listPercent) / 100 - 7).coerceAtLeast(40) else width
    fun resizeList(dir: Int) {
        if (!split) return navigator.showToast("The models and the details share the window only when it is at least 100 columns wide.", false)
        val next = sizeStep(listPercent, dir).coerceIn(LIBRARY_LIST_MIN, LIBRARY_LIST_MAX)
        if (next == listPercent) return navigator.showToast("The list is already at its ${if (dir < 0) "narrowest" else "widest"}: $listPercent %.", false)
        app.update(app.config.copy(evalsListPercent = next))
        navigator.showToast("List $next %, details ${100 - next} % ([ narrower, ] wider; Settings → Evals → Compare list width sets it too).", false)
    }
    // a new choice shows its details from the top in the same frame (an effect would run after the frame, so the new text was first drawn at the old scroll position)
    remember(chosenModel, chosenRow?.key, page) { output.showTop(); true }
    val lines = remember(runs, detailRuns, sizes, page, suite, width, chosenModel, detailWidth, chosenRun, chosenGroup, defaultsKnown, customTable, rerunAsk, driftReport, driftFocus, driftAll, advice) {
        when (current) {
            EvalsPage.Run -> emptyList()
            EvalsPage.Results -> if (rerunAsk != null) rerunLines(rerunAsk!!, detailWidth, rerunRecheck) else if (chosenGroup != null) sequenceDetailLines(chosenGroup, detailWidth) else if (chosenRun == null) emptyEvalsLines() else runDetailLines(allRuns, chosenRun, detailWidth)
            EvalsPage.Compare -> if (chosenModel == null) compareLines(runs, sizes, width, healthRange.models.associate { it.model to it.rate }) else modelDetailLines(detailRuns, sizes, chosenModel, detailWidth)
            EvalsPage.Drift -> driftLines(driftReport, width, driftFocus, driftAll, touchesNow.size)
            EvalsPage.Custom -> customLines(customTable, detailWidth)
            EvalsPage.Overview -> compareLines(runs, sizes, width, healthRange.models.associate { it.model to it.rate })
            EvalsPage.Cases -> casesLines(runs, suite, width)
            EvalsPage.Context -> emptyList()
            EvalsPage.Health -> healthLines(allRuns, suitesMap, advice, width)
            EvalsPage.Failures -> failureLines(runs, width)
            EvalsPage.History -> historyLines(runs, width)
            EvalsPage.Help -> helpLines(width)
        }.map { rs -> Line(rs.joinToString("") { it.text }, runs = rs) }
    }
    // the cursor of the Drift page moves a row that may be far down the page: the view follows it (the offset counts from the bottom, so the row's place is its distance from the end)
    LaunchedEffect(driftFocus, driftAll, page) {
        if (current == EvalsPage.Drift && driftFocus >= 0) {
            val at = lines.indexOfFirst { it.runs?.firstOrNull()?.text == "  ▶ " }
            if (at >= 0) output.offset = (lines.size - at - output.visible / 3).coerceIn(0, output.maxOffset.coerceAtLeast(0))
        }
    }
    val ses = session
    com.arcana.brain.app.navigation.KeyHelp(when {
        job != null || jobAsk != null -> null
        moreForm != null && ses == null -> evalSetupHelp()
        form != null && ses == null -> evalSetupHelp()
        ses != null -> when (ses.phase) {
            EvalSession.Phase.Ready -> evalReadyHelp()
            EvalSession.Phase.Running -> evalRunningHelp(false)
            EvalSession.Phase.Paused -> evalRunningHelp(true)
            EvalSession.Phase.Done -> evalDoneHelp(ses.save)
            else -> null
        }
        current == EvalsPage.Run -> evalRunPageHelp()
        current == EvalsPage.Health -> evalHealthHelp()
        current == EvalsPage.Compare && chosenModel != null -> evalCompareHelp()
        current == EvalsPage.Drift -> evalDriftHelp()
        current == EvalsPage.Custom -> evalCustomHelp()
        current == EvalsPage.Context -> evalContextHelp()
        current == EvalsPage.Results && chosenRow != null -> evalResultsHelp()
        else -> evalsScreenHelp()
    })
    when {
        job != null -> job!!.let { j -> if (jobCancelAsk) Hints("y  stop it", "any other key  keep going") else if (j.state == EvalJob.State.Running) Hints("c  stop it (asks first)") else Hints("Enter / Esc  close") }
        jobAsk != null -> Hints("y  ${jobAsk!!.yes.lowercase()}", "any other key  no")
        current == EvalsPage.Health && !healthDetails -> if (healthFocus) Hints("↑↓ PgUp PgDn  scroll the evidence", "Tab / Esc  back to the actions", "←→  page") else Hints("↑↓  choose", "Enter  do it (asks first)", "Tab  scroll the evidence", "d  the whole report as text", "←→  page")
        current == EvalsPage.Health -> Hints("↑↓ PgUp PgDn  scroll", "d  back to the overview", "←→  page")
        moreForm != null && ses == null -> Hints("Enter  start", "Esc  back")
        form != null && ses == null -> Hints("↑↓  move", "Space  tick", "←→  change an option", "Tab  choose what runs", "Enter  start", "Esc  back")
        ses != null -> when (ses.phase) {
            EvalSession.Phase.Ready -> Hints("Enter  start the run", "Esc  back, nothing runs")
            EvalSession.Phase.Running -> if (ses.confirmCancel) Hints("y  cancel the run", "any other key  keep going") else Hints("p  pause", "?  all keys", if (ses.parallel > 1) "s  (off: cases at once)" else "s  skip this case", "x  stop after this case${if (ses.upNext.isNotEmpty()) " (and the rest)" else ""}", *(if (ses.upNext.isNotEmpty() && !ses.halted && !ses.finishModelOnly) arrayOf("f  finish this model, then stop") else emptyArray()), *(if (ses.needsModel) arrayOf("+ -  attempts per case, at least ${ses.targetRepeat.coerceAtLeast(1)} (a case may ask more)") else emptyArray()), "c  cancel (asks first)")
            EvalSession.Phase.Paused -> if (ses.confirmCancel) Hints("y  cancel the run", "any other key  keep going") else Hints("p  resume", "?  all keys", if (ses.parallel > 1) "s  (off: cases at once)" else "s  skip this case", "x  stop after this case${if (ses.upNext.isNotEmpty()) " (and the rest)" else ""}", *(if (ses.upNext.isNotEmpty() && !ses.halted) arrayOf("f  finish only this run") else emptyArray()), *(if (ses.needsModel) arrayOf("+ -  attempts per case, at least ${ses.targetRepeat.coerceAtLeast(1)} (a case may ask more)") else emptyArray()), "c  cancel (asks first)")
            EvalSession.Phase.Done -> if (confirmDiscard) Hints("y  discard it for good", "any other key  keep it") else Hints(if (ses.save && !ses.saved) "Enter  SAVE this run" else if (ses.save) "Saved  ·  Enter  leave" else "Enter  leave", "d  discard it (asks first)", *(if (plan?.let { it.at < stepsOf(it).size - 1 } == true) arrayOf("n  next run (saves what finished)") else emptyArray()))
            else -> Hints("Esc  back")
        }
        current == EvalsPage.Run -> Hints("↑↓  choose", "→ ←  open / close", "Space  tick", "A  tick all", "Enter  set up a run of the ticked (or this row)", "Esc  untick", "Tab  page", "K  keep failed cases")
        current == EvalsPage.Results && rerunAsk != null -> Hints("Enter  start", "Esc  back, nothing runs", "↑↓ PgUp PgDn  scroll")
        current == EvalsPage.Drift -> Hints("↑↓ PgUp PgDn  scroll", "w  rerun what the change touched", "f  check failed again", "v  verify all", ".  ,  pick a test", "a  ${if (driftAll) "only tests that need a look" else "list every test"}", *(if (driftFocus >= 0) arrayOf("Enter  run its whole suite", "Esc  let go") else emptyArray()), "←→  page", "n  run a suite", "r  reload the runs")
        current == EvalsPage.Results && chosenRow != null -> if (deleting != null) Hints("y  delete ${if ((deleting?.size ?: 1) > 1) "these ${deleting?.size} runs" else "this run"}", "any other key  keep ${if ((deleting?.size ?: 1) > 1) "them" else "it"}") else if (chosenGroup != null) Hints("↑↓  choose", "Space  tick its failed runs", "f  ask failed again", "F  all failed", "x  delete the whole batch", "Enter  ${if (chosenGroup.id in openSequences) "close" else "open"} the batch", *(if (runTicks.isNotEmpty()) arrayOf("Esc  untick") else emptyArray()), "[ ]  list width", "PgUp PgDn  scroll the details", "←→  page") else Hints("↑↓  choose a run", "Space  tick", "a  tick all failed", "f  ask failed again", "F  all failed", "x  delete this run", "t  more attempts (close cases)", "T  more attempts (all below 6)", *(if (runTicks.isNotEmpty()) arrayOf("Esc  untick") else emptyArray()), "[ ]  list width", "PgUp PgDn  scroll the details", "x  delete it", "←→  page", "n  run a suite")
        readingNow -> Hints("↑↓  scroll", "PgUp PgDn  a page", "Home End  top / bottom", *(if (current == EvalsPage.Custom) arrayOf("d  discuss in the Chat", "y  copy it") else emptyArray()), "←→  page", "Enter / Esc  back to the lists")
        current == EvalsPage.Context -> if (context.picker.filtering) Hints("↑↓  move", "Esc  clear the search") else Hints("↑↓  choose", "o  sort", "m  model", "s  suite", "/  search", "←→  page")
        current == EvalsPage.Custom -> Hints("Enter  read the report full screen", "Tab  models / aspects", "Space  tick", "?  all keys", "[ ]  list width", "a  all", "c  clear", "d  discuss in the Chat", "y  copy", "←→  page")
        current == EvalsPage.Compare && deletingModel != null -> Hints("y  delete all its runs for good", "any other key  keep them")
        current == EvalsPage.Compare && chosenModel != null -> Hints("↑↓  choose a model", "Enter  read its details full screen", "Space  tick to compare", *(if (ticked.isNotEmpty()) arrayOf("Esc  show all") else emptyArray()), "f  ask its failed cases again", "[ ]  list width", "PgUp PgDn  scroll the details", "x  delete this model's runs", "←→  page", "n  run a suite", "K  keep failed cases", "r  reload the runs")
        else -> Hints("←→  page", "↑↓  scroll", *(if (ticked.isNotEmpty() && current != EvalsPage.Run && current != EvalsPage.Results && current != EvalsPage.Help) arrayOf("Esc  show all models") else emptyArray()), "n  run a suite", "s  next suite", "K  keep failed cases", "r  reload the runs")
    }
    fun listKey(key: Key): Boolean {
        val row = picker.selected(treeRows) { rowLabel(it) }
        val info = row?.info
        fun unreadable(i: EvalCatalog.SuiteInfo) = navigator.showToast("${i.name} cannot be read: ${i.error ?: "it has no cases"}", true)
        return when {
            picker.handle(key, treeRows) { rowLabel(it) } -> true
            key == Key.Escape && caseTicks.isNotEmpty() -> { caseTicks.clear(); true }
            key.char == 'A' -> { if (caseTicks.isNotEmpty()) caseTicks.clear() else infos.filter { it.error == null }.forEach { toggleSuite(it, caseTicks) }; true }
            key.char == ' ' && row != null && info != null -> {
                when {
                    row.case != null -> tickKey(info.name, row.case.id).let { k -> if (k in caseTicks) caseTicks.remove(k) else caseTicks.add(k) }
                    info === allRow -> if (infos.filter { it.error == null }.all { tickState(it, caseTicks) == 2 }) caseTicks.clear() else infos.filter { it.error == null }.forEach { if (tickState(it, caseTicks) != 2) toggleSuite(it, caseTicks) }
                    info.cases.isEmpty() -> unreadable(info)
                    else -> toggleSuite(info, caseTicks)
                }
                picker.index++; true
            }
            key == Key.Right && row != null && info != null && info !== allRow && row.case == null && info.cases.isNotEmpty() -> {
                if (info.name !in openSuites) openSuites.add(info.name) else picker.index++
                true
            }
            key == Key.Left && row?.case != null -> { picker.index = treeRows.indexOfFirst { it.case == null && it.info === info }.coerceAtLeast(0); true }
            key == Key.Left && row != null && row.case == null && info?.name in openSuites -> { openSuites.remove(info!!.name); true }
            key.char == 'c' && row != null && info != null && info !== allRow -> {
                if (info.cases.isEmpty()) unreadable(info) else if (info.name in openSuites) openSuites.remove(info.name) else openSuites.add(info.name)
                true
            }
            key == Key.Enter && caseTicks.isNotEmpty() -> { val (suites, ids) = tickedRun(infos, caseTicks); openForm(suites, ids); true }
            key == Key.Enter && row != null && info === allRow -> { if (allNames.isEmpty()) navigator.showToast("No suite can be read.", true) else openForm(allNames); true }
            key == Key.Enter && row?.case != null -> { openForm(listOf(info!!.name), listOf(row.case.id)); true }
            key == Key.Enter && info != null -> { if (info.cases.isEmpty()) unreadable(info) else openForm(listOf(info.name)); true }
            else -> false
        }
    }
    KeyHandler { key ->
        val s = session
        val f = form
        when {
            job != null -> {
                val j = job!!
                when {
                    jobCancelAsk -> { if (key.char == 'y') j.cancel(); jobCancelAsk = false }
                    j.state == EvalJob.State.Running -> if (key.char == 'c') jobCancelAsk = true
                    key == Key.Escape || key == Key.Enter -> { job = null; tick++ }
                }
                true
            }
            jobAsk != null -> { val a = jobAsk; jobAsk = null; if (key.char == 'y' && a != null) job = a.make(); true }
            deleting != null -> {
                val rs = deleting
                if (key.char == 'y' && rs != null) {
                    val store = EvalCatalog.store(vaultRoot)
                    val gone = rs.count { store?.delete(it) == true }
                    val freed = if (gone > 0 && vaultRoot != null) com.arcana.brain.core.eval.AttemptStore.prune(vaultRoot).second else 0L
                    runTicks.clear(); tick++
                    navigator.showToast(if (gone == rs.size) "Deleted: ${if (gone == 1) "that run is" else "$gone runs are"} gone from the vault." + (if (freed > 0) " ${"%.1f".format(java.util.Locale.ROOT, freed / 1_048_576.0)} MB of kept attempts freed." else "") else "Deleted $gone of ${rs.size} runs; the rest could not be removed.", gone != rs.size)
                }
                deleting = null; true
            }
            deletingModel != null -> {
                val m = deletingModel
                if (key.char == 'y' && m != null) {
                    val store = EvalCatalog.store(vaultRoot)
                    val mine = allRuns.filter { it.model == m }
                    val gone = mine.count { store?.delete(it) == true }
                    val freed = if (gone > 0 && vaultRoot != null) com.arcana.brain.core.eval.AttemptStore.prune(vaultRoot).second else 0L
                    ticked.remove(m); modelPicker.reset(); tick++
                    navigator.showToast(if (gone == mine.size) "Deleted ${variantLabel(m)}: $gone saved run${if (gone == 1) "" else "s"} gone from the vault." + (if (freed > 0) " ${"%.1f".format(java.util.Locale.ROOT, freed / 1_048_576.0)} MB of kept attempts freed." else "") else "Deleted $gone of ${mine.size} runs of ${variantLabel(m)}; the rest could not be removed.", gone != mine.size)
                }
                deletingModel = null; true
            }
            moreForm != null && s == null -> { val m = moreForm; when { key == Key.Enter && m != null -> startMore(m, moreAll.filter { it !== m }); key == Key.Escape -> moreForm = null }; true }
            f != null -> when {
                key == Key.Enter -> { startForm(f); true }
                key == Key.Escape -> { form = null; true }
                else -> { f.handle(key); true }
            }
            // a run under way or ready: its own keys, as on the Settings page
            s != null -> when (s.phase) {
                EvalSession.Phase.Ready -> when { key == Key.Enter -> { s.start(); true }; key == Key.Escape -> { session = null; plan = null; true }; else -> false }
                EvalSession.Phase.Running, EvalSession.Phase.Paused -> when {
                    s.confirmCancel -> { if (key.char == 'y') { s.cancel(); s.confirmCancel = false } else s.confirmCancel = false; true }
                    key.char == 'p' -> { s.togglePause(); true }
                    key.char == '+' -> { s.moreAttempts(1); true }
                    key.char == '-' -> { s.moreAttempts(-1); true }
                    key.char == 's' -> { s.skipCase(); true }
                    key.char == 'x' -> { s.stopAfterCase(); true }
                    key.char == 'f' && s.upNext.isNotEmpty() -> { s.finishThisRunOnly(); true }
                    key.char == 'c' -> { s.confirmCancel = true; true }
                    else -> false
                }
                EvalSession.Phase.Done -> when {
                    confirmDiscard -> {
                        confirmDiscard = false
                        if (key.char == 'y') { s.discard(); tick++; navigator.showToast("Discarded: this run was not saved." + if (plan?.let { stepsOf(it).size - it.at > 1 } == true) " The rest of the batch was dropped." else ""); session = null; plan = null }
                        true
                    }
                    key == Key.Enter || key.char == 's' -> {
                        val ok = s.saveRun()
                        tick++
                        afterRun(if (ok) "Saved: it is on Compare and History now." else if (!s.save) "A single case is not saved as a run." else "Nothing was saved (no vault is chosen).")
                        true
                    }
                    // n: go on with the next run of the sequence without waiting (a run that stopped early is saved with what finished, or not at all when nothing did): never a dead end after a failed run
                    key.char == 'n' && plan?.let { it.at < stepsOf(it).size - 1 } == true -> {
                        val p = plan!!
                        val ok = s.saveRun(); tick++
                        val next = stepsOf(p)[p.at + 1]
                        navigator.showToast((if (ok) "Saved what finished. " else if (s.saved) "" else "This run was not saved: nothing in it finished. ") + "Starting ${next.label()}.", false)
                        prepare(p.suites, p.caseIds, p.level, p.models, p.thinkings, p.auto, p.at + 1, p.tallies + s.tally(stepsOf(p)[p.at].label()), p.repeat, p.parallel, p.sequenceId, p.choices, p.omit, p.rounds, p.reruns)
                        if (session === s) { navigator.showToast("The batch is finished: every run left had nothing missing."); session = null; plan = null } else session?.start()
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
            labelsNote != null -> { labelsNote = null; true }
            confirmDropJournal -> { confirmDropJournal = false; val e = unfinished.firstOrNull(); if (key.char == 'y' && e != null) { EvalCatalog.journal(vaultRoot)?.delete(e.file); tick++; navigator.showToast("Thrown away: that unfinished run is gone.") }; true }
            // u and U are on every page (the banner offering them is): not while a list is being filtered, where they are letters of the filter
            unfinished.isNotEmpty() && !readingNow && !(picker.filtering || modelPicker.filtering || runPicker.filtering || customModelPicker.filtering || customAspectPicker.filtering || context.picker.filtering) && key.char == 'u' -> { continueRun(unfinished.first()); true }
            unfinished.isNotEmpty() && !readingNow && !(picker.filtering || modelPicker.filtering || runPicker.filtering || customModelPicker.filtering || customAspectPicker.filtering || context.picker.filtering) && key.char == 'U' -> {
                val e = unfinished.first(); val j = EvalCatalog.journal(vaultRoot)
                if (e.results.isEmpty()) navigator.showToast("Nothing finished in that run: there is nothing to save.", true)
                else { EvalCatalog.store(vaultRoot)?.save(j!!.asRun(e)); j!!.delete(e.file); tick++; navigator.showToast("Saved as it is: ${e.results.size} cases of ${e.head.suite} (marked * as a part of the suite).") }
                true
            }
            unfinished.isNotEmpty() && !readingNow && !(picker.filtering || modelPicker.filtering || runPicker.filtering || customModelPicker.filtering || customAspectPicker.filtering || context.picker.filtering) && key.char == 'X' -> { confirmDropJournal = true; true }
            current == EvalsPage.Run && listKey(key) -> true
            // before the other keys of the screen: j, k, s and the rest belong to this list here, and while its search is open so does every key
            current == EvalsPage.Context && context.handle(key, contextRows) -> true
            readingNow && (key == Key.Escape || key == Key.Enter || key.char == 'q') -> { readingOn = false; true }
            readingNow && output.handle(key, emptyList()) -> true
            readingNow && (key == Key.Tab || key.char in setOf('a', 'c', '[', ']', 'x', 'n', 'K', 'r', 's')) -> true
            (current == EvalsPage.Custom || (current == EvalsPage.Compare && chosenModel != null && deletingModel == null)) && key == Key.Enter -> { readingOn = true; output.showTop(); true }
            // the reruns wait for Enter (or y); Esc or n goes back; the details scroll meanwhile
            current == EvalsPage.Results && rerunAsk != null -> {
                val items = rerunAsk!!
                when {
                    key == Key.Enter || key.char == 'y' -> { rerunAsk = null; rerunBack = null; startRerun(items) }
                    key == Key.Escape || key.char == 'n' -> { rerunAsk = null; runTicks.clear(); rerunBack?.let { page = it; rerunBack = null; output.showTop() } }
                    key == Key.PageUp || key == Key.PageDown || key == Key.Home || key == Key.End || key == Key.Up || key == Key.Down -> output.handle(key, emptyList(), letters = false)
                }
                true
            }
            // k: the change check; t / T on a saved run: more attempts for a close result; Health: clean up (proposal 0021: everything the commands do is on the screen too)
            key.char == 'k' && vaultRoot != null && ses == null && f == null -> { askCheck(); true }
            current == EvalsPage.Results && chosenRun != null && rerunAsk == null && deleting == null && (key.char == 't' || key.char == 'T') -> { askMoreAttempts(chosenRun, settleAsked = key.char == 't'); true }
            current == EvalsPage.Health && key.char == 'p' && vaultRoot != null -> { askPrune(); true }
            current == EvalsPage.Health && key.char == 'c' && vaultRoot != null -> { askForgetReplies(); true }
            current == EvalsPage.Health && key.char == 'b' && vaultRoot != null -> { askBaseline(); true }
            current == EvalsPage.Health && key.char == 'l' && vaultRoot != null -> { askRecalibrate(); true }
            current == EvalsPage.Health && key.char == 'x' && vaultRoot != null -> { askShippedLabels(); true }
            current == EvalsPage.Health && key.char == 'd' -> { healthDetails = !healthDetails; true }
            current == EvalsPage.Health && !healthDetails && key == Key.Tab -> { healthFocus = !healthFocus; true }
            current == EvalsPage.Health && healthFocus && key == Key.Escape -> { healthFocus = false; true }
            current == EvalsPage.Health && healthFocus && !healthDetails && (key == Key.Up || key == Key.Down || key == Key.PageUp || key == Key.PageDown) -> {
                val step = if (key == Key.Up || key == Key.Down) 1 else 8
                healthScroll = (healthScroll + if (key == Key.Up || key == Key.PageUp) -step else step).coerceIn(0, healthMax[0]); true
            }
            current == EvalsPage.Health && !healthDetails && key == Key.Up -> { healthAt = (healthAt - 1).coerceAtLeast(0); true }
            current == EvalsPage.Health && !healthDetails && key == Key.Down -> { healthAt = (healthAt + 1).coerceAtMost(healthActs.size - 1); true }
            current == EvalsPage.Health && !healthDetails && key == Key.Enter && vaultRoot != null -> {
                healthDo(healthActs.getOrNull(healthAt)?.id)
                true
            }
            // the letter of an action on the Health list does it (t, n, g…): the list shows them as keys
            current == EvalsPage.Health && !healthDetails && vaultRoot != null && key.char != null && healthActs.indexOfFirst { it.key == key.char.toString() }.let { it >= 0 && (key.char == 't' || key.char == 'n' || key.char == 'g') } -> { val i = healthActs.indexOfFirst { it.key == key.char.toString() }; healthAt = i; healthDo(healthActs[i].id); true }
            (current == EvalsPage.Health && !healthDetails || current == EvalsPage.Drift) && key.char == 'w' && vaultRoot != null && ses == null && f == null -> { openTouched[0](); true }
            current == EvalsPage.Drift && (key.char == 'f' || key.char == 'v') -> { askRecheck(key.char == 'v', driftReport.series.getOrNull(driftFocus)); true }
            // the cursor of the Drift page: . and , move over the tests; Esc lets go; Enter sets up a run of the whole suite of the test it is on, as it was run
            current == EvalsPage.Drift && (key.char == '.' || key.char == ',') -> {
                // the cursor goes over the tests the page lists (a shows them all); the quiet ones are skipped
                val listed = driftReport.series.indices.filter { driftAll || driftReport.series[it].needsLook }
                if (listed.isNotEmpty()) driftFocus = if (key.char == '.') (listed.firstOrNull { it > driftFocus } ?: listed.first()) else (listed.lastOrNull { it < driftFocus } ?: listed.last())
                else navigator.showToast("Nothing failed or is flaky: no test needs a look (a lists them all).", false)
                true
            }
            current == EvalsPage.Drift && key.char == 'a' -> { driftAll = !driftAll; true }
            current == EvalsPage.Drift && driftFocus >= 0 && key == Key.Escape -> { driftFocus = -1; true }
            current == EvalsPage.Drift && driftFocus >= 0 && key == Key.Enter -> {
                val sr = driftReport.series.getOrNull(driftFocus)
                if (sr != null && session == null) {
                    val level = com.arcana.brain.core.eval.EvalSetup.reasoning(sr.variant).ifBlank { "default" }
                    holder.lastChoice = RunChoice(listOf(sr.model), listOf(level), 0, 1, true)
                    openForm(listOf(sr.suite))
                } else if (sr != null) navigator.showToast("A run is under way: set up the next one when it is saved or cancelled.", true)
                true
            }
            // Space ticks a run that has failed cases (a sequence ticks all its own), a ticks the newest such run of every model and suite, f asks the ticked ones again (or the one picked), F does a and f at once
            current == EvalsPage.Results && chosenRow != null && key.char == ' ' -> {
                val have = (chosenRun?.let { listOf(it) } ?: chosenGroup?.runs.orEmpty()).filter { EvalRerun.hasFailures(it) }
                if (have.isEmpty()) navigator.showToast("Nothing failed here: there is nothing to tick. (Enter opens or closes a batch.)", false)
                else if (have.all { runKey(it) in runTicks }) runTicks.removeAll(have.map { runKey(it) }.toSet()) else runTicks += have.map { runKey(it) }.filter { it !in runTicks }
                true
            }
            current == EvalsPage.Results && key.char == 'a' -> {
                val latest = EvalRerun.latestWithFailures(allRuns).map { runKey(it) }
                if (latest.isEmpty()) navigator.showToast("No saved run has failed cases.", false)
                else if (latest.all { it in runTicks }) runTicks.clear() else { runTicks.clear(); runTicks += latest; navigator.showToast("${latest.size} run${if (latest.size == 1) "" else "s"} ticked: the newest run of each model and suite that has failed cases. f asks them again.", false) }
                true
            }
            current == EvalsPage.Results && key == Key.Escape && runTicks.isNotEmpty() -> { runTicks.clear(); true }
            current == EvalsPage.Results && key.char == 'f' && chosenRow != null -> { askRerun(if (runTicks.isNotEmpty()) allRuns.filter { runKey(it) in runTicks } else chosenRun?.let { listOf(it) } ?: chosenGroup?.runs.orEmpty()); true }
            current == EvalsPage.Results && key.char == 'F' -> { askRerun(EvalRerun.latestWithFailures(allRuns)); true }
            current == EvalsPage.Compare && chosenModel != null && deletingModel == null && key.char == 'f' -> {
                val mine = EvalRerun.latestWithFailures(allRuns.filter { it.model == chosenModel })
                if (mine.isEmpty()) navigator.showToast("Nothing failed in the latest runs of this model: there is nothing to ask again.", false)
                else { readingOn = false; page = EvalsPage.Results.ordinal; askRerun(mine) }
                true
            }
            current == EvalsPage.Results && chosenGroup != null && key == Key.Enter -> { if (!openSequences.remove(chosenGroup.id)) openSequences += chosenGroup.id; true }
            current == EvalsPage.Results && resultRows.isNotEmpty() && (key.char == '[' || key.char == ']') -> { resizeList(if (key.char == ']') 1 else -1); true }
            current == EvalsPage.Results && resultRows.isNotEmpty() && (key == Key.PageUp || key == Key.PageDown || key == Key.Home || key == Key.End) -> { output.handle(key, emptyList(), letters = false); true }
            current == EvalsPage.Results && chosenRun != null && key.char == 'x' -> { deleting = listOf(chosenRun); true }
            current == EvalsPage.Results && chosenGroup != null && key.char == 'x' -> { deleting = chosenGroup.runs; true }
            current == EvalsPage.Results && resultRows.isNotEmpty() && runPicker.handle(key, resultRows) { it.key } -> true
            current == EvalsPage.Custom && (key.char == '[' || key.char == ']') -> { resizeList(if (key.char == ']') 1 else -1); true }
            current == EvalsPage.Custom && key == Key.Tab -> { customOnAspects = !customOnAspects; true }
            current == EvalsPage.Custom && (key == Key.PageUp || key == Key.PageDown || key == Key.Home || key == Key.End) -> { output.handle(key, emptyList(), letters = false); true }
            current == EvalsPage.Custom && key.char == ' ' -> {
                val list = if (customOnAspects) customAspects else customModels
                val items = if (customOnAspects) aspectList else models
                val at = (if (customOnAspects) customAspectPicker else customModelPicker).selected(items) { it }
                if (at != null && !list.remove(at)) list += at
                true
            }
            current == EvalsPage.Custom && key.char == 'a' -> { (if (customOnAspects) customAspects else customModels).let { l -> l.clear(); l += if (customOnAspects) aspectList else models }; true }
            current == EvalsPage.Custom && key.char == 'c' -> { (if (customOnAspects) customAspects else customModels).clear(); true }
            current == EvalsPage.Custom && key.char == 'y' -> { val md = CustomCompare.markdown(customTable, ::variantLabel); navigator.showToast(if (com.idea.ink.input.Clipboard.writeText(md)) "✓ Copied: ${customTable.models.size} models × ${customTable.aspects.size} aspects, ${md.lines().size} lines (${md.length / 1000 + 1} KB). Now: 1 Chat → Enter → paste, then ask." else "Could not reach the clipboard.", false); true }
            current == EvalsPage.Custom && key.char == 'd' -> {
                val md = CustomCompare.markdown(customTable, ::variantLabel).replace("Question for you: \n", "") + "\n" + CustomCompare.details(allRuns, customTable, ::variantLabel)
                app.chat.attachments.files.removeAll { it.name == "arcana-comparison.md" }
                app.chat.attachments.files += com.arcana.brain.core.FileAttachment("arcana-comparison.md", md.take(com.arcana.brain.core.TextFiles.MAX_CHARS), truncated = md.length > com.arcana.brain.core.TextFiles.MAX_CHARS)
                navigator.showToast("✓ Attached to the Chat: arcana-comparison.md (${customTable.models.size} models × ${customTable.aspects.size} aspects, with setups and failed cases). Enter, ask your question.", false)
                navigator.navigate(com.arcana.brain.app.navigation.Screen.Chat)
                true
            }
            current == EvalsPage.Custom && key == Key.Escape && (customModels.isNotEmpty() || customAspects.isNotEmpty()) -> { customModels.clear(); customAspects.clear(); true }
            current == EvalsPage.Custom && (if (customOnAspects) aspectList else models).isNotEmpty() && (if (customOnAspects) customAspectPicker.handle(key, aspectList) { it } else customModelPicker.handle(key, models) { it }) -> true
            current == EvalsPage.Compare && chosenModel != null && key.char == 'x' -> { deletingModel = chosenModel; true }
            current == EvalsPage.Compare && models.isNotEmpty() && (key.char == '[' || key.char == ']') -> { resizeList(if (key.char == ']') 1 else -1); true }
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
            key == Key.Right || key == Key.Tab -> { readingOn = false; page = (page + 1).mod(pages.size); output.showTop(); true }
            key == Key.Left || key == Key.BackTab -> { readingOn = false; page = (page - 1).mod(pages.size); output.showTop(); true }
            key.char == 's' && suites.isNotEmpty() -> { suiteAt = (suiteAt + 1).mod(suites.size); output.showTop(); true }
            key.char == 'r' -> { tick++; output.showTop(); modelsRefresh++; true }
            key.char == 'n' -> { page = 0; true }
            key.char == 'K' -> { val (text, bad) = EvalCatalog.keepFailuresMessage(vaultRoot); navigator.showToast(text, bad); true }
            // g: every saved run graded again from its kept attempts with today's checks (proposal 0021); no model is asked for tools cases, answer cases ask the judge
            key.char == 'g' && vaultRoot != null -> { askRegrade(); true }
            else -> false
        }
    }
    val mf = moreForm
    if (mf != null && ses == null) { Stack { MoreFormView(mf, moreAll.ifEmpty { listOf(mf) }) }; return }
    val fm = form
    if (fm != null && ses == null) {
        val plan = remember(fm.ticked.toList(), fm.levels.toList(), fm.repeat, fm.rounds, fm.omit.toList(), fm.chosenChoices(), fm.tier, tick) { formPlan(fm) }
        fm.nodes = if (LocalContentWidth.current >= 110) fm.nodesOf(plan) else emptyList()
        if (fm.nodes.isEmpty()) fm.inTree = false
        RunFormView(fm, plan, app.config.model, app.config.evalRepeats, LocalContentWidth.current, { m -> app.memoryAdvice(m, com.arcana.brain.core.ModelFit.Role.Main) != null }, fm.nodes)
        return
    }
    val banner = if (jobAsk != null) null else advice.firstOrNull { it.urgent } ?: if (current == EvalsPage.Run) advice.firstOrNull { it.key.isNotEmpty() } else null
    /** The rows the banner and the question about a task take above the page: the Run page's lists are sized from what is left. */
    val topRows = (jobAsk?.let { 3 + it.text.length / LocalContentWidth.current.coerceAtLeast(40) } ?: 0) + (banner?.let { 2 + it.text.length / LocalContentWidth.current.coerceAtLeast(40) } ?: 0)
    val jb = job
    if (jb != null) { Stack { EvalJobView(jb, jobCancelAsk, LocalContentHeight.current) }; return }
    if (ses != null) {
        // a screen's top-level children must sit in a Stack, or they are drawn on top of each other (the panels covered the run's header)
        Stack { if (confirmDiscard) {
            ScreenHeader("Evals", "Discard this run?")
            VGap()
            ConfirmDialog("Discard this finished run for good?", "Discard run", danger = true, message = "Its results are lost: they were never saved. Any other key keeps the run (Enter then saves it).", keepLabel = "Keep it")
        } else EvalRunView(ses, "Evals") }
        return
    }
    Stack {
        ScreenHeader("Evals", "${allRuns.size} saved run${if (allRuns.size == 1) "" else "s"} · ${if (ticked.isEmpty()) "${models.size} model${if (models.size == 1) "" else "s"}" else "comparing ${ticked.size} of ${models.size} models (Esc shows all)"} · ${current.about}")
        sweepNote?.let { Label(it, color = Palette.Orange, wrap = true) }
        VGap()
        TabBar(pages.map { it.title }, page)
        VGap()
        jobAsk?.let { JobQuestion(it.text, it.yes); VGap() }
        // the most urgent thing to do next is on every page, with its key; on the Run page the first suggestion too; all of them are on the Health page
        if (banner != null) { Label("▶ " + banner.text, color = if (banner.urgent) Palette.Orange else Palette.Muted, wrap = true); VGap() }
        labelsNote?.let { AlertDialog("The labels already fit your baseline models", listOf(ActionItem("any key", "Close")), style = DialogStyle.Info, message = it) }
        if (confirmDropJournal) AlertDialog("Throw the first unfinished run away for good?", listOf(ActionItem("y", "Throw it away"), ActionItem("any other key", "Keep it")), style = DialogStyle.Danger, message = "Its finished cases are lost and it cannot be continued or saved.")
        if (current == EvalsPage.Run) {
            if (unfinished.isNotEmpty()) {
                Panel("Not saved yet · u continues the first · U saves it as it is · X throws it away") {
                    unfinished.take(3).forEachIndexed { i, e ->
                        val total = infos.firstOrNull { it.name == e.head.suite }?.cases?.size ?: 0
                        val ok = e.results.count { !it.error }
                        Label("${if (i == 0) "▶" else " "} ${e.head.suite} · ${modelLabel(e.head.model)}${e.head.thinking?.let { " · " + levelLabel(e.head.model, it) } ?: ""} · started ${e.head.at.replace('T', ' ')} · $ok of $total cases finished" + (e.results.count { it.error }.let { if (it > 0) " · $it could not run (asked again)" else "" }), color = if (i == 0) Palette.Cta else Palette.Muted)
                    }
                    if (unfinished.size > 3) Label("  and ${unfinished.size - 3} more (the keys act on the first)", color = Palette.Dim)
                }
            }
            run {
                // a tree: the suites, an opened one followed by its cases; the highlighted row is explained on the right, both panels end on the same line
                val unfH = if (unfinished.isEmpty()) 0 else unfinished.take(3).size + (if (unfinished.size > 3) 1 else 0) + 2
                val picked = picker.selected(treeRows) { rowLabel(it) }
                val ticks = caseTicks.size
                // the keys, said in words under the panels and following the row: what Enter will do now, and how to open and tick
                val onSuite = picked != null && picked.case == null && picked.info !== allRow
                val actions = listOfNotNull(
                    ActionItem("Enter", when {
                        ticks > 0 -> "set up a run of the $ticks ticked case${if (ticks == 1) "" else "s"}"
                        picked?.case != null -> "set up this case alone"
                        picked?.info === allRow -> "set up every suite"
                        else -> "set up this suite"
                    }, accent = Palette.Cta),
                    ActionItem("Space", if (picked?.case != null) "tick this case" else if (picked?.info === allRow) "tick every suite" else "tick the suite (all its cases)"),
                    if (onSuite) ActionItem("→", if (picked!!.info.name in openSuites) "go to its cases" else "open its cases") else null,
                    if (onSuite && picked!!.info.name in openSuites) ActionItem("←", "close") else if (picked?.case != null) ActionItem("←", "back to the suite") else null,
                    ActionItem("A", if (ticks > 0) "untick all" else "tick all"),
                    if (ticks > 0) ActionItem("Esc", "untick") else null,
                    ActionItem("/", "filter"),
                    ActionItem("Tab", "next page"),
                )
                val fullH = (LocalContentHeight.current - 8 - unfH - topRows - actionBarRows(actions)).coerceAtLeast(8)
                val suitesPanel: @Composable () -> Unit = {
                    Panel(if (ticks == 0) "Suites · → opens, Space ticks, Enter sets up the run" else "Suites · ✓ $ticks case${if (ticks == 1) "" else "s"} ticked · Enter sets them up · Esc unticks", if (split) Modifier.height(fullH) else Modifier) {
                        Picker(
                            treeRows, picker, label = { rowLabel(it) }, rows = if (split) (fullH - 3).coerceAtLeast(3) else treeRows.size.coerceIn(3, bodyRows(extra = 24)),
                            indent = { if (it.inside) 1 else 0 },
                            // a tree as everyone knows it: ▸ closed ▾ open, then a box ([ ] nothing, [-] some of the cases, [x] all), the pass state sits in the detail
                            icon = { r ->
                                val i = r.info
                                val box = when (if (r.case != null) (if (tickKey(i.name, r.case.id) in caseTicks) 2 else 0) else if (i === allRow) (if (infos.isNotEmpty() && infos.filter { it.error == null }.all { tickState(it, caseTicks) == 2 }) 2 else 0) else tickState(i, caseTicks)) { 2 -> "[x]"; 1 -> "[-]"; else -> "[ ]" }
                                when {
                                    r.case != null -> box
                                    i === allRow -> "  $box"
                                    else -> (if (i.name in openSuites) "▾ " else "▸ ") + box
                                }
                            },
                            iconColor = { r ->
                                val i = r.info
                                val on = if (r.case != null) tickKey(i.name, r.case.id) in caseTicks else i !== allRow && tickState(i, caseTicks) > 0
                                if (on) Palette.Accent else if (r.case != null || i === allRow) Palette.Muted else suiteColor(i)
                            },
                            labelColor = { if (it.info === allRow && !it.inside) Palette.Cta else if (it.inside) Palette.Muted else Palette.Text },
                            meta = { r -> r.case?.let { c -> (r.info.last?.results?.firstOrNull { it.id == c.id }?.let { x -> if (x.passed) "✓ " else "✕ " } ?: "○ ") + c.level + (if (c.repeat > 1) " ×${c.repeat}" else "") } ?: metaOf(r.info) },
                        )
                    }
                }
                val detailsPanel: @Composable () -> Unit = {
                    val h = if (split) Modifier.height(fullH) else Modifier
                    val c = picked?.case
                    if (c != null) Stack { EvalCaseDetails(c, picked.info.last?.results?.firstOrNull { it.id == c.id }) }
                    else if (picked?.info === allRow) {
                        Panel("Details · all suites", h) {
                        Label("Runs every suite that ships with Arcana${if (EvalCatalog.REGRESSIONS in allNames) " and your regressions" else ""}: ${allNames.joinToString(", ")}.", color = Palette.Text, wrap = true)
                        Label("Enter sets up the run: tick the models and the reasoning levels; each model goes through every suite at each level, in turn (a suite that only searches is run once). Every run is saved, and the next starts by itself after 2 seconds; you watch each one and can pause, skip, stop or cancel (c cancels the whole batch).", color = Palette.Muted, wrap = true)
                        Label("mcp-open needs the internet. Counting each case's repeats, the set is about ${allNames.sumOf { n -> infos.first { it.name == n }.repeats }} runs per model: it takes a long time on a large model, so start with a small one.", color = Palette.Dim, wrap = true)
                        }
                    } else EvalDetails(picked?.info, onRunPage = true, modifier = h, rows = if (split) fullH - 2 else null)
                }
                if (split) {
                    val total = LocalContentWidth.current
                    Row(Modifier.fillMaxWidth()) {
                        Box(Modifier.weight(listPercent.toFloat())) { CompositionLocalProvider(LocalContentWidth provides (total * listPercent / 100 - 1).coerceAtLeast(20)) { suitesPanel() } }
                        HGap()
                        Box(Modifier.weight((100 - listPercent).toFloat())) { CompositionLocalProvider(LocalContentWidth provides (total * (100 - listPercent) / 100 - 1).coerceAtLeast(20)) { detailsPanel() } }
                    }
                } else { suitesPanel(); detailsPanel() }
                ActionBar(actions)
            }
        } else if (current == EvalsPage.Results && chosenRow != null) {
            // run names are long (date, suite, model): this list is never narrower than 40 %
            val rPercent = listPercent.coerceAtLeast(40)
            val rowsOf = outputRows(fixed = if (split) 8 else 8 + 12 + 5, notice = null) - (if (deleting != null) 3 else 0)
            // both panels end on the same line: the full height of the output beside the list (frame included)
            val fullH = rowsOf + 2 + (if (deleting != null) 3 else 0)
            val listPanel: @Composable () -> Unit = {
                val tickedRuns = allRuns.filter { runKey(it) in runTicks }
                Panel(if (tickedRuns.isEmpty()) "Saved runs · newest first · Space ticks, f reruns failed" else "Saved runs · ${tickedRuns.size} ticked · ${rerunAsk?.let { ra -> ra.filter { it.ok && runKey(it.run) in runTicks }.sumOf { it.failed.size } } ?: tickedRuns.sumOf { EvalRerun.notPassed(it).size }} cases to ask again", if (split) Modifier.height(fullH) else Modifier) {
                    fun rate(p: Int, f: Int) = if (p + f == 0) 0.0 else p.toDouble() / (p + f)
                    // a box in front of every run (or sequence) that has failed cases: [ ] not ticked, [x] ticked, [-] some of a sequence's runs; no box = nothing failed there
                    fun box(row: ResultRow): String {
                        val have = (row.run?.let { listOf(it) } ?: row.group.runs).filter { EvalRerun.hasFailures(it) }
                        if (have.isEmpty()) return "    "
                        val n = have.count { runKey(it) in runTicks }
                        return if (n == 0) "[ ] " else if (n == have.size) "[x] " else "[-] "
                    }
                    Picker(
                        resultRows, runPicker, rows = if (split) (fullH - 3).coerceAtLeast(3) else 8, total = allRuns.size,
                        label = { row ->
                            val r = row.run
                            when {
                                r == null -> box(row) + "${shortTime(row.group.startedAt)} " + (row.group.runs.map { runVariant(it) }.distinct().let { v -> v.singleOrNull()?.let { variantShort(it, 34) } ?: "${v.size} model and reasoning pairs" })
                                row.inside -> box(row) + runInGroup(row.group, r)
                                else -> box(row) + "${shortTime(r.at)} ${r.suite}"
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
                                else -> "${variantShort(runVariant(r), 30)} · ${r.tally()}"
                            }
                        },
                    )
                }
            }
            val runPanel: @Composable () -> Unit = {
                Panel(if (rerunAsk != null) (if (rerunRecheck) "Check again under today's harness" else "Ask the failed cases again") else if (chosenRun == null) "Batch · ${chosenGroup?.runs?.size} runs" else "Run · ${chosenRun.suite} · ${runVariant(chosenRun)}", if (split) Modifier.height(fullH) else Modifier) {
                    if (deleting != null) (deleting!!.size > 1).let { many -> ConfirmDialog(if (many) "Delete all ${deleting!!.size} runs of this batch for good?" else "Delete this saved run for good?", if (many) "Delete the batch" else "Delete run", danger = true, message = (if (many) "They disappear" else "It disappears") + " from every page and from the vault; there is no undo. Any other key keeps ${if (many) "them" else "it"}.", keepLabel = if (many) "Keep them" else "Keep it") }
                    else ScrollView(lines, rowsOf, output)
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
            val rowsOf = outputRows(fixed = if (split || readingNow) 8 else 8 + models.size + 5) - (if (deletingModel != null) 4 else 0)
            // both columns end on the same line: the model list and the details are the full output height (the suite by model table is on Overview)
            val fullH = rowsOf + 2
            val modelPanel: @Composable () -> Unit = {
                Panel(if (ticked.isEmpty()) "Models · best first · ⛨ all cases % · ✪ headline % · Space ticks" else "Models · ✓ ${ticked.size} compared · Esc all", if (split) Modifier.height(fullH) else Modifier) {
                    Picker(
                        models, modelPicker, label = { pickLabel(it) }, rows = if (split) (fullH - 3).coerceAtLeast(2) else models.size.coerceIn(2, 12),
                        icon = { m -> if (m in ticked) "✓" else "${models.indexOf(m) + 1}" }, iconColor = { m -> if (m in ticked) Palette.Accent else Palette.Muted },
                        meta = { m -> guardMeta(m) }, labelColor = { m -> modelColor(m) },
                        metaTail = { m -> headlineTail(m) },
                        metaTailColor = { _ -> TierColors.headline },
                        metaColor = { _ -> TierColors.guard },
                    )
                }
            }
            val detailPanel: @Composable () -> Unit = { Panel("Details · ${variantLabel(chosenModel)}" + (traits[variantParts(chosenModel).first]?.label()?.takeIf { it.isNotEmpty() }?.let { " · $it" } ?: "") + (if (readingNow) " · reading" else ""), if (split || readingNow) Modifier.height(fullH) else Modifier) {
                ScrollView(lines, rowsOf, output)
            } }
            // the question stands across the top, in red like "NOT SAVED": it is final, so it cannot be missed or mistaken for a scroll
            deletingModel?.let { dm ->
                AlertDialog("Delete every saved run of ${variantLabel(dm)}?", listOf(ActionItem("y", "Delete them for good"), ActionItem("any other key", "Keep them")), style = DialogStyle.Danger, message = "${allRuns.count { it.model == dm }} saved runs disappear from every page and from the vault; there is no undo.")
            }
            if (readingNow) detailPanel()
            else if (split) {
                val total = LocalContentWidth.current
                Row(Modifier.fillMaxWidth()) {
                    Box(Modifier.weight(listPercent.toFloat())) { CompositionLocalProvider(LocalContentWidth provides (total * listPercent / 100 - 1).coerceAtLeast(20)) { modelPanel() } }
                    HGap()
                    Box(Modifier.weight((100 - listPercent).toFloat())) { CompositionLocalProvider(LocalContentWidth provides (total * (100 - listPercent) / 100 - 1).coerceAtLeast(20)) { detailPanel() } }
                }
            } else { modelPanel(); detailPanel() }
        } else if (current == EvalsPage.Custom) {
            val rowsOf = outputRows(fixed = if (split || readingNow) 8 else 8 + models.size.coerceIn(2, 8) + aspectList.size.coerceIn(2, 8) + 8)
            // both columns end on the same line: the aspects take what they need (at most half), the models the rest
            val fullH = rowsOf + 2
            val aspectsH = (aspectList.size + 3).coerceIn(5, (fullH / 2).coerceAtLeast(5))
            val modelsH = (fullH - aspectsH).coerceAtLeast(5)
            val pickPanels: @Composable () -> Unit = {
                Stack {
                    Panel((if (!customOnAspects) "▸ " else "") + (if (customModels.isEmpty()) "Models · all · Space ticks" else "Models · ✓ ${customModels.size} · Esc all"), if (split) Modifier.height(modelsH) else Modifier) {
                        Picker(
                            models, customModelPicker, label = { pickLabel(it) }, rows = if (split) (modelsH - 3).coerceAtLeast(2) else models.size.coerceIn(2, 8),
                            icon = { m -> if (m in customModels) "✓" else "·" }, iconColor = { m -> if (m in customModels) Palette.Accent else Palette.Muted },
                            meta = { m -> guardMeta(m) }, labelColor = { m -> modelColor(m) }, metaColor = { _ -> TierColors.guard },
                            metaTail = { m -> headlineTail(m) }, metaTailColor = { _ -> TierColors.headline },
                        )
                    }
                    Panel((if (customOnAspects) "▸ " else "") + (if (customAspects.isEmpty()) "Aspects · all · Space ticks" else "Aspects · ✓ ${customAspects.size} · Esc all"), if (split) Modifier.height(aspectsH) else Modifier) {
                        Picker(
                            aspectList, customAspectPicker, label = { CustomCompare.aspectLabel(it) }, rows = if (split) (aspectsH - 3).coerceAtLeast(2) else aspectList.size.coerceIn(2, 8),
                            icon = { a -> if (a in customAspects) "✓" else "·" }, iconColor = { a -> if (a in customAspects) Palette.Accent else Palette.Muted },
                            meta = { a -> "${sizes[a] ?: ""}" },
                        )
                    }
                }
            }
            val comparePanel: @Composable () -> Unit = { Panel("Comparison · ${customTable.models.size} model${if (customTable.models.size == 1) "" else "s"} × ${customTable.aspects.size} aspect${if (customTable.aspects.size == 1) "" else "s"}" + (if (readingNow) " · reading" else ""), if (split || readingNow) Modifier.height(fullH) else Modifier) { ScrollView(lines, rowsOf, output) } }
            if (readingNow) comparePanel()
            else if (split) {
                val total = LocalContentWidth.current
                Row(Modifier.fillMaxWidth()) {
                    Box(Modifier.weight(listPercent.toFloat())) { CompositionLocalProvider(LocalContentWidth provides (total * listPercent / 100 - 1).coerceAtLeast(20)) { pickPanels() } }
                    HGap()
                    Box(Modifier.weight((100 - listPercent).toFloat())) { CompositionLocalProvider(LocalContentWidth provides (total * (100 - listPercent) / 100 - 1).coerceAtLeast(20)) { comparePanel() } }
                }
            } else { pickPanels(); comparePanel() }
        } else if (current == EvalsPage.Health && !healthDetails && allRuns.isNotEmpty()) {
            run {
                val h = (LocalContentHeight.current - 4 - topRows).coerceAtLeast(20)
                val lay = healthLayout(h, LocalContentWidth.current, healthActs.size, healthRange)
                val n = evidenceRows(healthRows, healthCoverage, LocalContentWidth.current / 2).size
                healthMax[0] = (n - (lay.bottomH - 3)).coerceAtLeast(0)
            }
            HealthView(healthActs, healthAt, healthRows, healthCoverage, healthRange, healthRange.models.associate { it.model to EvalStats.summary(allRuns, it.model).rate }, LocalContentWidth.current, (LocalContentHeight.current - 4 - topRows).coerceAtLeast(20), healthFocus, healthScroll)
        } else if (current == EvalsPage.Context) {
            val actions = contextActions(context)
            ContextPage(contextRows, context, LocalContentWidth.current - 4, (LocalContentHeight.current - 16 - topRows - actionBarRows(actions)).coerceAtLeast(4))
            ActionBar(actions)
        } else Panel(current.title) {
            ScrollView(lines, outputRows(fixed = 8), output)
        }
    }
}
