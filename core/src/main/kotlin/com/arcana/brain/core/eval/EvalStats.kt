package com.arcana.brain.core.eval

/**
 * What the saved eval runs say when put side by side (the Evals screen): how each model did overall and per suite and level, which cases are hard, why runs fail, and how a suite
 * went over time. Pure functions over [EvalRun]s, so they are tested. A run with model `none` searched only (no chat model): it is kept apart from the models.
 */
object EvalStats {
    /** A pass rate as whole percent, the one rule of every screen: cut off, never rounded up, so 89.6% reads 89% and "90%" always means the top of the Range
     *  ([EvalRange.CEILING]); the tiny margin keeps 0.29 from showing as 28% (0.29 × 100 is 28.999… in floating point). */
    fun percent(rate: Double): Int = kotlin.math.floor(rate * 100 + 1e-9).toInt()
    const val SEARCH_ONLY = "none"

    /** Runs that were made together: a sequence (several runs, oldest first) or a run on its own (one run). */
    data class RunGroup(val id: String, val runs: List<EvalRun>) {
        val sequence: Boolean get() = runs.size > 1
        val startedAt: String get() = runs.first().at
        val passed: Int get() = runs.sumOf { it.passed }
        val failed: Int get() = runs.sumOf { it.failed }
        val millis: Long get() = runs.sumOf { it.costMillis }
        val models: List<String> get() = runs.map { it.model }.filter { it != SEARCH_ONLY }.distinct()
    }

    /** How long after one run ended the next may start and still count as the same sequence, for the runs saved before runs said which sequence they belong to. */
    const val SEQUENCE_GAP_SECONDS = 30L

    /**
     * The runs grouped as they were made, the newest group first: the runs with the same [EvalRun.sequence] are one group; a run saved without one joins the run before it when it
     * started (its time minus its cases' time) within [SEQUENCE_GAP_SECONDS] of that run's end, as the runs of a sequence do (they follow each other after 2 seconds; sequences started by hand were minutes apart).
     */
    fun groups(runs: List<EvalRun>): List<RunGroup> {
        val fmt = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH-mm-ss")
        fun seconds(at: String): Long? = runCatching { java.time.LocalDateTime.parse(at, fmt).toEpochSecond(java.time.ZoneOffset.UTC) }.getOrNull()
        val out = ArrayList<MutableList<EvalRun>>()
        val byId = HashMap<String, MutableList<EvalRun>>()
        var loose: MutableList<EvalRun>? = null
        for (r in runs.sortedBy { it.at }) {
            if (r.sequence.isNotBlank()) {
                loose = null
                byId.getOrPut(r.sequence) { ArrayList<EvalRun>().also { out += it } } += r
                continue
            }
            val prev = loose?.last()
            val end = prev?.let { seconds(it.at) }; val start = seconds(r.at)?.minus(r.millis / 1000)
            if (loose != null && end != null && start != null && start - end in -60..SEQUENCE_GAP_SECONDS) loose += r
            else loose = arrayListOf(r).also { out += it }
        }
        return out.map { g -> RunGroup(g.first().sequence.ifBlank { g.first().at }, g) }.sortedByDescending { it.runs.last().at }
    }

    /** The latest run of each suite and model. */
    /**
     * The runs as the screens compare them: a model run at a chosen reasoning level is its own entry (`qwen3:8b · high`), so a run at `high` never replaces the one at `off` of the same
     * model. The model's default reasoning stays the plain name (the screens add `· default`); a run saved without its setup is `· not recorded`; a search-only run has no reasoning.
     */
    fun byVariant(runs: List<EvalRun>): List<EvalRun> = runs.map { r ->
        val level = variantLevel(r.setup)
        if (r.model == SEARCH_ONLY || r.model == "none" || level.isBlank()) r else r.copy(model = "${r.model} · $level", baseModel = r.model)
    }

    /** What a run saved before its setup was kept is called: its reasoning is not known, so it is not taken for any level (nor the default). */
    const val NOT_RECORDED = "not recorded"

    /** The reasoning level that makes a run its own variant: blank for the model's default; [NOT_RECORDED] for a run saved without its setup. */
    fun variantLevel(setup: String): String {
        val level = EvalSetup.reasoning(setup).let { if (it == "default") "" else it.ifBlank { NOT_RECORDED } }
        // chosen sampling or another context makes a variant of its own too (`off · T0.7 P0.8 K20`, `default · 64k`): the defaults stay the plain name
        val sampling = EvalSetup.extraTag(setup) ?: return level
        return "${level.ifEmpty { "default" }} · $sampling"
    }

    /** The saved runs of [suite] by [model] at the same reasoning as [setup]: the only runs a new run may be compared with (reasoning changes both the score and the time). */
    fun sameVariant(runs: List<EvalRun>, suite: String, model: String, setup: String): List<EvalRun> {
        val level = variantLevel(setup)
        return runs.filter { it.suite == suite && it.model == model && variantLevel(it.setup) == level }
    }

    /** The suites whose latest runs (by the models in [runs]) were made with different cases: their numbers are not like for like. */
    fun changedSuites(runs: List<EvalRun>): Set<String> =
        latest(runs).values.groupBy { it.suite }.filterValues { rs -> rs.map { it.suiteHash }.distinct().size > 1 }.keys

    /** Suites that use servers on the internet (`mcp-open`): shown, but not in a model's totals. */
    val ONLINE_SUITES = setOf("mcp-open")

    fun latest(runs: List<EvalRun>): Map<Pair<String, String>, EvalRun> = runs.sortedBy { it.at }.associateBy { it.suite to it.model }

    /** The models that have runs, the best first (by the share of cases passed in their latest runs); search-only runs are not a model. */
    fun models(runs: List<EvalRun>): List<String> = runs.map { it.model }.distinct().filter { it != SEARCH_ONLY }.sortedByDescending { summary(runs, it).rate }

    /** How one suite went for one model in its latest run. [total] is how many cases the suite has (a run that covered fewer is [partial]). */
    class Cell(val suite: String, val model: String, val passed: Int, val ran: Int, val skipped: Int, val total: Int, val score: Double, val millis: Long, val at: String, /** The sum of the share of attempts passed over the cases that ran: [rate] is pass@1. */ val passAt1Sum: Double = passed.toDouble()) {
        val rate: Double get() = if (ran == 0) 0.0 else passAt1Sum / ran
        val partial: Boolean get() = total > 0 && ran < total
    }

    /** One cell per suite and model; [suiteSizes] says how many cases each suite has now (to tell a partial run). */
    fun cells(runs: List<EvalRun>, suiteSizes: Map<String, Int> = emptyMap()): List<Cell> = latest(runs).values.map { r ->
        Cell(r.suite, r.model, r.results.count { it.passed }, r.results.count { !it.skipped }, r.results.count { it.skipped }, suiteSizes[r.suite] ?: r.results.size, r.score, r.costMillis, r.at, r.results.filter { !it.skipped }.sumOf { EvalInsight.rate(it) })
    }

    /**
     * How long the rest of a run should take, from the last saved run of the same suite and model: [expected] is the time of each case by id there.
     * The case now running counts what is left of its usual time; a case that run did not have counts the mean of those it did. Null when nothing is known.
     */
    fun remainingMillis(expected: Map<String, Long>, caseIds: List<String>, caseIndex: Int, elapsedInCase: Long): Long? {
        if (expected.isEmpty()) return null
        val mean = expected.values.sum() / expected.size
        return caseIds.drop(caseIndex).mapIndexed { i, id -> val e = expected[id] ?: mean; if (i == 0) (e - elapsedInCase).coerceAtLeast(0) else e }.sum()
    }

    /** A model over the latest run of every suite it has run: cases, passes, mean score, time and the split by level and by kind of failure. */
    class ModelSummary(
        val model: String, val suites: Int, val cases: Int, val passed: Int, val score: Double, val millis: Long,
        val byLevel: Map<String, Pair<Int, Int>>, val failures: Map<String, Int>, val latestAt: String,
        /** Every single run of every case counted (a case asked three times is three trials) and how many passed: the sample the range is worked out from. */
        val trials: Int = 0, val trialPasses: Int = 0, val tokens: Long = 0, val genTokens: Long = 0, val genMillis: Long = 0,
        /** The sum over cases of the share of attempts passed: [rate] is this over the cases (pass@1, the headline, proposal 0021 5.1); defaults to [passed], the same when every case was asked once. */
        val passAt1Sum: Double = passed.toDouble(),
    ) {
        /** Tokens written per second of generating, from the time Ollama reports; 0 when nothing was generated (search only). */
        val tokensPerSecond: Double get() = if (genMillis <= 0) 0.0 else genTokens * 1000.0 / genMillis
        /**
         * The range the true pass rate probably lies in (95%, Wilson), around the rate shown ([passed] of [cases]): counted by case, because the repeats of one case are not independent
         * (counting them as separate trials made the range too narrow, and it did not even hold the rate shown when a case passes only some of its repeats).
         */
        val range: Pair<Double, Double> get() = wilson(Math.round(passAt1Sum).toInt(), cases)
        val tokensPerCase: Long get() = if (cases == 0) 0 else tokens / cases
        /** pass@1: the mean over cases of the share of attempts passed. The Compare list and the Overview rank by it, not by the cases that passed every attempt. */
        val rate: Double get() = if (cases == 0) 0.0 else passAt1Sum / cases
        val perCaseMillis: Long get() = if (cases == 0) 0 else millis / cases
    }

    fun summary(runs: List<EvalRun>, model: String): ModelSummary {
        // a suite whose cases depend on services on the internet is left out of the totals: its score moves with the network, not the model
        val mine = latest(runs).filterKeys { it.second == model && it.first !in ONLINE_SUITES }.values
        val results = mine.flatMap { it.results }.filter { !it.skipped }
        return ModelSummary(
            model, mine.size, results.size, results.count { it.passed }, if (results.isEmpty()) 0.0 else results.sumOf { it.score } / results.size, mine.sumOf { it.costMillis },
            results.groupBy { it.level }.mapValues { (_, r) -> r.count { it.passed } to r.size },
            results.filter { !it.passed }.groupingBy { failureKind(it.detail) }.eachCount(), mine.maxOfOrNull { it.at }.orEmpty(),
            results.sumOf { it.runs.coerceAtLeast(1) }, results.sumOf { if (it.runs <= 1) (if (it.passed) 1 else 0) else it.passes }, results.sumOf { it.tokens }, results.filter { it.genMillis > 0 }.sumOf { it.genTokens }, results.sumOf { it.genMillis },
            results.sumOf { EvalInsight.rate(it) },
        )
    }

    /** What went wrong in a failed case, in a few words (the first problem the detail names). */
    fun failureKind(detail: String): String = when {
        detail.startsWith(EvalRunner.ERROR_PREFIX) -> "could not run"
        detail.contains(EvalRunner.CONTEXT_FULL) -> "context full"
        detail.startsWith("empty reply") -> "empty reply"
        // saved runs say "rounds", newer ones "steps"
        detail.contains("more than") && (detail.contains("steps") || detail.contains("rounds")) -> "too many steps"
        detail.contains("missing call") -> "missing tool call"
        detail.contains("forbidden tool") -> "forbidden tool"
        detail.contains("unknown tool") -> "unknown tool name"
        detail.contains("answer lacks") -> "wrong answer"
        detail.contains("does not exist") || detail.contains("exists but") || detail.contains("lacks \"") -> "file check"
        detail.startsWith("MCP server") || detail.contains("MCP servers offer no tool") -> "MCP server"
        detail.contains("claimed without a real quote") || detail.contains("rubric item") || Regex("item \\d+ (failed|not judged)").containsMatchIn(detail) -> "judge: rubric"
        detail.contains("not found; got") -> "search miss"
        detail.contains("needs an embedding model") -> "no embedding model"
        detail.contains("no model") -> "no model"
        else -> "other"
    }

    /** One case across the models: how each did in the latest run of [suite], and the mean score (hard cases have a low one). */
    class CaseRow(val id: String, val level: String, val perModel: Map<String, CaseResult>) {
        val mean: Double get() = if (perModel.isEmpty()) 0.0 else perModel.values.sumOf { it.score } / perModel.size
        val disagreement: Boolean get() = perModel.values.map { it.passed }.distinct().size > 1
        /** Models whose result counts (a skipped case or one that could not run says nothing). */
        private val counted: List<CaseResult> get() = perModel.values.filter { !it.skipped && !it.error }
        /** No model passes it (three or more tried): most likely the case is wrong, not every model; read a trace before trusting the failure. */
        val nobodyPasses: Boolean get() = counted.size >= SUSPECT_MIN && counted.none { it.passed }
        /** Every model passes it (three or more tried): it tells the models apart by nothing. */
        val everybodyPasses: Boolean get() = counted.size >= SUSPECT_MIN && counted.all { it.passed }
        /** Some model passes some attempts and fails others. */
        val flaky: Boolean get() = counted.any { it.runs > 1 && it.passes in 1 until it.runs }
    }

    /** How many models must have run a case before "nobody" or "everybody passes it" is said. */
    const val SUSPECT_MIN = 3

    /** The cases of [suite] with each model's result, the hardest first; only models that have a run of the suite count. */
    fun caseTable(runs: List<EvalRun>, suite: String): List<CaseRow> {
        val mine = latest(runs).filterKeys { it.first == suite }.values
        val ids = mine.flatMap { r -> r.results.map { it.id } }.distinct()
        return ids.map { id ->
            val per = mine.mapNotNull { r -> r.results.firstOrNull { it.id == id }?.let { r.model to it } }.toMap()
            CaseRow(id, per.values.firstOrNull()?.level.orEmpty(), per)
        }.sortedBy { it.mean }
    }

    class Point(val at: String, val rate: Double, val score: Double, val millis: Long, /** The run's [EvalRun.suiteHash]. */ val suiteHash: String)

    /** The runs of [suite] by [model] over time (oldest first): the share passed, the mean score and the time of each. */
    fun trend(runs: List<EvalRun>, suite: String, model: String): List<Point> =
        runs.filter { it.suite == suite && it.model == model }.sortedBy { it.at }.map { r -> Point(r.at, if (r.results.isEmpty()) 0.0 else r.passed.toDouble() / r.results.size, r.score, r.costMillis, r.suiteHash) }

    /** The 95% Wilson interval of [passes] out of [n] trials: honest about a small sample (3 of 3 is not "certainly 100%"). */
    fun wilson(passes: Int, n: Int): Pair<Double, Double> {
        if (n <= 0) return 0.0 to 1.0
        val z = 1.96; val p = passes.toDouble() / n; val z2 = z * z
        val centre = (p + z2 / (2 * n)) / (1 + z2 / n)
        val half = z * Math.sqrt(p * (1 - p) / n + z2 / (4.0 * n * n)) / (1 + z2 / n)
        return (centre - half).coerceIn(0.0, 1.0) to (centre + half).coerceIn(0.0, 1.0)
    }

    /**
     * Whether two models differ on the cases where they disagree, more than chance would make them (the exact McNemar test): [better] cases only the first passes, [worse] only the
     * second. The two-sided p-value: below 0.05 the difference is clear; above it, it could be chance.
     */
    fun mcnemar(better: Int, worse: Int): Double {
        val n = better + worse
        if (n == 0) return 1.0
        val k = minOf(better, worse)
        // the binomial tail with p = 1/2, summed in logs so a long list does not overflow
        var logC = 0.0; var tail = 0.0
        for (i in 0..k) { if (i > 0) logC += Math.log((n - i + 1).toDouble()) - Math.log(i.toDouble()); tail += Math.exp(logC - n * Math.log(2.0)) }
        return (2 * tail).coerceAtMost(1.0)
    }

    /** How search did, the way retrieval benchmarks report it: [mrr] (mean reciprocal rank), [recall1]/[recall5]/[recall10] (the share of questions whose note came in the top k) and [ndcg10]. With one right note per question nDCG is 1/log2(rank+1). */
    class Retrieval(val suite: String, val questions: Int, val mrr: Double, val recall1: Double, val recall5: Double, val recall10: Double, val ndcg10: Double)

    /** The retrieval numbers of the latest run of each retrieval suite (a run with only retrieval cases). */
    fun retrieval(runs: List<EvalRun>): List<Retrieval> = latest(runs).values.filter { r -> r.results.isNotEmpty() && r.results.all { it.level == EvalLevel.RETRIEVAL } }.map { r ->
        val ranks = r.results.map { it.rank }
        val n = ranks.size.toDouble()
        fun at(k: Int) = ranks.count { it in 1..k } / n
        Retrieval(r.suite, ranks.size, ranks.sumOf { if (it > 0) 1.0 / it else 0.0 } / n, at(1), at(5), at(10), ranks.sumOf { if (it in 1..10) 1 / (Math.log(it + 1.0) / Math.log(2.0)) else 0.0 } / n)
    }
}
