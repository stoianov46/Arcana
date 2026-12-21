package com.arcana.brain.core.eval

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EvalFillTest {
    private val setup = "reasoning default · sampling model defaults · context 8192 tokens · prompt aaaaaa"
    private val now = "tools 07cf01 · prompts fd32c1 · limits 880a5b · build 1"
    private val cases = listOf(EvalCase("a", EvalLevel.TOOLS, "p", tier = EvalTier.HEADLINE), EvalCase("b", EvalLevel.TOOLS, "p", tier = EvalTier.GUARD), EvalCase("c", EvalLevel.TOOLS, "p", tier = EvalTier.GUARD))
    private fun res(id: String) = CaseResult(id, EvalLevel.TOOLS, true, 1.0, "ok", 10)
    private fun run(at: String, ids: List<String>, model: String = "m", harness: String = now, setup: String = this.setup) =
        EvalRun("s", model, at, ids.map(::res), setup = setup, suiteHash = EvalSuite.fingerprint(cases.filter { it.id in ids }), harness = harness)

    @Test fun aNewModelAsksEveryCase() {
        val p = EvalFill.plan(emptyList(), "s", cases, "m", setup, now)
        assertNull(p.from); assertEquals(3, p.missing.size); assertEquals("", p.why)
    }

    @Test fun aSavedRunUnderTheSameConditionsAsksOnlyWhatItLacks() {
        val p = EvalFill.plan(listOf(run("2026-12-13T10-00-00", listOf("a"))), "s", cases, "m", setup, now)
        assertEquals("2026-12-13T10-00-00", p.from?.at); assertEquals(listOf("b", "c"), p.missing.map { it.id })
    }

    /** 2026-12-21: gemma4:31b's needle-depth timed out twice; the Range showed it as not run, but Run what is missing said nothing was missing. */
    @Test fun aCaseThatCouldNotRunIsMissing_andItsNewResultReplacesTheError() {
        val saved = EvalRun("s", "m", "2026-12-13T10-00-00", listOf(res("a"), res("b"), res("c").copy(passed = false, error = true)), setup = setup, suiteHash = EvalSuite.fingerprint(cases), harness = now)
        val p = EvalFill.plan(listOf(saved), "s", cases, "m", setup, now)
        assertEquals("2026-12-13T10-00-00", p.from?.at); assertEquals(listOf("c"), p.missing.map { it.id })
        val merged = EvalFill.merge(saved, saved.copy(results = listOf(res("c"))), cases)
        assertEquals(3, merged.results.size); assertTrue(merged.results.none { it.error })
    }

    @Test fun aRunMadeUnderOtherPromptsIsNotCompleted_andARunOfChangedCasesIsNot() {
        // only a prompt text changed (2026-12-18: the message sent when no tools are left): the saved run cannot be completed, every case is asked again
        val other = EvalFill.plan(listOf(run("2026-12-13T10-00-00", listOf("a"), harness = "tools 07cf01 · prompts 000000 · limits 880a5b · build 1")), "s", cases, "m", setup, now)
        assertNull(other.from); assertEquals(3, other.missing.size); assertTrue("prompts" in other.why, other.why)
        // a case of the suite changed (its budget, its check): the run's suite hash no longer fits
        val changed = cases.map { if (it.id == "a") it.copy(prompt = "another prompt") else it }
        val p = EvalFill.plan(listOf(run("2026-12-13T10-00-00", listOf("a"))), "s", changed, "m", setup, now)
        assertNull(p.from); assertEquals(3, p.missing.size)
    }

    /** 2026-12-19: two ladder rungs were removed and skill-long reworded, and Run what is missing then planned no ladders or skills run for any model (the whole-suite hash differed). */
    @Test fun aRunWithKeyedResults_dropsRemovedCases_andAsksAgainOnlyTheReworded() {
        val old = cases + EvalCase("gone", EvalLevel.TOOLS, "p", tier = EvalTier.GUARD)
        val ids = listOf("a", "b", "gone")
        val saved = EvalRun("s", "m", "2026-12-13T10-00-00", ids.map { id -> res(id).copy(ask = CaseKeys.ask(old.first { it.id == id })) }, setup = setup, suiteHash = EvalSuite.fingerprint(old.filter { it.id in ids }), harness = now)
        val today = cases.map { if (it.id == "b") it.copy(prompt = "reworded") else it }
        val p = EvalFill.plan(listOf(saved), "s", today, "m", setup, now)
        assertEquals("2026-12-13T10-00-00", p.from?.at, p.why)
        assertEquals(listOf("b", "c"), p.missing.map { it.id }, "the reworded case and the new one; the removed one is not asked")
        // after the merge the run fits today's cases: nothing is missing, and more attempts may be added to it
        val extra = EvalRun("s", "m", "2026-12-19T09-00-00", listOf("b", "c").map { id -> res(id).copy(ask = CaseKeys.ask(today.first { it.id == id })) }, setup = setup, harness = now)
        val merged = EvalFill.merge(saved, extra, today)
        assertTrue(EvalFill.plan(listOf(merged), "s", today, "m", setup, now).complete)
        assertEquals(EvalSuite.fingerprint(today.filter { c -> merged.results.any { it.id == c.id } }), merged.suiteHash)
    }

    @Test fun aCompleteRunAsksNothing() {
        assertTrue(EvalFill.plan(listOf(run("2026-12-13T10-00-00", listOf("a", "b", "c"))), "s", cases, "m", setup, now).complete)
    }

    @Test fun aRunMadeUnderOtherToolsIsNotCompleted_afreshRunWithTheReason() {
        val p = EvalFill.plan(listOf(run("2026-12-13T10-00-00", listOf("a"), harness = "tools fceaa8 · prompts fd32c1 · limits 880a5b · build 1")), "s", cases, "m", setup, now)
        assertNull(p.from); assertEquals(3, p.missing.size); assertTrue("tools" in p.why && "2026-12-13" in p.why, p.why)
    }

    @Test fun anotherSamplingOrModelIsNotTheSameVariant() {
        val other = run("2026-12-13T10-00-00", listOf("a"), setup = setup.replace("model defaults", "T0.5"))
        assertTrue("setup" in EvalFill.plan(listOf(other), "s", cases, "m", setup, now).why)
        assertEquals("", EvalFill.plan(listOf(run("2026-12-13T10-00-00", listOf("a"), model = "x")), "s", cases, "m", setup, now).why)
    }

    @Test fun theLatestRunThatMayBeCompletedWins() {
        val ok = run("2026-12-12T10-00-00", listOf("a", "b"))
        val bad = run("2026-12-13T10-00-00", listOf("a"), harness = "tools fceaa8 · prompts fd32c1 · limits 880a5b · build 1")
        assertEquals("2026-12-12T10-00-00", EvalFill.plan(listOf(ok, bad), "s", cases, "m", setup, now).from?.at)
    }

    @Test fun theMergedRunIsLikeARunOfAllItsCases_soMoreAttemptsWorkOnIt() {
        val from = run("2026-12-13T10-00-00", listOf("a"))
        val extra = EvalRun("s", "m", "2026-12-14T09-00-00", listOf(res("b"), res("c")), setup = setup, judge = "j", harness = now)
        val merged = EvalFill.merge(from, extra, cases)
        assertEquals(listOf("a", "b", "c"), merged.results.map { it.id }); assertEquals("2026-12-13T10-00-00", merged.at)
        assertNull(EvalTopUp.mismatch(merged, "m", setup, EvalSuite.fingerprint(cases), now))
        assertTrue(EvalFill.plan(listOf(merged), "s", cases, "m", setup, now).complete)
    }

    @Test fun aSuiteWithoutAModelIsCompleteWhenItsCasesAreThere() {
        val r = EvalRun("s", "none", "2026-12-13T10-00-00", cases.map { res(it.id) }, suiteHash = EvalSuite.fingerprint(cases))
        assertTrue(EvalFill.plan(listOf(r), "s", cases, "none", "", "").complete)
        assertTrue("cases" in EvalFill.plan(listOf(r.copy(suiteHash = "zz")), "s", cases, "none", "", "").why)
    }
}
