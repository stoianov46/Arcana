package com.arcana.brain.core.eval

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EvalCheckTest {
    private fun result(id: String, passes: Int, runs: Int = 2, ask: String = "a-$id") = CaseResult(id, EvalLevel.TOOLS, passes == runs, 1.0, "", runs = runs, passes = passes, ask = ask)
    private fun run(vararg r: CaseResult, at: String = "2026-12-12T10-00-00") = EvalRun("s", "m", at, r.toList())
    private fun ids(n: Int) = (1..n).map { "c$it" }

    @Test fun nothingChangedIsATieWithNothingMoved() {
        val rs = ids(10).map { result(it, 1) }
        val report = EvalCheck.compare(listOf(run(*rs.toTypedArray())), listOf(run(*rs.toTypedArray(), at = "2026-12-12T11-00-00")))
        assertTrue(report.moved.isEmpty()); assertEquals(EvalInsight.Call.TIE, report.all.call)
    }

    @Test fun sixCasesThatGoFromNoneToAllPassedAreAWin() {
        val before = ids(10).map { result(it, 0) }
        val now = ids(10).mapIndexed { i, id -> result(id, if (i < 6) 2 else 0) }
        val report = EvalCheck.compare(listOf(run(*before.toTypedArray())), listOf(run(*now.toTypedArray(), at = "2026-12-12T11-00-00")))
        assertEquals(6, report.moved.size); assertTrue(report.moved.all { it.better }); assertEquals(EvalInsight.Call.FIRST, report.all.call)
    }

    @Test fun aCaseAskedDifferentlyIsNotComparedAndANewOneIsListed() {
        val before = listOf(result("a", 0), result("b", 2))
        val now = listOf(result("a", 2, ask = "other"), result("b", 2), result("new", 2))
        val report = EvalCheck.compare(listOf(run(*before.toTypedArray())), listOf(run(*now.toTypedArray(), at = "2026-12-12T11-00-00")))
        assertEquals(listOf("s/a"), report.changedCases); assertEquals(listOf("s/new"), report.newCases)
        assertTrue(report.moved.isEmpty()); assertEquals(1, report.all.n)
    }

    @Test fun heldOutCasesAreJudgedOnTheirOwn() {
        val before = ids(4).map { result(it, 0) }
        val now = ids(4).map { result(it, 2) }
        val report = EvalCheck.compare(listOf(run(*before.toTypedArray())), listOf(run(*now.toTypedArray(), at = "2026-12-12T11-00-00")), holdoutIds = setOf("s/c1", "s/c2"))
        assertNotNull(report.holdout); assertEquals(2, report.holdout!!.n); assertEquals(4, report.all.n)
        assertNull(EvalCheck.compare(listOf(run(*before.toTypedArray())), listOf(run(*now.toTypedArray(), at = "x"))).holdout)
    }
}
