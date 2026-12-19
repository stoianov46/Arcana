package com.arcana.brain.core.eval

/** One thing to do next on the Evals screen: [text] says what and why, [key] is the key that does it ("" when it is a page to go to), [urgent] marks what makes the results untrustworthy. */
data class Advice(val text: String, val key: String = "", val urgent: Boolean = false)

/**
 * What the user should do next, worked out from what is saved (proposal 0021): a person cannot know the sequence of steps (run the set, check a change, add attempts to a close result), so the screen
 * says which one is needed now and which key does it. Pure: it reads the saved runs, the suites, the harness of the running Arcana and the models, and asks no model.
 */
object EvalAdvice {
    /** A headline case whose best pair of models has a Fisher p between [ALPHA] and this is close: a few more attempts would decide it. */
    const val CLOSE_P = 0.25

    /** The attempts "more attempts for close cases" asks up to (the same number the Health action uses). */
    const val SETTLE_TO = 5

    fun next(
        runs: List<EvalRun>, suites: Map<String, List<EvalCase>>, harnessNow: HarnessPrint?, installed: List<String> = emptyList(), unfinished: Int = 0, baseline: Set<String>? = null,
    ): List<Advice> = buildList {
        if (unfinished > 0) add(Advice("A run was stopped before it ended and is not saved yet: press u to continue it, U to save what it has, or X to throw it away.", "u", urgent = true))
        val modelRuns = runs.filter { it.model.isNotBlank() && it.model != "none" }
        if (modelRuns.isEmpty()) {
            add(Advice("Nothing has been run with a model yet. Health → Run what is missing (n) opens the setup filled in; Enter asks the headline set (the cases that tell models apart); set the model and the reasoning in the setup.", "n", urgent = true))
            return@buildList
        }
        // what Arcana put between the model and the task changed since the latest run: its results may not hold
        val latest = modelRuns.maxByOrNull { it.at }
        val before = latest?.harness?.let { HarnessPrint.parse(it) }
        if (before != null && harnessNow != null) {
            val changed = harnessNow.changed(before).filter { it != "build" }
            if (changed.isNotEmpty()) add(Advice("Arcana changed since your latest run (${changed.joinToString(", ")}): press k to check that nothing got worse (the headline cases twice with the reference model, only what changed is asked).", "k", urgent = true))
        }
        // the headline suites the model of the latest run has no run of
        val headlineSuites = suites.filter { (_, cases) -> cases.any { it.tier == EvalTier.HEADLINE && it.level != EvalLevel.RETRIEVAL } }.keys
        // every model that has runs (not only the latest one) and lacks a run of a headline suite: a stopped sequence leaves the later models like that
        val lacking = modelRuns.filter { it.model != EvalStats.SEARCH_ONLY }.groupBy { it.model }.mapNotNull { (m, rs) -> headlineSuites.filter { s -> rs.none { it.suite == s } }.takeIf { it.isNotEmpty() }?.let { m to it } }
        if (lacking.isNotEmpty()) {
            val first = lacking.first()
            add(Advice("${first.first} has no run of ${first.second.joinToString(", ")}, which carry headline cases${if (lacking.size > 1) " (and ${lacking.size - 1} more model${if (lacking.size > 2) "s" else ""} lack some)" else ""}: Health → Run what is missing (n) opens the setup filled in with only what is missing; Enter starts it.", "n"))
        }
        val neverRun = installed.filter { m -> modelRuns.none { it.model == m } }
        if (neverRun.isNotEmpty()) add(Advice("Installed, never run: ${neverRun.take(3).joinToString(", ")}${if (neverRun.size > 3) " and ${neverRun.size - 3} more" else ""}. Health → Run what is missing (n) opens the setup filled in and puts a model on the same scale as the others.", "n"))
        // headline cases that nearly tell models apart
        val close = EvalInsight.health(modelRuns, suites).filter { h -> h.tier == EvalTier.HEADLINE && (h.separationP ?: 1.0).let { it >= EvalInsight.ALPHA && it < CLOSE_P } }
        // only while "more attempts" has something to ask: a case can stay close after every run has its 5 attempts, and then another top-up would change nothing
        val canAsk = modelRuns.any { r -> r.model != EvalStats.SEARCH_ONLY && r.model != "none" && EvalTopUp.settle(r.results, suites[r.suite].orEmpty().filter { it.level != EvalLevel.RETRIEVAL }, SETTLE_TO).isNotEmpty() }
        if (close.isNotEmpty() && canAsk) add(Advice("${close.size} headline case${if (close.size == 1) " is" else "s are"} close to telling models apart (${close.take(3).joinToString(", ") { it.id }}${if (close.size > 3) "…" else ""}): a few more attempts would decide them (Health → More attempts, or Results → t / T).", "t"))
        // the models outgrew the headline set (or the set narrowed): the owner must see when a new level of model performance is reached
        val range = EvalRange.report(modelRuns, suites, baseline)
        if (range.level == EvalRange.Level.CEILING) add(0, Advice("NEW LEVEL. " + range.say + " See Health → Range.", "", urgent = true))
        else if (range.level == EvalRange.Level.LITTLE_ROOM) add(Advice("The headline set has little room above your strongest model. " + range.say + " See Health → Range."))
        else if (range.level == EvalRange.Level.NARROWING) add(Advice("The headline set is narrowing. " + range.say + " See Health → Range."))
        if (baseline != null) EvalRecalibrate.propose(modelRuns, suites, baseline).takeIf { it.changes.isNotEmpty() }?.let { p ->
            add(Advice("${p.changes.size} case label${if (p.changes.size == 1) "" else "s"} no longer match your baseline models (${p.promote.size} should tell models apart, ${p.demote.size} are passed by all of them): Health → Recalibrate (key l) shows which and asks before changing anything.", "l"))
        }
        if (baseline == null && range.level != EvalRange.Level.NO_DATA) add(Advice("Say which models the headline set is calibrated for (Health → Set the baseline, key b). Until you do, a model at the top is reported as little room, never as a new level.", "b"))
        if (isEmpty()) add(Advice("Nothing to do: the results hold for this Arcana. Compare ranks the models, Health says which cases carry the ranking."))
    }
}
