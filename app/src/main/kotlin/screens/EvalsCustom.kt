package com.arcana.brain.app.screens

import com.arcana.brain.core.eval.CustomCompare
import com.arcana.brain.core.eval.CustomCompare.Skip
import com.arcana.brain.core.eval.EvalRun
import com.idea.ink.theme.*
import com.idea.ink.ui.*

/**
 * The Custom page of the Evals screen (proposal 0012): the models and aspects the user ticked, a rule-based verdict, a bar for every model on every aspect (the leader marked) and
 * the speed. The numbers come from [CustomCompare]; this only lays them out.
 */
internal fun customLines(table: CustomCompare.Table, width: Int): List<List<Run>> {
    val out = ArrayList<List<Run>>()
    fun r(text: String, color: com.jakewharton.mosaic.ui.Color = Palette.Text) = Run(text, color)
    if (table.models.isEmpty() || table.aspects.isEmpty()) return listOf(listOf(r("Nothing to compare yet: run a suite that needs a chat model (Run page), then tick models and aspects here.", Palette.Dim)))
    // the model and its effort are the main information: the column is as wide as the longest one (a narrow window is the only reason to cut)
    val nameW = (table.models.maxOf { variantLabel(it).length } + 1).coerceIn(12, (width - 44).coerceAtLeast(34))
    val barW = (width - nameW - 36).coerceIn(8, 28)
    out += listOf(r("Verdict (worked out from the saved runs by rules; no model involved)", Palette.Accent))
    CustomCompare.verdict(table, ::variantLabel).forEach { line ->
        val short = line.startsWith("In short") || line.startsWith("No clear lead")
        wrapText(line, (width - 4).coerceAtLeast(20), "    ").forEachIndexed { i, l -> out += listOf(r(if (i == 0) "  $l" else l, if (short) Palette.Cta else Palette.Text)) }
    }
    out += emptyList<Run>()
    out += listOf(r("Pass rate by aspect (★ clear leader · ≈ level with the best · * part of the suite)", Palette.Accent))
    for (a in table.aspects) {
        val res = table.results.getValue(a)
        out += listOf(r("  ${CustomCompare.aspectLabel(a)}", Palette.Text), r("  ($a)", Palette.Dim))
        for (m in table.models) {
            val c = table.cell(m, a)
            val label = "    ${variantShort(m, nameW).padEnd(nameW)} "
            when {
                c == null || c.skip == Skip.NoRun -> out += listOf(r(label, Palette.Muted), r("no run", Palette.Dim))
                c.skip == Skip.OtherCases -> out += listOf(r(label, Palette.Muted), r("other cases than the newest run: not compared (run it again)", Palette.Orange))
                else -> {
                    out += listOf(r(label, if (marker(res, m) != "") Palette.Text else Palette.Muted)) + rateBar(c.rate, barW) +
                        listOf(r(" ${Math.round(c.rate * 100)}%".padStart(5) + " ", passColor(c.rate)), r("${c.passed}/${c.ran}${if (c.partial) "*" else ""}".padEnd(8), Palette.Muted), r(marker(res, m), Palette.Cta))
                }
            }
        }
        out += emptyList<Run>()
    }
    table.overallResult?.let { res ->
        out += listOf(r("Overall (${CustomCompare.overallAspects(table).joinToString(", ") { CustomCompare.aspectLabel(it) }}; only aspects every model has a run for)", Palette.Accent))
        for (m in table.models) {
            val c = table.overall.getValue(m)
            out += listOf(r("    ${variantShort(m, nameW).padEnd(nameW)} ", if (marker(res, m) != "") Palette.Text else Palette.Muted)) + rateBar(c.rate, barW) +
                listOf(r(" ${Math.round(c.rate * 100)}%".padStart(5) + " ", passColor(c.rate)), r("${c.passed}/${c.ran}".padEnd(8), Palette.Muted), r(marker(res, m), Palette.Cta))
        }
        out += emptyList<Run>()
    }
    val speeds = table.models.filter { (table.speed[it] ?: 0.0) >= 0.5 }
    if (speeds.isNotEmpty()) {
        val top = speeds.maxOf { table.speed.getValue(it) }.coerceAtLeast(1.0)
        out += listOf(r("Speed (★ clearly fastest, 10% or more · tokens per second · time per case)", Palette.Accent))
        speeds.sortedByDescending { table.speed.getValue(it) }.forEach { m ->
            val v = table.speed.getValue(m)
            out += listOf(r("    ${variantShort(m, nameW).padEnd(nameW)} ", Palette.Muted)) + rateBar(v / top, barW, Palette.ChartA) +
                listOf(r("  ${"%.0f".format(java.util.Locale.ROOT, v)} tok/s${if (m in table.fastest) " ★" else ""}", Palette.Text), r("  ${"%.1f".format(java.util.Locale.ROOT, (table.perCaseMillis[m] ?: 0) / 1000.0)}s per case${if (m in table.quickest) " ★" else ""}", if (m in table.quickest) Palette.Cta else Palette.Dim))
        }
        out += emptyList<Run>()
    }
    out += listOf(r("  Colours: ", Palette.Dim), r("green 90%+", Palette.Green), r(" · ", Palette.Dim), r("blue 70%+", Palette.Blue), r(" · ", Palette.Dim), r("amber 40%+", Palette.Orange), r(" · ", Palette.Dim), r("red below", Palette.Red))
    wrapText("A lead counts when it is at least ${Math.round(CustomCompare.MARGIN * 100)} points and a whole case; less is \"about equal\". Only what a suite measures is judged: there is no coding or agentic suite yet.", (width - 4).coerceAtLeast(20)).forEach { out += listOf(r("  $it", Palette.Dim)) }
    return out
}

/** ★ for a clear leader, ≈ for a model level with the best when nobody leads clearly, nothing otherwise. */
private fun marker(res: CustomCompare.Result, model: String): String = when {
    res.compared < 2 -> ""
    !res.equal && model in res.leaders -> "★"
    res.equal && model in res.level -> "≈"
    else -> ""
}
