package com.arcana.brain.core.eval

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * What the saved runs say about the evals themselves (proposal 0020): how reliable a run is (pass@1 and pass^k side by side), whether one model really beats another or the gap is inside the
 * noise (a paired comparison with a tie), and which cases still earn their time (always pass, never pass, flip, or tell models apart). Pure functions over [EvalRun]s, tested, no model asked.
 */
object EvalInsight {
    /** A result that says something about the model: not skipped, not unable to run. */
    private fun counted(r: CaseResult) = !r.skipped && !r.error && r.runs > 0

    /** The share of attempts of [r] that passed (a case asked once is 0 or 1). */
    fun rate(r: CaseResult): Double = if (r.runs <= 0) 0.0 else r.passes.toDouble() / r.runs

    /**
     * How a run did, in the numbers an agent eval needs side by side. [passAt1] is the mean over cases of the share of attempts passed (one attempt, the way the model is used);
     * [passAll] is the share of cases that passed every attempt (pass^k: the model can be relied on); the gap between them is the model's inconsistency. [partial] is the mean score
     * (steps done of a skill, tests passed of a coding case, rubric items met). [steps] and [calls] are means per attempt over the cases that counted them.
     */
    class Reliability(val cases: Int, val attempts: Int, val passAt1: Double, val passAll: Double, val flaky: Int, val partial: Double, val steps: Double, val calls: Double) {
        /** The most attempts any case had: pass^k is pass^[k]. */
        val k: Int get() = maxOf(1, attempts / maxOf(cases, 1))
        val inconsistency: Double get() = passAt1 - passAll
    }

    fun reliability(run: EvalRun): Reliability {
        val rs = run.results.filter { counted(it) }
        if (rs.isEmpty()) return Reliability(0, 0, 0.0, 0.0, 0, 0.0, 0.0, 0.0)
        val counting = rs.filter { it.steps > 0 }
        val attempts = rs.sumOf { it.runs }
        return Reliability(
            rs.size, attempts, rs.map { rate(it) }.average(), rs.count { it.passes == it.runs }.toDouble() / rs.size, rs.count { it.passes in 1 until it.runs }, rs.sumOf { it.score } / rs.size,
            if (counting.isEmpty()) 0.0 else counting.sumOf { it.steps }.toDouble() / counting.sumOf { it.runs }, if (counting.isEmpty()) 0.0 else counting.sumOf { it.calls }.toDouble() / counting.sumOf { it.runs },
        )
    }

    enum class Call(val words: String) { FIRST("the first is better"), SECOND("the second is better"), TIE("a tie: the gap is inside the noise"), TOO_FEW("too few cases in common to say") }

    /**
     * Two runs of the same cases side by side, case by case. [mean] is the average of (first − second) over the [n] cases both ran, in share of attempts passed; [low]..[high] is its 95% range
     * (the standard error of the paired differences, as in Miller's "Adding Error Bars to Evals"). Only when that range leaves zero is one model called better; a gap inside it is a [Call.TIE],
     * however large it looks: with 3 attempts a rate moves in steps of a third, so a small gap is one case's luck.
     */
    class Paired(val n: Int, val mean: Double, val low: Double, val high: Double, val firstOnly: Int, val secondOnly: Int, val same: Int, val call: Call) {
        val standardError: Double get() = (high - low) / (2 * Z)
    }

    private const val Z = 1.96
    /** Fewer cases in common than this: no verdict (the standard error of a handful of differences means nothing). */
    const val MIN_PAIRED = 8

    fun paired(first: EvalRun, second: EvalRun): Paired {
        val b = second.results.filter { counted(it) }.associateBy { it.id }
        return pairedOf(first.results.filter { counted(it) }.mapNotNull { a -> b[a.id]?.let { rate(a) - rate(it) } })
    }

    /** The paired comparison of per-case differences ([first] − second, in share of attempts passed): see [Paired]. Used for two runs, and across suites where the screens pool the cases of two models. */
    fun pairedOf(diffs: List<Double>): Paired {
        val n = diffs.size
        val firstOnly = diffs.count { it > 1e-9 }; val secondOnly = diffs.count { it < -1e-9 }
        if (n == 0) return Paired(0, 0.0, 0.0, 0.0, 0, 0, 0, Call.TOO_FEW)
        val mean = diffs.average()
        val sd = if (n < 2) 0.0 else sqrt(diffs.sumOf { (it - mean) * (it - mean) } / (n - 1))
        val half = Z * sd / sqrt(n.toDouble())
        val call = when {
            n < MIN_PAIRED -> Call.TOO_FEW
            mean - half > 1e-9 -> Call.FIRST
            mean + half < -1e-9 -> Call.SECOND
            else -> Call.TIE
        }
        return Paired(n, mean, mean - half, mean + half, firstOnly, secondOnly, n - firstOnly - secondOnly, call)
    }

    /** What the cases of a suite did across the models that ran them. */
    enum class Health(val words: String) {
        /** Every model passed every attempt: it cannot tell models apart (a guard case). */
        ALWAYS("always passes"),
        /** No model passed any attempt: most likely the case is broken (Anthropic: a 0% pass rate over many trials usually is). */
        NEVER("never passes: suspect the case"),
        /** Some model passed some attempts and failed others: luck decides; it needs more attempts. */
        FLIPS("flips"),
        /** Models differ and none is flaky on it: the case tells them apart. */
        SEPARATES("tells models apart"),
        /** Fewer than [EvalStats.SUSPECT_MIN] models ran it. */
        TOO_FEW("too few models to say"),
    }

    /** One case over the latest run of every model variant that ran it ([rates]: model · reasoning → share of attempts passed). [separation] is the share of model pairs it puts in a different place. */
    class CaseHealth(val suite: String, val id: String, val tier: String, val rates: Map<String, Double>, val health: Health, val separation: Double, val steps: Double, val millis: Long) {
        val key: String get() = "$suite/$id"
        /** The tier the data supports: a case that always passes is a guard; anything else still carries information. */
        val suggestedTier: String get() = if (health == Health.ALWAYS) EvalTier.GUARD else EvalTier.HEADLINE
    }

    /**
     * The health of every case of [suites] (name → cases), over the latest run of each model variant (reasoning level is part of a model's identity, as everywhere in the evals). Retrieval cases
     * and search-only runs are left out: a search gives the same answer every time.
     */
    fun health(runs: List<EvalRun>, suites: Map<String, List<EvalCase>>): List<CaseHealth> {
        val latest = EvalStats.latest(EvalStats.byVariant(runs.filter { it.model != EvalStats.SEARCH_ONLY && it.model != "none" })).values
        return suites.flatMap { (suite, cases) ->
            val mine = latest.filter { it.suite == suite }
            cases.filter { it.level != EvalLevel.RETRIEVAL }.map { case ->
                val per = mine.mapNotNull { r -> r.results.firstOrNull { it.id == case.id && counted(it) }?.let { r.model to it } }
                val rates = per.associate { it.first to rate(it.second) }
                val values = rates.values.toList()
                val pairs = values.indices.sumOf { i -> (i + 1 until values.size).count { j -> abs(values[i] - values[j]) > 1e-9 } }
                val total = values.size * (values.size - 1) / 2
                val health = when {
                    values.size < EvalStats.SUSPECT_MIN -> Health.TOO_FEW
                    values.all { it >= 1.0 - 1e-9 } -> Health.ALWAYS
                    values.all { it <= 1e-9 } -> Health.NEVER
                    values.any { it > 1e-9 && it < 1.0 - 1e-9 } -> Health.FLIPS
                    else -> Health.SEPARATES
                }
                val steps = per.map { it.second }.filter { it.steps > 0 }.let { s -> if (s.isEmpty()) 0.0 else s.sumOf { it.steps }.toDouble() / s.sumOf { it.runs } }
                CaseHealth(suite, case.id, case.tier, rates, health, if (total == 0) 0.0 else pairs.toDouble() / total, steps, if (per.isEmpty()) 0 else per.sumOf { it.second.millis } / per.size)
            }
        }
    }

    /** Cases whose pass/fail pattern over the models is the same and not trivial (they fail for the same models): candidates to be one case. A hint for the owner, never a reason to delete. */
    fun duplicates(health: List<CaseHealth>): List<List<CaseHealth>> =
        health.filter { it.health == Health.SEPARATES || it.health == Health.FLIPS }
            .groupBy { h -> h.suite to h.rates.toSortedMap().entries.joinToString("|") { "${it.key}=${"%.2f".format(java.util.Locale.ROOT, it.value)}" } }
            .values.filter { it.size > 1 }.map { g -> g.sortedBy { it.id } }

    /**
     * The cases in the order they add information about the ranking of the models: the first is the case that alone orders the models most like the full suite does, the next adds the most, and
     * so on. [Ranked.correlation] is the Spearman correlation between the models' mean over the cases picked so far and over all of them. In-sample, on the few models a vault has: a guide
     * for the owner (which cases carry the ranking), not a proof that the rest are useless.
     */
    class Ranked(val key: String, val correlation: Double)

    fun ranking(runs: List<EvalRun>, health: List<CaseHealth>, limit: Int = 12): List<Ranked> {
        val models = health.flatMap { it.rates.keys }.distinct()
        if (models.size < 3) return emptyList()
        val usable = health.filter { h -> models.all { it in h.rates } }
        if (usable.size < 2) return emptyList()
        fun means(cases: List<CaseHealth>) = models.map { m -> cases.map { it.rates.getValue(m) }.average() }
        val full = means(usable)
        val picked = ArrayList<CaseHealth>(); val out = ArrayList<Ranked>()
        val left = usable.toMutableList()
        while (left.isNotEmpty() && out.size < limit) {
            val best = left.maxByOrNull { c -> spearman(means(picked + c), full) } ?: break
            picked += best; left -= best
            out += Ranked(best.key, spearman(means(picked), full))
        }
        return out
    }

    /** The Spearman rank correlation of two lists (ties get their mean rank); 0 when either has no spread. */
    fun spearman(a: List<Double>, b: List<Double>): Double {
        fun ranks(x: List<Double>): List<Double> = x.map { v -> x.count { it < v - 1e-12 } + (x.count { abs(it - v) <= 1e-12 } + 1) / 2.0 }
        val ra = ranks(a); val rb = ranks(b)
        val ma = ra.average(); val mb = rb.average()
        val cov = ra.indices.sumOf { (ra[it] - ma) * (rb[it] - mb) }
        val va = ra.sumOf { (it - ma) * (it - ma) }; val vb = rb.sumOf { (it - mb) * (it - mb) }
        return if (va <= 0 || vb <= 0) 0.0 else cov / sqrt(va * vb)
    }

    /** The health report as text for the terminal and for the analysis skill: what to look at after a run. */
    fun report(health: List<CaseHealth>, ranked: List<Ranked>): List<String> = buildList {
        val by = health.groupBy { it.health }
        add("Case health over the latest run of every model variant (${health.map { it.suite }.distinct().size} suites, ${health.size} cases)")
        Health.entries.forEach { h -> by[h]?.let { add("  ${h.words.padEnd(34)} ${it.size}") } }
        by[Health.NEVER]?.let { add(""); add("Never pass (read a failed transcript before trusting the failure):"); it.forEach { c -> add("  ${c.key}") } }
        by[Health.FLIPS]?.let { add(""); add("Flip (add attempts: arcana --eval-settle <suite>):"); it.forEach { c -> add("  ${c.key}  ${c.rates.values.joinToString(" ") { r -> "%.2f".format(java.util.Locale.ROOT, r) }}") } }
        val always = by[Health.ALWAYS].orEmpty()
        if (always.isNotEmpty()) { add(""); add("Always pass (${always.size}): guard tier. Not yet there: ${always.filter { it.tier != EvalTier.GUARD }.joinToString { it.key }.ifEmpty { "none, all are guards" }}") }
        val headlineAlways = health.filter { it.tier == EvalTier.GUARD && it.health != Health.ALWAYS && it.health != Health.TOO_FEW }
        if (headlineAlways.isNotEmpty()) { add(""); add("Guard cases that failed for some model (a regression, or promote to headline):"); headlineAlways.forEach { c -> add("  ${c.key}") } }
        duplicates(health).takeIf { it.isNotEmpty() }?.let { g -> add(""); add("Same pattern over the models (candidates to be one case):"); g.forEach { grp -> add("  ${grp.joinToString(" = ") { it.key }}") } }
        if (ranked.isNotEmpty()) { add(""); add("Cases that carry the ranking (in-sample, few models):"); ranked.forEachIndexed { i, r -> add("  ${i + 1}. ${r.key.padEnd(40)} correlation with the full ranking ${"%.2f".format(java.util.Locale.ROOT, r.correlation)}") } }
    }
}
