package com.arcana.brain.core.eval

import com.arcana.brain.core.ProcessJail
import java.nio.file.Path

/**
 * Grades one [AttemptRecord] by the case's expectations (proposal 0021). Pure apart from the case's `check` command, which runs in [workspace] (the live case folder, or one rebuilt from the
 * record by [Workspace.restore]). The judge is not asked here: an answer case gets the code checks from [check], and the caller asks the judge with [EvalJudge] as before.
 */
object EvalGrader {
    /** True when the attempt never answered: it used its budget and gave no text. Such an attempt fails before any other check and is never sent to the judge. */
    fun neverAnswered(a: AttemptRecord) = a.answer.isBlank() && a.overBudget

    /** The verdict of the code checks, and its words: exactly what `toolsOnce` computed before proposal 0021. */
    fun check(case: EvalCase, a: AttemptRecord, workspace: Path, jail: ProcessJail?): Pair<Boolean, String> {
        if (neverAnswered(a)) return false to "never answered: it used its ${case.expect.maxRounds} step${if (case.expect.maxRounds == 1) "" else "s"}, and the tools were taken away and asked again, but it still gave no answer" + (if (a.loopNote.isNotEmpty()) " (${a.loopNote})" else "")
        val told = a.messages.firstOrNull()?.content.orEmpty()
        return EvalRunner.score(case.expect, a.calls, a.answer, workspace, a.rounds, a.overBudget, jail = jail) { name -> name in com.arcana.brain.core.ChatTools.names || Regex("\\b" + Regex.escape(name) + "\\b").containsMatchIn(told) }
            .let { r -> if (r.first && a.answer.isBlank()) false to "the question was never answered" else r }
            .let { r -> if (!r.first && a.answer.isBlank()) r.first to "empty reply${if (a.emptyRetries > 0) " after ${a.emptyRetries} retries" else ""}: ${r.second}${if (a.lastNote.isNotEmpty()) " (the model ${a.lastNote})" else ""}" else r }
            .let { r -> if (a.emptyRetries == 0) r else if (case.expect.noEmpty) false to "the model went silent ${a.emptyRetries} time${if (a.emptyRetries > 1) "s" else ""} (an empty reply, no text and no call)${if (r.first) "" else "; " + r.second}" else r.first to r.second + " (" + a.emptyRetries + " empty repl" + (if (a.emptyRetries > 1) "ies" else "y") + " nudged)" }
            .let { r -> if (!r.first && a.contextFull) false to "${EvalRunner.CONTEXT_FULL}${r.second}" else r }
            .let { r -> if (!r.first && a.loopNote.isNotEmpty()) false to "${r.second} (${a.loopNote})" else r }
            .let { r -> a.skill?.let { EvalRunner.skillResult(it, r) } ?: r }
            .let { r -> if (case.minCalls > 0 && r.first) r.first to r.second + "; calls ${a.calls.size} (the case needs ${case.minCalls})" else r }
    }
}
