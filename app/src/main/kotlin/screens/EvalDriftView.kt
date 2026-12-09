package com.arcana.brain.app.screens

import com.arcana.brain.core.eval.EvalDrift
import com.arcana.brain.core.eval.EvalSetup
import com.arcana.brain.core.eval.EvalStats
import com.arcana.brain.core.eval.EvalDrift.Kind
import com.arcana.brain.core.eval.EvalDrift.State
import com.arcana.brain.core.eval.EvalDrift.Verdict
import com.idea.ink.theme.*
import com.idea.ink.ui.*
import com.jakewharton.mosaic.ui.Color

/** `1m 20s`, `45s`, `1h 05m`: a time to spend, short. */
internal fun spend(millis: Long): String { val s = millis / 1000; return when { s >= 3600 -> "${s / 3600}h ${"%02d".format(s / 60 % 60)}m"; s >= 60 -> "${s / 60}m ${"%02d".format(s % 60)}s"; else -> "${s}s" } }

/** `qwen3.5:9b · high`, with the sampling when it was chosen: the model and how it was set up, as the other pages name a variant. */
internal fun driftName(s: EvalDrift.Series): String {
    val reasoning = EvalSetup.reasoning(s.variant).ifBlank { "default" }
    val sampling = EvalSetup.samplingTag(s.variant)
    return "${s.model} · $reasoning" + (sampling?.let { " · $it" } ?: "")
}

private fun verdictColor(v: Verdict): Color = when (v) { Verdict.IMPROVED -> Palette.Green; Verdict.REGRESSED -> Palette.Red; Verdict.MIXED -> Palette.Orange; Verdict.UNCLEAR -> Palette.Blue; else -> Palette.Dim }
private fun verdictMark(v: Verdict) = when (v) { Verdict.IMPROVED -> "▲"; Verdict.REGRESSED -> "▼"; Verdict.MIXED -> "◆"; Verdict.UNCLEAR -> "?"; Verdict.WITHIN_NOISE -> "="; Verdict.NOT_COMPARABLE -> "–" }
private fun points(d: Double): String { val n = Math.round(d * 100); return "${if (n >= 0) "+" else "−"}${Math.abs(n)} point${if (Math.abs(n) == 1L) "" else "s"}" }
private fun pct(rate: Double) = "${Math.round(rate * 100)}%".padStart(4)
private fun day(at: String) = at.take(10)

/** The ids of a list of cases cut to [max] names with the rest counted. */
private fun names(ids: List<String>, max: Int = 8): String = if (ids.size <= max) ids.joinToString(", ") else ids.take(max).joinToString(", ") + " … +${ids.size - max}"

/**
 * The Drift page: whether each saved result still holds for the harness running now, what each change of the harness did to the cases (judged against the noise measured on repeated runs),
 * the flaky cases, and the cheapest set of reruns that would bring everything up to date. [report] is [EvalDrift.analyse].
 */
internal fun driftLines(report: EvalDrift.Report, width: Int): List<List<Run>> {
    val w = (width - 6).coerceAtLeast(40)
    val out = ArrayList<List<Run>>()
    fun title(t: String) { if (out.isNotEmpty()) out += blank(); out += heading(t) }
    fun para(t: String, color: Color = Palette.Muted, indent: String = "  ") = wrapText(t, w).forEach { out += listOf(run(indent + it, color)) }
    if (report.series.isEmpty()) {
        out += heading("Drift: did the results change because Arcana changed?")
        out += blank()
        para("There is nothing to compare yet: no saved run of a model on a suite with tool or answer cases (search-only runs do not depend on the harness).", Palette.Text)
        para("Run a suite (n). Every run keeps the harness it was made under, so after you change Arcana (a tool description, a prompt, a limit) and run again, this page says what the change did.")
        if (report.ignored.isNotEmpty()) { title("Left out"); report.ignored.take(8).forEach { para(it, Palette.Dim, "  · ") } }
        return out
    }
    out += heading("Drift: did the results change because Arcana changed?")
    para("Every run keeps the harness it was made under: the tools offered, the prompt texts, the limits and the build. Runs of the same test (suite, model, reasoning, sampling, context) are put side by side across harnesses, and what moved is judged against how much the results move by luck alone. Nothing here asks a model anything: it is what the runs you already have can tell.")
    out += blank()
    out += listOf(run("  Harness now  ", Palette.Dim), run(EvalDrift.PARTS.filter { it in report.now }.joinToString(" · ") { "$it ${report.now[it]}" }, Palette.Text))
    val n = report.noise
    if (n == null) para("Noise: not measured yet. It is measured on two runs of the same test under the same harness (a top-up, or a run you repeat); until then a change needs 2 clear gains or losses to count.", Palette.Orange, "  ")
    else para("Noise: measured on ${n.pairs} pair${if (n.pairs == 1) "" else "s"} of runs under the same harness (${n.cases} cases): ${Math.round(n.movedRate * 100)}% of the cases moved and ${Math.round(n.decisiveRate * 100)}% moved clearly with nothing changed. A change is judged against that.", Palette.Muted, "  ")

    // 1. every series: does it hold today?
    title("Do the saved results hold for the harness now?")
    val count = { st: State -> report.series.count { it.status.state == st } }
    out += listOf(run("  ${report.series.size} test${if (report.series.size == 1) "" else "s"}  ·  ", Palette.Muted), run("${count(State.CURRENT)} current", Palette.Green), run("  ·  ", Palette.Muted),
        run("${count(State.OUTDATED)} outdated", if (count(State.OUTDATED) > 0) Palette.Orange else Palette.Muted), run("  ·  ", Palette.Muted), run("${count(State.NOT_RECORDED)} not recorded", if (count(State.NOT_RECORDED) > 0) Palette.Blue else Palette.Muted))
    val nameW = report.series.maxOf { driftName(it).length }.coerceIn(18, (w - 52).coerceAtLeast(18))
    out += listOf(run("  ${"suite".padEnd(14)} ${"model · reasoning".padEnd(nameW)}  ${"last run".padEnd(7)} ${"pass rate".padEnd(13)} status", Palette.Dim))
    report.series.forEach { s ->
        val v = s.latest
        val total = s.versions.flatMap { it.cases.keys }.distinct().size
        val (mark, color, word) = when (s.status.state) {
            State.CURRENT -> Triple("✓", Palette.Green, "current")
            State.OUTDATED -> Triple("⟳", Palette.Orange, "outdated · ${s.stale.size} of $total cases")
            State.NOT_RECORDED -> Triple("?", Palette.Blue, "not recorded · ${s.stale.size} of $total cases")
        }
        out += listOf(run("  ${s.suite.take(14).padEnd(14)} ${driftName(s).take(nameW).padEnd(nameW)}  ${day(s.latestRun.at).substring(5).padEnd(7)} ", Palette.Text)) + rateBar(v.caseRate, 8) +
            listOf(run(" ${pct(v.caseRate)}  ", passColor(v.caseRate)), run("$mark $word", color))
        if (s.status.state != State.CURRENT) {
            val cheap = s.recheck.size
            out += listOf(run("      ${if (s.status.changed.isEmpty()) "harness unknown" else "since: " + s.status.changed.joinToString(", ")}", Palette.Dim),
                run("  ·  ${if (cheap == 0) "nothing failed or flaky" else "check again: $cheap case${if (cheap == 1) "" else "s"} ≈ ${spend(s.recheckMillis)}"}", if (cheap == 0) Palette.Dim else Palette.Muted))
        }
    }
    para("✓ every case was last seen under today's harness · ⟳ some cases were last seen under an older one (a rerun asks only some cases, the rest keep their old result) · ? the run did not record its harness, so nothing can be said until it is checked once.", Palette.Dim)

    // 2. what each change did
    title("What each change of the harness did")
    val changes = report.changes
    if (changes.isEmpty()) {
        para("No test has run under two different harnesses yet, so nothing can be compared. Change Arcana, check the outdated results above (f), and the change is explained here: which cases got better, which got worse, and whether that is more than luck.", Palette.Muted)
    }
    changes.take(10).forEach { c ->
        val s = report.series.first { s -> s.changes.any { it === c } }
        out += listOf(run("  ${verdictMark(c.verdict)} ", verdictColor(c.verdict)), run(driftName(s), Palette.Text), run("  ${s.suite}", Palette.Muted), run("   ${shortTime(c.from.firstAt)} → ${shortTime(c.to.firstAt)}", Palette.Dim))
        out += listOf(run("      changed    ", Palette.Dim), run(if (c.changed.isEmpty()) "nothing the harness print shows" else c.changed.joinToString(", "), Palette.Text),
            run("   ·  pass rate ${pct(c.from.caseRate).trim()} → ${pct(c.to.caseRate).trim()} (${points(c.delta)} over ${c.cases.size} cases)", Palette.Muted))
        out += listOf(run("      verdict    ", Palette.Dim), run(c.verdict.words, verdictColor(c.verdict)), run(" · ${c.why}", Palette.Muted))
        fun line(label: String, cs: List<EvalDrift.CaseChange>, color: Color) { if (cs.isNotEmpty()) wrapText(cs.joinToString(", ") { "${it.id} ${it.before.passes}/${it.before.runs}→${it.after.passes}/${it.after.runs}" }, w - 18).forEachIndexed { i, l -> out += listOf(run("      ${(if (i == 0) label else "").padEnd(11)}", Palette.Dim), run(l, color)) } }
        line("fixed", c.of(Kind.FIXED), Palette.Green); line("broken", c.of(Kind.BROKEN), Palette.Red)
        line("better", c.of(Kind.UP), Palette.Green); line("worse", c.of(Kind.DOWN), Palette.Red)
        val settle = c.toSettle
        if (settle.isNotEmpty() && c.verdict != Verdict.NOT_COMPARABLE) wrapText("not proven (${names(settle.map { it.id }, 6)}): ask these more often to settle it: arcana --eval-topup ${s.suite} --repeat 5", w - 18).forEachIndexed { i, l -> out += listOf(run("      ${(if (i == 0) "to settle" else "").padEnd(11)}", Palette.Dim), run(l, Palette.Blue)) }
        out += blank()
    }
    if (changes.size > 10) para("${changes.size - 10} older changes are not shown.", Palette.Dim)

    // 3. flaky
    val flaky = report.series.filter { it.flaky.isNotEmpty() }
    if (flaky.isNotEmpty()) {
        title("Flaky cases: some attempts passed and some did not")
        para("These move by luck, not because of the harness: judge a change on them only with more attempts.", Palette.Dim)
        flaky.take(10).forEach { s ->
            val head = "  ${s.suite} · ${driftName(s)}:  "
            wrapText(s.flaky.joinToString(", ") { "${it.id} ${it.passes}/${it.runs}" }, (w - head.length).coerceAtLeast(20)).forEachIndexed { i, l -> out += listOf(run(if (i == 0) head else " ".repeat(head.length), Palette.Text), run(l, Palette.Muted)) }
        }
        if (flaky.size > 10) para("… and ${flaky.size - 10} more tests.", Palette.Dim)
    }

    // 4. the cheapest way to bring everything current
    val stale = report.series.filter { it.status.state != State.CURRENT }
    title("Bringing the results up to date, as cheaply as possible")
    if (stale.isEmpty()) para("Everything was last seen under the harness running now. Nothing needs to be run.", Palette.Green)
    else {
        val cheapCases = stale.sumOf { it.recheck.size }; val cheapMs = stale.sumOf { it.recheckMillis }
        val verifyCases = stale.sumOf { it.stale.size }; val verifyMs = stale.sumOf { it.verifyMillis }; val fullMs = stale.sumOf { it.fullMillis }
        out += listOf(run("  f  ", Palette.Accent), run("ask again the failed and flaky cases: ", Palette.Text), run("$cheapCases case${if (cheapCases == 1) "" else "s"} ≈ ${spend(cheapMs)}", Palette.Muted), run(if (fullMs > 0) "   (the whole suites: ${spend(fullMs)})" else "", Palette.Dim))
        out += listOf(run("  v  ", Palette.Accent), run("verify every case not seen under today's harness: ", Palette.Text), run("$verifyCases case${if (verifyCases == 1) "" else "s"} ≈ ${spend(verifyMs)}", Palette.Muted), run(if (fullMs > 0 && verifyMs < fullMs * 0.95) "   (saves ${Math.round((1 - verifyMs.toDouble() / fullMs) * 100)}% of running the suites again)" else "   (as much as running the suites again)", Palette.Dim))
        para("Both are reruns: the model, reasoning, sampling and context are set as in the saved run, the cases not asked are carried over as they were, and the result is saved as a new whole run. The cheap one is where a fix shows; the full one is where a regression of a case that passed before would show. A case that passed solidly is the last to worry about.", Palette.Dim)
    }

    if (report.ignored.isNotEmpty()) { title("Left out of the comparison"); report.ignored.take(6).forEach { para(it, Palette.Dim, "  · ") }; if (report.ignored.size > 6) para("… and ${report.ignored.size - 6} more.", Palette.Dim) }
    title("How to read it")
    para("▲ better, ▼ worse: a change that moved cases clearly (an exact test on the attempts, and more than the noise would). ◆ some cases clearly better and some clearly worse. = within the noise. ? cases moved but none is proven: give them more attempts. – too few cases in common.", Palette.Dim)
    para("A change shows as 'build' only when the code changed and none of the tools, prompts or limits did: it can be a commit that has nothing to do with the harness.", Palette.Dim)
    return out
}
