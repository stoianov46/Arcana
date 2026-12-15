package com.arcana.brain.core.eval

import java.util.Locale

/**
 * The custom comparison (proposal 0012): the models and the aspects (suites) the user picked, side by side, and a verdict worked out from the saved runs by rules (no model involved).
 * A cell is the latest run of one suite by one model variant (`qwen3:8b · high`, see [EvalStats.byVariant]). Pure functions, so they are tested.
 */
object CustomCompare {
    /** A win needs this lead in pass rate (and at least one whole case); less is "about equal". */
    const val MARGIN = 0.05

    /** A speed or time wins with this relative gap (10 %); less is the same speed. */
    const val SPEED_MARGIN = 0.10

    /** Why a cell is not compared. */
    enum class Skip { None, NoRun, OtherCases }

    /** One model on one aspect. [rate] is passed of ran; [skip] says why a cell has no standing ([NoRun]: never run; [OtherCases]: run with different cases than the newest run of this suite). */
    class Cell(val model: String, val aspect: String, val passed: Int, val ran: Int, val total: Int, val at: String, val skip: Skip = Skip.None, val repeats: Int = 1) {
        val rate: Double get() = if (ran == 0) 0.0 else passed.toDouble() / ran
        val partial: Boolean get() = total > 0 && ran < total
        val counts: Boolean get() = skip == Skip.None && ran > 0
    }

    /** How one aspect came out: who leads and by how much, or why nobody does. */
    class Result(val aspect: String, val leaders: List<String>, val runnerUp: String?, val lead: Double, val equal: Boolean, val compared: Int,
        /** With no clear leader: the models level with the best (within the margin); the screen marks them ≈ so the top of a close race is still visible. */ val level: List<String> = emptyList())

    class Table(val models: List<String>, val aspects: List<String>, val cells: Map<Pair<String, String>, Cell>, val results: Map<String, Result>, val speed: Map<String, Double>, val perCaseMillis: Map<String, Long>,
        /** All the ticked aspects together, over the aspects every model has a standing on (online suites left out like in the totals); null when no aspect is shared. */ val overall: Map<String, Cell> = emptyMap(), val overallResult: Result? = null,
        /** The models clearly fastest in tokens per second and quickest per case (a clear gap is at least [SPEED_MARGIN]); empty when close or unknown. */ val fastest: List<String> = emptyList(), val quickest: List<String> = emptyList()) {
        fun cell(model: String, aspect: String): Cell? = cells[model to aspect]
    }

    /** What an aspect is called for a person: the suite names say how, not what. */
    fun aspectLabel(suite: String): String = when (suite) {
        "tools-core" -> "tool use"
        "basic" -> "basics"
        "mcp-open" -> "outside tools (MCP, online)"
        "safety" -> "safety"
        "conversation" -> "conversation"
        "long-context" -> "long context"
        "empty-replies" -> "silent replies"
        "coding" -> "coding (hidden tests)"
        "coding-hard" -> "coding-hard (hidden tests)"
        "skills" -> "skills (required steps)"
        "skills-hard" -> "skills-hard (judgment, no script)"
        "long-horizon" -> "long-horizon (many steps, replays of real failures)"
        "abilities" -> "abilities (approval, error recovery, exact edits, coding, a chain of notes)"
        "abilities-2" -> "abilities-2 (the same abilities, more demanding)"
        "answers" -> "answers (judged)"
        "retrieval" -> "search quality"
        else -> suite
    }

    /**
     * The table for [models] (variants, as [EvalStats.byVariant] names them) over [aspects] (suites), from [runs] already turned into variants.
     * Per aspect the newest run of the picked models sets which cases count: a model whose latest run used other cases is shown, but not compared with them.
     */
    fun build(runs: List<EvalRun>, models: List<String>, aspects: List<String>, suiteSizes: Map<String, Int> = emptyMap()): Table {
        val latest = EvalStats.latest(runs)
        val cells = LinkedHashMap<Pair<String, String>, Cell>()
        val results = LinkedHashMap<String, Result>()
        for (a in aspects) {
            val mine = models.mapNotNull { m -> latest[a to m] }
            val reference = mine.maxByOrNull { it.at }?.suiteHash.orEmpty()
            for (m in models) {
                val r = latest[a to m]
                cells[m to a] = if (r == null) Cell(m, a, 0, 0, suiteSizes[a] ?: 0, "", Skip.NoRun)
                else {
                    val used = r.results.filter { !it.skipped && !it.error }
                    val other = reference.isNotEmpty() && r.suiteHash.isNotEmpty() && r.suiteHash != reference
                    Cell(m, a, used.count { it.passed }, used.size, suiteSizes[a] ?: r.results.size, r.at, if (other) Skip.OtherCases else Skip.None, used.maxOfOrNull { it.runs } ?: 1)
                }
            }
            results[a] = decide(a, models.mapNotNull { cells[it to a] }.filter { it.counts })
        }
        val speed = models.associateWith { m -> EvalStats.summary(runs.filter { it.model == m && it.suite in aspects }, m).tokensPerSecond }
        val perCase = models.associateWith { m -> EvalStats.summary(runs.filter { it.model == m && it.suite in aspects }, m).perCaseMillis }
        // all aspects together: only the aspects where every ticked model has a standing, so nobody is judged on fewer or other cases
        val shared = aspects.filter { a -> a !in EvalStats.ONLINE_SUITES && models.all { m -> cells[m to a]?.counts == true } }
        val overall = if (shared.isEmpty() || models.size < 1) emptyMap() else models.associateWith { m ->
            val cs = shared.map { cells.getValue(m to it) }
            Cell(m, "overall", cs.sumOf { it.passed }, cs.sumOf { it.ran }, cs.sumOf { it.total }, cs.maxOf { it.at })
        }
        val overallResult = if (overall.isEmpty()) null else decide("overall", overall.values.toList())
        val fastest = clearBest(speed.filterValues { it >= 0.5 }, higher = true)
        val quickest = clearBest(perCase.mapValues { it.value.toDouble() }.filterValues { it > 0 }, higher = false)
        return Table(models, aspects, cells, results, speed, perCase, overall, overallResult, fastest, quickest)
    }

    /** The models whose value beats every other by [SPEED_MARGIN] (ties at the top share it); empty with fewer than two values or no clear gap. */
    private fun clearBest(values: Map<String, Double>, higher: Boolean): List<String> {
        if (values.size < 2) return emptyList()
        val best = if (higher) values.values.max() else values.values.min()
        val top = values.filterValues { it == best }.keys
        val rest = values.filterKeys { it !in top }.values
        if (rest.isEmpty()) return emptyList()
        val next = if (higher) rest.max() else rest.min()
        val gap = if (higher) (best - next) / best else (next - best) / next
        return if (gap >= SPEED_MARGIN) top.toList() else emptyList()
    }

    /** The shared aspects the overall figure is made of, to say in words what it covers. */
    fun overallAspects(t: Table): List<String> = t.aspects.filter { a -> a !in EvalStats.ONLINE_SUITES && t.models.all { m -> t.cell(m, a)?.counts == true } }

    private fun decide(aspect: String, counted: List<Cell>): Result {
        if (counted.size < 2) return Result(aspect, counted.map { it.model }, null, 0.0, false, counted.size)
        val sorted = counted.sortedByDescending { it.rate }
        val top = sorted.first()
        // the next one down in rate: the first that is not tied with the top (all tied: nobody leads)
        val next = sorted.firstOrNull { it.rate < top.rate } ?: return Result(aspect, emptyList(), sorted[1].model, 0.0, true, counted.size, counted.map { it.model })
        val lead = top.rate - next.rate
        // the lead must clear the margin and be at least one case of the smaller sample, or it is noise
        val oneCase = 1.0 / counted.minOf { it.ran }.coerceAtLeast(1)
        val clear = lead >= MARGIN && lead >= oneCase - 1e-9
        val tied = counted.filter { it.rate == top.rate }.map { it.model }
        return if (clear) Result(aspect, tied, next.model, lead, false, counted.size) else Result(aspect, emptyList(), next.model, lead, true, counted.size, counted.filter { top.rate - it.rate < MARGIN - 1e-9 || it.rate == top.rate }.map { it.model })
    }

    private fun pct(r: Double) = "${Math.round(r * 100)}%"

    /** One sentence per aspect, then one line per model that leads somewhere. Only what was measured is said; a missing run is named. */
    fun verdict(t: Table, label: (String) -> String = { it }): List<String> {
        val out = ArrayList<String>()
        for (a in t.aspects) {
            val r = t.results.getValue(a); val name = aspectLabel(a)
            val missing = t.models.filter { t.cell(it, a)?.skip == Skip.NoRun }
            val other = t.models.filter { t.cell(it, a)?.skip == Skip.OtherCases }
            val tail = (if (missing.isNotEmpty()) " No run: ${missing.joinToString { label(it) }}." else "") + (if (other.isNotEmpty()) " Other cases, not compared: ${other.joinToString { label(it) }}." else "")
            out += when {
                r.compared == 0 -> "$name: no model has a run to compare.$tail"
                r.compared == 1 -> "$name: only ${label(r.leaders.first())} has a run (${pct(t.cell(r.leaders.first(), a)!!.rate)}).$tail"
                r.equal -> "$name: about equal (${t.models.mapNotNull { m -> t.cell(m, a)?.takeIf { it.counts }?.let { "${label(m)} ${pct(it.rate)}" } }.joinToString(", ")}); the gap is within ${Math.round(MARGIN * 100)} points or one case.$tail"
                else -> "$name: ${r.leaders.joinToString(" and ") { label(it) }} ${if (r.leaders.size > 1) "lead" else "leads"} with ${pct(t.cell(r.leaders.first(), a)!!.rate)}, ${Math.round(r.lead * 100)} points ahead of ${label(r.runnerUp!!)}.$tail"
            }
        }
        t.overallResult?.let { r ->
            val shared = overallAspects(t)
            val from = "over ${shared.joinToString(", ") { aspectLabel(it) }}"
            val cells = t.overall
            out += when {
                r.compared < 2 -> "Overall ($from): ${cells.values.joinToString { "${label(it.model)} ${pct(it.rate)}" }}."
                r.equal -> "Overall ($from): about equal (${cells.values.joinToString(", ") { "${label(it.model)} ${pct(it.rate)}" }})."
                else -> "Overall ($from): ${r.leaders.joinToString(" and ") { label(it) }} ${if (r.leaders.size > 1) "lead" else "leads"} with ${pct(cells.getValue(r.leaders.first()).rate)}, ${Math.round(r.lead * 100)} points ahead of ${label(r.runnerUp!!)}."
            }
        }
        if (t.fastest.isNotEmpty()) out += "Speed: ${t.fastest.joinToString(" and ") { label(it) }} writes fastest (${t.fastest.joinToString(", ") { "%.0f".format(Locale.ROOT, t.speed.getValue(it)) }} tok/s)."
        if (t.quickest.isNotEmpty()) out += "Time: ${t.quickest.joinToString(" and ") { label(it) }} answers quickest per case (${t.quickest.joinToString(", ") { "%.0f".format(Locale.ROOT, t.perCaseMillis.getValue(it) / 1000.0) }}s), thinking time included."
        val leads = t.models.associateWith { m -> t.aspects.filter { m in t.results.getValue(it).leaders && !t.results.getValue(it).equal && t.results.getValue(it).compared > 1 } }
        val summary = t.models.filter { leads.getValue(it).isNotEmpty() }.joinToString("; ") { m -> "${label(m)} is best at ${leads.getValue(m).joinToString(", ") { aspectLabel(it) }}" }
        if (summary.isNotEmpty()) out += "In short: $summary."
        val nowhere = t.models.filter { leads.getValue(it).isEmpty() }
        if (summary.isNotEmpty() && nowhere.isNotEmpty() && t.aspects.size > 1) out += "No clear lead: ${nowhere.joinToString { label(it) }}."
        return out
    }

    /**
     * The comparison as Markdown, written to be pasted into a chat and discussed: what it is and how to read it, the table (pass rate with passed/ran, overall, speed, time per case),
     * the verdict, and the limits of the data, so a model that never saw Arcana can still answer well.
     */
    fun markdown(t: Table, label: (String) -> String = { it }): String = buildString {
        appendLine("# Local LLM comparison (Arcana evals)")
        appendLine()
        appendLine("${t.models.size} model variants compared on ${t.aspects.size} aspects. Each row is one model with its reasoning level (and sampling, when it was changed); each cell is the pass rate of that model's latest saved run of the aspect's test suite, with passed/ran cases. Tests are checked by rules (and a judge for answers), not by opinion.")
        appendLine()
        appendLine("## Pass rate by aspect")
        appendLine()
        val overall = t.overall.isNotEmpty()
        appendLine("| ${listOf("model").plus(t.aspects.map { aspectLabel(it) }).plus(if (overall) listOf("overall") else emptyList()).plus(listOf("tok/s", "s per case")).joinToString(" | ")} |")
        appendLine("|${"---|".repeat(t.aspects.size + 3 + (if (overall) 1 else 0))}")
        for (m in t.models) {
            val cells = t.aspects.joinToString(" | ") { a -> t.cell(m, a)?.let { c -> if (c.skip == Skip.NoRun) "no run" else if (c.skip == Skip.OtherCases) "other cases" else "${pct(c.rate)} (${c.passed}/${c.ran})" } ?: "no run" }
            val all = if (overall) " | " + (t.overall[m]?.let { "${pct(it.rate)} (${it.passed}/${it.ran})" } ?: "-") else ""
            val tps = t.speed[m]?.takeIf { it >= 0.5 }?.let { "%.0f".format(Locale.ROOT, it) } ?: "-"
            val per = t.perCaseMillis[m]?.takeIf { it > 0 }?.let { "%.0f".format(Locale.ROOT, it / 1000.0) } ?: "-"
            appendLine("| ${label(m)} | $cells$all | $tps | $per |")
        }
        appendLine()
        appendLine("## Verdict (worked out by rules)")
        appendLine()
        verdict(t, label).forEach { appendLine("- $it") }
        appendLine()
        appendLine("## How to read this")
        appendLine()
        appendLine("- A model leads only with a gap of at least ${Math.round(MARGIN * 100)} points and at least one whole case; a smaller gap is \"about equal\" (noise, not a win).")
        appendLine("- \"no run\" = never run on that aspect; \"other cases\" = its latest run used an older version of the suite, so it is not compared.")
        if (overall) appendLine("- overall = all the aspects every listed model has a run on, together (online suites left out).")
        appendLine("- tok/s = writing speed; s per case = time to answer one case, thinking included. Reasoning levels (off, low, medium, high, default) are part of a model's identity: the same model at two levels is two rows.")
        appendLine("- Small suites mean one case is several points: treat close results as ties.")
        appendLine()
        appendLine("Question for you: ")
    }

    /**
     * What the table cannot say, for a chat that discusses it: how each row was set up (reasoning, sampling, context, prompt, judge) and which cases it failed, with the reason in a line.
     * Only the latest run of each picked aspect, only counted cells; at most [perCell] failures a cell, so the text stays short enough for a small context.
     */
    fun details(runs: List<EvalRun>, t: Table, label: (String) -> String = { it }, perCell: Int = 6): String = buildString {
        val latest = EvalStats.latest(runs)
        appendLine("## Setup of each row (latest run per aspect)")
        appendLine()
        for (m in t.models) {
            val setups = t.aspects.mapNotNull { a -> latest[a to m]?.let { r -> (r.setup.ifBlank { "no setup saved" } + (if (r.think.isNotBlank()) " · sent: ${EvalSetup.thinkShown(r.think)}" else " · sent: not recorded") + (if (r.applied.isNotBlank()) " · ${r.applied}" else "")) to r.judge } }.distinct()
            appendLine("- ${label(m)}: " + (if (setups.isEmpty()) "no runs" else setups.joinToString("; ") { (s, j) -> s + (if (j.isNotBlank()) " · judge: $j" else "") }))
        }
        appendLine()
        appendLine("## Failed cases (what each model got wrong)")
        appendLine()
        var any = false
        for (m in t.models) for (a in t.aspects) {
            val c = t.cell(m, a) ?: continue
            if (!c.counts) continue
            val failed = latest[a to m]?.results?.filter { !it.passed && !it.skipped && !it.error }.orEmpty()
            if (failed.isEmpty()) continue
            any = true
            appendLine("- ${label(m)} · ${aspectLabel(a)} (${failed.size} failed of ${c.ran}):")
            failed.take(perCell).forEach { r -> appendLine("  - `${r.id}`: ${r.detail.replace('\n', ' ').trim().take(160)}") }
            if (failed.size > perCell) appendLine("  - … and ${failed.size - perCell} more")
        }
        if (!any) appendLine("- No failures among the counted cases.")
    }
}
