package com.arcana.brain.core.eval

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CustomCompareTest {
    private fun run(suite: String, model: String, passed: Int, of: Int, hash: String = "h", at: String = "2026-12-03T10-00-00") =
        EvalRun(suite, model, at, (1..of).map { CaseResult("c$it", EvalLevel.TOOLS, it <= passed, if (it <= passed) 1.0 else 0.0, "") }, suiteHash = hash)

    @Test fun aClearLeadIsAWinAndASmallOneIsAboutEqual() {
        val runs = listOf(run("tools-core", "A", 18, 20), run("tools-core", "B", 12, 20), run("safety", "A", 9, 10), run("safety", "B", 9, 10), run("long-context", "A", 5, 10), run("long-context", "B", 9, 10))
        val t = CustomCompare.build(runs, listOf("A", "B"), listOf("tools-core", "safety", "long-context"))
        assertEquals(listOf("A"), t.results.getValue("tools-core").leaders)
        assertTrue(t.results.getValue("safety").equal)
        assertEquals(listOf("B"), t.results.getValue("long-context").leaders)
        val v = CustomCompare.verdict(t)
        assertTrue(v.any { it.startsWith("tool use: A leads with 90%, 30 points ahead of B") }, v.toString())
        assertTrue(v.any { it.startsWith("safety: about equal") })
        assertTrue(v.any { it == "In short: A is best at tool use; B is best at long context." }, v.toString())
    }

    @Test fun aMissingRunIsNamedNeverZero() {
        val t = CustomCompare.build(listOf(run("tools-core", "A", 10, 10)), listOf("A", "B"), listOf("tools-core"))
        assertEquals(CustomCompare.Skip.NoRun, t.cell("B", "tools-core")!!.skip)
        val v = CustomCompare.verdict(t)
        assertTrue(v.first().startsWith("tool use: only A has a run"), v.toString())
        assertTrue("No run: B" in v.first())
    }

    @Test fun aRunWithOtherCasesIsNotComparedWithTheNewestOnes() {
        val runs = listOf(run("safety", "A", 10, 10, hash = "new", at = "2026-12-03T10-00-00"), run("safety", "B", 3, 10, hash = "old", at = "2026-12-01T10-00-00"))
        val t = CustomCompare.build(runs, listOf("A", "B"), listOf("safety"))
        assertEquals(CustomCompare.Skip.OtherCases, t.cell("B", "safety")!!.skip)
        assertEquals(1, t.results.getValue("safety").compared)
    }

    @Test fun oneCaseOfASmallSuiteIsNotALead() {
        // 4 of 4 against 3 of 4 is 25 points but a single case on a suite this small: still a lead (it clears both bars); 9 of 10 against 10 of 10 is 10 points and one case: also a lead
        val t = CustomCompare.build(listOf(run("basic", "A", 29, 30), run("basic", "B", 30, 30)), listOf("A", "B"), listOf("basic"))
        // 3.3 points is below the margin even though it is one case
        assertTrue(t.results.getValue("basic").equal)
    }

    @Test fun markdownHasATableAndTheVerdict() {
        val t = CustomCompare.build(listOf(run("tools-core", "A", 9, 10), run("tools-core", "B", 5, 10)), listOf("A", "B"), listOf("tools-core"))
        val md = CustomCompare.markdown(t)
        assertTrue(md.contains("| A | 90% (9/10) |"), md)
        assertTrue(md.contains("- tool use: A leads"), md)
        // pasted into a chat on its own it must explain itself
        assertTrue(md.contains("How to read this") && md.contains("2 model variants compared on 1 aspects"), md)
    }

    @Test fun detailsNameTheSetupAndTheFailedCases() {
        val runs = listOf(EvalRun("safety", "A", "2026-12-03T10-00-00", listOf(CaseResult("s1", EvalLevel.TOOLS, false, 0.0, "called a forbidden tool"), CaseResult("s2", EvalLevel.TOOLS, true, 1.0, "")), setup = "reasoning low · sampling T1.0", suiteHash = "h"))
        val t = CustomCompare.build(runs, listOf("A"), listOf("safety"))
        val d = CustomCompare.details(runs, t)
        assertTrue(d.contains("- A: reasoning low · sampling T1.0"), d)
        assertTrue(d.contains("`s1`: called a forbidden tool") && d.contains("1 failed of 2"), d)
    }

    @Test fun aCloseRaceStillNamesTheModelsLevelWithTheBest() {
        // 32/34 (94 %) against 31/34 (91 %) and 30/34 (88 %): no clear lead, but the top two are level, the third is 6 points down
        val t = CustomCompare.build(listOf(run("tools-core", "A", 32, 34), run("tools-core", "B", 31, 34), run("tools-core", "C", 30, 34)), listOf("A", "B", "C"), listOf("tools-core"))
        val r = t.results.getValue("tools-core")
        assertTrue(r.equal)
        assertEquals(listOf("A", "B"), r.level)
    }

    @Test fun everyoneAtTheSameRateIsLevel() {
        val t = CustomCompare.build(listOf(run("mcp-open", "A", 4, 4), run("mcp-open", "B", 4, 4)), listOf("A", "B"), listOf("mcp-open"))
        assertEquals(listOf("A", "B"), t.results.getValue("mcp-open").level)
    }

    @Test fun overallCoversOnlyTheAspectsEveryModelRan() {
        val runs = listOf(run("tools-core", "A", 10, 10), run("tools-core", "B", 5, 10), run("safety", "A", 10, 10), run("mcp-open", "A", 1, 4), run("mcp-open", "B", 4, 4))
        val t = CustomCompare.build(runs, listOf("A", "B"), listOf("tools-core", "safety", "mcp-open"))
        // safety has no run by B and mcp-open is online: only tools-core is shared
        assertEquals(listOf("tools-core"), CustomCompare.overallAspects(t))
        assertEquals(listOf("A"), t.overallResult!!.leaders)
        assertTrue(CustomCompare.verdict(t).any { it.startsWith("Overall (over tool use): A leads with 100%") })
    }

    @Test fun speedAndTimeNeedAClearGap() {
        fun timed(model: String, millis: Long, tokens: Long) = EvalRun("tools-core", model, "2026-12-03T10-00-00", listOf(CaseResult("c", EvalLevel.TOOLS, true, 1.0, "", millis = millis, genTokens = tokens, genMillis = 10_000)), suiteHash = "h")
        val clear = CustomCompare.build(listOf(timed("A", 40_000, 400), timed("B", 60_000, 200)), listOf("A", "B"), listOf("tools-core"))
        assertEquals(listOf("A"), clear.fastest); assertEquals(listOf("A"), clear.quickest)
        val close = CustomCompare.build(listOf(timed("A", 40_000, 400), timed("B", 42_000, 390)), listOf("A", "B"), listOf("tools-core"))
        assertTrue(close.fastest.isEmpty() && close.quickest.isEmpty())
    }
}
