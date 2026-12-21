package com.arcana.brain.core.eval

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The owner must see when the models outgrow the headline set: a model at the top of it means the set cannot rank it against a stronger one (the cases are fixed, the ladders do not grow). */
class EvalRangeTest {
    private val ids = (1..10).map { "c$it" }
    private val suites = mapOf("s" to ids.map { EvalCase(it, EvalLevel.TOOLS, "p", tier = EvalTier.HEADLINE) })
    private fun res(id: String, passes: Int, runs: Int = 3) = CaseResult(id, EvalLevel.TOOLS, passes == runs, passes.toDouble() / runs, "$passes/$runs", runs, passes, millis = 1000)
    /** A model that passes the first [n] of the 10 cases fully. */
    private fun model(name: String, n: Int) = model(name, (0 until n).toSet())
    private fun model(name: String, passed: Set<Int>) = EvalRun("s", name, "2026-12-01T10-00-00", ids.mapIndexed { i, id -> res(id, if (i in passed) 3 else 0) }, setup = "reasoning default · sampling model defaults · context 131072 tokens · prompt aaaaaa", harness = "")

    @Test fun aModelRunAtAChosenTemperatureCountsOnceWithItsOwnSamplingTwin() {
        val runs = listOf(model("a · default (high)", 10), model("a · default (high) · T0.5", 10), model("b", 5), model("c", 2))
        val r = EvalRange.report(runs, suites)
        assertEquals(listOf("a · default (high)", "b", "c"), r.models.map { it.model })
        // with no twin the sampled variant stands for the model
        assertEquals(listOf("a · default (high) · T0.5", "b", "c"), EvalRange.report(listOf(model("a · default (high) · T0.5", 10), model("b", 5), model("c", 2)), suites).models.map { it.model })
    }

    @Test fun eachModelSaysHowManyCasesItsNumbersStandOn_aCaseNotRunIsLeftOutNotFailed() {
        val withGuards = mapOf("s" to suites.getValue("s") + EvalCase("g1", EvalLevel.TOOLS, "p", tier = EvalTier.GUARD))
        val full = model("full", 5).let { it.copy(results = it.results + res("g1", 3)) }
        val headOnly = model("head-only", 5)
        val part = model("part", 5).let { it.copy(results = it.results.drop(1) + res("g1", 3)) }
        val r = EvalRange.report(listOf(full, headOnly, part), withGuards)
        assertEquals(10, r.headline); assertEquals(11, r.cases)
        val by = r.models.associateBy { it.model }
        assertEquals(Triple(10, 11, 1), by.getValue("full").let { Triple(it.cases, it.allCases, it.guards) })
        assertEquals(Triple(10, 10, 0), by.getValue("head-only").let { Triple(it.cases, it.allCases, it.guards) })
        assertEquals(Triple(9, 10, 1), by.getValue("part").let { Triple(it.cases, it.allCases, it.guards) })
        assertTrue(r.complete(by.getValue("full")) && r.complete(by.getValue("head-only")) && !r.complete(by.getValue("part")))
        // the missing case does not count as failed: 4 of the 9 it ran
        assertEquals(4.0 / 9, by.getValue("part").rate, 1e-9)
        assertTrue(EvalRange.lines(r).any { "9 of 10 headline cases" in it && "part" in it })
    }

    @Test fun withFewerThanThreeModelsItSaysItCannotTellYet() {
        val r = EvalRange.report(listOf(model("a", 9), model("b", 2)), suites)
        assertEquals(EvalRange.Level.NO_DATA, r.level)
    }

    @Test fun modelsSpreadOverTheSetAreInRange() {
        val r = EvalRange.report(listOf(model("strong", setOf(0, 1, 2, 3, 4, 5, 6)), model("mid", setOf(0, 1, 2, 7, 8)), model("weak", setOf(3, 4, 9))), suites)
        assertEquals(EvalRange.Level.IN_RANGE, r.level, r.say)
    }

    @Test fun aModelAtTheTopOfTheSetIsANewLevel_andTheAdviceIsUrgentAndFirst() {
        val runs = listOf(model("new:big", 10), model("strong", 7), model("weak", 3))
        val r = EvalRange.report(runs, suites, setOf("strong", "weak"))
        assertEquals(EvalRange.Level.CEILING, r.level); assertTrue(r.models.first().atCeiling && r.models.first().model == "new:big")
        val a = EvalAdvice.next(runs, suites, null, baseline = setOf("strong", "weak"))
        assertTrue(a.first().urgent && a.first().text.startsWith("NEW LEVEL") && "new:big" in a.first().text, a.toString())
        assertTrue(EvalRange.lines(r).any { "at the top" in it })
    }

    @Test fun aModelInTheBaselineAtTheTopIsLittleRoomNotANewLevel_aModelOutsideItIs_andWithoutABaselineNoNewLevelIsEverClaimed() {
        val runs = listOf(model("old:big", 10), model("mid", 5), model("weak", 3))
        val base = setOf("old:big", "mid", "weak")
        assertEquals(EvalRange.Level.LITTLE_ROOM, EvalRange.report(runs, suites, base).level)
        assertEquals(EvalRange.Level.LITTLE_ROOM, EvalRange.report(runs, suites, null).level)
        assertEquals(EvalRange.Level.CEILING, EvalRange.report(runs + model("new:big", 10), suites, base).level)
        assertEquals(EvalRange.Level.LITTLE_ROOM, EvalRange.report(runs + model("new:big", 10), suites, null).level)
        val none = EvalAdvice.next(runs, suites, null)
        assertTrue(none.any { it.key == "b" && !it.urgent }, none.toString())
        assertTrue(EvalAdvice.next(runs, suites, null, baseline = base).none { it.key == "b" })
    }

    @Test fun theBaselineIsKeptInTheVaultAsPlainTextAndNamesNoModelInCode() {
        val dir = java.nio.file.Files.createTempDirectory("arcana-baseline")
        assertEquals(null, EvalBaseline.read(dir))
        EvalBaseline.write(dir, setOf("b:2", "a:1"), "2026-12-14T10-00-00")
        assertEquals(EvalBaseline.Baseline(setOf("a:1", "b:2"), "2026-12-14T10-00-00"), EvalBaseline.read(dir))
        assertEquals(setOf("m1"), EvalBaseline.modelsOf(listOf(model("m1", 3).copy(model = "m1 · high", baseModel = "m1"), model("none", 0))))
        dir.toFile().deleteRecursively()
    }

    @Test fun whenMostCasesAreEasyForEveryModelTheSetIsNarrowing() {
        // 4 of 10 cases passed by all three, none at the top
        val runs = listOf(model("a", setOf(0, 1, 2, 3, 4, 5, 7)), model("b", setOf(0, 1, 2, 3, 4, 8)), model("c", setOf(0, 1, 2, 3, 6, 9)))
        val r = EvalRange.report(runs, suites)
        assertEquals(4, r.tooEasy.size); assertEquals(EvalRange.Level.NARROWING, r.level, r.say)
        assertTrue(EvalAdvice.next(runs, suites, null).any { "narrowing" in it.text && !it.urgent })
    }
}

class EvalRecalibrateTest {
    private val ids = (1..4).map { "c$it" }
    private fun res(id: String, passes: Int, runs: Int = 6) = CaseResult(id, EvalLevel.TOOLS, passes == runs, passes.toDouble() / runs, "$passes/$runs", runs, passes, millis = 1000)
    private fun run(model: String, vararg passes: Int) = EvalRun("s", model, "2026-12-01T10-00-00", ids.mapIndexed { i, id -> res(id, passes[i]) }, setup = "reasoning default · sampling model defaults · context 131072 tokens · prompt aaaaaa", harness = "")
    // c1: strong 6/6, mid 3/6, weak 0/6 (tells apart); c2: everybody 6/6; c3: 4/6, 3/6, 3/6 (not proven); c4: nobody
    private val runs = listOf(run("a", 6, 6, 4, 0), run("b", 3, 6, 3, 0), run("c", 0, 6, 3, 0), run("outside", 6, 0, 0, 6))
    private val suites = mapOf("s" to listOf(
        EvalCase("c1", EvalLevel.TOOLS, "p", tier = EvalTier.GUARD), EvalCase("c2", EvalLevel.TOOLS, "p", tier = EvalTier.HEADLINE),
        EvalCase("c3", EvalLevel.TOOLS, "p", tier = EvalTier.HEADLINE), EvalCase("c4", EvalLevel.TOOLS, "p", tier = EvalTier.GUARD)))

    @Test fun theRuleIsAppliedToTheBaselineModelsOnly_andNothingIsDemotedForLackOfAttempts() {
        val p = EvalRecalibrate.propose(runs, suites, setOf("a", "b", "c"))
        assertEquals(listOf("s/c1"), p.promote.map { it.key }); assertEquals(listOf("s/c2"), p.demote.map { it.key })
        assertEquals(1, p.undecided.size); assertTrue("s/c3" in p.undecided.single())
        // the model outside the baseline would have changed the answer for c2 and c4: it is not asked
        assertTrue(EvalRecalibrate.propose(runs, suites, setOf("a", "b", "c", "outside")).demote.isEmpty())
    }

    @Test fun theOwnersLabelsAreKeptInTheVaultAndLaidOverTheShippedOnes() {
        val dir = java.nio.file.Files.createTempDirectory("arcana-tiers")
        assertEquals(emptyMap(), EvalRecalibrate.read(dir))
        EvalRecalibrate.apply(dir, EvalRecalibrate.propose(runs, suites, setOf("a", "b", "c")).changes)
        assertEquals(mapOf("s/c1" to EvalTier.HEADLINE, "s/c2" to EvalTier.GUARD), EvalRecalibrate.read(dir))
        val over = EvalRecalibrate.overlay(EvalSuite("s", suites.getValue("s")), EvalRecalibrate.read(dir)).cases.associate { it.id to it.tier }
        assertEquals(EvalTier.HEADLINE, over["c1"]); assertEquals(EvalTier.GUARD, over["c2"]); assertEquals(EvalTier.HEADLINE, over["c3"])
        EvalRecalibrate.write(dir, emptyMap()); assertEquals(emptyMap(), EvalRecalibrate.read(dir))
        dir.toFile().deleteRecursively()
    }

    /** 2026-12-19: the eval may not grow longer, so the dialog says what the changes cost: a headline case is asked [EvalCase.repeat] times, a guard once. */
    @Test fun theTimeChangeCountsTheAttemptsBetweenHeadlineAndGuard_timedFromTheBaselineRuns() {
        val three = suites.mapValues { (_, l) -> l.map { it.copy(repeat = 3) } }
        val base = setOf("a", "b", "c")
        val t = EvalRecalibrate.timeChange(EvalRecalibrate.propose(runs, three, base).changes, runs, three, base)
        // each result: 1000 ms over 6 attempts = 166 ms an attempt; promoting c1 adds 2 attempts, demoting c2 takes 2 away
        assertEquals(332L, t.addedMillis); assertEquals(332L, t.removedMillis); assertEquals(0, t.unknown)
        // a case asked once either way changes nothing
        assertEquals(EvalRecalibrate.TimeChange(0, 0, 0), EvalRecalibrate.timeChange(EvalRecalibrate.propose(runs, suites, base).changes, runs, suites, base))
    }

    @Test fun theScreenAdvisesRecalibratingOnlyWhenABaselineIsSetAndSomethingWouldChange() {
        val advice = EvalAdvice.next(runs, suites, null, baseline = setOf("a", "b", "c"))
        assertTrue(advice.any { it.key == "l" && !it.urgent }, advice.toString())
        assertTrue(EvalAdvice.next(runs, suites, null).none { it.key == "l" })
    }
}

class PercentRuleTest {
    @kotlin.test.Test fun aRateIsCutOffNotRounded_andFloatingPointNeverDropsAPoint() {
        kotlin.test.assertEquals(82, EvalStats.percent(0.827))
        kotlin.test.assertEquals(89, EvalStats.percent(0.8999))
        kotlin.test.assertEquals(90, EvalStats.percent(0.90))
        kotlin.test.assertEquals(29, EvalStats.percent(0.29))
        kotlin.test.assertEquals(57, EvalStats.percent(0.57))
        kotlin.test.assertEquals(100, EvalStats.percent(1.0))
        kotlin.test.assertEquals(0, EvalStats.percent(0.0))
    }
}
