package com.arcana.brain.core.eval

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EvalTopUpTest {
    private val fixture = mapOf("A.md" to "# A\n\nhello\n")
    private fun case(id: String, level: String = EvalLevel.TOOLS) = EvalCase(id, level, "go", fixture, EvalExpect(answerContains = listOf("yes")))
    private fun result(id: String, runs: Int, passes: Int, extra: CaseResult.() -> CaseResult = { this }) =
        CaseResult(id, EvalLevel.TOOLS, passes == runs, passes.toDouble() / runs, if (runs > 1) "$passes/$runs: why" else "why", runs, passes, millis = 10, tokens = 5).extra()

    @Test fun onlyCasesBelowTheTargetThatCanBeAskedAgainNeedMore() {
        val cases = listOf(case("one"), case("three"), case("skip"), case("err"), case("find", EvalLevel.RETRIEVAL))
        val results = listOf(result("one", 1, 1), result("three", 3, 2), result("skip", 1, 0) { copy(skipped = true) }, result("err", 1, 0) { copy(skipped = true, error = true) }, result("find", 1, 1))
        assertEquals(listOf("one" to 4, "three" to 2), EvalTopUp.missing(results, cases, 5).map { it.first.id to it.second })
        assertTrue(EvalTopUp.missing(results, cases, 3).map { it.first.id } == listOf("one"))
    }

    @Test fun mergingAddsAttemptsPassesAndTheMeanScore() {
        val m = EvalTopUp.merge(result("c", 3, 3), result("c", 2, 1))
        assertEquals(5, m.runs); assertEquals(4, m.passes); assertFalse(m.passed)
        assertEquals(0.8, m.score, 1e-9)
        assertEquals("4/5: why", m.detail)
        assertEquals(20, m.millis); assertEquals(10, m.tokens)
    }

    @Test fun aTopUpIsAskedForTheMissingAttemptsOnly_andAnErrorAddsNothing() {
        var asked = 0
        val model = EvalModel { _, _ -> asked++; EvalReply("yes") }
        val cases = listOf(case("a"), case("b"))
        val out = EvalTopUp.apply(listOf(result("a", 1, 0), result("b", 2, 2)), cases, 3, model)
        assertEquals(3, out[0].runs); assertEquals(2, out[0].passes)   // 1 old (failed) + 2 new (passed)
        assertEquals(3, out[1].runs); assertEquals(3, out[1].passes)
        assertTrue(asked >= 3)
    }

    @Test fun onlyTheSameConditionsMayBeAddedTogether() {
        val run = EvalRun("s", "m", "2026-12-07T10-00-00", emptyList(), setup = "reasoning high · parallel 2", suiteHash = "abc")
        assertTrue(EvalTopUp.sameConditions(run, "m", "reasoning high", "abc"))
        assertFalse(EvalTopUp.sameConditions(run, "m", "reasoning low", "abc"))
        assertFalse(EvalTopUp.sameConditions(run, "m", "reasoning high", "other"))
        assertFalse(EvalTopUp.sameConditions(run.copy(suiteHash = ""), "m", "reasoning high", ""))
        // a new commit (the build) does not stop a top-up; changed tools, prompts or limits do
        val printed = run.copy(harness = "tools a1 · prompts b2 · limits c3 · build old1234")
        assertTrue(EvalTopUp.sameConditions(printed, "m", "reasoning high", "abc", "tools a1 · prompts b2 · limits c3 · build new5678"))
        assertFalse(EvalTopUp.sameConditions(printed, "m", "reasoning high", "abc", "tools a1 · prompts CHANGED · limits c3 · build old1234"))
    }

    @Test fun runsOfAnOlderScoringAreRemovedForGood_andNothingIsKeptOrConverted() {
        val vault = java.nio.file.Files.createTempDirectory("vault")
        val evals = vault.resolve(".arcana/evals")
        listOf("runs/old.json", "traces/t/case.md", "journal/j.jsonl").forEach { f -> evals.resolve(f).let { java.nio.file.Files.createDirectories(it.parent); java.nio.file.Files.writeString(it, "{}") } }
        assertEquals(3, EvalCatalog.sweepOld(vault))
        assertTrue(EvalCatalog.takeSweepNote(vault)!!.contains("3 old eval files"))
        assertEquals(null, EvalCatalog.takeSweepNote(vault), "said once")
        assertFalse(java.nio.file.Files.exists(evals.resolve("runs")) || java.nio.file.Files.exists(evals.resolve("traces")) || java.nio.file.Files.exists(evals.resolve("journal")))
        // under the current scoring a saved run stays
        EvalCatalog.store(vault)!!.save(EvalRun("s", "m", "2026-12-07T10-00-00", emptyList(), setup = "x", suiteHash = "h"))
        assertEquals(1, EvalCatalog.store(vault)!!.all().size)
    }

    @Test fun aRunFileThatDoesNotReadIsDeleted_notSkipped() {
        val dir = java.nio.file.Files.createTempDirectory("runs")
        val bad = dir.resolve("2026-12-07T10-00-00-m-s.json"); java.nio.file.Files.writeString(bad, "{\"suite\":\"s\"}")
        assertEquals(0, EvalStore(dir).all().size)
        assertFalse(java.nio.file.Files.exists(bad))
    }

    @Test fun aSecondJudgeIsOnlyComparedNeverCounted() {
        val first = EvalModel { _, _ -> EvalReply("""[{"item":1,"pass":true,"quote":"yes it is"},{"item":2,"pass":true,"quote":"also yes sure"}]""") }
        val second = EvalModel { _, _ -> EvalReply("""[{"item":1,"pass":true,"quote":"x"},{"item":2,"pass":false,"quote":""}]""") }
        val check = JudgeCheck(first, second)
        val v = EvalJudge.score(listOf("a", "b"), "yes it is. also yes sure", "", check)
        assertEquals(1.0, v.score, "the first judge's verdict is the score")
        assertEquals(2, check.itemsCompared); assertEquals(1, check.itemsDiffering)
        assertTrue(check.summary("m2").contains("disagreed on 1 of 2"), check.summary("m2"))
        val broken = JudgeCheck(first, EvalModel { _, _ -> throw IllegalStateException("down") })
        assertEquals(1.0, EvalJudge.score(listOf("a", "b"), "yes it is. also yes sure", "", broken).score)
        assertEquals(0, broken.itemsCompared)
    }

    @Test fun `a guard that passed every attempt is asked again only when passed guards are asked for`() {
        val g = case("g").copy(tier = EvalTier.GUARD)
        val r = result("g", 1, 1)
        assertTrue(EvalTopUp.missing(listOf(r), listOf(g), 6).isEmpty())
        assertEquals(listOf("g" to 5), EvalTopUp.missing(listOf(r), listOf(g), 6, passedGuards = true).map { it.first.id to it.second })
    }
}
