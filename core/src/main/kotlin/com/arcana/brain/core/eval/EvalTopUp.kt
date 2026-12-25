package com.arcana.brain.core.eval

/**
 * More attempts for cases already run: a case that was asked once is asked again until it has [target] attempts, and the new attempts are added to what it has
 * (`3/5` becomes `5/8`). It is how a saved run, or a run that is still going when the target is raised, gets a steadier pass rate without being run again from the start.
 *
 * Only the same conditions may be added together: the caller checks that the model, reasoning and cases are those of the run ([sameConditions]).
 */
object EvalTopUp {
    /** The cases of [results] that have fewer than [target] attempts and can be asked again, with how many more each needs. Retrieval cases never vary, and a skipped case or one that could not run is not topped up. */
    fun missing(results: List<CaseResult>, cases: List<EvalCase>, target: Int, passedGuards: Boolean = false): List<Pair<EvalCase, Int>> =
        cases.filter { it.level != EvalLevel.RETRIEVAL }.mapNotNull { case ->
            val r = results.firstOrNull { it.id == case.id } ?: return@mapNotNull null
            // a case that was edited since (its question differs) is not topped up: the old attempts answered another question, so it is rerun
            if (r.ask.isNotEmpty() && r.ask != CaseKeys.ask(case)) return@mapNotNull null
            // a guard case that passed every attempt is not asked again (unless [passedGuards]: the owner asked for every case, which is how a guard that another model fails gets a fair number of attempts to be told apart): it is the set that passes for everyone, so more attempts would only cost time
            if (r.skipped || r.error || r.runs >= target || (!passedGuards && case.tier == EvalTier.GUARD && r.passes == r.runs)) null else case to (target - r.runs)
        }

    /**
     * The cases to ask again after a run, to settle what luck left open: only those that passed some attempts and not others ([EvalStats.CaseRow.flaky] says the same across models), up to
     * [target] attempts each. A case that passed or failed every attempt is not asked again, so the extra time goes where the result is least sure.
     */
    fun settle(results: List<CaseResult>, cases: List<EvalCase>, target: Int): List<Pair<EvalCase, Int>> =
        missing(results, cases, target).filter { (case, _) -> results.first { it.id == case.id }.let { it.passes in 1 until it.runs } }

    /** [old] and the [extra] attempts of the same case as one result: the attempts and passes add up, the score is the mean over all attempts, a failure's detail and trace are kept. */
    fun merge(old: CaseResult, extra: CaseResult): CaseResult {
        val runs = old.runs + extra.runs
        val passes = old.passes + extra.passes
        fun raw(c: CaseResult) = c.detail.replaceFirst(Regex("^\\d+/\\d+: "), "")
        val shown = listOf(old, extra).firstOrNull { it.passes < it.runs }?.let(::raw) ?: raw(old)
        return old.copy(
            passed = passes == runs, score = (old.score * old.runs + extra.score * extra.runs) / runs, detail = "$passes/$runs: $shown", runs = runs, passes = passes,
            millis = old.millis + extra.millis, tokens = old.tokens + extra.tokens, genTokens = old.genTokens + extra.genTokens, genMillis = old.genMillis + extra.genMillis,
            judgeMillis = old.judgeMillis + extra.judgeMillis, trace = old.trace.ifBlank { extra.trace }, steps = old.steps + extra.steps, calls = old.calls + extra.calls, thinkChars = old.thinkChars + extra.thinkChars, malformedCalls = old.malformedCalls + extra.malformedCalls,
            attempts = old.attempts + extra.attempts, modelMillis = old.modelMillis + extra.modelMillis, requests = old.requests + extra.requests, replayed = old.replayed + extra.replayed, peakPrompt = maxOf(old.peakPrompt, extra.peakPrompt),
        )
    }

    /**
     * Asks the cases that need it again and returns [results] with the new attempts added. An extra batch that could not run (Ollama gone, the judge failing) adds nothing:
     * the result stays as it was. [onCase] sees each case that was topped up; a cancelled run ([watch]) throws [EvalCancelled] and nothing is returned.
     */
    fun apply(
        results: List<CaseResult>, cases: List<EvalCase>, target: Int, model: EvalModel, judge: EvalModel? = model, systemPrompt: String? = null, watch: EvalWatch? = null,
        onlyFlaky: Boolean = false, passedGuards: Boolean = false, recorder: EvalRecorder? = null, onStart: (EvalCase, Int, Int, Int) -> Unit = { _, _, _, _ -> }, onCase: (CaseResult) -> Unit = {},
    ): List<CaseResult> {
        val more = (if (onlyFlaky) settle(results, cases, target) else missing(results, cases, target, passedGuards)).associateBy { it.first.id }
        if (more.isEmpty()) return results
        val out = results.toMutableList()
        for ((n, entry) in more.entries.withIndex()) {
            val (id, pair) = entry
            watch?.control?.checkpoint()
            val (case, extra) = pair
            onStart(case, extra, n + 1, more.size)
            // the extra attempts of a guard case that failed are asked as a headline case would be: its single attempt is not what is being repeated
            val firstSlot = (results.firstOrNull { it.id == id }?.runs ?: 0) + 1
            val added = EvalRunner.tools(case.copy(repeat = extra, tier = EvalTier.HEADLINE), model, judge, watch, 0, systemPrompt, recorder, firstSlot)
            if (added.error || added.skipped) continue
            val at = out.indexOfFirst { it.id == id }
            out[at] = merge(out[at], added).also(onCase)
        }
        return out
    }

    /** The setup without how many cases ran at once: that changes the times, not the answers. */
    private fun unparallel(setup: String) = setup.replace(Regex(" · parallel \\d+"), "")

    /** The harness print without the build: the build is the commit, so it changes with every commit, however small; the tools, the prompts and the limits are what change what a model is asked. */
    private fun withoutBuild(harness: String) = harness.replace(Regex(" · build .*$"), "")

    /** Why a saved run may not be topped up by a run made now (the first thing that differs, in words), or null when it may: the same model, the same setup (reasoning, sampling, prompt), the same cases, and the same tools, prompts and limits (not the same build: any commit changes that, and a top-up after one would never be possible). */
    fun mismatch(run: EvalRun, model: String, setup: String, suiteHash: String, harness: String = ""): String? {
        if (run.model != model) return "it was made by another model"
        if (run.setup.isBlank() || unparallel(run.setup) != unparallel(setup)) return "its setup (reasoning, sampling, context or prompt) is not the one now"
        if (run.suiteHash.isBlank() || run.suiteHash != suiteHash) return "the cases of the suite changed since"
        if (run.harness.isNotBlank() && harness.isNotBlank() && withoutBuild(run.harness) != withoutBuild(harness)) {
            val was = HarnessPrint.parse(run.harness); val now = HarnessPrint.parse(harness)
            val what = if (was != null && now != null) was.changed(now).filter { it != "build" }.joinToString(" and ") else "tools, prompts or limits"
            return "the $what Arcana gives the model changed since (that is what the saved run was asked with)"
        }
        return null
    }

    /** Whether a saved run may be topped up by a run made now: see [mismatch]. */
    fun sameConditions(run: EvalRun, model: String, setup: String, suiteHash: String, harness: String = ""): Boolean = mismatch(run, model, setup, suiteHash, harness) == null
}
