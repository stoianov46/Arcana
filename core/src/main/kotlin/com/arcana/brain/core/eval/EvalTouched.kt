package com.arcana.brain.core.eval

/**
 * The cases that need asking again after a change, per saved run, so "rerun what the change touched" is a complete preset and nothing has to be picked by hand. For the newest run of
 * each suite, model and reasoning, a case needs asking again when it was changed since the run (its `ask` or `expect` key is not the case's today), when it was lost to a bug that is
 * fixed now (the old "never answered" at the step limit: the model was never asked again, which Arcana now does), or when it failed or is flaky and was last seen under another harness
 * ([stale], from the Drift page). The cases that passed and did not change are carried over, as in any rerun.
 */
object EvalTouched {
    /** One run to ask again: [level] is the reasoning of the saved run (`default` when nothing was sent), [ask] the ids to ask, [why] says what touched it. */
    class Touch(val run: EvalRun, val suite: String, val model: String, val level: String, val why: String, val ask: Set<String>)

    /** The wording of a case lost at the step limit before the model was asked again (see [EvalGrader]); runs saved since never contain it. */
    const val OLD_NEVER_ANSWERED = "gave no answer without tools"

    fun of(runs: List<EvalRun>, casesOf: (String) -> List<EvalCase>, stale: (EvalRun) -> Set<String> = { emptySet() }): List<Touch> {
        val newest = LinkedHashMap<Triple<String, String, String>, EvalRun>()
        runs.filter { it.model != EvalStats.SEARCH_ONLY && it.model != "none" }.sortedBy { it.at }.forEach { r ->
            newest[Triple(r.suite, r.baseModel.ifBlank { r.model }, EvalSetup.reasoning(r.setup).ifBlank { "default" })] = r
        }
        return newest.mapNotNull { (k, r) ->
            val cases = casesOf(k.first)
            if (cases.isEmpty()) return@mapNotNull null
            val byId = cases.associateBy { it.id }
            val inSuite = r.results.filter { it.id in byId }
            var changed = inSuite.filter { res -> byId.getValue(res.id).let { c -> res.ask.isNotBlank() && res.expect.isNotBlank() && (res.ask != CaseKeys.ask(c) || res.expect != CaseKeys.expect(c)) } }.map { it.id }.toSet()
            // a run saved before the cases carried their own keys: only the whole-suite print tells, so every case of it is asked
            if (changed.isEmpty() && inSuite.any { it.ask.isBlank() } && r.suiteHash.isNotBlank() && r.suiteHash != EvalSuite.fingerprint(cases.filter { it.id in r.results.map { x -> x.id }.toSet() })) changed = inSuite.map { it.id }.toSet()
            val lost = inSuite.filter { OLD_NEVER_ANSWERED in it.detail }.map { it.id }.toSet()
            val old = stale(r).filter { it in byId && it !in changed && it !in lost }.toSet()
            val ask = changed + lost + old
            // same request, only the check changed: the kept answer is replayed and only the judge or the check runs again (no model time)
            val gradeOnly = changed.filter { id -> inSuite.first { it.id == id }.let { res -> res.ask.isNotBlank() && res.ask == CaseKeys.ask(byId.getValue(id)) } }.toSet()
            if (ask.isEmpty()) return@mapNotNull null
            val day = r.at.take(10)
            val why = listOfNotNull(
                (changed - gradeOnly).size.takeIf { it > 0 }?.let { "$it case${if (it == 1) "" else "s"} changed since the run of $day (asked again)" },
                gradeOnly.size.takeIf { it > 0 }?.let { "$it case${if (it == 1) "" else "s"} with a new check: graded again from the kept answer, no model time" },
                lost.size.takeIf { it > 0 }?.let { "$it never got their answer at the step limit (a fixed bug)" },
                old.size.takeIf { it > 0 }?.let { "$it failed or wobbled under an older harness" },
            ).joinToString(" · ")
            Touch(r, k.first, k.second, k.third, why, ask)
        }.sortedWith(compareBy({ it.model }, { it.level }, { it.suite }))
    }
}
