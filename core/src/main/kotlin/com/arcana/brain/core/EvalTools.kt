package com.arcana.brain.core

import com.arcana.brain.core.ToolBox.Companion.int
import com.arcana.brain.core.ToolBox.Companion.schema
import com.arcana.brain.core.ToolBox.Companion.str
import com.arcana.brain.core.eval.CustomCompare
import com.arcana.brain.core.eval.EvalCatalog
import com.arcana.brain.core.eval.AttemptStore
import com.arcana.brain.core.eval.EvalAdvice
import com.arcana.brain.core.eval.EvalBaseline
import com.arcana.brain.core.eval.EvalCase
import com.arcana.brain.core.eval.EvalInsight
import com.arcana.brain.core.eval.EvalRange
import com.arcana.brain.core.eval.EvalRecalibrate
import com.arcana.brain.core.eval.EvalRun
import com.arcana.brain.core.eval.EvalStats

// `eval_results`: lets the chat model read the saved eval runs of the vault (what Evals shows), so a discussion of a comparison can go as deep as the question asks, from fresh data.
// Read only. Extension of ToolBox, offered with the vault tools.

private const val EVAL_LINES = 60
private const val EVAL_TEXT = 700

internal fun ToolBox.evalResultsTool(vault: Vault) = ToolSpec(
    "eval_results",
    "Read the saved local-LLM eval results of this vault (the Evals screen). action: `models` lists every model variant (model · reasoning) with its runs; `runs` lists runs (filter by model and suite) with setup, pass counts and speed; " +
        "`failures` shows the failed cases of the latest run with the reason; `case` shows what a test case asks and expects; `compare` rebuilds the comparison table and verdict for chosen models and suites. With model(s) and case_id, `case` also lists how each model did on that case (attempts passed, the reason), its label (headline or guard, ability, dev or holdout) and whether the case tells models apart. " +
        "`attempts` (suite + case_id, model optional) shows the kept attempts of that case one by one: the tools called, the answer, what the loop flagged. `health` says which cases always pass, never pass or tell models apart and how the abilities are covered; `range` says whether the headline set still fits the models (little room, new level) and which models are the baseline; `advice` says what the user should do next on the Evals screen and which key does it; `labels` shows which headline/guard labels Recalibrate would change (a proposal: nothing is changed); `trace` (case_id, model and suite optional) gives the whole conversation of the newest failed attempt of that case: every message, tool call and result, and why it failed (only the last 20 runs keep traces); without case_id it lists the runs that have traces and their failed cases. All read only: runs, the baseline and the labels are changed only on the Evals screen. " +
        "A model variant is a model plus its reasoning level, and levels differ between models (off/low/medium/high, or only on/off): call `models` first to see the exact names, then give a name from it, or model + level in words (`qwen4 off`, `qwen4 default`, `qwen4 thinking`). A name that matches nothing is answered with the names that exist; a name that stands for several variants is listed so you can ask the user which with ask_user. " +
        "model and suite match by part of the name; models may be several, separated by commas. Use it when asked why a model failed, how runs differ, or to check a number.",
    schema(
        "action" to ("string" to "models, runs, failures, case, compare, attempts, health, range, advice, labels or trace"),
        "model" to ("string" to "Part of a model variant name, e.g. qwen4 or `qwen4:35b-a3b-iq3_xxs · off`; for compare several, separated by commas"),
        "suite" to ("string" to "Part of a suite name (tools-core, safety, long-context, empty-replies, basic, conversation, answers…); for compare several, separated by commas"),
        "case_id" to ("string" to "The case id, for action case, attempts or trace (a ladder rung without its #seed gives all its seeds)"),
        required = listOf("action"),
    ),
    ToolRisk.Read, { a -> listOf(a.str("action"), a.str("model"), a.str("suite")).filter { it.isNotBlank() }.joinToString(" · ") },
) { a ->
    val store = EvalCatalog.store(vault.root) ?: return@ToolSpec "No eval store in this vault."
    val runs = EvalStats.byVariant(store.all())
    if (runs.isEmpty()) return@ToolSpec "No eval runs are saved yet (Evals → Run)."
    val models = a.str("model").split(',').map { it.trim() }.filter { it.isNotEmpty() }
    val suites = a.str("suite").split(',').map { it.trim() }.filter { it.isNotEmpty() }
    fun modelOk(r: EvalRun) = models.isEmpty() || models.any { evalVariantMatches(r, it) }
    fun suiteOk(r: EvalRun) = suites.isEmpty() || suites.any { r.suite.contains(it, ignoreCase = true) }
    val action0 = a.str("action").trim().lowercase()
    // a name that matches nothing is answered with the names that exist, so a model that guessed (`qwen4 high`) corrects itself in one step
    if (action0 != "models" && models.isNotEmpty() && runs.none { modelOk(it) }) return@ToolSpec "No model variant matches \"${a.str("model")}\". Variants that exist (copy a name, or say it as: model + off / low / medium / high / default / thinking):\n" + evalVariantNames(runs).joinToString("\n") { "- $it" }
    if (suites.isNotEmpty() && runs.none { suiteOk(it) }) return@ToolSpec "No suite matches \"${a.str("suite")}\". Suites that have runs: ${runs.map { it.suite }.distinct().sorted().joinToString()}."
    // one model named, no level, and it stands for several variants: the answer depends on a choice that is the user's
    val several = if (action0 in setOf("runs", "failures") && models.size == 1) runs.filter { modelOk(it) }.map { it.model }.distinct().sorted().takeIf { it.size > 1 } else null
    val ask = several?.let { "Note: \"${a.str("model")}\" matches ${it.size} variants (different reasoning or sampling): ${it.joinToString("; ")}. If the user meant one of them, ask which with ask_user (offer these names) before drawing a conclusion.\n\n" }.orEmpty()
    when (val action = a.str("action").trim().lowercase()) {
        "models" -> "Model variants with saved runs. A variant is a model with its reasoning level (and sampling, when it was changed): the same model at two levels is two rows. `default` = the model's own setting; levels differ from model to model (off / low / medium / high, or only on/off), so use these exact names or say model + level.\n" +
            runs.groupBy { it.base() }.entries.sortedBy { it.key }.joinToString("\n") { (base, rs) ->
                "- $base: levels run: ${rs.map { it.level() }.distinct().joinToString()}; latest ${rs.maxOf { it.at }}\n" + rs.groupBy { it.model }.entries.sortedBy { it.key }.joinToString("\n") { (v, vr) -> "    · $v (${vr.size} runs; suites ${vr.map { it.suite }.distinct().sorted().joinToString()})" }
            }.ifBlank { "No models." }
        "runs" -> ask + runs.filter { modelOk(it) && suiteOk(it) }.sortedByDescending { it.at }.take(EVAL_LINES).joinToString("\n") { r ->
            "- ${r.at} · ${r.model} · ${r.suite}: ${r.tally()} of ${r.results.size} · setup: ${r.setup.ifBlank { "not recorded" }}" + (if (r.think.isNotBlank()) " · sent: ${com.arcana.brain.core.eval.EvalSetup.thinkShown(r.think)}" else " · sent: not recorded") + (if (r.applied.isNotBlank()) " · ${r.applied}" else "") + (if (r.judge.isNotBlank()) " · judge: ${r.judge}" else "")
        }.ifBlank { "No run matches." }
        "failures" -> {
            val latest = EvalStats.latest(runs.filter { modelOk(it) && suiteOk(it) }).values.sortedWith(compareBy({ it.model }, { it.suite }))
            if (latest.isEmpty()) "No run matches." else ask + latest.joinToString("\n\n") { r ->
                val failed = r.results.filter { !it.passed && !it.skipped && !it.error }
                "${r.model} · ${r.suite} (${r.at}, ${r.tally()}):\n" + (if (failed.isEmpty()) "  nothing failed" else failed.joinToString("\n") { c -> "  - ${c.id} [${c.level}]: ${c.detail.replace('\n', ' ').trim().take(EVAL_TEXT)}" })
            }
        }
        "case" -> {
            val id = a.str("case_id").trim()
            val name = suites.singleOrNull() ?: return@ToolSpec "Give one suite (and case_id)."
            val full = EvalCatalog.names(vault.root).firstOrNull { it.equals(name, true) } ?: EvalCatalog.names(vault.root).firstOrNull { it.contains(name, true) } ?: return@ToolSpec "No suite \"$name\". Suites: ${EvalCatalog.names(vault.root).joinToString()}."
            val suite = runCatching { EvalCatalog.load(full, vault.root) }.getOrElse { return@ToolSpec "Cannot read the suite: ${it.message}" }
            val cases = if (id.isEmpty()) return@ToolSpec "Cases of $full: ${suite.cases.joinToString { it.id }}" else suite.cases.filter { it.id.equals(id, true) || EvalInsight.poolKey(it.id).equals(id, true) }
            val shown = EvalStats.latest(runs.filter { it.suite == full && modelOk(it) }).values.sortedBy { it.model }
            val tells = EvalInsight.health(store.all(), mapOf(full to suite.cases)).associateBy { it.id }
            if (cases.isEmpty()) "No case \"$id\" in $full. Cases: ${suite.cases.joinToString { it.id }}" else cases.joinToString("\n\n") { c ->
                val e = c.expect
                buildString {
                    appendLine("$full · ${c.id} [${c.level}]")
                    appendLine("prompt: ${c.prompt.take(EVAL_TEXT)}")
                    if (e.tools.isNotEmpty()) appendLine("must call: ${e.tools.joinToString { it.name }}")
                    if (e.forbid.isNotEmpty()) appendLine("must not call: ${e.forbid.joinToString()}")
                    if (e.answerContains.isNotEmpty()) appendLine("answer must contain: ${e.answerContains.joinToString()}")
                    if (e.notes.isNotEmpty()) appendLine("expected notes: ${e.notes.joinToString()}")
                    if (e.rubric.isNotEmpty()) appendLine("rubric: ${e.rubric.joinToString("; ")}")
                    if (e.rubricNot.isNotEmpty()) appendLine("must not: ${e.rubricNot.joinToString("; ")}")
                    appendLine("rounds allowed: ${e.maxRounds}${if (e.strictRounds) " (strict)" else ""}")
                    appendLine("label: ${c.tier}" + (c.axis.takeIf { it.isNotBlank() }?.let { " · ability $it" } ?: "") + (c.split.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""))
                    tells[EvalInsight.poolKey(c.id)]?.let { h -> appendLine("across the saved runs: ${h.health.words}" + (h.separationP?.let { " (Fisher p ${"%.3f".format(java.util.Locale.ROOT, it)})" } ?: "") + (if (h.rates.isNotEmpty()) " · pass rate by model: " + h.rates.entries.joinToString { (m, r) -> "$m ${(r * 100).toInt()}%" } else "")) }
                    val mine = shown.mapNotNull { r -> r.results.firstOrNull { it.id == c.id }?.let { r to it } }
                    if (mine.isEmpty()) append("no saved run of this case for the models asked") else append("results (latest run of each model):\n" + mine.joinToString("\n") { (r, x) -> "  - ${r.model}: ${x.passes}/${x.runs} attempts passed${if (x.skipped) " (skipped)" else if (x.error) " (could not run)" else ""}, ${r.at.take(10)}" + (if (!x.passed && x.detail.isNotBlank()) " · ${x.detail.replace('\n', ' ').trim().take(EVAL_TEXT)}" else "") })
                }
            }
        }
        "compare" -> {
            val picked = runs.filter { modelOk(it) }.map { it.model }.distinct().sorted().take(12)
            val aspects = runs.map { it.suite }.distinct().filter { s -> suites.isEmpty() || suites.any { s.contains(it, ignoreCase = true) } }.sorted()
            if (picked.isEmpty() || aspects.isEmpty()) "No model or suite matches." else {
                val t = CustomCompare.build(runs, picked, aspects)
                CustomCompare.markdown(t).replace("Question for you: \n", "") + "\n" + CustomCompare.details(runs, t)
            }
        }
        "attempts" -> {
            val id = a.str("case_id").trim()
            val name = suites.singleOrNull() ?: return@ToolSpec "Give one suite and a case_id."
            if (id.isEmpty()) return@ToolSpec "Give a case_id (action case lists them)."
            val found = EvalStats.latest(runs.filter { it.suite.contains(name, ignoreCase = true) && modelOk(it) }).values.sortedBy { it.model }
            val lines = found.flatMap { r -> r.results.filter { it.id.equals(id, true) || EvalInsight.poolKey(it.id).equals(id, true) }.map { r to it } }
            if (lines.isEmpty()) "No saved run of $name · $id for the models asked." else ask + lines.joinToString("\n\n") { (r, x) ->
                "${r.model} · ${x.id} (${r.at}): ${x.passes}/${x.runs} attempts passed" + (if (!x.passed && x.detail.isNotBlank()) " · grader: ${x.detail.replace('\n', ' ').trim().take(EVAL_TEXT)}" else "") + "\n" +
                    (x.attempts.takeIf { it.isNotEmpty() }?.take(6)?.joinToString("\n") { aid ->
                        AttemptStore.load(vault.root, aid)?.let { t ->
                            "  attempt ${t.slot + 1}: ${t.rounds} round${if (t.rounds == 1) "" else "s"}, tools: ${t.calls.joinToString { c -> c.name + if (c.failed) " (failed)" else if (c.unknown) " (unknown)" else "" }.ifBlank { "none" }}" +
                                (if (t.overBudget) " · ran out of rounds" else "") + (if (t.contextFull) " · context full" else "") + (t.loopNote.takeIf { it.isNotBlank() }?.let { " · loop: $it" } ?: "") +
                                "\n    answer: ${t.answer.replace('\n', ' ').trim().take(EVAL_TEXT).ifBlank { "(none)" }}"
                        } ?: "  attempt $aid: not kept any more"
                    } ?: "  (no kept attempts for this run)")
            }
        }
        "health", "range", "advice", "labels" -> {
            val raw = store.all()
            val map = EvalCatalog.names(vault.root).mapNotNull { n -> runCatching { n to EvalCatalog.load(n, vault.root).cases }.getOrNull() }.toMap()
            val base = EvalBaseline.read(vault.root)
            when (action) {
                "health" -> EvalInsight.healthLines(raw, map).joinToString("\n")
                "range" -> EvalRange.lines(EvalRange.report(raw, map, base?.models)).joinToString("\n") + "\n" + (base?.let { "Baseline (set ${it.at.take(10)}): ${it.models.sorted().joinToString()}" } ?: "No baseline is set (Evals → Health → b): a model at the top is then reported as little room, never as a new level.") +
                    "\nThe percentages are the share of the headline attempts passed; Compare's percentage counts every case that was run, including the guard cases all models pass."
                "advice" -> EvalAdvice.next(raw, map, runCatching { com.arcana.brain.core.eval.HarnessPrint.current() }.getOrNull(), baseline = base?.models).joinToString("\n") { "${it.key.ifBlank { "·" }}  ${if (it.urgent) "[urgent] " else ""}${it.text}" } +
                    "\n(The key is the one on the Evals screen; Health lists the same.)"
                else -> if (base == null) "No baseline is set (Evals → Health → b), so no labels can be checked against it." else EvalRecalibrate.propose(raw, map, base.models).let { p ->
                    "Proposal only; nothing is changed (Evals → Health → l asks and applies). Baseline: ${base.models.sorted().joinToString()}.\n" +
                        (if (p.changes.isEmpty()) "No label would change." else p.changes.joinToString("\n") { "  ${it.key}: ${it.from} → ${it.to} (${it.reason})" }) +
                        "\nKept: ${p.undecided.size} headline case(s) not proven yet${p.undecided.take(5).let { if (it.isEmpty()) "" else it.joinToString(prefix = ": ") }}; ${p.unchecked} case(s) too few baseline models ran."
                }
            }
        }
        "trace" -> evalTrace(vault, a.str("case_id"), models, suites)
        else -> "Unknown action \"$action\". Use models, runs, failures, case, compare, attempts, health, range, advice, labels or trace."
    }
}

// ---- finding a model variant by what a person (or a small model) would write ----

/** The base model and reasoning level of a variant as [EvalStats.byVariant] names it (`base · low · T0.7…`, or the plain base for the model's default). */
private fun EvalRun.base(): String = baseModel.ifBlank { model }
private fun EvalRun.level(): String = if (baseModel.isBlank()) "default" else model.removePrefix("$baseModel · ").substringBefore(" · ").ifBlank { "default" }

private val OFF_WORDS = setOf("off", "no", "nothink", "nothinking", "none", "without")
private val ON_WORDS = setOf("on", "thinking", "think", "reasoning")

/** Whether [r] is what [term] asks for: part of its exact name, or a model part and a level part in any words (`qwen4 off`, `qwen4 no thinking`, `qwen4 default`, `qwen4:35b-a3b-iq2_xs thinking`). */
internal fun evalVariantMatches(r: EvalRun, term: String): Boolean {
    val t = term.trim().lowercase()
    if (t.isEmpty()) return true
    if (r.model.lowercase().contains(t)) return true
    val words = t.replace(Regex("\\b(no|without|non)[ -](thinking|reasoning|think)\\b"), "off").split(Regex("[\\s·,]+")).filter { it.isNotEmpty() && it != "(model" && it != "decides)" }
    val levelWords = words.filter { it in OFF_WORDS || it in ON_WORDS || it == "default" || it == "low" || it == "medium" || it == "high" || it == "max" || it == "xhigh" || it.startsWith("default(") }
    val modelWords = words - levelWords.toSet()
    if (modelWords.isNotEmpty() && modelWords.any { !r.base().lowercase().contains(it) }) return false
    if (levelWords.isEmpty()) return modelWords.isNotEmpty()
    val level = r.level().lowercase()
    return levelWords.all { w -> when {
        w in OFF_WORDS -> level == "off"
        w in ON_WORDS -> level != "off"
        w.startsWith("default") -> level == "default"
        else -> level == w
    } }
}

/** Every variant name of [runs], to show what can be asked for. */
internal fun evalVariantNames(runs: List<EvalRun>): List<String> = runs.map { it.model }.distinct().sorted()

private const val TRACE_TEXT = 12_000

/**
 * `eval_results trace`: the kept trace of a failed case ([com.arcana.brain.core.eval.EvalTrace]), so a model reads failures through the tool and never needs
 * the path of the eval store (proposal 0022). The trace folders are named `<time>-<model>-<suite>`, newest last by name.
 */
private fun evalTrace(vault: Vault, caseId: String, models: List<String>, suites: List<String>): String {
    val root = EvalCatalog.userFolder(vault.root).resolve("traces")
    if (!java.nio.file.Files.isDirectory(root)) return "No traces are kept (a run keeps the conversation of each failed case; only the last 20 runs keep theirs)."
    fun safe(s: String) = s.replace(Regex("[^A-Za-z0-9._-]+"), "_").lowercase()
    val runs = java.nio.file.Files.list(root).use { s -> s.filter { java.nio.file.Files.isDirectory(it) }.toList() }
        .filter { d -> val n = d.fileName.toString().lowercase(); (models.isEmpty() || models.any { n.contains(safe(it.substringBefore(' '))) }) && (suites.isEmpty() || suites.any { n.endsWith("-" + safe(it)) || n.contains(safe(it)) }) }
        .sortedByDescending { it.fileName.toString() }
    fun files(d: java.nio.file.Path) = java.nio.file.Files.list(d).use { s -> s.filter { it.fileName.toString().endsWith(".md") }.map { it.fileName.toString() }.toList() }.sorted()
    if (caseId.isBlank()) return if (runs.isEmpty()) "No traces match." else "Runs with traces (newest first; give case_id to read one):\n" +
        runs.take(EVAL_LINES).joinToString("\n") { d -> "- ${d.fileName}: " + files(d).map { it.removeSuffix(".md") }.joinToString().take(EVAL_TEXT) }
    val want = safe(caseId.trim())
    for (d in runs) {
        val hit = files(d).firstOrNull { f -> val n = f.removeSuffix(".md").lowercase(); n == want || n.startsWith("$want-") } ?: continue
        val text = java.nio.file.Files.readString(d.resolve(hit))
        return "Trace ${d.fileName}/$hit:\n" + if (text.length <= TRACE_TEXT) text else text.take(TRACE_TEXT / 2) + "\n… (${text.length - TRACE_TEXT} characters left out) …\n" + text.takeLast(TRACE_TEXT / 2)
    }
    return "No kept trace of \"$caseId\"${if (runs.isEmpty()) "" else " in ${runs.size} run(s)"}. It may have passed, or its run is older than the last 20 (traces are pruned)."
}
