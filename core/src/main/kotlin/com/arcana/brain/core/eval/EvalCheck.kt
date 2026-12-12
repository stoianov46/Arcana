package com.arcana.brain.core.eval

/**
 * The change check (proposal 0021): the runs of the reference model now against its runs before the change, case by case. Cases asked differently ([CaseResult.ask]) are not compared.
 * [moved] are the cases whose pass rate changed: the ones worth more attempts. The verdict is the paired comparison over every case in common ([EvalInsight.pairedOf]), and on its own
 * for the held-out cases ([holdout], phase 8), so a change that only helps the cases it was tuned on shows.
 */
object EvalCheck {
    class Moved(val key: String, val before: CaseResult, val now: CaseResult) {
        val better: Boolean get() = EvalInsight.rate(now) > EvalInsight.rate(before)
    }
    class Report(val moved: List<Moved>, val all: EvalInsight.Paired, val holdout: EvalInsight.Paired?, val newCases: List<String>, val changedCases: List<String>, val replayed: Int, val requests: Int, val costMillis: Long)

    /** The latest run of each suite in [before], against the run of the same suite in [now]. */
    fun compare(before: List<EvalRun>, now: List<EvalRun>, holdoutIds: Set<String> = emptySet()): Report {
        val diffs = ArrayList<Double>(); val hold = ArrayList<Double>(); val moved = ArrayList<Moved>(); val fresh = ArrayList<String>(); val changed = ArrayList<String>()
        for (run in now) {
            val old = before.filter { it.suite == run.suite }.maxByOrNull { it.at }?.results?.associateBy { it.id }.orEmpty()
            for (r in run.results.filter { !it.skipped && !it.error && it.runs > 0 }) {
                val key = "${run.suite}/${r.id}"
                val o = old[r.id]
                when {
                    o == null || o.skipped || o.error -> fresh += key
                    o.ask != r.ask -> changed += key
                    else -> {
                        val d = EvalInsight.rate(r) - EvalInsight.rate(o)
                        (if (key in holdoutIds) hold else diffs) += d
                        if (kotlin.math.abs(d) > 1e-9) moved += Moved(key, o, r)
                    }
                }
            }
        }
        return Report(moved.sortedBy { it.key }, EvalInsight.pairedOf(diffs + hold), if (hold.isEmpty()) null else EvalInsight.pairedOf(hold), fresh, changed,
            now.sumOf { r -> r.results.sumOf { it.replayed } }, now.sumOf { r -> r.results.sumOf { it.requests } }, now.sumOf { it.costMillis })
    }

    fun lines(r: Report): List<String> = buildList {
        val f = { x: Double -> "%+.2f".format(java.util.Locale.ROOT, x) }
        add("Change check: ${r.all.n} cases compared · ${r.replayed} of ${r.requests} requests replayed · ${"%.1f".format(java.util.Locale.ROOT, r.costMillis / 60000.0)} model minutes")
        add("Overall: ${f(r.all.mean)} (95% ${f(r.all.low)} to ${f(r.all.high)}): ${r.all.call.words.replace("the first", "after the change").replace("the second", "before it")}")
        r.holdout?.let { add("Held-out cases: ${f(it.mean)} (95% ${f(it.low)} to ${f(it.high)}): ${it.call.words.replace("the first", "after the change").replace("the second", "before it")}") }
        if (r.moved.isNotEmpty()) { add("Moved:"); r.moved.forEach { m -> add("  ${if (m.better) "better" else "WORSE "}  ${m.key}: ${m.before.passes}/${m.before.runs} → ${m.now.passes}/${m.now.runs}  ${if (m.better) "" else m.now.detail.take(120)}") } }
        if (r.changedCases.isNotEmpty()) add("Asked differently now, not compared: ${r.changedCases.joinToString()}")
        if (r.newCases.isNotEmpty()) add("New, nothing to compare with: ${r.newCases.joinToString()}")
    }
}
