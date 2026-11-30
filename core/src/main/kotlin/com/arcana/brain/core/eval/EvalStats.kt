package com.arcana.brain.core.eval

/**
 * What the saved eval runs say when put side by side (the Evals screen): how each model did overall and per suite and level, which cases are hard, why runs fail, and how a suite
 * went over time. Pure functions over [EvalRun]s, so they are tested. A run with model `none` searched only (no chat model): it is kept apart from the models.
 */
object EvalStats {
    const val SEARCH_ONLY = "none"

    /** The latest run of each suite and model. */
    fun latest(runs: List<EvalRun>): Map<Pair<String, String>, EvalRun> = runs.sortedBy { it.at }.associateBy { it.suite to it.model }

    /** The models that have runs, the best first (by the share of cases passed in their latest runs); search-only runs are not a model. */
    fun models(runs: List<EvalRun>): List<String> = runs.map { it.model }.distinct().filter { it != SEARCH_ONLY }.sortedByDescending { summary(runs, it).rate }

    /** How one suite went for one model in its latest run. [total] is how many cases the suite has (a run that covered fewer is [partial]). */
    class Cell(val suite: String, val model: String, val passed: Int, val ran: Int, val skipped: Int, val total: Int, val score: Double, val millis: Long, val at: String) {
        val rate: Double get() = if (ran == 0) 0.0 else passed.toDouble() / ran
        val partial: Boolean get() = total > 0 && ran < total
    }

    /** One cell per suite and model; [suiteSizes] says how many cases each suite has now (to tell a partial run). */
    fun cells(runs: List<EvalRun>, suiteSizes: Map<String, Int> = emptyMap()): List<Cell> = latest(runs).values.map { r ->
        Cell(r.suite, r.model, r.results.count { it.passed }, r.results.count { !it.skipped }, r.results.count { it.skipped }, suiteSizes[r.suite] ?: r.results.size, r.score, r.millis, r.at)
    }

    /** A model over the latest run of every suite it has run: cases, passes, mean score, time and the split by level and by kind of failure. */
    class ModelSummary(
        val model: String, val suites: Int, val cases: Int, val passed: Int, val score: Double, val millis: Long,
        val byLevel: Map<String, Pair<Int, Int>>, val failures: Map<String, Int>, val latestAt: String,
    ) {
        val rate: Double get() = if (cases == 0) 0.0 else passed.toDouble() / cases
        val perCaseMillis: Long get() = if (cases == 0) 0 else millis / cases
    }

    fun summary(runs: List<EvalRun>, model: String): ModelSummary {
        val mine = latest(runs).filterKeys { it.second == model }.values
        val results = mine.flatMap { it.results }.filter { !it.skipped }
        return ModelSummary(
            model, mine.size, results.size, results.count { it.passed }, if (results.isEmpty()) 0.0 else results.sumOf { it.score } / results.size, mine.sumOf { it.millis },
            results.groupBy { it.level }.mapValues { (_, r) -> r.count { it.passed } to r.size },
            results.filter { !it.passed }.groupingBy { failureKind(it.detail) }.eachCount(), mine.maxOfOrNull { it.at }.orEmpty(),
        )
    }

    /** What went wrong in a failed case, in a few words (the first problem the detail names). */
    fun failureKind(detail: String): String = when {
        detail.contains("more than") && detail.contains("rounds") -> "too many rounds"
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
    }

    /** The cases of [suite] with each model's result, the hardest first; only models that have a run of the suite count. */
    fun caseTable(runs: List<EvalRun>, suite: String): List<CaseRow> {
        val mine = latest(runs).filterKeys { it.first == suite }.values
        val ids = mine.flatMap { r -> r.results.map { it.id } }.distinct()
        return ids.map { id ->
            val per = mine.mapNotNull { r -> r.results.firstOrNull { it.id == id }?.let { r.model to it } }.toMap()
            CaseRow(id, per.values.firstOrNull()?.level.orEmpty(), per)
        }.sortedBy { it.mean }
    }

    class Point(val at: String, val rate: Double, val score: Double, val millis: Long)

    /** The runs of [suite] by [model] over time (oldest first): the share passed, the mean score and the time of each. */
    fun trend(runs: List<EvalRun>, suite: String, model: String): List<Point> =
        runs.filter { it.suite == suite && it.model == model }.sortedBy { it.at }.map { r -> Point(r.at, if (r.results.isEmpty()) 0.0 else r.passed.toDouble() / r.results.size, r.score, r.millis) }
}
