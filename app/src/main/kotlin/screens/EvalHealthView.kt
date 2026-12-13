package com.arcana.brain.app.screens

import com.arcana.brain.core.eval.Advice
import com.arcana.brain.core.eval.EvalCase
import com.arcana.brain.core.eval.EvalInsight
import com.arcana.brain.core.eval.EvalRun
import com.arcana.brain.app.design.*
import com.idea.ink.theme.*
import com.idea.ink.ui.*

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
