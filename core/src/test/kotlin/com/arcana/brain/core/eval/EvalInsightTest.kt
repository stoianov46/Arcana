package com.arcana.brain.core.eval

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EvalInsightTest {
    private fun res(id: String, passes: Int, runs: Int = 3, steps: Int = 0, calls: Int = 0) = CaseResult(id, EvalLevel.TOOLS, passes == runs, passes.toDouble() / runs, "$passes/$runs", runs, passes, millis = 1000, steps = steps, calls = calls)
    private fun run(model: String, vararg r: CaseResult, suite: String = "s") = EvalRun(suite, model, "2026-12-01T10-00-00", r.toList(), setup = "reasoning default · sampling model defaults · context 8192 tokens · prompt aaaaaa")
    private val ids = (1..30).map { "c$it" }

    @Test fun passAtOneAndPassAllSitSideBySide_andTheInconsistencyIsTheGap() {
        val r = run("m", res("a", 3, steps = 12, calls = 9), res("b", 2, steps = 15, calls = 12), res("c", 0, steps = 30, calls = 3))
        val rel = EvalInsight.reliability(r)
        assertEquals(3, rel.cases); assertEquals(9, rel.attempts)
        assertEquals((1.0 + 2 / 3.0 + 0.0) / 3, rel.passAt1, 1e-9)
        assertEquals(1 / 3.0, rel.passAll, 1e-9)
        assertEquals(1, rel.flaky)
        assertEquals(3, rel.k)
        assertEquals((12 + 15 + 30) / 9.0, rel.steps, 1e-9)
        assertEquals((9 + 12 + 3) / 9.0, rel.calls, 1e-9)
        assertEquals(5 / 9.0 - 1 / 3.0, rel.inconsistency, 1e-9)
    }

    @Test fun aGapOfThreePointsIsATie_aGapOfThirtyIsNot() {
        val base = ids.map { res(it, 3) }
        val oneSlip = ids.map { res(it, if (it == "c1") 2 else 3) }   // one case lost one attempt of three: about 1 point
        val tie = EvalInsight.paired(run("a", *base.toTypedArray()), run("b", *oneSlip.toTypedArray()))
        assertEquals(EvalInsight.Call.TIE, tie.call, "${tie.mean} ${tie.low}..${tie.high}")
        // about 3 points: one whole case lost out of 30 (0.033)
        val threePoints = ids.map { res(it, if (it == "c1") 0 else 3) }
        val p3 = EvalInsight.paired(run("a", *base.toTypedArray()), run("b", *threePoints.toTypedArray()))
        assertEquals(EvalInsight.Call.TIE, p3.call, "${p3.mean} ${p3.low}..${p3.high}")
        // 10 of 30 cases lost: 33 points, clearly worse
        val far = ids.map { res(it, if (it.removePrefix("c").toInt() <= 10) 0 else 3) }
        val clear = EvalInsight.paired(run("a", *base.toTypedArray()), run("b", *far.toTypedArray()))
        assertEquals(EvalInsight.Call.FIRST, clear.call, "${clear.mean} ${clear.low}..${clear.high}")
        assertEquals(10, clear.firstOnly); assertEquals(0, clear.secondOnly); assertEquals(20, clear.same)
        assertEquals(EvalInsight.Call.SECOND, EvalInsight.paired(run("b", *far.toTypedArray()), run("a", *base.toTypedArray())).call)
    }

    @Test fun tooFewCasesInCommonGiveNoVerdict() {
        val a = run("a", res("x", 3), res("y", 0)); val b = run("b", res("x", 0), res("y", 3))
        assertEquals(EvalInsight.Call.TOO_FEW, EvalInsight.paired(a, b).call)
        assertEquals(EvalInsight.Call.TOO_FEW, EvalInsight.paired(a, run("c", res("z", 1))).call)
    }

    @Test fun skippedAndUnrunnableCasesAreNotPaired() {
        val skipped = res("c1", 0).copy(skipped = true)
        val a = run("a", *(listOf(skipped) + ids.drop(1).map { res(it, 3) }).toTypedArray())
        val b = run("b", *ids.map { res(it, 3) }.toTypedArray())
        val p = EvalInsight.paired(a, b)
        assertEquals(29, p.n); assertEquals(EvalInsight.Call.TIE, p.call)
    }

    @Test fun healthSortsCasesIntoAlwaysNeverFlipsAndSeparates_andSuggestsTheTier() {
        val runs = listOf(
            run("m1", res("all", 3), res("none", 0), res("luck", 2), res("sep", 3)),
            run("m2", res("all", 3), res("none", 0), res("luck", 3), res("sep", 0)),
            run("m3", res("all", 3), res("none", 0), res("luck", 3), res("sep", 3)),
        )
        val cases = listOf("all", "none", "luck", "sep").map { EvalCase(it, EvalLevel.TOOLS, "p") }
        val h = EvalInsight.health(runs, mapOf("s" to cases)).associateBy { it.id }
        assertEquals(EvalInsight.Health.ALWAYS, h.getValue("all").health)
        assertEquals(EvalInsight.Health.NEVER, h.getValue("none").health)
        assertEquals(EvalInsight.Health.FLIPS, h.getValue("luck").health)
        assertEquals(EvalInsight.Health.SEPARATES, h.getValue("sep").health)
        assertEquals(EvalTier.GUARD, h.getValue("all").suggestedTier)
        assertEquals(EvalTier.HEADLINE, h.getValue("sep").suggestedTier)
        assertEquals(2 / 3.0, h.getValue("sep").separation, 1e-9)
        assertTrue(EvalInsight.report(h.values.toList(), emptyList()).any { "Never pass" in it })
    }

    @Test fun fewerThanThreeModelsAreTooFewToSay() {
        val runs = listOf(run("m1", res("a", 3)), run("m2", res("a", 3)))
        assertEquals(EvalInsight.Health.TOO_FEW, EvalInsight.health(runs, mapOf("s" to listOf(EvalCase("a", EvalLevel.TOOLS, "p")))).single().health)
    }

    @Test fun rankingPicksTheCaseThatOrdersTheModelsLikeTheWholeSet() {
        // four models of rising ability: 'hard' separates them all; 'easy' is passed by all
        val abilities = mapOf("m1" to 0, "m2" to 1, "m3" to 2, "m4" to 3)
        val runs = abilities.map { (m, a) -> run(m, res("easy", 3), res("hard", if (a >= 2) 3 else 0), res("mid", if (a >= 1) 3 else 0), res("top", if (a >= 3) 3 else 0)) }
        val cases = listOf("easy", "hard", "mid", "top").map { EvalCase(it, EvalLevel.TOOLS, "p") }
        val h = EvalInsight.health(runs, mapOf("s" to cases))
        val r = EvalInsight.ranking(runs, h)
        assertTrue(r.first().key != "s/easy", r.joinToString { it.key })
        assertEquals(1.0, r.last().correlation, 1e-9)
        assertEquals(1.0, EvalInsight.spearman(listOf(1.0, 2.0, 3.0), listOf(10.0, 20.0, 30.0)), 1e-9)
        assertEquals(0.0, EvalInsight.spearman(listOf(1.0, 1.0, 1.0), listOf(1.0, 2.0, 3.0)), 1e-9)
    }

    @Test fun twoCasesFailedByTheSameModelsAreTheSameCaseToTheModels() {
        val runs = listOf(
            run("m1", res("a", 0), res("b", 0), res("c", 3)), run("m2", res("a", 3), res("b", 3), res("c", 0)), run("m3", res("a", 3), res("b", 3), res("c", 3)),
        )
        val h = EvalInsight.health(runs, mapOf("s" to listOf("a", "b", "c").map { EvalCase(it, EvalLevel.TOOLS, "p") }))
        assertEquals(listOf(listOf("a", "b")), EvalInsight.duplicates(h).map { g -> g.map { it.id } })
    }

    @Test fun aGuardCaseIsAskedOnceAndNotToppedUpWhilePassing_aFlakyCaseIsSettled() {
        val guard = EvalCase("g", EvalLevel.TOOLS, "p", tier = EvalTier.GUARD)
        val head = EvalCase("h", EvalLevel.TOOLS, "p")
        val flaky = EvalCase("f", EvalLevel.TOOLS, "p")
        val results = listOf(res("g", 1, 1), res("h", 3), res("f", 2))
        val missing = EvalTopUp.missing(results, listOf(guard, head, flaky), 5).map { it.first.id }
        assertEquals(listOf("h", "f"), missing)
        assertEquals(listOf("f"), EvalTopUp.settle(results, listOf(guard, head, flaky), 5).map { it.first.id })
        val failedGuard = EvalTopUp.missing(listOf(res("g", 0, 1)), listOf(guard), 3)
        assertEquals(listOf("g" to 2), failedGuard.map { it.first.id to it.second })
    }

    @Test fun theTierIsALabelThatNeverChangesTheFingerprint() {
        val a = EvalCase("x", EvalLevel.TOOLS, "p")
        assertEquals(EvalSuite.fingerprint(listOf(a)), EvalSuite.fingerprint(listOf(a.copy(tier = EvalTier.GUARD))))
        assertEquals(listOf("x"), EvalTier.select(listOf(a, a.copy(id = "y", tier = EvalTier.GUARD)), EvalTier.HEADLINE).map { it.id })
        assertEquals(2, EvalTier.select(listOf(a, a.copy(id = "y", tier = EvalTier.GUARD)), EvalTier.ALL).size)
        val bad = runCatching { EvalCase("z", EvalLevel.TOOLS, "p", tier = "gold") }
        assertTrue(bad.isFailure)
    }
}
