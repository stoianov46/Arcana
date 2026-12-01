package com.arcana.brain.core.eval

/** Which model grades the answers of an eval: the one set in Settings → Evals, unless it is the model being tested (a model should not grade itself), then the backup judge. */
object EvalJudges {
    /** [model] grades; [self] says the tested model grades itself because no other judge is set, so the result must say so. */
    class Pick(val model: String, val self: Boolean)

    fun pick(judge: String, backup: String, tested: String): Pick {
        val j = judge.trim(); val b = backup.trim()
        return when {
            j.isNotEmpty() && j != tested -> Pick(j, false)
            b.isNotEmpty() && b != tested -> Pick(b, false)
            else -> Pick(tested, true)
        }
    }
}
