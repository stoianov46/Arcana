package com.arcana.brain.app.screens

import com.arcana.brain.core.eval.Advice
import com.arcana.brain.core.eval.EvalBaseline
import com.arcana.brain.core.eval.EvalCase
import com.arcana.brain.core.eval.EvalInsight
import com.arcana.brain.core.eval.EvalRange
import com.arcana.brain.core.eval.EvalRun
import com.arcana.brain.core.eval.EvalTier
import com.arcana.brain.app.design.*
import com.idea.ink.theme.*
import com.idea.ink.ui.*
import com.jakewharton.mosaic.layout.fillMaxWidth
import com.jakewharton.mosaic.layout.height
import com.jakewharton.mosaic.modifier.Modifier
import com.jakewharton.mosaic.ui.Box
import com.jakewharton.mosaic.ui.Row

/** The Health page: what to do next (each with its key), then what the saved runs say about the cases (the same text as `arcana --eval-health`). Nothing is run and no model is asked. */
internal fun healthLines(runs: List<EvalRun>, suites: Map<String, List<EvalCase>>, advice: List<Advice>, width: Int): List<List<Run>> {
    val out = ArrayList<List<Run>>()
    out += heading("What to do next")
    advice.forEach { a -> wrapped(a.text, width - 6).forEachIndexed { i, l -> out += listOf(run(if (i == 0) (if (a.key.isNotEmpty()) "  ${a.key}  " else "     ") else "     ", Palette.Accent), run(l, if (a.urgent) Palette.Orange else Palette.Text)) } }
    out += note("")
    out += note("Keys: k  check that a change broke nothing · Results → t / T  more attempts for a close run · g  grade again · p  delete unused kept attempts · c  forget kept replies")
    out += note("")
    out += heading("What the saved runs say about the cases")
    EvalInsight.healthLines(runs, suites).forEach { l -> out += if (l.isBlank()) note("") else listOf(run(l, if (l.startsWith("  ") || l.startsWith("-")) Palette.Muted else Palette.Text)) }
    return out
}

/** [text] cut into lines of at most [width] characters, at spaces. */
private fun wrapped(text: String, width: Int): List<String> {
    val w = width.coerceAtLeast(20)
    val out = ArrayList<String>(); var line = StringBuilder()
    for (word in text.split(' ')) {
        if (line.isNotEmpty() && line.length + 1 + word.length > w) { out += line.toString(); line = StringBuilder() }
        if (line.isNotEmpty()) line.append(' ')
        line.append(word)
    }
    if (line.isNotEmpty()) out += line.toString()
    return out
}

/** One thing the Health page lets the user do: [state] is "needed" or "suggested" when [EvalAdvice] says so, blank otherwise; the four texts say what it does, why now, how long and what changes. */
internal class HealthAction(val id: String, val title: String, val key: String, val state: String, val does: String, val why: String, val takes: String, val after: String)

/** The actions of the Health page, in the order a person needs them: the ones advised now are marked. [moreFor] says which run "more attempts" would take (null: no open case). */
internal fun healthActions(advice: List<Advice>, reference: String, moreFor: String?, judge: String, baseline: EvalBaseline.Baseline? = null, models: Set<String> = emptySet(), ownLabels: Int = 0, touched: Int = 0): List<HealthAction> {
    fun stateOf(vararg keys: String) = advice.firstOrNull { it.key in keys }?.let { if (it.urgent) "needed" else "suggested" }.orEmpty()
    fun whyOf(vararg keys: String) = advice.firstOrNull { it.key in keys }?.text
    return listOf(
        HealthAction("run", "Run what is missing", "n", stateOf("n", "u"), "Opens the run setup already filled in: the models of your saved runs at their default reasoning, only the cases they have no result for, in the saved runs it can complete (a suite a model never ran, or whose run is from another setup, is left out: `w` and Drift handle those). Nothing to pick: press Enter.",
            whyOf("n", "u") ?: "Nothing is missing now.", "The headline set is about an hour on a slow model; what was asked before is replayed.", "New runs appear in Compare, Cases and here."),
        HealthAction("touched", "Rerun what the change touched", "w", if (touched == 0) "" else if (advice.any { it.key == "k" && it.urgent }) "needed" else "suggested",
            "Shows the complete list of cases that need asking again: the changed ones, the ones lost to a fixed bug, and the failures last seen under an older harness, each model with its own. Nothing to pick: press Enter to start, Esc to go back.",
            if (touched == 0) "Nothing to ask again: every saved result has today's cases and what failed was seen under today's harness." else "$touched saved run${if (touched == 1) "" else "s"} ${if (touched == 1) "has" else "have"} cases to ask again (changed, lost to a fixed bug, or failed under an older harness).",
            "Only those cases are asked (replies already kept are replayed); the other cases are carried over.", "Fresh runs of those suites appear in Compare, Cases and here."),
        HealthAction("check", "Check a change", "k", stateOf("k"), "Asks the headline cases twice with $reference, compares with its last run before the change and asks again only the cases that moved.",
            whyOf("k") ?: "Use it after you change a prompt, a tool or a limit; nothing changed now.", "Up to half an hour on a slow model. Replies kept from before are replayed, so unchanged parts cost seconds.", "A verdict (better, worse or no change) and the cases that moved."),
        HealthAction("more", "More attempts for close cases", "t", stateOf("t"), "Asks again only the cases that passed some attempts and failed others, up to 5 attempts each${moreFor?.let { ", for $it" } ?: ""}.",
            whyOf("t") ?: if (moreFor == null) "No case is left open by luck now." else "A result with few attempts can be luck; more attempts decide if a case tells models apart.", "Asks first, with the number of attempts and the time.", "Health and Compare use the new attempts; the old ones stay."),
        HealthAction("regrade", "Grade again", "g", "", "Grades every saved run again with today's checks from the kept attempts. Tools cases cost no model time; answer cases ask the judge (${judge.ifBlank { "the tested model" }}).",
            "Use it after a check or a grader was fixed.", "Seconds for tools cases; minutes if answer cases need the judge.", "Results change only where the new check disagrees with the old one."),
        HealthAction("prune", "Delete unused kept attempts", "p", "", "Deletes kept attempts that no saved run refers to. Never by age; runs and results stay.",
            "Frees disk space after you delete runs.", "Seconds.", "Nothing you can see; the files are gone."),
        HealthAction("replies", "Forget kept replies", "c", "", "Forgets the model replies kept for replay. The next run asks the model again instead of replaying them.",
            "Use it when you want fresh samples or suspect a kept reply is stale.", "Seconds now; later runs are slower.", "Runs and attempts stay."),
        HealthAction("baseline", "Set the baseline", "b", stateOf("b"), "Remembers the ${models.size} model${if (models.size == 1) "" else "s"} of your saved runs (${models.sorted().take(4).joinToString()}${if (models.size > 4) "…" else ""}) as what the headline set is calibrated for. A model outside this list that passes 90% or more of the headline set is then reported as a new level.",
            whyOf("b") ?: if (baseline == null) "No baseline is set." else "Baseline set ${baseline.at.take(10)} for ${baseline.models.size} model${if (baseline.models.size == 1) "" else "s"}: ${baseline.models.sorted().take(4).joinToString()}. Set it again after you replace your models.", "Seconds; no model is run.", "Replaces the earlier baseline. Runs and results stay."),
        HealthAction("recalibrate", "Recalibrate the labels", "l", stateOf("l"), "Applies the headline rule (the best pair of your baseline models differs by more than luck, Fisher p < 0.05) to every case and shows which labels should change: cases to make headline, cases every model passes to make guard. Nothing changes until you confirm; then the labels are saved in your vault, over the shipped ones.",
            whyOf("l") ?: if (baseline == null) "Set the baseline first (b): the rule needs to know which models it is for." else "The labels match your baseline models now." + if (ownLabels > 0) " $ownLabels label${if (ownLabels == 1) " is" else "s are"} your own." else "", "Seconds; no model is run.", "Compare, Health and the headline run use the new labels. Runs and results stay."),
        HealthAction("shipped", "Back to the shipped labels", "x", "", "Deletes your own labels ($ownLabels now) so the labels that come with Arcana apply again.", "Use it if you replaced your models by mistake, or want the original headline set.", "Seconds.", "Runs and results stay."),
        HealthAction("details", "Show every case", "d", "", "Switches to the full text: which cases always pass, never pass or tell models apart.",
            "When you want the list behind the bars.", "Nothing is asked.", "Press d again to come back."),
    ).sortedBy { when (it.state) { "needed" -> 0; "suggested" -> 1; else -> 2 } }
}

/** The Health page: what to do (a list with a cursor, Enter does it), what the highlighted one means, and the evidence as bars. Nothing here asks a model. */
@androidx.compose.runtime.Composable
internal fun HealthView(actions: List<HealthAction>, at: Int, health: List<EvalInsight.CaseHealth>, coverage: Pair<List<EvalInsight.CoverageRow>, Int>, range: EvalRange.Report, allRates: Map<String, Double>, width: Int, height: Int = 0, evidenceFocus: Boolean = false, evidenceAt: Int = 0) {
    val sel = actions[at.coerceIn(0, actions.size - 1)]
    val wide = width >= 100
    val listBox: @androidx.compose.runtime.Composable (Modifier) -> Unit = { mod ->
        Panel(if (evidenceFocus) "What to do" else "What to do · ↑↓ choose · Enter does it", mod) {
            actions.forEachIndexed { i, a ->
                val on = i == at.coerceIn(0, actions.size - 1)
                val color = when (a.state) { "needed" -> Palette.Orange; "suggested" -> Palette.Accent; else -> if (on) Palette.Text else Palette.Muted }
                Row { Label(if (on) "▌ " else "  ", color = Palette.Accent); Label((if (a.state == "needed") "▶ " else if (a.state == "suggested") "• " else "  "), color = color); Label(a.key.padEnd(3), color = Palette.Dim); Label(a.title.padEnd(32), color = if (on) Palette.Text else color); if (a.state.isNotEmpty()) Label(a.state, color = color) }
            }
        }
    }
    val aboutBox: @androidx.compose.runtime.Composable (Modifier) -> Unit = { mod ->
        Panel(sel.title + if (sel.state.isNotEmpty()) " · ${sel.state}" else "", mod) {
            Label("What it does", color = Palette.Accent); Label(sel.does, color = Palette.Text, wrap = true)
            Label("Why now", color = Palette.Accent); Label(sel.why, color = if (sel.state == "needed") Palette.Orange else Palette.Text, wrap = true)
            Label("How long", color = Palette.Accent); Label(sel.takes, color = Palette.Text, wrap = true)
            Label("Afterwards", color = Palette.Accent); Label(sel.after, color = Palette.Text, wrap = true)
        }
    }
    val rangeBox: @androidx.compose.runtime.Composable (Modifier) -> Unit = { mod ->
        val lc = when (range.level) { EvalRange.Level.CEILING -> Palette.Orange; EvalRange.Level.NARROWING, EvalRange.Level.LITTLE_ROOM -> Palette.Blue; EvalRange.Level.IN_RANGE -> Palette.Green; EvalRange.Level.NO_DATA -> Palette.Muted }
        Panel("Range · does the headline set still fit your models?", mod, accent = lc) {
            Row { Label(when (range.level) { EvalRange.Level.CEILING -> "▲ NEW LEVEL  "; EvalRange.Level.NARROWING -> "◆ NARROWING  "; EvalRange.Level.LITTLE_ROOM -> "◆ LITTLE ROOM  "; EvalRange.Level.IN_RANGE -> "● IN RANGE  "; EvalRange.Level.NO_DATA -> "○ NO DATA  " }, color = lc); Label(range.level.words.substringAfter(": ", range.level.words), color = Palette.Muted) }
            Label(range.say, color = Palette.Text, wrap = true)
            // after the bar: ✪ and ⛨, each with `n/N` only when the model has not run every case, so a part run stands out and a complete one stays short
            val pct = { r: Double -> "%3d".format(com.arcana.brain.core.eval.EvalStats.percent(r)) + "%" }
            var partial = false
            val tails = range.models.associate { m ->
                val full = range.complete(m)
                if (!full || m.guards == 0 || m.allCases < range.cases) partial = true
                val head = " ✪ ${pct(m.rate)}" + (if (full) "" else " ${m.cases}/${range.headline}") + (if (m.atCeiling) " top" else if (m.atFloor) " bottom" else "")
                val all = if (m.guards == 0) "  ⛨  —  no guards" else allRates[m.model]?.let { "  ⛨ ${pct(it)}" + if (m.allCases < range.cases) " ${m.allCases}/${range.cases}" else "" }.orEmpty()
                m.model to (head to all)
            }
            // the name gives way first, then the bar: the numbers are never cut (inside the frame: 1 border and 2 padding on each side)
            val inner = LocalContentWidth.current - 6
            // ⛨ starts in one column on every row
            val headW = tails.values.maxOfOrNull { it.first.length } ?: 0
            val tailW = headW + (tails.values.maxOfOrNull { it.second.length } ?: 0)
            val nameW = (range.models.maxOfOrNull { variantLabel(it.model).length } ?: 0).coerceIn(10, 56).coerceAtMost((inner - tailW - 9).coerceAtLeast(10))
            val barW = (inner - nameW - 1 - tailW).coerceIn(8, 40)
            range.models.forEach { m ->
                val full = range.complete(m)
                val c = if (!full) Palette.Dim else if (m.atCeiling && !m.known) Palette.Orange else if (m.atCeiling) Palette.Blue else if (m.nearCeiling) Palette.Blue else if (m.atFloor) Palette.Dim else Palette.Green
                val (head, all) = tails.getValue(m.model)
                Row {
                    Label(variantShort(m.model, nameW).padEnd(nameW) + " ", color = if (full) Palette.Text else Palette.Dim)
                    rateBar(m.rate, barW, c).forEach { Label(it.text, color = it.color) }
                    Label(head.padEnd(headW), color = c)
                    Label(all, color = Palette.Dim)
                }
            }
            // short on purpose: the panel's height is fixed, and the note on part runs must not be pushed out by the legend
            if (partial) Label("A case not run is left out, not failed. Dim: not every headline case ran, so its ✪ is over fewer cases (Run → missing fills it).", color = Palette.Muted, wrap = true)
            if (range.models.isNotEmpty()) Label("✪ headline, the cases that tell models apart (bar, top = ${(EvalRange.CEILING * 100).toInt()}%) · ⛨ all cases with the guards, as Compare shows · n/N: a model has not run every case", color = Palette.Dim, wrap = true)
        }
    }
    val evidenceBox: @androidx.compose.runtime.Composable (Modifier, Int) -> Unit = { mod, inner ->
        val rows = evidenceRows(health, coverage, width / (if (wide) 2 else 1))
        val scrolls = inner in 3 until rows.size
        val take = if (scrolls) inner - 1 else rows.size
        val at = evidenceAt.coerceIn(0, (rows.size - take).coerceAtLeast(0))
        Panel(if (evidenceFocus) "▸ Evidence · ↑↓ PgUp PgDn scroll · Tab back to the actions" else "Evidence · what the saved runs show", mod, accent = if (evidenceFocus) Palette.Accent else Palette.Dim) {
            rows.drop(at).take(take).forEach { r -> Row { r.forEach { Label(it.text, color = it.color) } } }
            if (scrolls) Label(if (evidenceFocus) "  ${at + 1}–${at + take} of ${rows.size} rows" + (if (at + take < rows.size) " · ▼ more" else "") + (if (at > 0) " · ▲ earlier" else "")
                else "  ▼ ${rows.size - take} more rows · press Tab, then ↑↓ to scroll (d: the whole report as text)", color = Palette.Orange)
        }
    }
    Stack {
        if (wide) {
            // a grid of four panels, equal in each row: the top row is as tall as the taller of the list and the range, the bottom row takes the rest
            val lay = healthLayout(height, width, actions.size, range)
            Row(Modifier.fillMaxWidth()) {
                Box(Modifier.weight(46f)) { androidx.compose.runtime.CompositionLocalProvider(LocalContentWidth provides (width * 46 / 100 - 1)) { Stack { listBox(if (height > 0) Modifier.height(lay.topH) else Modifier); aboutBox(if (height > 0) Modifier.height(lay.bottomH) else Modifier) } } }
                HGap()
                Box(Modifier.weight(54f)) { androidx.compose.runtime.CompositionLocalProvider(LocalContentWidth provides (width * 54 / 100 - 1)) { Stack { rangeBox(if (height > 0) Modifier.height(lay.topH) else Modifier); evidenceBox(if (height > 0) Modifier.height(lay.bottomH) else Modifier, if (height > 0) lay.bottomH - 2 else 0) } } }
            }
        } else { listBox(Modifier); aboutBox(Modifier); rangeBox(Modifier); evidenceBox(Modifier, 0) }
    }
}

/** The heights of the grid: the top row (the list and the range) is as tall as the taller of the two, the bottom row (the explanation and the evidence) takes what is left. */
internal class HealthLayout(val topH: Int, val bottomH: Int)

internal fun healthLayout(height: Int, width: Int, actionCount: Int, range: EvalRange.Report): HealthLayout {
    val colW = (width * 54 / 100 - 4).coerceAtLeast(20)
    val rangeH = 2 + 1 + (range.say.length / colW + 1) + range.models.size + 2 + 1
    val top = maxOf(actionCount + 2, rangeH)
    val rest = (height - 1).coerceAtLeast(top + 10)
    return HealthLayout(top, rest - top)
}

/** Every row of the Evidence panel, so the panel can scroll when it is taller than the screen: the bar of case health, the abilities in two columns, and every case not told apart yet. */
internal fun evidenceRows(health: List<EvalInsight.CaseHealth>, coverage: Pair<List<EvalInsight.CoverageRow>, Int>, width: Int): List<List<Run>> {
    val out = ArrayList<List<Run>>()
    val total = health.size.coerceAtLeast(1)
    val counts = listOf(
        Triple("always pass", health.count { it.health == EvalInsight.Health.ALWAYS }, Palette.Dim), Triple("not told apart yet", health.count { it.health == EvalInsight.Health.FLIPS }, Palette.Orange),
        Triple("tell models apart", health.count { it.health == EvalInsight.Health.SEPARATES }, Palette.Green), Triple("never pass", health.count { it.health == EvalInsight.Health.NEVER }, Palette.Red),
        // most cases are usually here (a suite that fewer than two models ran): without this part the bar showed a few cells out of 140 and looked unfinished
        Triple("run by too few models", health.count { it.health == EvalInsight.Health.TOO_FEW }, Palette.Muted),
    )
    val barW = (width - 8).coerceIn(20, 80)
    out += listOf(run("Cases (${health.size})", Palette.Accent))
    out += counts.map { (name, n, c) -> run((if (name.startsWith("run by")) "░" else "█").repeat(Math.round(barW.toDouble() * n / total).toInt().let { if (n > 0) it.coerceAtLeast(1) else 0 }), c) }
    out += counts.flatMap { (name, n, c) -> listOf(run("■ ", c), run("$n $name  ", Palette.Muted)) }
    out += listOf(run("", Palette.Dim))
    out += listOf(run("Abilities · ● dev  ○ holdout · gap = fewer than two headline cases", Palette.Accent))
    val cols = if (width >= 60) 2 else 1
    fun cell(r: EvalInsight.CoverageRow?): List<Run> = if (r == null) emptyList() else listOf(
        run("  " + r.axis.padEnd(17), Palette.Text), run(("●".repeat(r.dev) + "○".repeat(r.holdout)).padEnd(6), if (r.gap) Palette.Orange else Palette.Green), run(if (r.gap) "gap " else "    ", Palette.Orange))
    val l = coverage.first
    if (cols == 1) l.forEach { out += cell(it) } else (0 until (l.size + 1) / 2).forEach { k -> out += cell(l[k]) + cell(l.getOrNull(k + (l.size + 1) / 2)) }
    if (coverage.second > 0) out += listOf(run("  ${coverage.second} headline case${if (coverage.second == 1) "" else "s"} without an ability", Palette.Orange))
    val open = health.filter { it.health == EvalInsight.Health.FLIPS }.sortedBy { it.separationP ?: 1.0 }
    if (open.isNotEmpty()) {
        out += listOf(run("", Palette.Dim))
        out += listOf(run("Not told apart yet (${open.size}) · closest first · p = chance they differ by luck", Palette.Accent))
        open.forEach { h -> out += listOf(run("  " + h.key.take(46).padEnd(47), Palette.Text), run("p ${"%.2f".format(java.util.Locale.ROOT, h.separationP ?: 1.0)}", Palette.Orange), run("  " + (if (h.tier == EvalTier.HEADLINE) "headline" else "guard"), Palette.Dim)) }
    }
    return out
}
