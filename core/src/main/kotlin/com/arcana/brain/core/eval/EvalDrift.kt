package com.arcana.brain.core.eval

import kotlin.math.abs
import kotlin.math.max

/**
 * Drift: what changed in the results when Arcana (the harness) changed, and what did not. Every saved run keeps the harness it was made under ([EvalRun.harness], and the system prompt
 * in its setup), so the runs of one test (suite, model, reasoning, sampling, context, the same cases) fall into **versions**, one per harness. This reads the saved runs and says, for each
 * change of harness: what changed, which cases got better or worse, whether that is more than the model's own noise, and which runs are now out of date and what a recheck of them must
 * cover. Nothing here asks a model anything: it is the most that can be got out of runs that already exist, so a new run is needed rarely. Pure functions, tested.
 */
object EvalDrift {
    /** The parts of a harness, in the order they are told. `build` alone is the weakest signal: it changes with every commit, also one that did not touch the harness. */
    val PARTS = listOf("tools", "prompts", "limits", "system prompt", "build")

    /** A case's attempts under one harness, all runs of that version added up. */
    class CaseObs(val id: String, val level: String, val passes: Int, val runs: Int, val millis: Long) {
        val rate: Double get() = if (runs == 0) 0.0 else passes.toDouble() / runs
        /** Some attempts passed and some did not: the model's own luck, not a verdict. */
        val flaky: Boolean get() = passes in 1 until runs
        val solid: Boolean get() = runs > 0 && passes == runs
    }

    /** One harness the test was run under: its runs, its cases, and how it did. */
    class Version(val key: String, val parts: Map<String, String>, val known: Boolean, val firstAt: String, val lastAt: String, val runs: List<EvalRun>, val cases: Map<String, CaseObs>) {
        val attempts: Int get() = cases.values.sumOf { it.runs }
        val passes: Int get() = cases.values.sumOf { it.passes }
        /** The mean share of attempts passed, case by case (every case counts the same, however many attempts it had). */
        val caseRate: Double get() = if (cases.isEmpty()) 0.0 else cases.values.map { it.rate }.average()
        /** The 95% range the pass rate probably lies in, from all the attempts. */
        val range: Pair<Double, Double> get() = EvalStats.wilson(passes, attempts)
        /** `tools 1a2b3c · prompts … · system prompt …`, or the words for a run that did not keep its harness. */
        fun label(): String = if (known) PARTS.filter { it in parts }.joinToString(" · ") { "$it ${parts[it]}" } else "harness not recorded" + (parts["system prompt"]?.let { " · system prompt $it" } ?: "")
    }

    enum class Kind { FIXED, BROKEN, UP, DOWN, SAME }
    enum class Verdict(val words: String) {
        IMPROVED("better"), REGRESSED("worse"), MIXED("better and worse"), WITHIN_NOISE("within the noise"), UNCLEAR("moved, not proven"), NOT_COMPARABLE("not comparable")
    }

    /** One case, before and after a change: its attempts, how it moved, and whether the move is more than luck ([decisive]: an exact test on the attempts, p <= 0.10). */
    class CaseChange(val id: String, val level: String, val before: CaseObs, val after: CaseObs, val kind: Kind, val p: Double, val decisive: Boolean)

    /** What the change from one harness to the next did to the cases both ran. */
    class Change(val from: Version, val to: Version, val changed: List<String>, val cases: List<CaseChange>, val verdict: Verdict, val delta: Double, val mcnemarP: Double, val why: String) {
        fun of(vararg kinds: Kind) = cases.filter { it.kind in kinds }
        /** The cases whose move is not proven either way: asking them more often (a top-up) would settle it. */
        val toSettle: List<CaseChange> get() = cases.filter { it.kind != Kind.SAME && !it.decisive }
    }

    enum class State { CURRENT, OUTDATED, NOT_RECORDED }

    /** Whether the newest runs of a test were made under the harness running now. */
    class Status(val state: State, val changed: List<String>)

    /**
     * One test: the same suite (the same cases), model, reasoning, sampling and context, over time and over harnesses. [stale] are the cases whose newest result was not made under the
     * harness running now (a rerun asks only some cases again, so the others keep an older harness: they are listed, not forgotten); [flaky] are the cases with some attempts passed and some not.
     */
    class Series(val suite: String, val model: String, val variant: String, val suiteHash: String, val versions: List<Version>, val changes: List<Change>, val status: Status, val flaky: List<CaseObs>, val stale: List<CaseObs>, val latestRun: EvalRun, val fullMillis: Long) {
        val latest: Version get() = versions.last()
        /** The cheap recheck: the stale cases that did not pass solidly (a fix of the harness is aimed at these). */
        val recheck: List<CaseObs> get() = stale.filter { !it.solid }
        val recheckMillis: Long get() = recheck.sumOf { it.millis }
        /** The whole check: every stale case, so a case that passed before is seen to pass under the new harness too (where a regression would hide). */
        val verifyMillis: Long get() = stale.sumOf { it.millis }
        /** The test has something to look at: a flaky case, or an out-of-date result that failed (the quiet ones are folded on the page). */
        val needsLook: Boolean get() = flaky.isNotEmpty() || (status.state != State.CURRENT && recheck.isNotEmpty())
    }

    /** How much the results move when nothing changed: measured on pairs of runs made under the same harness ([pairs] of them), so a change is judged against it. */
    class Noise(val pairs: Int, val cases: Int, val movedRate: Double, val decisiveRate: Double, val wobble: Double)

    class Report(val now: Map<String, String>, val series: List<Series>, val noise: Noise?, val ignored: List<String>) {
        val outdated: List<Series> get() = series.filter { it.status.state == State.OUTDATED }
        val changes: List<Change> get() = series.flatMap { it.changes }.sortedByDescending { it.to.firstAt }
        /** The numbers of the page's header, worked out once: see [Summary]. */
        val summary: Summary by lazy { summarise(this) }
    }

    /**
     * The page in numbers: how many tests hold, how many do not, what bringing them up to date costs (the cheap recheck and the full verify), how many cases are flaky, and what the
     * changes of the harness did (by verdict). [toSettle] counts the moves that are not proven: asking those cases more often would settle them.
     */
    class Summary(
        val tests: Int, val current: Int, val outdated: Int, val unrecorded: Int,
        val staleCases: Int, val recheckCases: Int, val recheckMillis: Long, val verifyMillis: Long, val fullMillis: Long,
        val flakyCases: Int, val flakyTests: Int,
        val changes: Int, val improved: Int, val regressed: Int, val mixed: Int, val withinNoise: Int, val unclear: Int, val toSettle: Int,
    ) {
        /** The share of tests whose newest results were made under the harness running now. */
        val heldShare: Double get() = if (tests == 0) 1.0 else current.toDouble() / tests
    }

    fun summarise(r: Report): Summary {
        val stale = r.series.filter { it.status.state != State.CURRENT }
        val ch = r.changes
        return Summary(
            r.series.size, r.series.count { it.status.state == State.CURRENT }, r.series.count { it.status.state == State.OUTDATED }, r.series.count { it.status.state == State.NOT_RECORDED },
            stale.sumOf { it.stale.size }, stale.sumOf { it.recheck.size }, stale.sumOf { it.recheckMillis }, stale.sumOf { it.verifyMillis }, stale.sumOf { it.fullMillis },
            r.series.sumOf { it.flaky.size }, r.series.count { it.flaky.isNotEmpty() },
            ch.size, ch.count { it.verdict == Verdict.IMPROVED }, ch.count { it.verdict == Verdict.REGRESSED }, ch.count { it.verdict == Verdict.MIXED }, ch.count { it.verdict == Verdict.WITHIN_NOISE }, ch.count { it.verdict == Verdict.UNCLEAR },
            ch.sumOf { if (it.verdict == Verdict.NOT_COMPARABLE) 0 else it.toSettle.size },
        )
    }

    /** The parts of the harness of [run], by name; the system prompt is kept apart (it is in the setup, not in the harness print). */
    fun partsOf(run: EvalRun): Map<String, String> = buildMap {
        HarnessPrint.parse(run.harness)?.let { put("tools", it.tools); put("prompts", it.prompts); put("limits", it.limits); put("build", it.build) }
        EvalSetup.promptOf(run.setup).takeIf { it.isNotEmpty() }?.let { put("system prompt", it) }
    }

    /** The parts of the harness running now: [print] and the system prompt of the Chat ([systemPrompt]). */
    fun nowParts(print: HarnessPrint, systemPrompt: String): Map<String, String> =
        mapOf("tools" to print.tools, "prompts" to print.prompts, "limits" to print.limits, "system prompt" to EvalSetup.promptPrint(systemPrompt), "build" to print.build)

    /** The parts that differ between two harnesses. The build counts only when no other part differs; a part one side does not know cannot be called changed. */
    fun changedParts(a: Map<String, String>, b: Map<String, String>): List<String> {
        val strong = PARTS.filter { it != "build" && a[it] != null && b[it] != null && a[it] != b[it] }
        if (strong.isNotEmpty()) return strong
        return if (a["build"] != null && b["build"] != null && a["build"] != b["build"]) listOf("build") else emptyList()
    }

    /** How the setup of a run reads without the system prompt (that is a part of the harness): what makes two runs the same test. */
    private fun variantOf(setup: String): String = EvalSetup.parts(setup).filterKeys { it in setOf("reasoning", "sampling", "context") }.entries.joinToString(" · ") { "${it.key} ${it.value}" }

    private fun keyOf(parts: Map<String, String>, known: Boolean): String = (if (known) "known" else "legacy") + "|" + PARTS.joinToString("|") { parts[it].orEmpty() }

    /** The exact two-sided Fisher test of passes of [n1] before against passes of [n2] after: how likely a move this large is by luck alone. */
    fun fisher(p1: Int, n1: Int, p2: Int, n2: Int): Double {
        val total = p1 + p2; val n = n1 + n2
        if (n1 == 0 || n2 == 0) return 1.0
        fun logC(a: Int, b: Int): Double { var s = 0.0; for (i in 1..b) s += Math.log((a - b + i).toDouble()) - Math.log(i.toDouble()); return s }
        fun prob(x: Int) = Math.exp(logC(n1, x) + logC(n2, total - x) - logC(n, total))
        val observed = prob(p1)
        var p = 0.0
        for (x in max(0, total - n2)..minOf(n1, total)) { val q = prob(x); if (q <= observed + 1e-12) p += q }
        return p.coerceAtMost(1.0)
    }

    private fun obsOf(results: List<CaseResult>, id: String): CaseObs? = results.filter { it.id == id }.let { rs ->
        if (rs.isEmpty()) null else CaseObs(id, rs.first().level, rs.sumOf { it.passes }, rs.sumOf { it.runs }, rs.sumOf { it.costMillis })
    }

    /** The cases of a run that were asked in it: not skipped, not unrunnable, not search (a search gives the same answer under any harness), and not carried over from the run it is a rerun of. */
    private fun asked(run: EvalRun, byAt: Map<String, EvalRun>): List<CaseResult> {
        val carried = when {
            run.rerunOf.isEmpty() -> emptySet()
            run.carried.isNotEmpty() -> run.carried.toSet()
            else -> byAt[run.rerunOf]?.results?.filter { it.passed }?.map { it.id }?.toSet().orEmpty()   // a rerun saved before the carried cases were written down
        }
        return run.results.filter { !it.skipped && !it.error && it.level != EvalLevel.RETRIEVAL && it.id !in carried && it.runs > 0 }
    }

    private fun addUp(runs: List<EvalRun>, byAt: Map<String, EvalRun>): Map<String, CaseObs> {
        val all = runs.flatMap { asked(it, byAt) }
        return all.map { it.id }.distinct().mapNotNull { id -> obsOf(all, id) }.associateBy { it.id }
    }

    private fun compare(from: Version, to: Version, noise: Noise?): Change {
        val common = from.cases.keys.intersect(to.cases.keys).sorted()
        val changed = changedParts(from.parts, to.parts)
        val cases = common.map { id ->
            val a = from.cases.getValue(id); val b = to.cases.getValue(id)
            val p = fisher(a.passes, a.runs, b.passes, b.runs)
            val kind = when {
                abs(a.rate - b.rate) < 1e-9 -> Kind.SAME
                a.rate < 0.5 && b.rate >= 0.5 -> Kind.FIXED
                b.rate < 0.5 && a.rate >= 0.5 -> Kind.BROKEN
                b.rate > a.rate -> Kind.UP
                else -> Kind.DOWN
            }
            CaseChange(id, b.level, a, b, kind, p, kind != Kind.SAME && p <= 0.10)
        }
        val better = cases.count { it.kind == Kind.FIXED }; val worse = cases.count { it.kind == Kind.BROKEN }
        val p = EvalStats.mcnemar(better, worse)
        val decUp = cases.count { it.decisive && (it.kind == Kind.FIXED || it.kind == Kind.UP) }
        val decDown = cases.count { it.decisive && (it.kind == Kind.BROKEN || it.kind == Kind.DOWN) }
        val moved = cases.count { it.kind != Kind.SAME }
        val delta = if (cases.isEmpty()) 0.0 else cases.map { it.after.rate - it.before.rate }.average()
        val expectedDecisive = (noise?.decisiveRate ?: 0.0) * common.size
        val expectedMoved = (noise?.movedRate ?: 0.0) * common.size
        val need = if (noise == null) 2.0 else max(1.0, expectedDecisive + 1)
        val (verdict, why) = when {
            common.size < 3 -> Verdict.NOT_COMPARABLE to "only ${common.size} case${if (common.size == 1) "" else "s"} in common"
            decUp > 0 && decDown > 0 -> Verdict.MIXED to "$decUp case${if (decUp == 1) "" else "s"} clearly better, $decDown clearly worse"
            decUp >= need || (better > worse && p <= 0.10) -> Verdict.IMPROVED to "$decUp clear gain${if (decUp == 1) "" else "s"}" + (if (noise != null) " against about ${"%.1f".format(java.util.Locale.ROOT, expectedDecisive)} expected from noise" else " (no noise measured yet: 2 are needed)")
            decDown >= need || (worse > better && p <= 0.10) -> Verdict.REGRESSED to "$decDown clear loss${if (decDown == 1) "" else "es"}" + (if (noise != null) " against about ${"%.1f".format(java.util.Locale.ROOT, expectedDecisive)} expected from noise" else " (no noise measured yet: 2 are needed)")
            moved == 0 || (noise != null && moved <= max(1.0, expectedMoved)) -> Verdict.WITHIN_NOISE to (if (moved == 0) "no case moved" else "$moved moved, about ${"%.1f".format(java.util.Locale.ROOT, expectedMoved)} are expected from noise alone")
            else -> Verdict.UNCLEAR to "$moved case${if (moved == 1) "" else "s"} moved but none is proven: more attempts on them would settle it"
        }
        return Change(from, to, changed, cases, verdict, delta, p, why)
    }

    /** The noise: pairs of runs of one version (made under the same harness), ignoring reruns (they were picked because they failed, so they move up by themselves). */
    private fun noiseOf(groups: List<List<EvalRun>>, byAt: Map<String, EvalRun>): Noise? {
        var pairs = 0; var cases = 0; var moved = 0; var decisive = 0; var wobble = 0.0
        for (runs in groups) {
            val own = runs.filter { it.rerunOf.isEmpty() }.sortedBy { it.at }
            for ((a, b) in own.zipWithNext()) {
                val ra = a.results.associateBy { it.id }; val rb = b.results.associateBy { it.id }
                val common = ra.keys.intersect(rb.keys).filter { id -> ra.getValue(id).let { !it.skipped && !it.error && it.level != EvalLevel.RETRIEVAL && it.runs > 0 } && rb.getValue(id).let { !it.skipped && !it.error && it.runs > 0 } }
                if (common.isEmpty()) continue
                pairs++
                for (id in common) {
                    val x = ra.getValue(id); val y = rb.getValue(id)
                    cases++
                    val d = abs(x.passes.toDouble() / x.runs - y.passes.toDouble() / y.runs)
                    wobble += d
                    if (d > 1e-9) { moved++; if (fisher(x.passes, x.runs, y.passes, y.runs) <= 0.10) decisive++ }
                }
            }
        }
        return if (cases == 0) null else Noise(pairs, cases, moved.toDouble() / cases, decisive.toDouble() / cases, wobble / cases)
    }

    /**
     * The drift report over [runs] (every saved run). [now] is the harness running now ([nowParts]); [suiteSizes] is not needed here. A run made under two harnesses (continued after a
     * change, [HarnessPrint.MIXED]) is left out and counted in [Report.ignored] with the others that cannot be used (search-only runs, runs without a model setup).
     */
    fun analyse(runs: List<EvalRun>, now: Map<String, String>): Report {
        val ignored = ArrayList<String>()
        val byAt = runs.associateBy { it.at }
        val usable = runs.filter { r ->
            when {
                r.model == EvalStats.SEARCH_ONLY || r.model == "none" -> false
                r.harness == HarnessPrint.MIXED -> { ignored += "${r.suite} · ${r.baseModel.ifEmpty { r.model }} · ${r.at}: continued after Arcana changed, so asked under two harnesses"; false }
                r.setup.isBlank() -> { ignored += "${r.suite} · ${r.baseModel.ifEmpty { r.model }} · ${r.at}: saved without its setup"; false }
                else -> true
            }
        }
        val allVersionGroups = ArrayList<List<EvalRun>>()
        val series = usable.groupBy { listOf(it.suite, it.baseModel.ifEmpty { it.model }, variantOf(it.setup), it.suiteHash) }.map { (k, rs) ->
            val sorted = rs.sortedBy { it.at }
            val byKey = LinkedHashMap<String, MutableList<EvalRun>>()
            sorted.forEach { r -> val parts = partsOf(r); byKey.getOrPut(keyOf(parts, HarnessPrint.parse(r.harness) != null)) { ArrayList() } += r }
            allVersionGroups += byKey.values.map { it.toList() }
            Triple(k, sorted, byKey)
        }
        val noise = noiseOf(allVersionGroups, byAt)
        val out = series.map { (k, sorted, byKey) ->
            val versions = byKey.values.map { vr ->
                val parts = partsOf(vr.first()); val known = HarnessPrint.parse(vr.first().harness) != null
                Version(keyOf(parts, known), parts, known, vr.first().at, vr.last().at, vr, addUp(vr, byAt))
            }.filter { it.cases.isNotEmpty() }.sortedBy { it.firstAt }
            val changes = versions.zipWithNext().map { (a, b) -> compare(a, b, noise) }
            if (versions.isEmpty()) return@map null
            // the newest harness each case was seen under: a case checked only before the change is stale now
            val newest = HashMap<String, Version>()
            versions.forEach { v -> v.cases.keys.forEach { id -> newest[id] = v } }
            val latest = versions.last()
            val stale = ArrayList<CaseObs>(); val changed = LinkedHashSet<String>(); var unrecorded = false
            newest.forEach { (id, v) ->
                val diff = changedParts(v.parts, now).let { c -> if (v.known) c else c.filter { it == "system prompt" } }
                if (diff.isNotEmpty()) { stale += v.cases.getValue(id); changed += diff } else if (!v.known) { stale += v.cases.getValue(id); unrecorded = true }
            }
            val status = when {
                stale.isEmpty() -> Status(State.CURRENT, emptyList())
                changed.isNotEmpty() -> Status(State.OUTDATED, PARTS.filter { it in changed })
                else -> Status(State.NOT_RECORDED, emptyList())
            }
            val flaky = latest.cases.values.filter { it.flaky }.sortedBy { it.id }
            Series(k[0] as String, k[1] as String, k[2] as String, k[3] as String, versions, changes, status, flaky, stale.sortedBy { it.id }, sorted.last(), sorted.last().millis)
        }.filterNotNull().sortedWith(compareBy({ it.status.state.ordinal.let { o -> if (o == State.OUTDATED.ordinal) 0 else 1 } }, { it.suite }, { it.model }))
        return Report(now, out, noise, ignored)
    }
}
