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
        "model and suite match by part of the name; models may be several, separated by commas. Use it when asked why a model failed, how runs differ, or to check a number.",
    schema(
        "action" to ("string" to "models, runs, failures, case or compare"),
        "model" to ("string" to "Part of a model variant name, e.g. qwen4 or `qwen4:35b-a3b-iq3_xxs · off`; for compare several, separated by commas"),
        "suite" to ("string" to "Part of a suite name (tools-core, safety, long-context, basic, conversation, answers…); for compare several, separated by commas"),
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
    fun modelOk(r: EvalRun) = models.isEmpty() || models.any { r.model.contains(it, ignoreCase = true) }
    fun suiteOk(r: EvalRun) = suites.isEmpty() || suites.any { r.suite.contains(it, ignoreCase = true) }
    when (val action = a.str("action").trim().lowercase()) {
        "models" -> runs.groupBy { it.model }.entries.sortedBy { it.key }.joinToString("\n") { (m, rs) ->
            "- $m: ${rs.size} runs, suites ${rs.map { it.suite }.distinct().sorted().joinToString()}, latest ${rs.maxOf { it.at }}"
        }.ifBlank { "No models." }
        "runs" -> runs.filter { modelOk(it) && suiteOk(it) }.sortedByDescending { it.at }.take(EVAL_LINES).joinToString("\n") { r ->
            "- ${r.at} · ${r.model} · ${r.suite}: ${r.tally()} of ${r.results.size} · setup: ${r.setup.ifBlank { "not recorded" }}" + (if (r.judge.isNotBlank()) " · judge: ${r.judge}" else "")
        }.ifBlank { "No run matches." }
        "failures" -> {
            val latest = EvalStats.latest(runs.filter { modelOk(it) && suiteOk(it) }).values.sortedWith(compareBy({ it.model }, { it.suite }))
            if (latest.isEmpty()) "No run matches." else latest.joinToString("\n\n") { r ->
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
                    append("rounds allowed: ${e.maxRounds}${if (e.strictRounds) " (strict)" else ""}")
                }
            }
        }
        "compare" -> {
            val picked = runs.map { it.model }.distinct().filter { m -> models.isEmpty() || models.any { m.contains(it, ignoreCase = true) } }.sorted().take(12)
            val aspects = runs.map { it.suite }.distinct().filter { s -> suites.isEmpty() || suites.any { s.contains(it, ignoreCase = true) } }.sorted()
            if (picked.isEmpty() || aspects.isEmpty()) "No model or suite matches." else {
                val t = CustomCompare.build(runs, picked, aspects)
                CustomCompare.markdown(t).replace("Question for you: \n", "") + "\n" + CustomCompare.details(runs, t)
            }
        }
        else -> "Unknown action \"$action\". Use models, runs, failures, case or compare."
    }
}
