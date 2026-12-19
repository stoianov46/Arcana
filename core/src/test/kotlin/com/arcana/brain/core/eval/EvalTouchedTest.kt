package com.arcana.brain.core.eval

import kotlin.test.Test
import kotlin.test.assertEquals

class EvalTouchedTest {
    private val cases = listOf(EvalCase("a", EvalLevel.TOOLS, "p"), EvalCase("b", EvalLevel.TOOLS, "p"))
    private fun res(id: String, detail: String = "ok") = CaseResult(id, EvalLevel.TOOLS, detail == "ok", 1.0, detail, 10)
    private fun run(at: String, model: String, results: List<CaseResult>, hash: String = EvalSuite.fingerprint(cases.filter { c -> c.id in results.map { it.id } }), setup: String = "reasoning default · sampling model defaults") =
        EvalRun("s", model, at, results, setup = setup, suiteHash = hash)

    @Test fun aRunOfTheSameCasesWithNothingLostIsNotTouched() {
        assertEquals(emptyList(), EvalTouched.of(listOf(run("2026-12-17T10-00-00", "m", listOf(res("a"), res("b")))), { cases }).map { it.model })
    }

    @Test fun aRunOfOtherCasesIsTouched() {
        val t = EvalTouched.of(listOf(run("2026-12-17T10-00-00", "m", listOf(res("a"), res("b")), hash = "old")), { cases })
        assertEquals(listOf("m"), t.map { it.model }); assertEquals("default", t.single().level)
    }

    @Test fun aCaseLostAtTheStepLimitTouchesItsRunButTheFixedTextDoesNot() {
        val lost = "never answered: it used its 6 steps and gave no answer without tools"
        val fixed = "never answered: it used its 6 steps, and the tools were taken away and asked again, but it still gave no answer"
        assertEquals(1, EvalTouched.of(listOf(run("2026-12-17T10-00-00", "m", listOf(res("a"), res("b", lost)))), { cases }).size)
        assertEquals(0, EvalTouched.of(listOf(run("2026-12-18T10-00-00", "m", listOf(res("a"), res("b", fixed)))), { cases }).size)
    }

    @Test fun onlyTheNewestRunOfAModelAndReasoningCounts() {
        val lost = "never answered: it used its 6 steps and gave no answer without tools"
        val runs = listOf(run("2026-12-17T10-00-00", "m", listOf(res("a"), res("b", lost))), run("2026-12-18T10-00-00", "m", listOf(res("a"), res("b"))))
        assertEquals(0, EvalTouched.of(runs, { cases }).size)
    }

    @Test fun eachReasoningLevelIsItsOwnRun() {
        val lost = "never answered: it used its 6 steps and gave no answer without tools"
        val runs = listOf(run("2026-12-17T10-00-00", "m", listOf(res("b", lost)), setup = "reasoning high · sampling x"), run("2026-12-18T10-00-00", "m", listOf(res("a"))))
        assertEquals(listOf("high"), EvalTouched.of(runs, { cases }).map { it.level })
    }

    @Test fun onlyTheChangedCaseOfARunIsAsked() {
        val a = cases[0]; val b = cases[1]
        val results = listOf(
            CaseResult("a", EvalLevel.TOOLS, true, 1.0, "ok", 10, ask = CaseKeys.ask(a), expect = CaseKeys.expect(a)),
            CaseResult("b", EvalLevel.TOOLS, true, 1.0, "ok", 10, ask = "old", expect = CaseKeys.expect(b)),
        )
        val t = EvalTouched.of(listOf(run("2026-12-17T10-00-00", "m", results)), { cases })
        assertEquals(setOf("b"), t.single().ask)
    }

    @Test fun staleFailuresAreAskedAndPassedUnchangedCasesAreNot() {
        val a = cases[0]; val b = cases[1]
        val results = listOf(
            CaseResult("a", EvalLevel.TOOLS, true, 1.0, "ok", 10, ask = CaseKeys.ask(a), expect = CaseKeys.expect(a)),
            CaseResult("b", EvalLevel.TOOLS, false, 0.0, "wrong", 10, ask = CaseKeys.ask(b), expect = CaseKeys.expect(b)),
        )
        val r = run("2026-12-17T10-00-00", "m", results)
        assertEquals(emptyList(), EvalTouched.of(listOf(r), { cases }).map { it.model })
        assertEquals(setOf("b"), EvalTouched.of(listOf(r), { cases }, { setOf("b") }).single().ask)
    }
}
