package com.arcana.brain.core.eval

/**
 * How much context one case cost one model, from what its newest saved result already holds. [avgPrompt] is the mean prompt of one request (what was read, not what was written) and
 * [peakPrompt] the largest one; both are null when the run did not record what they need. [requests] and [total] are per attempt. [total] adds up every request, so the same history is
 * in it once per round: it is what the case cost, not how big its context grew.
 */
data class ContextRow(
    val suite: String, val case: String, val model: String, val at: String, val passed: Boolean, val passes: Int, val attempts: Int,
    val requests: Double, val avgPrompt: Long?, val peakPrompt: Long?, val total: Long,
) {
    val key: String get() = "$model|$suite|$case"
}

object EvalContext {
    /** One row per model, suite and case: the newest saved result that asked a model (a skipped, errored or search-only result says nothing about context). */
    fun rows(runs: List<EvalRun>): List<ContextRow> {
        val latest = LinkedHashMap<String, ContextRow>()
        for (run in runs.sortedByDescending { it.at }) for (r in run.results) {
            if (r.skipped || r.error || r.tokens <= 0) continue
            val attempts = r.runs.coerceAtLeast(1)
            val row = ContextRow(
                run.suite, r.id, run.model, run.at, r.passed, r.passes, attempts, r.requests.toDouble() / attempts,
                if (r.requests > 0) (r.tokens - r.genTokens) / r.requests else null, r.peakPrompt.takeIf { it > 0 }, r.tokens / attempts,
            )
            latest.putIfAbsent(row.key, row)
        }
        return latest.values.toList()
    }
}
