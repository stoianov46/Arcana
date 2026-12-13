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
        val r = EvalRange.report(runs, suites)
        assertEquals(EvalRange.Level.CEILING, r.level); assertTrue(r.models.first().atCeiling && r.models.first().model == "new:big")
        val a = EvalAdvice.next(runs, suites, null)
        assertTrue(a.first().urgent && a.first().text.startsWith("NEW LEVEL") && "new:big" in a.first().text, a.toString())
        assertTrue(EvalRange.lines(r).any { "at the top" in it })
    }

    @Test fun aReferenceModelAtTheTopIsLittleRoomNotANewLevel_andAnotherModelThere_isANewLevel() {
        val runs = listOf(model("qwen4:35b-a3b-iq3_xxs", 10), model("gemma4:26b", 5), model("qwen3.5:9b", 3))
        val r = EvalRange.report(runs, suites)
        assertEquals(EvalRange.Level.LITTLE_ROOM, r.level, r.say)
        assertTrue(EvalAdvice.next(runs, suites, null).any { !it.urgent && "little room" in it.text })
        assertEquals(EvalRange.Level.CEILING, EvalRange.report(runs + model("new:big", 10), suites).level)
    }

    @Test fun whenMostCasesAreEasyForEveryModelTheSetIsNarrowing() {
        // 4 of 10 cases passed by all three, none at the top
        val runs = listOf(model("a", setOf(0, 1, 2, 3, 4, 5, 7)), model("b", setOf(0, 1, 2, 3, 4, 8)), model("c", setOf(0, 1, 2, 3, 6, 9)))
        val r = EvalRange.report(runs, suites)
        assertEquals(4, r.tooEasy.size); assertEquals(EvalRange.Level.NARROWING, r.level, r.say)
        assertTrue(EvalAdvice.next(runs, suites, null).any { "narrowing" in it.text && !it.urgent })
    }
}
