package com.arcana.brain.core.eval

/** Which model grades the answers of an eval: the one set in Settings → Evals, unless it is the model being tested (a model should not grade itself), then the backup judge. */
object EvalJudges {
    /** [model] grades; [self] says the tested model grades itself because no other judge is set, so the result must say so. */
    class Pick(val model: String, val self: Boolean)

    /** The judge's own settings, the same for every run whatever the tested model was set to: no reasoning, temperature 0, a context that holds the sources. So two runs are graded alike. */
    fun config(base: com.arcana.brain.core.AppConfig, judge: String): com.arcana.brain.core.AppConfig =
        com.arcana.brain.core.Sampling.toModel(base).copy(model = judge, thinking = "off", samplingMode = com.arcana.brain.core.Sampling.CUSTOM, temperature = 0.0, keepThinking = false, contextTokens = maxOf(base.contextTokens, JUDGE_CONTEXT))

    /** The context the judge gets at least: the rubric, the answer and the sources (cut at [EvalJudge.SOURCES_LIMIT] characters). */
    const val JUDGE_CONTEXT = 16_384

    /** How a run names its judge: `qwen3:14b · reasoning off · temperature 0`. */
    fun describe(judge: String): String = "$judge · reasoning off · temperature 0"

    fun pick(judge: String, backup: String, tested: String): Pick {
        val j = judge.trim(); val b = backup.trim()
        return when {
            j.isNotEmpty() && j != tested -> Pick(j, false)
            b.isNotEmpty() && b != tested -> Pick(b, false)
            else -> Pick(tested, true)
        }
    }
}
