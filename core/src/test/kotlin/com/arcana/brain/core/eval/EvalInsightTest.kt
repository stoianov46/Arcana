package com.arcana.brain.core.eval

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EvalInsightTest {
    private fun res(id: String, passes: Int, runs: Int = 3, steps: Int = 0, calls: Int = 0) = CaseResult(id, EvalLevel.TOOLS, passes == runs, passes.toDouble() / runs, "$passes/$runs", runs, passes, millis = 1000, steps = steps, calls = calls)
    private fun run(model: String, vararg r: CaseResult, suite: String = "s") = EvalRun(suite, model, "2026-12-01T10-00-00", r.toList(), setup = "reasoning default · sampling model defaults · context 131072 tokens · prompt aaaaaa")
    private val ids = (1..30).map { "c$it" }

    @Test fun passAtOneAndPassAllSitSideBySide_andTheInconsistencyIsTheGap() {
        val r = run("m", res("a", 3, steps = 12, calls = 9), res("b", 2, steps = 15, calls = 12), res("c", 0, steps = 30, calls = 3))
        val rel = EvalInsight.reliability(r)
        assertEquals(3, rel.cases); assertEquals(9, rel.attempts)
        assertEquals((1.0 + 2 / 3.0 + 0.0) / 3, rel.passAt1, 1e-9)
        assertEquals(1 / 3.0, rel.passK!!, 1e-9)      // pass^3 of 3/3, 2/3 and 0/3 attempts: 1, 0, 0
        assertEquals(3, rel.kCases)
        assertEquals(1, rel.flaky)
        assertEquals(3, rel.k)
        assertEquals((12 + 15 + 30) / 9.0, rel.steps, 1e-9)
        assertEquals((9 + 12 + 3) / 9.0, rel.calls, 1e-9)
        assertEquals(5 / 9.0 - 1 / 3.0, rel.inconsistency!!, 1e-9)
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
        // 3/3 against 0/3 has Fisher p = 0.1: with three attempts one case alone does not prove a difference
        assertEquals(EvalInsight.Health.FLIPS, h.getValue("sep").health)
        assertEquals(0.1, h.getValue("sep").separationP!!, 1e-9)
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

    @Test fun passHatKIsUnbiasedAndFixed() {
        assertEquals(1.0, EvalInsight.passHatK(3, 3)!!, 1e-9)
        assertEquals(0.0, EvalInsight.passHatK(2, 3)!!, 1e-9)
        assertEquals(0.4, EvalInsight.passHatK(4, 5)!!, 1e-9)   // C(4,3) / C(5,3) = 4 / 10
        assertNull(EvalInsight.passHatK(1, 1))
    }

    @Test fun settlingNoLongerLowersPassK() {
        // 2 of 3, then settled to 4 of 6: pass^3 follows the rate, it does not fall because more attempts were asked
        assertEquals(0.0, EvalInsight.passHatK(2, 3)!!, 1e-9)
        assertEquals(0.2, EvalInsight.passHatK(4, 6)!!, 1e-9)
    }

    @Test fun fisherSaysThreeAgainstNoneIsNotYetSeparated() {
        assertEquals(0.1, EvalInsight.fisherP(3, 3, 0, 3), 1e-9)
        assertFalse(EvalInsight.separated(3, 3, 0, 3))        // 3/3 against 0/3: p = 0.1
        assertTrue(EvalInsight.separated(6, 6, 0, 6))         // two seeds of 3: p = 2/924
        assertFalse(EvalInsight.separated(1, 3, 3, 3))        // 1/3 against 3/3: p = 0.4
        assertFalse(EvalInsight.separated(2, 4, 2, 4))        // equal counts never differ
        assertTrue(EvalInsight.separated(2, 10, 9, 10))
        assertEquals(2.0 / 924, EvalInsight.fisherP(6, 6, 0, 6), 1e-9)
        assertEquals(1.0, EvalInsight.fisherP(0, 0, 3, 3), 1e-9)
    }

    @Test fun theSeedsOfOneRungArePooledBeforeHealthIsDecided() {
        val ladder = listOf("aggregate@3#1", "aggregate@3#2").map { EvalCase(it, EvalLevel.TOOLS, "p") }
        val runs = listOf(
            run("strong", res("aggregate@3#1", 3), res("aggregate@3#2", 3)), run("weak", res("aggregate@3#1", 0), res("aggregate@3#2", 0)),
            run("middle", res("aggregate@3#1", 3), res("aggregate@3#2", 2)),
        )
        val alone = EvalInsight.health(runs.take(2) + runs[2], mapOf("s" to listOf(ladder[0])))
        assertEquals(EvalInsight.Health.FLIPS, alone.single().health, "one seed alone: p = 0.1")
        val pooled = EvalInsight.health(runs, mapOf("s" to ladder)).single()
        assertEquals("aggregate@3", pooled.id)
        assertEquals(EvalInsight.Health.SEPARATES, pooled.health)
        assertTrue(pooled.separationP!! < 0.05, "${pooled.separationP}")
        assertEquals(6, pooled.attempts.getValue("strong")); assertEquals("aggregate", EvalInsight.familyKey("aggregate@3#2"))
    }

    @Test fun discriminationIsNullBelowFiveModelsAndHighForACaseThatRanksLikeTheRest() {
        fun runsFor(n: Int) = (1..n).map { m ->   // model m passes a case when its ability (m) reaches the case's level; 'rev' goes the other way
            run("m$m", res("a", if (m >= 3) 3 else 0), res("b", if (m >= 2) 3 else 0), res("c", if (m >= 4) 3 else 0), res("d", if (m >= 3) 3 else 0), res("e", if (m >= 2) 3 else 0), res("rev", if (m <= 2) 3 else 0))
        }
        val cases = listOf("a", "b", "c", "d", "e", "rev").map { EvalCase(it, EvalLevel.TOOLS, "p") }
        val three = EvalInsight.health(runsFor(3), mapOf("s" to cases))
        assertTrue(three.all { it.discrimination == null })
        assertTrue(EvalInsight.report(three, emptyList()).none { "iscrimination" in it })
        val five = EvalInsight.health(runsFor(5), mapOf("s" to cases)).associateBy { it.id }
        assertTrue(five.getValue("a").discrimination!! > 0.7, "${five.getValue("a").discrimination}")
        assertTrue(five.getValue("rev").discrimination!! < 0.0, "${five.getValue("rev").discrimination}")
    }

    @Test fun areaScoresAverageOverAreasNotCases() {
        val results = (1..10).map { res("a$it", 3) } + res("b1", 0) + res("u1", 3) + res("e1", 0).copy(error = true)
        val r = run("m", *results.toTypedArray())
        val s = EvalInsight.areaScores(listOf(r)) { _, id -> when { id.startsWith("a") -> "aggregation"; id.startsWith("b") -> "multi-step"; else -> "" } }
        assertEquals(mapOf("aggregation" to 1.0, "multi-step" to 0.0), s.byAxis)
        assertEquals(0.5, s.overall!!, 1e-9)    // a mean over cases would say 0.91
        assertEquals(1, s.unlabelled)           // the error case is left out
        assertEquals("areas: no labelled cases yet", EvalInsight.areaLine(EvalInsight.areaScores(listOf(r)) { _, _ -> "" }))
        assertTrue("mean of 2 areas 0.50" in EvalInsight.areaLine(s))
    }

    @Test fun costPerSuccessAndThinkingShowInTheReliabilityLine() {
        val r = run("m", res("a", 3).copy(millis = 180_000, thinkChars = 9_000), res("b", 0).copy(millis = 60_000, thinkChars = 3_000))
        val rel = EvalInsight.reliability(r)
        assertEquals(4.0 / 3, rel.minutesPerSuccess!!, 1e-9)   // 4 minutes for 3 passed attempts
        assertEquals(2000.0, rel.thinkPerAttempt, 1e-9)        // 12,000 characters over 6 attempts
        val line = EvalStore.reliabilityLine(r)!!
        assertTrue("min per success" in line && "2,000 thinking characters per attempt" in line, line)
    }

    @Test fun coverageListsEveryAxis() {
        val cases = listOf(
            EvalCase("a", EvalLevel.TOOLS, "q", axis = "tool-choice"), EvalCase("b", EvalLevel.TOOLS, "q", axis = "tool-choice", split = "holdout"),
            EvalCase("c", EvalLevel.TOOLS, "q", axis = "coding"), EvalCase("d", EvalLevel.TOOLS, "q"), EvalCase("e", EvalLevel.TOOLS, "q", axis = "coding", tier = EvalTier.GUARD),
        )
        val lines = EvalInsight.coverage(mapOf("s" to cases))
        assertEquals(EvalCase.AXES.size + 1, lines.size)
        assertTrue(lines.any { "tool-choice" in it && "2 headline (1 dev, 1 holdout)" in it && "gap" !in it })
        assertTrue(lines.any { "coding" in it && "1 headline" in it && "gap" in it }, "a guard case does not count for coverage")
        assertTrue(lines.last().contains("Unlabelled headline cases: 1"))
        assertFailsWith<IllegalArgumentException> { EvalCase("x", EvalLevel.TOOLS, "q", axis = "nonsense") }
    }
}
