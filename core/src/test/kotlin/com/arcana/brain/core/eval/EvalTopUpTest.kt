package com.arcana.brain.core.eval

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EvalTopUpTest {
    private val fixture = mapOf("A.md" to "# A\n\nhello\n")
    private fun case(id: String, level: String = EvalLevel.TOOLS) = EvalCase(id, level, "go", fixture, EvalExpect(answerContains = listOf("yes")))
    private fun result(id: String, runs: Int, passes: Int, extra: CaseResult.() -> CaseResult = { this }) =
        CaseResult(id, EvalLevel.TOOLS, passes == runs, passes.toDouble() / runs, if (runs > 1) "$passes/$runs: why" else "why", runs, passes, millis = 10, tokens = 5).extra()

    @Test fun onlyCasesBelowTheTargetThatCanBeAskedAgainNeedMore() {
        val cases = listOf(case("one"), case("three"), case("skip"), case("err"), case("find", EvalLevel.RETRIEVAL))
        val results = listOf(result("one", 1, 1), result("three", 3, 2), result("skip", 1, 0) { copy(skipped = true) }, result("err", 1, 0) { copy(skipped = true, error = true) }, result("find", 1, 1))
        assertEquals(listOf("one" to 4, "three" to 2), EvalTopUp.missing(results, cases, 5).map { it.first.id to it.second })
        assertTrue(EvalTopUp.missing(results, cases, 3).map { it.first.id } == listOf("one"))
    }

    @Test fun mergingAddsAttemptsPassesAndTheMeanScore() {
        val m = EvalTopUp.merge(result("c", 3, 3), result("c", 2, 1))
        assertEquals(5, m.runs); assertEquals(4, m.passes); assertFalse(m.passed)
        assertEquals(0.8, m.score, 1e-9)
        assertEquals("4/5: why", m.detail)
        assertEquals(20, m.millis); assertEquals(10, m.tokens)
    }

    @Test fun aTopUpIsAskedForTheMissingAttemptsOnly_andAnErrorAddsNothing() {
        var asked = 0
        val model = EvalModel { _, _ -> asked++; EvalReply("yes") }
        val cases = listOf(case("a"), case("b"))
        val out = EvalTopUp.apply(listOf(result("a", 1, 0), result("b", 2, 2)), cases, 3, model)
        assertEquals(3, out[0].runs); assertEquals(2, out[0].passes)   // 1 old (failed) + 2 new (passed)
        assertEquals(3, out[1].runs); assertEquals(3, out[1].passes)
        assertTrue(asked >= 3)
    }

    @Test fun onlyTheSameConditionsMayBeAddedTogether() {
        val run = EvalRun("s", "m", "2026-12-07T10-00-00", emptyList(), setup = "reasoning high · parallel 2", suiteHash = "abc")
        assertTrue(EvalTopUp.sameConditions(run, "m", "reasoning high", "abc"))
        assertFalse(EvalTopUp.sameConditions(run, "m", "reasoning low", "abc"))
        assertFalse(EvalTopUp.sameConditions(run, "m", "reasoning high", "other"))
        assertFalse(EvalTopUp.sameConditions(run.copy(suiteHash = ""), "m", "reasoning high", ""))
    }
}
