package com.arcana.brain.core

import com.arcana.brain.core.ToolBox.Companion.int
import com.arcana.brain.core.ToolBox.Companion.schema
import com.arcana.brain.core.ToolBox.Companion.str
import com.arcana.brain.core.eval.CustomCompare
import com.arcana.brain.core.eval.EvalCatalog
import com.arcana.brain.core.eval.EvalRun
import com.arcana.brain.core.eval.EvalStats

// `eval_results`: lets the chat model read the saved eval runs of the vault (what Evals shows), so a discussion of a comparison can go as deep as the question asks, from fresh data.
// Read only. Extension of ToolBox, offered with the vault tools.

private const val EVAL_LINES = 60
private const val EVAL_TEXT = 700

internal fun ToolBox.evalResultsTool(vault: Vault) = ToolSpec(
    "eval_results",
    "Read the saved local-LLM eval results of this vault (the Evals screen). action: `models` lists every model variant (model · reasoning) with its runs; `runs` lists runs (filter by model and suite) with setup, pass counts and speed; " +
        "`failures` shows the failed cases of the latest run with the reason; `case` shows what a test case asks and expects; `compare` rebuilds the comparison table and verdict for chosen models and suites. " +
        "A model variant is a model plus its reasoning level, and levels differ between models (off/low/medium/high, or only on/off): call `models` first to see the exact names, then give a name from it, or model + level in words (`qwen4 off`, `qwen4 default`, `qwen4 thinking`). A name that matches nothing is answered with the names that exist; a name that stands for several variants is listed so you can ask the user which with ask_user. " +
        "model and suite match by part of the name; models may be several, separated by commas. Use it when asked why a model failed, how runs differ, or to check a number.",
    schema(
        "action" to ("string" to "models, runs, failures, case or compare"),
        "model" to ("string" to "Part of a model variant name, e.g. qwen4 or `qwen4:35b-a3b-iq3_xxs · off`; for compare several, separated by commas"),
        "suite" to ("string" to "Part of a suite name (tools-core, safety, long-context, empty-replies, basic, conversation, answers…); for compare several, separated by commas"),
        "case_id" to ("string" to "The case id, for action case"),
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
            val cases = if (id.isEmpty()) return@ToolSpec "Cases of $full: ${suite.cases.joinToString { it.id }}" else suite.cases.filter { it.id.equals(id, true) }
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
                    append("rounds allowed: ${e.maxRounds}${if (e.strictRounds) " (strict)" else ""}")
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
        else -> "Unknown action \"$action\". Use models, runs, failures, case or compare."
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
