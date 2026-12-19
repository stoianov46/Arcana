package com.arcana.brain.core.eval

/**
 * One saved run to be asked again, for the cases it did not pass only. The cases it passed are [kept] as they were (the run that results carries them over, marked
 * [EvalRun.rerunOf]), so the new run is a whole run of the suite and compares with the others like any other. [problem] says why it cannot be done, in words for the user.
 */
class RerunItem(val run: EvalRun, val failed: List<CaseResult>, val kept: List<CaseResult>, val problem: String?, /** Why these cases are asked, when it is not that they failed (the changes behind a recheck). */ val why: String = "") {
    /** The model as it was saved (the screens may show it with its reasoning appended). */
    val model: String get() = run.baseModel.ifEmpty { run.model }
    /** The reasoning level of the run, as a run is set up with it. */
    val level: String get() = EvalSetup.reasoning(run.setup).ifBlank { "default" }
    val ok: Boolean get() = problem == null
    /** `3 failed · 1 could not run`, the part of the run that is asked again. */
    fun failedWords(): String {
        val errors = failed.count { it.error }; val skipped = failed.count { it.skipped && !it.error }
        val real = failed.size - errors - skipped
        return listOfNotNull(real.takeIf { it > 0 }?.let { "$it failed" }, skipped.takeIf { it > 0 }?.let { "$it skipped" }, errors.takeIf { it > 0 }?.let { "$it could not run" }).joinToString(" · ")
    }
}

/**
 * "Run the failed cases again": which runs have something to ask again, and what must be true for the new run to mean the same as the old one. A rerun is the same test: the same model,
 * reasoning, sampling and context ([EvalSetup.restore]), on the same cases and the same system prompt; if any of those changed, the cases that passed are no longer evidence for the new
 * conditions, so the rerun is refused with the reason and the run is done in full instead.
 */
object EvalRerun {
    /** What a rerun asks again: everything that did not pass (failed, skipped by the user, or could not run). */
    fun notPassed(run: EvalRun): List<CaseResult> = run.results.filter { !it.passed }

    /** A run with something to ask again. A run that only searches gives the same result every time, so there is nothing to ask again. */
    fun hasFailures(run: EvalRun): Boolean = run.model != EvalStats.SEARCH_ONLY && run.model != "none" && notPassed(run).isNotEmpty()

    /** What identifies "the same test": suite, model as saved, and how it was set up. */
    private fun identity(r: EvalRun) = Triple(r.suite, r.baseModel.ifEmpty { r.model }, r.setup)

    /** The newest run of every suite, model and setup that has something to ask again (an older run of the same test was superseded by the newer one). */
    fun latestWithFailures(runs: List<EvalRun>): List<EvalRun> =
        runs.groupBy { identity(it) }.values.map { g -> g.maxBy { it.at } }.filter { hasFailures(it) }.sortedBy { it.at }

    /**
     * A recheck of [run]: the cases in [ids] asked again under the harness of now, all the other results carried over as they were. This is what brings a run up to date after Arcana changed
     * (see [EvalDrift]); unlike [plan] it does not refuse when the system prompt changed (that is the very reason to recheck), only when the cases changed.
     */
    fun recheck(run: EvalRun, ids: Set<String>, load: (String) -> EvalSuite?): RerunItem {
        val asked = run.results.filter { it.id in ids }
        fun refuse(why: String) = RerunItem(run, asked, emptyList(), why)
        if (run.model == EvalStats.SEARCH_ONLY || run.model == "none") return refuse("it only searches, so it gives the same result every time")
        if (ids.isEmpty()) return refuse("nothing to check again")
        val suite = load(run.suite) ?: return refuse("the suite ${run.suite} cannot be read now")
        if (run.suiteHash.isNotBlank() && run.suiteHash != EvalSuite.fingerprint(suite.cases)) return refuse("the cases of ${run.suite} changed since: run the suite again in full")
        val known = suite.cases.map { it.id }.toSet()
        return RerunItem(run, asked.filter { it.id in known }, run.results.filter { it.id !in ids && it.id in known }, null)
    }

    /**
     * The reruns for [runs], oldest first. [load] reads a suite by name (null when it is gone or unreadable), [systemPrompt] is the one the chat has now. A run that cannot be rerun is
     * still in the list, with its [RerunItem.problem], so the user sees why instead of a silent gap.
     */
    fun plan(runs: List<EvalRun>, load: (String) -> EvalSuite?, systemPrompt: String): List<RerunItem> = runs.distinctBy { listOf(it.at, it.model, it.suite) }.sortedBy { it.at }.map { r ->
        val failed = notPassed(r)
        fun refuse(why: String) = RerunItem(r, failed, emptyList(), why)
        if (r.model == EvalStats.SEARCH_ONLY || r.model == "none") return@map refuse("it only searches, so it gives the same result every time")
        if (failed.isEmpty()) return@map refuse("nothing failed in it")
        val suite = load(r.suite) ?: return@map refuse("the suite ${r.suite} cannot be read now")
        if (r.suiteHash.isNotBlank() && r.suiteHash != EvalSuite.fingerprint(suite.cases)) return@map refuse("the cases of ${r.suite} changed since: run the suite again in full")
        val was = EvalSetup.promptOf(r.setup)
        if (was.isNotEmpty() && was != EvalSetup.promptPrint(systemPrompt)) return@map refuse("the system prompt changed since: run the suite again in full")
        val ids = suite.cases.map { it.id }.toSet()
        RerunItem(r, failed.filter { it.id in ids }, r.results.filter { it.passed && it.id in ids }, null)
    }
}
