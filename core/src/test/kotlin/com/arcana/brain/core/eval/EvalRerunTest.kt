package com.arcana.brain.core.eval

import com.arcana.brain.core.AppConfig
import com.arcana.brain.core.Sampling
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EvalRerunTest {
    private fun case(id: String) = EvalCase(id = id, level = EvalLevel.TOOLS, prompt = "do $id")
    private fun suite(vararg ids: String) = EvalSuite("s", ids.map { case(it) })
    private fun res(id: String, ok: Boolean, error: Boolean = false, skipped: Boolean = false) = CaseResult(id, EvalLevel.TOOLS, ok, if (ok) 1.0 else 0.0, if (ok) "ok" else "no", skipped = skipped || error, error = error)
    private fun run(suite: EvalSuite, results: List<CaseResult>, at: String = "2026-12-08T10-00-00", model: String = "m:1b", setup: String = "reasoning high · sampling model defaults · context model default · prompt abc123", hash: String = EvalSuite.fingerprint(suite.cases)) =
        EvalRun(suite.name, model, at, results, setup = setup, suiteHash = hash)

    @Test fun `what did not pass is asked again, what passed is kept`() {
        val su = suite("a", "b", "c", "d")
        val r = run(su, listOf(res("a", true), res("b", false), res("c", false, error = true), res("d", false, skipped = true)))
        val item = EvalRerun.plan(listOf(r), { su }, "").single().let { it }
        // the prompt print in the setup is of "", not of abc123: refused, so use a run with the real print
        assertEquals("the system prompt changed since: run the suite again in full", item.problem)
        val ok = run(su, r.results, setup = "reasoning high · sampling model defaults · context model default · prompt ${EvalSetup.promptPrint("")}")
        val i = EvalRerun.plan(listOf(ok), { su }, "").single()
        assertNull(i.problem)
        assertEquals(listOf("b", "c", "d"), i.failed.map { it.id })
        assertEquals(listOf("a"), i.kept.map { it.id })
        assertEquals("1 failed · 1 skipped · 1 could not run", i.failedWords())
        assertEquals("m:1b", i.model); assertEquals("high", i.level)
    }

    @Test fun `a changed suite, a missing suite, a search-only run and a clean run are refused with a reason`() {
        val su = suite("a", "b")
        val p = EvalSetup.promptPrint("")
        val setup = "reasoning off · sampling model defaults · context model default · prompt $p"
        val failing = listOf(res("a", true), res("b", false))
        assertTrue(EvalRerun.plan(listOf(run(su, failing, setup = setup)), { suite("a", "b", "x") }, "").single().problem!!.contains("changed since"))
        assertTrue(EvalRerun.plan(listOf(run(su, failing, setup = setup)), { null }, "").single().problem!!.contains("cannot be read"))
        assertTrue(EvalRerun.plan(listOf(run(su, failing, setup = setup, model = "none")), { su }, "").single().problem!!.contains("only searches"))
        assertTrue(EvalRerun.plan(listOf(run(su, listOf(res("a", true), res("b", true)), setup = setup)), { su }, "").single().problem!!.contains("nothing failed"))
        assertTrue(EvalRerun.plan(listOf(run(su, failing, setup = setup)), { su }, "another prompt").single().problem!!.contains("system prompt"))
    }

    @Test fun `only the newest run of the same test is offered`() {
        val su = suite("a", "b")
        val bad = listOf(res("a", false), res("b", true))
        val old = run(su, bad, at = "2026-12-01T10-00-00")
        val new = run(su, bad, at = "2026-12-02T10-00-00")
        val other = run(su, bad, at = "2026-12-03T10-00-00", model = "n:2b")
        val clean = run(su, listOf(res("a", true), res("b", true)), at = "2026-12-04T10-00-00", model = "k:3b")
        val latest = EvalRerun.latestWithFailures(listOf(old, new, other, clean))
        assertEquals(listOf(new.at, other.at), latest.map { it.at })
        assertFalse(EvalRerun.hasFailures(clean))
    }

    @Test fun `a saved setup is restored exactly`() {
        val base = AppConfig()
        val sampled = EvalSetup.restore(base, "reasoning low · sampling temperature 0.7 top_p 0.8 top_k 20 · context 8192 tokens · prompt abc")
        assertEquals("low", sampled.thinking); assertEquals(Sampling.CUSTOM, sampled.samplingMode)
        assertEquals(0.7, sampled.temperature); assertEquals(0.8, sampled.topP); assertEquals(20, sampled.topK); assertNull(sampled.minP); assertEquals(8192, sampled.contextTokens)
        val own = EvalSetup.restore(base.copy(samplingMode = Sampling.CUSTOM, contextTokens = 4096), "reasoning off · sampling model defaults · context model default · prompt abc")
        assertEquals(Sampling.MODEL, own.samplingMode); assertEquals(0, own.contextTokens); assertEquals("off", own.thinking)
        // restoring a setup written from a config gives the same text again: a rerun is the same variant
        val again = EvalSetup.describe(sampled)
        assertEquals(again, EvalSetup.describe(EvalSetup.restore(base, again)))
        assertEquals("abc", EvalSetup.promptOf("reasoning low · prompt abc"))
    }

    @Test fun `a recheck asks the chosen cases, carries the rest over, and does not mind a changed system prompt`() {
        val su = suite("a", "b", "c")
        val r = run(su, listOf(res("a", true), res("b", true), res("c", false)))
        val item = EvalRerun.recheck(r, setOf("a", "c"), { su })
        assertNull(item.problem)
        assertEquals(listOf("a", "c"), item.failed.map { it.id })
        assertEquals(listOf("b"), item.kept.map { it.id })
        assertEquals("nothing to check again", EvalRerun.recheck(r, emptySet(), { su }).problem)
        assertEquals("the suite s cannot be read now", EvalRerun.recheck(r, setOf("a"), { null }).problem)
        assertEquals("the cases of s changed since: run the suite again in full", EvalRerun.recheck(r.copy(suiteHash = "old"), setOf("a"), { su }).problem)
    }
}
