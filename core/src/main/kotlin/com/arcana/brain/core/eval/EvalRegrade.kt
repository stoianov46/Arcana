package com.arcana.brain.core.eval

import java.nio.file.Files
import java.nio.file.Path

/**
 * Grades saved runs again from their kept attempts (proposal 0021), so a fixed check, a new expectation or a new grader version costs no model time. A case whose [CaseKeys.ask] changed
 * was asked something else: it is left as it was and reported as stale (rerun it). A case whose attempts are missing, or whose workspace was cut while its check needs it, is reported too.
 */
object EvalRegrade {
    class Report(val runs: Int, val regraded: Int, val changed: List<String>, val stale: List<String>, val missing: List<String>, val needsJudge: List<String>) {
        fun lines(): List<String> = buildList {
            add("Graded again: $regraded case results in $runs runs.")
            if (changed.isNotEmpty()) { add("Verdict changed (${changed.size}):"); changed.forEach { add("  $it") } }
            if (stale.isNotEmpty()) { add("Stale, the case asks something else now: rerun (${stale.size}):"); stale.forEach { add("  $it") } }
            if (missing.isNotEmpty()) { add("Attempts missing or cut, cannot grade offline (${missing.size}):"); missing.forEach { add("  $it") } }
            if (needsJudge.isNotEmpty()) { add("Answer cases left as they were, no judge given (${needsJudge.size}):"); needsJudge.forEach { add("  $it") } }
        }
    }

    fun all(vaultRoot: Path, judge: EvalModel?): Report {
        val store = EvalCatalog.store(vaultRoot) ?: return Report(0, 0, emptyList(), emptyList(), emptyList(), emptyList())
        var regraded = 0; val changed = ArrayList<String>(); val stale = ArrayList<String>(); val missing = ArrayList<String>(); val needsJudge = ArrayList<String>()
        val runs = store.all()
        // the loop variable is not called `run`: `run { … }` below is the standard function
        for (saved in runs) {
            val cases = runCatching { EvalCatalog.load(saved.suite, vaultRoot).cases.associateBy { it.id } }.getOrNull() ?: continue
            var touched = false
            val results = saved.results.map { r ->
                val case = cases[r.id]
                val where = "${saved.suite}/${r.id} · ${saved.model} · ${saved.at}"
                when {
                    case == null || r.attempts.isEmpty() || r.skipped || r.error -> r
                    r.ask != CaseKeys.ask(case) -> { stale += where; r }
                    r.expect == CaseKeys.expect(case) -> r
                    case.level == EvalLevel.ANSWER && judge == null -> { needsJudge += where; r }
                    else -> regradeOne(vaultRoot, case, r, judge)?.also { n -> regraded++; touched = true; if (n.passes != r.passes) changed += "$where: ${r.passes}/${r.runs} → ${n.passes}/${n.runs}" } ?: run { missing += where; r }
                }
            }
            if (touched) store.save(saved.copy(results = results))
        }
        return Report(runs.size, regraded, changed, stale, missing, needsJudge)
    }

    /** [r] graded again from its attempts; null when an attempt is missing, or its workspace was cut and the case has a check or file expectation. */
    fun regradeOne(vaultRoot: Path, case: EvalCase, r: CaseResult, judge: EvalModel?): CaseResult? {
        val attempts = r.attempts.map { AttemptStore.load(vaultRoot, it) ?: return null }
        val needsFiles = case.expect.check.isNotBlank() || case.expect.files.isNotEmpty()
        if (needsFiles && attempts.any { it.workspaceCut || (case.expect.check.isNotBlank() && Workspace.hasBinary(it.workspace)) }) return null
        val verdicts = attempts.map { a ->
            val dir = EvalTemp.dir("regrade-")
            val home = if (EvalIsolation.needsShell(case)) EvalTemp.dir("home-") else null
            try {
                Workspace.restore(a.workspace, dir)
                val jail = home?.let { EvalIsolation.jailFor(dir, it, case.network) }
                val checked = EvalGrader.check(case, a, dir, jail)
                if (case.level != EvalLevel.ANSWER || EvalGrader.neverAnswered(a)) Triple(checked.first, if (checked.first) 1.0 else 0.0, checked.second)
                else {
                    val v = EvalJudge.score(case.expect.rubric, a.answer, a.sources, judge!!, case.expect.rubricNot)
                    Triple(checked.first && v.score >= 1.0, v.score, listOfNotNull(checked.second.takeIf { !checked.first }, v.detail).joinToString("; "))
                }
            } finally { listOfNotNull(dir, home).forEach { d -> runCatching { Files.walk(d).use { s -> s.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } } } } }
        }
        val passes = verdicts.count { it.first }
        val detail = verdicts.firstOrNull { !it.first }?.third ?: verdicts.first().third
        return r.copy(passed = passes == verdicts.size, passes = passes, runs = verdicts.size, score = verdicts.sumOf { it.second } / verdicts.size,
            detail = if (verdicts.size > 1) "$passes/${verdicts.size}: $detail" else detail, expect = CaseKeys.expect(case))
    }
}
