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
private fun pct(rate: Double) = "${com.arcana.brain.core.eval.EvalStats.percent(rate)}%".padStart(4)
private fun day(at: String) = at.take(10)

/** The ids of a list of cases cut to [max] names with the rest counted. */
private fun names(ids: List<String>, max: Int = 8): String = if (ids.size <= max) ids.joinToString(", ") else ids.take(max).joinToString(", ") + " … +${ids.size - max}"

/**
 * One line of coloured [parts] after a [lead] (a label, a key), wrapped at [width] with the lines after the first indented to [hang] cells: a long line of coloured text is cut off by the pane
 * otherwise. Words are not split; a run keeps its colour across the break.
 */
private fun flow(lead: List<Run>, hang: Int, parts: List<Run>, width: Int): List<List<Run>> {
    val lines = ArrayList<List<Run>>()
    var cur = ArrayList<Run>(lead); var used = lead.sumOf { it.text.length }
    for (p in parts) {
        Regex("\\S+\\s*|\\s+").findAll(p.text).forEach { m ->
            val w = m.value
            if (used + w.trimEnd().length > width && used > hang) { lines += cur; cur = arrayListOf(run(" ".repeat(hang), Palette.Dim)); used = hang }
            cur += run(if (used == hang && cur.size == 1) w.trimStart() else w, p.color, p.background); used += w.length
        }
    }
    lines += cur
    return lines
}

/** A bar of [width] cells split by [parts] (a count and a colour each), as wide as the share: the whole in one glance. */
private fun stackedBar(parts: List<Pair<Int, Color>>, width: Int): List<Run> {
    val total = parts.sumOf { it.first }
    if (total == 0) return listOf(run("░".repeat(width), Palette.Dim))
    val cells = parts.map { (n, _) -> if (n == 0) 0 else Math.max(1, Math.round(width * n.toDouble() / total).toInt()) }.toMutableList()
    // rounding must not make the bar longer or shorter than asked: the largest part gives or takes the difference
    val big = cells.indices.maxByOrNull { cells[it] } ?: 0
    cells[big] = (cells[big] + width - cells.sum()).coerceAtLeast(0)
    return parts.indices.filter { cells[it] > 0 }.map { run("█".repeat(cells[it]), parts[it].second) }
}

/**
 * The Drift page, as a dashboard: the numbers first (do the saved results hold, what would it cost to bring them up to date, what the changes of Arcana did), then what to do about it, then one
 * line per test, then the changes and the flaky cases. [focus] is the test the cursor is on (-1 = none): it is marked, its details open under it, and f / v / Enter act on it alone.
 * [report] is [EvalDrift.analyse].
 */
internal fun driftLines(report: EvalDrift.Report, width: Int, focus: Int = -1, showAll: Boolean = false, touched: Int = 0): List<List<Run>> {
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
    val sm = report.summary
    val picked = report.series.getOrNull(focus)
    out += heading("Drift: did the results change because Arcana changed?")
    para("Every run keeps the harness it was made under (tools, prompt texts, limits, build). Runs of one test are put side by side across harnesses and judged against the noise. Nothing here asks a model anything.", Palette.Dim)

    // 1. the numbers
    title("Overview")
    val labelW = 14
    fun stat(label: String, vararg parts: Run) { out += flow(listOf(run("  ${label.padEnd(labelW)}", Palette.Dim)), 2 + labelW, parts.toList(), w) }
    val barW = (w - 30).coerceIn(12, 48)
    out += listOf(run("  ${"Hold today".padEnd(labelW)}", Palette.Dim)) + stackedBar(listOf(sm.current to Palette.Green, sm.outdated to Palette.Orange, sm.unrecorded to Palette.Blue), barW) +
        listOf(run("  ${Math.round(sm.heldShare * 100)}%", passColor(sm.heldShare)), run("  ${sm.current} of ${sm.tests} tests", Palette.Muted))
    stat("Tests", run("${sm.current} current", Palette.Green), run("  ·  ", Palette.Dim), run("${sm.outdated} outdated", if (sm.outdated > 0) Palette.Orange else Palette.Dim), run("  ·  ", Palette.Dim), run("${sm.unrecorded} not recorded", if (sm.unrecorded > 0) Palette.Blue else Palette.Dim))
    if (sm.staleCases > 0) stat("Out of date", run("${sm.staleCases} cases", Palette.Orange), run(" not seen under today's harness  ·  ", Palette.Muted), run("${sm.recheckCases} failed or flaky", if (sm.recheckCases > 0) Palette.Text else Palette.Dim), run(" ≈ ${spend(sm.recheckMillis)} to ask again; all ≈ ${spend(sm.verifyMillis)}", Palette.Muted))
    stat("Flaky", if (sm.flakyCases == 0) run("none: no case passed only some of its attempts", Palette.Dim) else run("${sm.flakyCases} case${if (sm.flakyCases == 1) "" else "s"} in ${sm.flakyTests} test${if (sm.flakyTests == 1) "" else "s"}", Palette.Orange), *(if (sm.flakyCases == 0) emptyArray() else arrayOf(run(" passed some attempts, not all", Palette.Muted))))
    if (sm.changes == 0) stat("Changes", run("none yet: no test ran under two harnesses", Palette.Dim))
    else stat("Changes seen", run("${sm.changes}  ", Palette.Text), run("▲ ${sm.improved}", if (sm.improved > 0) Palette.Green else Palette.Dim), run("  ▼ ${sm.regressed}", if (sm.regressed > 0) Palette.Red else Palette.Dim), run("  ◆ ${sm.mixed}", if (sm.mixed > 0) Palette.Orange else Palette.Dim), run("  = ${sm.withinNoise}", Palette.Muted), run("  ? ${sm.unclear}", if (sm.unclear > 0) Palette.Blue else Palette.Dim), run(if (sm.toSettle > 0) "   ${sm.toSettle} case${if (sm.toSettle == 1) "" else "s"} not proven" else "", Palette.Blue))
    val n = report.noise
    if (n == null) stat("Noise", run("not measured yet: needs two runs of one test under one harness", Palette.Orange))
    else stat("Noise", run("${Math.round(n.movedRate * 100)}% of cases move and ${Math.round(n.decisiveRate * 100)}% move clearly with nothing changed", Palette.Muted), run("  (${n.pairs} pair${if (n.pairs == 1) "" else "s"}, ${n.cases} cases)", Palette.Dim))
    stat("Harness now", run(EvalDrift.PARTS.filter { it in report.now }.joinToString(" · ") { "$it ${report.now[it]}" }, Palette.Text))

    // 2. what to do
    title("What to do")
    if (sm.outdated + sm.unrecorded == 0) out += listOf(run("  ✓ ", Palette.Green), run("Everything was last seen under the harness running now. Nothing needs to be run.", Palette.Green))
    else {
        val scope = picked?.let { "for ${driftName(it)} · ${it.suite}" } ?: "for every outdated test"
        val cheap = picked?.let { if (it.status.state == State.CURRENT) 0 else it.recheck.size } ?: sm.recheckCases
        val cheapMs = picked?.takeIf { it.status.state != State.CURRENT }?.recheckMillis ?: if (picked != null) 0L else sm.recheckMillis
        val all = picked?.let { if (it.status.state == State.CURRENT) 0 else it.stale.size } ?: sm.staleCases
        val allMs = picked?.takeIf { it.status.state != State.CURRENT }?.verifyMillis ?: if (picked != null) 0L else sm.verifyMillis
        out += flow(listOf(run("  w  ", Palette.Accent)), 5, listOf(run("rerun exactly the cases that need it ", Palette.Text), run(if (touched == 0) "nothing to ask again" else "$touched saved run${if (touched == 1) "" else "s"}", if (touched > 0) Palette.Muted else Palette.Dim), run("   changed, lost to a fixed bug or failed under an older harness: the plan opens, Enter starts it", Palette.Dim)), w)
        out += flow(listOf(run("  f  ", Palette.Accent)), 5, listOf(run("ask again the failed and flaky cases ", Palette.Text), run("$cheap case${if (cheap == 1) "" else "s"} ≈ ${spend(cheapMs)}", if (cheap > 0) Palette.Muted else Palette.Dim), run("   $scope", Palette.Dim)), w)
        out += flow(listOf(run("  v  ", Palette.Accent)), 5, listOf(run("verify every case not seen under today's harness ", Palette.Text), run("$all case${if (all == 1) "" else "s"} ≈ ${spend(allMs)}", if (all > 0) Palette.Muted else Palette.Dim), run(if (sm.fullMillis > 0 && picked == null && sm.verifyMillis < sm.fullMillis * 0.95) "   saves ${Math.round((1 - sm.verifyMillis.toDouble() / sm.fullMillis) * 100)}% of running the suites again" else "", Palette.Dim)), w)
    }
    out += flow(listOf(run("  Enter  ", Palette.Accent)), 9, listOf(run(if (picked != null) "set up a run of the whole suite ${picked.suite} for ${driftName(picked)}" else "pick a test first (. next, , previous): Enter then sets up a run of its whole suite", if (picked != null) Palette.Text else Palette.Dim)), w)
    out += flow(listOf(run("  . ,  ", Palette.Accent)), 7, listOf(run(if (picked != null) "move to the next / previous test · Esc lets go of this one" else "put the cursor on a test: f, v and Enter then act on it alone", Palette.Muted)), w)
    para("A rerun sets the model, reasoning, sampling and context as in the saved run, carries over the cases it does not ask, and saves a whole new run. The cheap one is where a fix shows; the full one is where a regression of a case that passed before would show.", Palette.Dim)

    // 3. by suite: where the work is
    if (report.series.map { it.suite }.distinct().size > 1) {
        title("By suite")
        val suiteNames = report.series.groupBy { it.suite }
        val sw = suiteNames.keys.maxOf { it.length }.coerceIn(8, 18)
        out += listOf(run("    ${"suite".padEnd(sw)} ${"tests".padStart(5)} ${"outdated".padStart(9)} ${"flaky".padStart(6)}  ${"check again".padEnd(22)} held", Palette.Dim))
        suiteNames.entries.sortedWith(compareByDescending<Map.Entry<String, List<EvalDrift.Series>>> { e -> e.value.sumOf { it.recheck.size } }.thenBy { it.key }).forEach { (suite, ss) ->
            val outdated = ss.count { it.status.state != State.CURRENT }; val recheck = ss.sumOf { it.recheck.size }; val flaky = ss.sumOf { it.flaky.size }
            val held = ss.count { it.status.state == State.CURRENT }.toDouble() / ss.size
            out += listOf(run("    ${suite.take(sw).padEnd(sw)} ${"${ss.size}".padStart(5)} ", Palette.Text), run("${outdated}".padStart(9), if (outdated > 0) Palette.Orange else Palette.Dim), run(" ${flaky}".padStart(7) + "  ", if (flaky > 0) Palette.Orange else Palette.Dim),
                run((if (recheck == 0) "nothing failed" else "$recheck case${if (recheck == 1) "" else "s"} ≈ ${spend(ss.sumOf { it.recheckMillis })}").padEnd(22), if (recheck == 0) Palette.Dim else Palette.Muted)) + rateBar(held, 6)
        }
    }

    // 4. one line per test (the ones that need a look; a for all)
    val shown = report.series.withIndex().filter { (i, s) -> showAll || i == focus || s.needsLook }
    title(if (showAll) "Tests (${report.series.size}, all shown: a hides the quiet ones)" else "Tests that need a look (${shown.size} of ${report.series.size}: a shows all)")
    if (shown.isEmpty()) para("Nothing failed or is flaky in any test, so nothing needs a look. v verifies the outdated ones anyway; a lists every test.", Palette.Green)
    val nameW = report.series.maxOf { driftName(it).length }.coerceIn(18, (w - 64).coerceAtLeast(18))
    val suiteW = report.series.maxOf { it.suite.length }.coerceIn(8, 16)
    out += listOf(run("    ${"suite".padEnd(suiteW)} ${"model · reasoning".padEnd(nameW)}  ${"last".padEnd(5)} ${"pass rate".padEnd(14)} ${"status".padEnd(16)} check again", Palette.Dim))
    shown.forEach { (i, s) ->
        val v = s.latest
        val total = s.versions.flatMap { it.cases.keys }.distinct().size
        val (mark, color, word) = when (s.status.state) {
            State.CURRENT -> Triple("✓", Palette.Green, "current")
            State.OUTDATED -> Triple("⟳", Palette.Orange, "${s.stale.size}/$total stale")
            State.NOT_RECORDED -> Triple("?", Palette.Blue, "${s.stale.size}/$total unrecorded")
        }
        val on = i == focus
        val bg = if (on) Palette.Selected else Color.Unspecified
        val again = if (s.status.state == State.CURRENT) "" else if (s.recheck.isEmpty()) "nothing failed" else "${s.recheck.size} ≈ ${spend(s.recheckMillis)}"
        out += listOf(run(if (on) "  ▶ " else "    ", Palette.Cta, bg), run("${s.suite.take(suiteW).padEnd(suiteW)} ${driftName(s).take(nameW).padEnd(nameW)}  ${day(s.latestRun.at).substring(5).padEnd(5)} ", if (on) Palette.Text else Palette.Muted, bg)) + rateBar(v.caseRate, 8).map { r -> if (on) run(r.text, r.color, bg) else r } +
            listOf(run(" ${pct(v.caseRate)}  ", passColor(v.caseRate), bg), run("$mark ${word.padEnd(14)}", color, bg), run(" $again", if (s.recheck.isEmpty()) Palette.Dim else Palette.Muted, bg))
        if (on) {
            fun detail(label: String, text: String, color: Color = Palette.Muted) { wrapText(text, w - 18).forEachIndexed { k, l -> out += listOf(run("        ${(if (k == 0) label else "").padEnd(12)}", Palette.Dim), run(l, color)) } }
            detail("harness", if (s.status.state == State.CURRENT) "the newest results were made under today's harness" else if (s.status.changed.isEmpty()) "the runs did not record it: check once to know" else "changed since the last run: ${s.status.changed.joinToString(", ")}", color)
            detail("versions", s.versions.joinToString("  →  ") { "${day(it.firstAt).substring(5)} ${pct(it.caseRate).trim()} (${it.cases.size} cases)" })
            if (s.stale.isNotEmpty()) detail("stale cases", names(s.stale.map { it.id }, 10), Palette.Orange)
            if (s.recheck.isNotEmpty()) detail("check again", s.recheck.joinToString(", ") { "${it.id} ${it.passes}/${it.runs}" }, Palette.Text)
            if (s.flaky.isNotEmpty()) detail("flaky", s.flaky.joinToString(", ") { "${it.id} ${it.passes}/${it.runs}" }, Palette.Orange)
            if (s.changes.isEmpty()) detail("changes", "never seen under two harnesses", Palette.Dim)
            else s.changes.forEach { c -> detail("change", "${verdictMark(c.verdict)} ${c.verdict.words}: ${c.why} (${points(c.delta)}; ${c.changed.ifEmpty { listOf("nothing the print shows") }.joinToString(", ")})", verdictColor(c.verdict)) }
            out += blank()
        }
    }
    if (!showAll && report.series.size > shown.size) para("${report.series.size - shown.size} more test${if (report.series.size - shown.size == 1) "" else "s"} where nothing failed or is flaky (a shows them; v verifies them).", Palette.Dim)
    para("✓ current · ⟳ some cases were last seen under an older harness (a rerun asks only some cases) · ? the run did not record its harness.", Palette.Dim)

    // 5. what each change did: one line each; the cases only where the move is more than noise
    title("What each change of the harness did")
    val changes = report.changes
    if (changes.isEmpty()) para("No test has run under two different harnesses yet. Change Arcana, check the outdated results above (f), and the change is explained here: which cases got better or worse, and whether that is more than luck.", Palette.Muted)
    changes.take(8).forEach { c ->
        val s = report.series.first { s -> s.changes.any { it === c } }
        out += listOf(run("  ${verdictMark(c.verdict)} ", verdictColor(c.verdict)), run("${c.verdict.words.padEnd(18)}", verdictColor(c.verdict)), run("${driftName(s)} · ${s.suite}", Palette.Text), run("   ${shortTime(c.from.firstAt)} → ${shortTime(c.to.firstAt)}", Palette.Dim))
        out += listOf(run("      ${pct(c.from.caseRate).trim()} → ${pct(c.to.caseRate).trim()} (${points(c.delta)}, ${c.cases.size} cases) · changed: ${if (c.changed.isEmpty()) "nothing the print shows" else c.changed.joinToString(", ")} · ${c.why}", Palette.Muted))
        if (c.verdict != Verdict.WITHIN_NOISE && c.verdict != Verdict.NOT_COMPARABLE || s === picked) {
            fun line(label: String, cs: List<EvalDrift.CaseChange>, color: Color) { if (cs.isNotEmpty()) wrapText(cs.joinToString(", ") { "${it.id} ${it.before.passes}/${it.before.runs}→${it.after.passes}/${it.after.runs}" }, w - 18).forEachIndexed { i, l -> out += listOf(run("      ${(if (i == 0) label else "").padEnd(11)}", Palette.Dim), run(l, color)) } }
            line("fixed", c.of(Kind.FIXED), Palette.Green); line("broken", c.of(Kind.BROKEN), Palette.Red); line("better", c.of(Kind.UP), Palette.Green); line("worse", c.of(Kind.DOWN), Palette.Red)
            val settle = c.toSettle
            if (settle.isNotEmpty() && c.verdict != Verdict.NOT_COMPARABLE) wrapText("not proven (${names(settle.map { it.id }, 6)}): ask more often: arcana --eval-settle ${s.suite}", w - 18).forEachIndexed { i, l -> out += listOf(run("      ${(if (i == 0) "to settle" else "").padEnd(11)}", Palette.Dim), run(l, Palette.Blue)) }
        }
    }
    if (changes.size > 8) para("${changes.size - 8} older changes are not shown.", Palette.Dim)

    // 6. flaky
    val flaky = report.series.filter { it.flaky.isNotEmpty() }
    if (flaky.isNotEmpty()) {
        title("Flaky cases: some attempts passed and some did not")
        para("They move by luck, not because of the harness: judge a change on them only with more attempts.", Palette.Dim)
        flaky.take(10).forEach { s ->
            val head = "  ${s.suite} · ${driftName(s)}:  "
            wrapText(s.flaky.joinToString(", ") { "${it.id} ${it.passes}/${it.runs}" }, (w - head.length).coerceAtLeast(20)).forEachIndexed { i, l -> out += listOf(run(if (i == 0) head else " ".repeat(head.length), Palette.Text), run(l, Palette.Muted)) }
        }
        if (flaky.size > 10) para("… and ${flaky.size - 10} more tests.", Palette.Dim)
    }
    if (report.ignored.isNotEmpty()) { title("Left out of the comparison"); report.ignored.take(6).forEach { para(it, Palette.Dim, "  · ") }; if (report.ignored.size > 6) para("… and ${report.ignored.size - 6} more.", Palette.Dim) }
    title("How to read it")
    para("▲ better, ▼ worse: cases moved clearly (an exact test on the attempts, and more than the noise). ◆ some clearly better and some clearly worse. = within the noise. ? cases moved but none is proven: give them more attempts. – too few cases in common.", Palette.Dim)
    para("A change shows as 'build' only when the code changed and none of the tools, prompts or limits did: it can be a commit that has nothing to do with the harness.", Palette.Dim)
    return out
}
