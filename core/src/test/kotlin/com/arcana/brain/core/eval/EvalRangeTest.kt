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
    private fun model(name: String, passed: Set<Int>) = EvalRun("s", name, "2026-12-01T10-00-00", ids.mapIndexed { i, id -> res(id, if (i in passed) 3 else 0) }, setup = "reasoning default · sampling model defaults · context 8192 tokens · prompt aaaaaa", harness = "")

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
