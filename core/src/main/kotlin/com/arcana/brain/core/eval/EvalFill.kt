package com.arcana.brain.core.eval

/**
 * Completing a model's set of cases (proposal 0021): the Run page's choice *missing* asks, for each model, only the cases that model has no result for in its saved run of the suite
 * (and the cases whose question changed since, when the run's results carry their keys), and adds them to that run (the same run, the same date), as more attempts add to a run. It is only done when the saved run was made under the same conditions as now
 * ([EvalTopUp.mismatch]: model, setup, cases, tools, prompts); otherwise the new results would sit in one run with old ones asked differently, and a fresh run of every case is
 * made instead, with the reason said.
 */
object EvalFill {
    /** What a run of one suite for one model asks: the saved run it completes ([from], null = a fresh run), the cases it asks ([missing]) and, when a saved run could not be completed, why ([why]). */
    class Plan(val from: EvalRun?, val missing: List<EvalCase>, val why: String = "") {
        /** Nothing to ask: the saved run already has every case. */
        val complete: Boolean get() = from != null && missing.isEmpty()
    }

    private fun realModel(r: EvalRun) = r.baseModel.ifBlank { r.model }

    /**
     * The plan for [suite] with [cases] (every case of the suite the run is about) and the model: [model] is `none` for a suite that needs no model (then [setup] is blank and only the cases count).
     * The latest saved run that may be completed is the one used; when runs exist but none may, the reason is that of the newest of them.
     */
    fun plan(runs: List<EvalRun>, suite: String, cases: List<EvalCase>, model: String, setup: String, harness: String): Plan {
        val mine = runs.filter { it.suite == suite && realModel(it) == model }.sortedBy { it.at }
        if (mine.isEmpty()) return Plan(null, cases)
        var newest = ""
        val current = cases.associateBy { it.id }
        for (r in mine.asReversed()) {
            val ids = r.results.map { it.id }.toSet()
            // a case that could not run (a time-out, Ollama gone) has no result: it is missing, as the Range counts it, and its answer replaces the error when the run is completed (2026-12-21)
            val got = r.results.filter { !it.error }.map { it.id }.toSet()
            // a run whose results carry their own question key is judged case by case (2026-12-19): a case removed from the suite is left out, a case whose question changed is asked
            // again, the rest is kept; before, one removed or reworded case made the whole suite's hash differ and every case of every model was asked again
            val keyed = model != EvalStats.SEARCH_ONLY && r.results.isNotEmpty() && r.results.all { it.ask.isNotEmpty() }
            val changed = if (keyed) r.results.filter { res -> current[res.id]?.let { CaseKeys.ask(it) != res.ask } == true }.map { it.id }.toSet() else emptySet()
            val hash = if (keyed) r.suiteHash else EvalSuite.fingerprint(cases.filter { it.id in ids })
            val why = if (model == EvalStats.SEARCH_ONLY) (if (r.suiteHash != hash) "the cases of the suite changed since" else null)
            else EvalTopUp.mismatch(r.copy(model = model, baseModel = ""), model, setup, hash, harness)
            if (why == null) return Plan(r, cases.filter { it.id !in got || it.id in changed })
            if (newest.isEmpty()) newest = "the run of ${r.at.take(10)} cannot be completed: $why"
        }
        return Plan(null, cases, newest)
    }

    /** The saved run [from] with the results of [extra] (the run just made for its missing cases) added; its fingerprint, isolation and harness describe all the cases now in it. */
    fun merge(from: EvalRun, extra: EvalRun, cases: List<EvalCase>): EvalRun {
        val added = extra.results.map { it.id }.toSet()
        val results = from.results.filter { it.id !in added } + extra.results
        val ids = results.map { it.id }.toSet()
        val inRun = cases.filter { it.id in ids }
        return from.copy(
            model = realModel(from), baseModel = "", results = results, suiteHash = EvalSuite.fingerprint(inRun), judge = from.judge.ifBlank { extra.judge },
            harness = extra.harness.ifBlank { from.harness }, isolation = EvalIsolation.kindOf(inRun),
        )
    }
}
