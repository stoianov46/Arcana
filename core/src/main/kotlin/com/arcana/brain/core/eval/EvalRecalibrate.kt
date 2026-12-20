package com.arcana.brain.core.eval

import java.nio.file.Files
import java.nio.file.Path

/**
 * The headline / guard labels of the shipped cases were set against the models the owner had (rule 0 of proposal 0021: the best pair of models separates with Fisher p < 0.05). With other models they
 * can be wrong. The owner's labels live in the vault (`<data>/evals/tiers`, one `suite/case tier` per line) and are read over the shipped ones; this works out, from the saved runs of the
 * baseline models ([EvalBaseline]) and the same rule, which labels should change. No model is asked, and nothing changes until the owner confirms.
 */
object EvalRecalibrate {
    data class Change(val suite: String, val pool: String, val from: String, val to: String, val reason: String) { val key: String get() = "$suite/$pool" }

    /** [undecided]: headline cases the baseline's runs do not prove (kept, never demoted for lack of attempts); [unchecked]: cases fewer than [EvalStats.SUSPECT_MIN] baseline models ran. */
    data class Proposal(val changes: List<Change>, val undecided: List<String>, val unchecked: Int, val models: Int) {
        val promote: List<Change> get() = changes.filter { it.to == EvalTier.HEADLINE }
        val demote: List<Change> get() = changes.filter { it.to == EvalTier.GUARD }
    }

    fun propose(runs: List<EvalRun>, suites: Map<String, List<EvalCase>>, baseline: Set<String>): Proposal {
        val mine = runs.filter { (it.baseModel.ifBlank { it.model.substringBefore(" · ") }) in baseline }
        val changes = ArrayList<Change>(); val undecided = ArrayList<String>(); var unchecked = 0
        for (h in EvalInsight.health(mine, suites)) {
            val headline = h.tier == EvalTier.HEADLINE
            when {
                h.health == EvalInsight.Health.TOO_FEW -> unchecked++
                h.health == EvalInsight.Health.SEPARATES && !headline -> changes += Change(h.suite, h.id, h.tier, EvalTier.HEADLINE, "your models disagree on it (Fisher p ${"%.3f".format(java.util.Locale.ROOT, h.separationP ?: 1.0)})")
                h.health == EvalInsight.Health.ALWAYS && headline -> changes += Change(h.suite, h.id, h.tier, EvalTier.GUARD, "every one of your models passes it every time")
                headline && h.health == EvalInsight.Health.FLIPS -> undecided += "${h.key} (not proven: more attempts)"
                headline && h.health == EvalInsight.Health.NEVER -> undecided += "${h.key} (no model passes it: read a failed transcript)"
            }
        }
        return Proposal(changes, undecided, unchecked, baseline.size)
    }

    /**
     * What [changes] do to the time of every later run, per model: a headline case is asked [EvalCase.repeat] times, a guard once, so a promotion adds the attempts between the two and a
     * demotion takes them away. One attempt is timed from the baseline models' saved runs of the case (the mean of their time per attempt). [unknown]: cases no saved run has timed.
     */
    data class TimeChange(val addedMillis: Long, val removedMillis: Long, val unknown: Int)

    fun timeChange(changes: List<Change>, runs: List<EvalRun>, suites: Map<String, List<EvalCase>>, baseline: Set<String>): TimeChange {
        val mine = runs.filter { (it.baseModel.ifBlank { it.model.substringBefore(" · ") }) in baseline }
        var added = 0L; var removed = 0L; var unknown = 0
        for (ch in changes) for (c in suites[ch.suite].orEmpty().filter { EvalInsight.poolKey(it.id) == ch.pool && it.level != EvalLevel.RETRIEVAL }) {
            val extra = maxOf(c.repeat, 1) - 1
            if (extra == 0) continue
            val perAttempt = mine.filter { it.suite == ch.suite }.flatMap { r -> r.results.filter { it.id == c.id && it.millis > 0 && !it.skipped } }.map { it.millis / it.runs.coerceAtLeast(1) }
            if (perAttempt.isEmpty()) { unknown++; continue }
            val ms = perAttempt.average().toLong() * extra
            if (ch.to == EvalTier.HEADLINE) added += ms else removed += ms
        }
        return TimeChange(added, removed, unknown)
    }

    private fun file(vaultRoot: Path): Path = EvalCatalog.userFolder(vaultRoot).resolve("tiers")

    /** The owner's labels: `suite/case` (a ladder rung's id without `#seed`) to tier. */
    fun read(vaultRoot: Path?): Map<String, String> =
        runCatching { Files.readAllLines(file(vaultRoot ?: return emptyMap())) }.getOrNull().orEmpty().mapNotNull { l -> l.trim().split(' ').takeIf { it.size == 2 && it[1] in listOf(EvalTier.HEADLINE, EvalTier.GUARD) }?.let { CaseRenames.key(it[0]) to it[1] } }.toMap()

    fun write(vaultRoot: Path, labels: Map<String, String>) {
        val f = file(vaultRoot)
        if (labels.isEmpty()) { Files.deleteIfExists(f); return }
        Files.createDirectories(f.parent)
        Files.writeString(f, labels.toSortedMap().entries.joinToString("\n") { "${it.key} ${it.value}" } + "\n")
    }

    fun apply(vaultRoot: Path, changes: List<Change>) = write(vaultRoot, read(vaultRoot) + changes.associate { it.key to it.to })

    /** [suite] with the owner's labels over the shipped ones. */
    fun overlay(suite: EvalSuite, labels: Map<String, String>): EvalSuite =
        if (labels.isEmpty()) suite else suite.copy(cases = suite.cases.map { c -> labels["${suite.name}/${EvalInsight.poolKey(c.id)}"]?.let { c.copy(tier = it) } ?: c })
}
