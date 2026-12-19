package com.arcana.brain.core.eval

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The screen says what to do next (proposal 0021): a user cannot know the order of run, check and top-up, so each state of the saved runs has its advice. */
class EvalAdviceTest {
    private fun res(id: String, passes: Int, runs: Int = 3) = CaseResult(id, EvalLevel.TOOLS, passes == runs, passes.toDouble() / runs, "$passes/$runs", runs, passes, millis = 1000)
    private fun run(model: String, suite: String, at: String, harness: String, vararg r: CaseResult) =
        EvalRun(suite, model, at, r.toList(), setup = "reasoning default · sampling model defaults · context 8192 tokens · prompt aaaaaa", harness = harness)
    private val suites = mapOf("s" to listOf(EvalCase("a", EvalLevel.TOOLS, "p"), EvalCase("b", EvalLevel.TOOLS, "p")), "t" to listOf(EvalCase("c", EvalLevel.TOOLS, "p")))
    private val now = HarnessPrint("t1", "p1", "l1", "b1")

    @Test fun withNothingRunTheFirstStepIsToRunTheHeadlineSet() {
        val a = EvalAdvice.next(emptyList(), suites, now)
        assertEquals(1, a.size)
        assertEquals("n", a.single().key); assertTrue(a.single().urgent); assertTrue("headline" in a.single().text)
    }

    @Test fun aChangedPromptTextAloneAdvisesTheCheck() {
        val old = "tools t1 · prompts p0 · limits l1 · build b1"
        val advice = EvalAdvice.next(listOf(run("m", "s", "2026-12-01T10-00-00", old, res("a", 3), res("b", 3))), suites, now)
        assertTrue(advice.any { it.key == "k" && it.urgent && "prompts" in it.text }, advice.toString())
    }

    @Test fun aStoppedRunComesFirst() {
        val a = EvalAdvice.next(emptyList(), suites, now, unfinished = 1)
        assertEquals("u", a.first().key)
    }

    @Test fun whenTheToolsPromptsOrLimitsChangedTheCheckIsAdvised_aNewBuildAloneIsNot() {
        val old = "tools t0 · prompts p1 · limits l1 · build b0"
        val r = run("m", "s", "2026-12-01T10-00-00", old, res("a", 3), res("b", 3))
        val changed = EvalAdvice.next(listOf(r, run("m", "t", "2026-12-01T10-10-00", old, res("c", 3))), suites, now)
        assertTrue(changed.any { it.key == "k" && it.urgent && "tools" in it.text }, changed.toString())
        val buildOnly = "tools t1 · prompts p1 · limits l1 · build b0"
        val same = EvalAdvice.next(listOf(run("m", "s", "2026-12-01T10-00-00", buildOnly, res("a", 3), res("b", 3)), run("m", "t", "2026-12-01T10-10-00", buildOnly, res("c", 3))), suites, now)
        assertTrue(same.none { it.key == "k" }, same.toString())
        assertEquals("", same.single().key); assertTrue("Nothing to do" in same.single().text)
    }

    @Test fun aModelWithoutARunOfAHeadlineSuiteAndAnInstalledModelNeverRunAreSaid() {
        val h = now.encode()
        val a = EvalAdvice.next(listOf(run("m", "s", "2026-12-01T10-00-00", h, res("a", 3), res("b", 3))), suites, now, installed = listOf("m", "fresh:7b"))
        assertTrue(a.any { "no run of t" in it.text && it.key == "n" }, a.toString())
        assertTrue(a.any { "fresh:7b" in it.text }, a.toString())
    }

    @Test fun closeHeadlineCasesAreSaidWithTheKeyThatAddsAttempts() {
        val h = now.encode()
        // three models, case a: 3/3, 1/3, 0/3 -> p about 0.1: close, not proven
        val runs = listOf(
            run("big", "s", "2026-12-01T10-00-00", h, res("a", 3), res("b", 3)), run("mid", "s", "2026-12-01T10-10-00", h, res("a", 1), res("b", 3)), run("small", "s", "2026-12-01T10-20-00", h, res("a", 0), res("b", 3)),
            run("big", "t", "2026-12-01T11-00-00", h, res("c", 3)), run("mid", "t", "2026-12-01T11-10-00", h, res("c", 3)), run("small", "t", "2026-12-01T11-20-00", h, res("c", 3)),
        )
        val a = EvalAdvice.next(runs, suites, now)
        assertTrue(a.any { it.key == "t" && "close" in it.text }, a.toString())
    }

    @Test fun noMoreAttemptsAreAdvisedOnceEveryRunHasItsFive_evenIfTheCaseIsStillClose() {
        val h = now.encode()
        // the same close case, but every run has its 5 attempts and the cases that passed only some are already at 5: a top-up would ask nothing
        val runs = listOf(
            run("big", "s", "2026-12-01T10-00-00", h, res("a", 5, 5), res("b", 5, 5)), run("mid", "s", "2026-12-01T10-10-00", h, res("a", 3, 5), res("b", 5, 5)), run("small", "s", "2026-12-01T10-20-00", h, res("a", 2, 5), res("b", 5, 5)),
            run("big", "t", "2026-12-01T11-00-00", h, res("c", 5, 5)), run("mid", "t", "2026-12-01T11-10-00", h, res("c", 5, 5)), run("small", "t", "2026-12-01T11-20-00", h, res("c", 5, 5)),
        )
        assertTrue(EvalAdvice.next(runs, suites, now).none { it.key == "t" })
    }
}
