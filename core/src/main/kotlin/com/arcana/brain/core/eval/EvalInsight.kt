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

    /** How far up a ladder a run got: [reached] is the highest rung such that it and every rung below passed at least half of their attempts (0 = not even the first). [rates] has one entry per rung (null: not asked). */
    class LadderScore(val ladder: String, val reached: Int, val rungs: Int, val rates: List<Double?>) {
        fun line(): String = "ladder $ladder: rung $reached of $rungs (" + rates.joinToString(" ") { if (it == null) "–" else "%.2f".format(java.util.Locale.ROOT, it) } + ")"
    }

    fun ladders(run: EvalRun, cases: List<EvalCase>): List<LadderScore> = scores(run, cases.filter { it.ladderOf.isNotEmpty() }.associate { it.id to (it.ladderOf to it.rung) })

    private val RUNG_ID = Regex("^(.+)@(\\d+)(#\\d+)?$")

    /** The same from the ids alone (`collect-status@2#1`): what a screen has when it does not load the suite. */
    fun ladders(run: EvalRun): List<LadderScore> = scores(run, run.results.mapNotNull { r -> RUNG_ID.find(r.id)?.let { m -> r.id to (m.groupValues[1] to m.groupValues[2].toInt()) } }.toMap())

    private fun scores(run: EvalRun, rungOf: Map<String, Pair<String, Int>>): List<LadderScore> =
        rungOf.entries.groupBy({ it.value.first }, { it.key to it.value.second }).mapNotNull { (id, instances) ->
            // a rung's rate pools its instances (every seed): passes over attempts
            val rates = instances.groupBy({ it.second }, { it.first }).toSortedMap().values.map { ids -> ids.mapNotNull { cid -> run.results.firstOrNull { it.id == cid && counted(it) } }.takeIf { it.isNotEmpty() }?.let { rs -> rs.sumOf { it.passes }.toDouble() / rs.sumOf { it.runs } } }
            if (rates.all { it == null }) null else LadderScore(id, rates.takeWhile { it != null && it >= 0.5 }.size, rates.size, rates)
        }

    /** The k of pass^k on every screen: fixed, so two runs always mean the same thing by it (proposal 0021, 5.1). */
    const val K = 3

    /**
     * The chance that [k] attempts, drawn from the [n] made, all passed, when [c] of them did: C(c,k) / C(n,k). It is the unbiased estimate of pass^k from n ≥ k attempts, so a case
     * asked 5 times and one asked 3 times are on the same scale. Null when fewer than [k] attempts were made (the case says nothing about pass^k).
     */
    fun passHatK(c: Int, n: Int, k: Int = K): Double? {
        if (n < k) return null
        if (c < k) return 0.0
        var p = 1.0
        for (i in 0 until k) p *= (c - i).toDouble() / (n - i)
        return p
    }

    /**
     * How a run did, in the numbers an agent eval needs side by side. [passAt1] is the mean over cases of the share of attempts passed (one attempt, the way the model is used, and the headline);
     * [passK] is pass^[K] over the [kCases] cases with at least [K] attempts (null when none has): the model can be relied on. [passAt1OfK] is pass@1 over those same cases, so the gap between them
     * ([inconsistency]) compares like with like. [partial] is the mean score (steps done of a skill, tests passed of a coding case, rubric items met). [steps] and [calls] are means per attempt over
     * the cases that counted them. [minutesPerSuccess] is the model's minutes divided by the attempts that passed (null with none) and [thinkPerAttempt] the characters thought per attempt: a cost.
     */
    class Reliability(
        val cases: Int, val attempts: Int, val passAt1: Double, val passK: Double?, val kCases: Int, val passAt1OfK: Double?, val flaky: Int, val partial: Double, val steps: Double, val calls: Double,
        val minutesPerSuccess: Double? = null, val thinkPerAttempt: Double = 0.0,
    ) {
        val k: Int get() = K
        /** pass@1 − pass^k over the same cases: how much a model's single tries overstate what it does every time. */
        val inconsistency: Double? get() = if (passK == null || passAt1OfK == null) null else passAt1OfK - passK
    }

    fun reliability(run: EvalRun): Reliability {
        val rs = run.results.filter { counted(it) }
        if (rs.isEmpty()) return Reliability(0, 0, 0.0, null, 0, null, 0, 0.0, 0.0, 0.0)
        val counting = rs.filter { it.steps > 0 }
        val attempts = rs.sumOf { it.runs }
        val ks = rs.mapNotNull { r -> passHatK(r.passes, r.runs)?.let { r to it } }
        val successes = rs.sumOf { it.passes }
        return Reliability(
            rs.size, attempts, rs.map { rate(it) }.average(), ks.takeIf { it.isNotEmpty() }?.map { it.second }?.average(), ks.size, ks.takeIf { it.isNotEmpty() }?.map { rate(it.first) }?.average(),
            rs.count { it.passes in 1 until it.runs }, rs.sumOf { it.score } / rs.size,
            if (counting.isEmpty()) 0.0 else counting.sumOf { it.steps }.toDouble() / counting.sumOf { it.runs }, if (counting.isEmpty()) 0.0 else counting.sumOf { it.calls }.toDouble() / counting.sumOf { it.runs },
            if (successes == 0) null else rs.sumOf { it.costMillis } / 60000.0 / successes, if (attempts == 0) 0.0 else rs.sumOf { it.thinkChars }.toDouble() / attempts,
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
        return pairedOf(first.results.filter { counted(it) }.mapNotNull { a -> b[a.id]?.takeIf { it.ask == a.ask }?.let { rate(a) - rate(it) } })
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
        /** The models differ by no more than their attempts' noise allows (Fisher p ≥ [ALPHA]): luck may decide; it needs more attempts, or more seeds pooled. */
        FLIPS("not told apart yet: add attempts"),
        /** Some pair of models differs by more than luck allows (Fisher p < [ALPHA] on the pooled attempts): the case tells them apart. */
        SEPARATES("tells models apart"),
        /** Fewer than [EvalStats.SUSPECT_MIN] models ran it. */
        TOO_FEW("too few models to say"),
    }

    /** The two-sided Fisher exact p-value for [c1] passes of [n1] attempts against [c2] of [n2]: the chance of a split at least as unlikely as the one seen, given the totals. 1.0 with no attempts. */
    fun fisherP(c1: Int, n1: Int, c2: Int, n2: Int): Double {
        if (n1 <= 0 || n2 <= 0) return 1.0
        val k = c1 + c2; val n = n1 + n2
        fun choose(a: Int, b: Int): Double { if (b < 0 || b > a) return 0.0; val m = minOf(b, a - b); var r = 1.0; for (i in 1..m) r = r * (a - m + i) / i; return r }
        val total = choose(n, k)
        fun p(x: Int) = choose(n1, x) * choose(n2, k - x) / total
        val seen = p(c1)
        var sum = 0.0
        for (x in maxOf(0, k - n2)..minOf(n1, k)) if (p(x) <= seen * (1 + 1e-9)) sum += p(x)
        return minOf(1.0, sum)
    }

    /** Whether [c1] of [n1] and [c2] of [n2] attempts differ by more than luck allows: Fisher p < [ALPHA]. Equal rates never do. */
    fun separated(c1: Int, n1: Int, c2: Int, n2: Int): Boolean = fisherP(c1, n1, c2, n2) < ALPHA
    const val ALPHA = 0.05

    /** The id of a ladder instance without its seed (`aggregate@3#2` → `aggregate@3`): the seeds of one rung are pooled before health is decided. A case that is no ladder instance is its own pool. */
    fun poolKey(id: String): String = id.substringBefore('#')
    /** The id of a ladder instance without rung and seed (`aggregate@3#2` → `aggregate`): the whole family, for a report that asks whether it tells the models apart at all. */
    fun familyKey(id: String): String = id.substringBefore('@')

    /** The fewest models for [discrimination]: a correlation over 3 or 4 models has 3 or 4 points and is nearly always ±1. */
    const val MIN_DISCRIMINATION_MODELS = 5

    /**
     * One case (or, for a ladder, one rung with its seeds pooled) over the latest run of every model variant that ran it ([rates]: model · reasoning → share of attempts passed; [passes] and
     * [attempts] the counts behind them). [separationP] is the smallest Fisher p over the pairs of models (null with fewer than two models); [separation] is the share of model pairs it puts in a
     * different place; [discrimination] is how much the case agrees with the rest about which model is better (null below [MIN_DISCRIMINATION_MODELS] models).
     */
    data class CaseHealth(
        val suite: String, val id: String, val tier: String, val rates: Map<String, Double>, val health: Health, val separation: Double, val steps: Double, val millis: Long,
        val passes: Map<String, Int> = emptyMap(), val attempts: Map<String, Int> = emptyMap(), val separationP: Double? = null, val discrimination: Double? = null,
    ) {
        val key: String get() = "$suite/$id"
        /** The tier the data supports: a case that always passes is a guard; anything else still carries information. */
        val suggestedTier: String get() = if (health == Health.ALWAYS) EvalTier.GUARD else EvalTier.HEADLINE
    }

    /**
     * The health of every case of [suites] (name → cases), over the latest run of each model variant (reasoning level is part of a model's identity, as everywhere in the evals). The attempts of the
     * seeds of one ladder rung are pooled ([poolKey]). Retrieval cases and search-only runs are left out: a search gives the same answer every time.
     */
    fun health(runs: List<EvalRun>, suites: Map<String, List<EvalCase>>): List<CaseHealth> {
        val latest = EvalStats.latest(EvalStats.byVariant(runs.filter { it.model != EvalStats.SEARCH_ONLY && it.model != "none" })).values
        val list = suites.flatMap { (suite, cases) ->
            val mine = latest.filter { it.suite == suite }
            cases.filter { it.level != EvalLevel.RETRIEVAL }.groupBy { poolKey(it.id) }.map { (pool, group) ->
                val ids = group.map { it.id }.toSet()
                val per = mine.mapNotNull { r -> r.results.filter { it.id in ids && counted(it) }.takeIf { it.isNotEmpty() }?.let { r.model to it } }
                val passes = per.associate { (m, rs) -> m to rs.sumOf { it.passes } }
                val attempts = per.associate { (m, rs) -> m to rs.sumOf { it.runs } }
                val rates = per.associate { (m, _) -> m to passes.getValue(m).toDouble() / attempts.getValue(m) }
                val models = rates.keys.toList()
                val values = rates.values.toList()
                val pairs = values.indices.sumOf { i -> (i + 1 until values.size).count { j -> abs(values[i] - values[j]) > 1e-9 } }
                val total = values.size * (values.size - 1) / 2
                val p = models.indices.flatMap { i -> (i + 1 until models.size).map { j -> fisherP(passes.getValue(models[i]), attempts.getValue(models[i]), passes.getValue(models[j]), attempts.getValue(models[j])) } }.minOrNull()
                val health = when {
                    values.size < EvalStats.SUSPECT_MIN -> Health.TOO_FEW
                    values.all { it >= 1.0 - 1e-9 } -> Health.ALWAYS
                    values.all { it <= 1e-9 } -> Health.NEVER
                    p != null && p < ALPHA -> Health.SEPARATES
                    else -> Health.FLIPS
                }
                val counted = per.flatMap { it.second }.filter { it.steps > 0 }
                CaseHealth(
                    suite, pool, group.first().tier, rates, health, if (total == 0) 0.0 else pairs.toDouble() / total, if (counted.isEmpty()) 0.0 else counted.sumOf { it.steps }.toDouble() / counted.sumOf { it.runs },
                    if (per.isEmpty()) 0 else per.sumOf { (_, rs) -> rs.sumOf { it.costMillis } } / per.size, passes, attempts, p,
                )
            }
        }
        return list.map { it.copy(discrimination = discrimination(it, list)) }
    }

    /**
     * How much a case agrees with the rest about which model is better: Pearson over the models of (this case's rate, the model's mean on every other case). Near 1: it ranks like the suite. Near 0
     * or negative: it measures something else, or noise. Null with fewer than [MIN_DISCRIMINATION_MODELS] models.
     */
    fun discrimination(case: CaseHealth, all: List<CaseHealth>): Double? {
        val models = case.rates.keys.toList()
        if (models.size < MIN_DISCRIMINATION_MODELS) return null
        val others = models.map { m -> all.filter { it !== case && m in it.rates }.map { it.rates.getValue(m) }.ifEmpty { return null }.average() }
        return pearson(models.map { case.rates.getValue(it) }, others)
    }

    /** The Pearson correlation of two lists; null when either has no spread. */
    fun pearson(a: List<Double>, b: List<Double>): Double? {
        val ma = a.average(); val mb = b.average()
        val va = a.sumOf { (it - ma) * (it - ma) }; val vb = b.sumOf { (it - mb) * (it - mb) }
        if (va <= 0 || vb <= 0) return null
        return a.indices.sumOf { (a[it] - ma) * (b[it] - mb) } / sqrt(va * vb)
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
        by[Health.FLIPS]?.let { add(""); add("Not told apart yet (add attempts: Evals → Results → pick the run → t, or arcana --eval-settle <suite>; or more seeds):"); it.forEach { c -> add("  ${c.key}  ${c.rates.values.joinToString(" ") { r -> "%.2f".format(java.util.Locale.ROOT, r) }}") } }
        by[Health.SEPARATES]?.let { add(""); add("Tell models apart (Fisher p over the best and worst pair, on the attempts pooled over seeds):"); it.sortedBy { c -> c.separationP ?: 1.0 }.forEach { c -> add("  ${c.key}  p ${"%.3f".format(java.util.Locale.ROOT, c.separationP ?: 1.0)}  ${c.rates.values.joinToString(" ") { r -> "%.2f".format(java.util.Locale.ROOT, r) }}") } }
        val always = by[Health.ALWAYS].orEmpty()
        if (always.isNotEmpty()) { add(""); add("Always pass (${always.size}): guard tier. Not yet there: ${always.filter { it.tier != EvalTier.GUARD }.joinToString { it.key }.ifEmpty { "none, all are guards" }}") }
        val headlineAlways = health.filter { it.tier == EvalTier.GUARD && it.health != Health.ALWAYS && it.health != Health.TOO_FEW }
        if (headlineAlways.isNotEmpty()) { add(""); add("Guard cases that failed for some model (a regression, or promote to headline):"); headlineAlways.forEach { c -> add("  ${c.key}") } }
        duplicates(health).takeIf { it.isNotEmpty() }?.let { g -> add(""); add("Same pattern over the models (candidates to be one case):"); g.forEach { grp -> add("  ${grp.joinToString(" = ") { it.key }}") } }
        if (ranked.isNotEmpty()) { add(""); add("Cases that carry the ranking (in-sample, a hint from ${health.flatMap { it.rates.keys }.distinct().size} models: never choose tiers by it):"); ranked.forEachIndexed { i, r -> add("  ${i + 1}. ${r.key.padEnd(40)} correlation with the full ranking ${"%.2f".format(java.util.Locale.ROOT, r.correlation)}") } }
        // only with enough models: a correlation over 3 or 4 of them is nearly always ±1, so nothing about it is said
        val low = health.filter { it.tier == EvalTier.HEADLINE && (it.discrimination ?: 1.0) < 0.2 }
        if (health.any { it.discrimination != null } && low.isNotEmpty()) { add(""); add("Low discrimination (below 0.2) among the headline: they measure something else or noise:"); low.forEach { c -> add("  ${c.key}  ${"%.2f".format(java.util.Locale.ROOT, c.discrimination!!)}") } }
    }

    /** One line per axis with its headline cases (dev / holdout), then the headline model cases not labelled yet; printed before the health report. */
    /** The whole health report as text lines: the coverage per ability, the health of the cases over the saved [runs], the ranking and the score per area (what `arcana --eval-health` prints and the Health page shows). */
    fun healthLines(runs: List<EvalRun>, suites: Map<String, List<EvalCase>>): List<String> {
        if (runs.isEmpty()) return listOf("No saved runs yet: run the headline set first (Evals → Run → all suites).")
        val health = health(runs, suites).filter { h -> runs.any { it.suite == h.suite } }
        return EvalRange.lines(EvalRange.report(runs, suites)) + "" + coverage(suites) + "" + report(health, ranking(runs, health)) + "" +
            areaLine(areaScores(runs) { suite, id -> suites[suite]?.firstOrNull { it.id == id }?.takeIf { it.tier == EvalTier.HEADLINE }?.axis.orEmpty() })
    }

    /** One ability and its headline cases: [dev] and [holdout] counts; fewer than two in all is a gap (the dev and holdout halves are the owner's rule). */
    data class CoverageRow(val axis: String, val dev: Int, val holdout: Int) { val gap: Boolean get() = dev + holdout < 2 }

    /** The coverage per ability as data (the Health page draws it) and the number of headline cases that have no axis yet. */
    fun coverageRows(suites: Map<String, List<EvalCase>>): Pair<List<CoverageRow>, Int> {
        val headline = suites.values.flatten().filter { it.tier == EvalTier.HEADLINE && it.level != EvalLevel.RETRIEVAL }
        return EvalCase.AXES.map { axis -> headline.filter { it.axis == axis }.let { CoverageRow(axis, it.count { c -> c.split == "dev" }, it.count { c -> c.split == "holdout" }) } } to headline.count { it.axis.isEmpty() }
    }

    fun coverage(suites: Map<String, List<EvalCase>>): List<String> = buildList {
        val (rows, open) = coverageRows(suites)
        rows.forEach { r -> add("  ${r.axis.padEnd(16)} ${r.dev + r.holdout} headline (${r.dev} dev, ${r.holdout} holdout)" + if (r.gap) "  ← gap: needs a case" else "") }
        add(if (open == 0) "  every headline case has an axis" else "  Unlabelled headline cases: $open")
    }

    /** pass@1 per axis over the headline cases of one model's runs, and the mean over the axes that have a case (never over cases: an area with more cases must not weigh more). */
    data class AreaScores(val byAxis: Map<String, Double>, val overall: Double?, val unlabelled: Int)

    /** [axisOf] gives a case id's axis (blank = not labelled yet; those are counted, not scored). A ladder instance counts for its family: the id before `@`. */
    fun areaScores(runs: List<EvalRun>, axisOf: (suite: String, caseId: String) -> String): AreaScores {
        val sums = mutableMapOf<String, Pair<Int, Int>>()   // axis → (passes, attempts)
        var unlabelled = 0
        for (run in runs) for (r in run.results) {
            if (r.error || r.skipped || r.runs == 0) continue
            val axis = axisOf(run.suite, r.id)
            if (axis.isBlank()) { unlabelled++; continue }
            val (p, n) = sums[axis] ?: (0 to 0)
            sums[axis] = (p + r.passes) to (n + r.runs)
        }
        val byAxis = sums.filterValues { it.second > 0 }.mapValues { (_, v) -> v.first.toDouble() / v.second }.toSortedMap()
        return AreaScores(byAxis, byAxis.values.takeIf { it.isNotEmpty() }?.average(), unlabelled)
    }

    /** `areas: aggregation 0.33 · … · mean of 7 areas 0.71 (2 cases not labelled)`, or `areas: no labelled cases yet`. */
    fun areaLine(a: AreaScores): String {
        if (a.byAxis.isEmpty()) return "areas: no labelled cases yet"
        val f = { x: Double -> "%.2f".format(java.util.Locale.ROOT, x) }
        return "areas: " + a.byAxis.entries.joinToString(" · ") { "${it.key} ${f(it.value)}" } + " · mean of ${a.byAxis.size} areas ${f(a.overall!!)}" + if (a.unlabelled > 0) " (${a.unlabelled} cases not labelled)" else ""
    }
}
