package com.arcana.brain.app.screens

import com.arcana.brain.core.eval.EvalCase
import com.arcana.brain.core.eval.EvalCatalog

/** A row of the Run page's tree: a suite ([case] null: its node, which can be opened) or one case inside an opened suite. */
internal class SuiteRow(val info: EvalCatalog.SuiteInfo, val case: EvalCase?) {
    val inside: Boolean get() = case != null
}

/** The Run tree: [head] (the row that runs everything, never opened), then every suite; an opened suite is followed by its cases. */
internal fun suiteRows(head: EvalCatalog.SuiteInfo, suites: List<EvalCatalog.SuiteInfo>, open: Collection<String>): List<SuiteRow> =
    listOf(SuiteRow(head, null)) + suites.flatMap { s -> listOf(SuiteRow(s, null)) + (if (s.name in open) s.cases.map { SuiteRow(s, it) } else emptyList()) }

/** How a case is named in the ticked set: ids are only unique inside a suite. */
internal fun tickKey(suite: String, caseId: String) = "$suite\u0000$caseId"

/** 0 nothing of the suite is ticked, 1 some of its cases, 2 all of them. */
internal fun tickState(info: EvalCatalog.SuiteInfo, ticks: Collection<String>): Int {
    val n = info.cases.count { tickKey(info.name, it.id) in ticks }
    return if (n == 0) 0 else if (n == info.cases.size) 2 else 1
}

/** Space on a suite: all its cases get ticked, or unticked when they all were. */
internal fun toggleSuite(info: EvalCatalog.SuiteInfo, ticks: MutableList<String>) {
    val keys = info.cases.map { tickKey(info.name, it.id) }
    if (tickState(info, ticks) == 2) ticks.removeAll(keys.toSet()) else ticks.addAll(keys.filter { it !in ticks })
}

/**
 * What the ticks ask to run: the suites with something ticked (in list order) and the ticked case ids; the ids are empty when every one of those suites is
 * ticked whole, so that it runs, and is saved, as a whole suite.
 */
internal fun tickedRun(suites: List<EvalCatalog.SuiteInfo>, ticks: Collection<String>): Pair<List<String>, List<String>> {
    val touched = suites.filter { tickState(it, ticks) > 0 }
    val whole = touched.all { tickState(it, ticks) == 2 }
    return touched.map { it.name } to (if (whole) emptyList() else touched.flatMap { s -> s.cases.filter { tickKey(s.name, it.id) in ticks }.map { it.id } })
}
