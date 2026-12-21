package com.arcana.brain.core.eval

/**
 * Does the headline set still measure the models in use? The headline cases were chosen because the reference models disagree on them (proposal 0021, rule 0); the cases are fixed, so a model much
 * stronger than those passes them all and the set stops ranking it, and a much weaker one fails them all. The ladders do not grow by themselves: a harder rung or case has to be written. This says,
 * from the saved runs alone (no model), when that is the case, so the owner sees when the models have outgrown the set.
 */
object EvalRange {
    /** A model that passes this share of the headline attempts is at the ceiling: the set can no longer tell it from a stronger one. */
    const val CEILING = 0.90
    /** From this share a model is close to the ceiling. */
    const val NEAR = 0.80
    /** A model that passes at most this share is at the floor: the set cannot tell it from a weaker one. */
    const val FLOOR = 0.10
    /** When this share of the headline cases is passed by every model (or by none), the set has narrowed. */
    const val NARROW_SHARE = 0.25
    private val SAMPLED = Regex(" · T\\d[^·]*$")

    enum class Level(val words: String) {
        NO_DATA("not enough runs to say"),
        IN_RANGE("in range: the set still ranks your models"),
        LITTLE_ROOM("little room above your strongest model"),
        NARROWING("narrowing: the set separates your models less than it did"),
        CEILING("new level: a model has reached the top of the set"),
    }

    /** One model variant: [rate] is its mean pass rate over the headline cases (each case counts once, an area with more cases does not weigh more). */
    data class ModelRow(val model: String, val rate: Double, /** In the owner's baseline (the models the set is calibrated for), or no baseline is set: then every model counts as known. */ val known: Boolean = true, /** The headline cases it has a result for: a case it has not run is left out of [rate], not counted as failed. */ val cases: Int = 0,
        /** All the cases it has a result for (headline and guard) and the guards among them: the ⛨ number stands on these. */ val allCases: Int = 0, val guards: Int = 0) {
        val atCeiling: Boolean get() = rate >= CEILING
        val nearCeiling: Boolean get() = rate >= NEAR && !atCeiling
        val atFloor: Boolean get() = rate <= FLOOR
    }

    data class Report(val level: Level, val models: List<ModelRow>, val headline: Int, val tooEasy: List<EvalInsight.CaseHealth>, val tooHard: List<EvalInsight.CaseHealth>, /** Every case some model has a result for, headline and guard: what ⛨'s coverage is out of. */ val cases: Int = 0) {
        val outOfRange: Int get() = tooEasy.size + tooHard.size
        /** [m] has a result for every headline case the models were asked: only then is its [ModelRow.rate] over the same cases as the others'. */
        fun complete(m: ModelRow): Boolean = m.cases >= headline
        /** One sentence that says what the level means and what to do. */
        val say: String get() = when (level) {
            Level.NO_DATA -> "Needs the headline set run with at least ${EvalStats.SUSPECT_MIN} models before it can say whether the set still fits them."
            Level.IN_RANGE -> "No model is at the top or the bottom of the headline set, and most of its cases still tell your models apart. Nothing to do."
            Level.LITTLE_ROOM -> "${models.filter { it.atCeiling }.joinToString { it.model.substringBefore(" · ") + " " + EvalStats.percent(it.rate) + "%" }} already passes nearly all of the headline set; so there is little room above it: a model that matches it cannot be ranked above it. A new model that reaches the top turns this into NEW LEVEL."
            Level.NARROWING -> "${outOfRange} of $headline headline cases are now passed by every model or by none (${tooEasy.size} too easy, ${tooHard.size} too hard)" +
                (models.filter { it.nearCeiling }.takeIf { it.isNotEmpty() }?.let { "; ${it.joinToString { m -> m.model }} is close to the top" } ?: "") + ". The set still works but has less room: new, harder cases are worth preparing."
            Level.CEILING -> "${models.filter { it.atCeiling && !it.known }.joinToString { it.model }} passes at least ${(CEILING * 100).toInt()}% of the headline set: the set cannot rank it against a stronger model. Harder rungs or cases are needed to measure the next level; rankings at the top are not reliable until then."
        }
    }

    /** The report over the latest run of every model variant; [baseline] is the model names the set is calibrated for ([EvalBaseline]; null: none set, every model counts as known, so no new level is reported). Needs [EvalStats.SUSPECT_MIN] variants with headline results. */
    fun report(runs: List<EvalRun>, suites: Map<String, List<EvalCase>>, baseline: Set<String>? = null): Report {
        val named = runs.filter { it.model != EvalStats.SEARCH_ONLY && it.model != "none" }
        // a model run at a chosen temperature (`m · default (on) · T0.5`) is a variant of its own, but counts once with its own-sampling twin: the twin stands for the model, so the set is not read as having more models than it has
        val plain = named.map { it.model }.toSet()
        val modelRuns = named.filter { r -> SAMPLED.find(r.model)?.let { m -> r.model.removeSuffix(m.value) !in plain } ?: true }
        val all = EvalInsight.health(modelRuns, suites).filter { it.rates.isNotEmpty() }
        val head = all.filter { it.tier == EvalTier.HEADLINE }
        val models = head.flatMap { it.rates.keys }.distinct().map { m ->
            ModelRow(m, head.mapNotNull { it.rates[m] }.average(), baseline == null || m.substringBefore(" · ") in baseline, head.count { m in it.rates }, all.count { m in it.rates }, all.count { it.tier == EvalTier.GUARD && m in it.rates })
        }.sortedByDescending { it.rate }
        if (models.size < EvalStats.SUSPECT_MIN || head.isEmpty()) return Report(Level.NO_DATA, models, head.size, emptyList(), emptyList(), all.size)
        val easy = head.filter { it.health == EvalInsight.Health.ALWAYS }
        val hard = head.filter { it.health == EvalInsight.Health.NEVER }
        val level = when {
            models.any { it.atCeiling && !it.known } -> Level.CEILING
            models.any { it.atCeiling } -> Level.LITTLE_ROOM
            models.any { it.nearCeiling } || (easy.size + hard.size).toDouble() / head.size >= NARROW_SHARE -> Level.NARROWING
            else -> Level.IN_RANGE
        }
        return Report(level, models, head.size, easy, hard, all.size)
    }

    /** The text lines of the report (the Health page's full text and `--eval-health`). */
    fun lines(r: Report): List<String> = buildList {
        add("Range: does the headline set still measure your models? ${r.level.words}")
        add("  ${r.say}")
        r.models.forEach { m -> add("  ${"%3d".format(EvalStats.percent(m.rate))}%  ${m.model}" + (if (r.complete(m)) "" else "  (${m.cases} of ${r.headline} headline cases: a case not run is left out)") + if (m.atCeiling) "  ← at the top" else if (m.nearCeiling) "  ← close to the top" else if (m.atFloor) "  ← at the bottom" else "") }
        if (r.tooEasy.isNotEmpty()) add("  Too easy now (every model passes): ${r.tooEasy.joinToString { it.key }}")
        if (r.tooHard.isNotEmpty()) add("  Too hard now (no model passes): ${r.tooHard.joinToString { it.key }}")
    }
}
