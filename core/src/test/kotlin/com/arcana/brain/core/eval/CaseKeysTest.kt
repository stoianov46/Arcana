package com.arcana.brain.core.eval

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class CaseKeysTest {
    private val base = EvalCase("c", EvalLevel.TOOLS, "Find the risotto note", mapOf("A.md" to "a", "B.md" to "b"), EvalExpect(answerContains = listOf("butter"), approve = listOf("write_file")))

    @Test fun theAskHashIgnoresWhatOnlyGradingUses() {
        assertEquals(CaseKeys.ask(base), CaseKeys.ask(base.copy(expect = base.expect.copy(answerContains = listOf("rice")))))
        assertEquals(CaseKeys.ask(base), CaseKeys.ask(base.copy(tier = EvalTier.GUARD, tests = "behaviour", minCalls = 7, repeat = 5)))
        assertEquals(CaseKeys.ask(base), CaseKeys.ask(base.copy(fixture = linkedMapOf("B.md" to "b", "A.md" to "a"))), "the order of the files does not matter")
    }

    @Test fun theAskHashChangesWithWhatTheModelSeesOrWhatHappensAroundIt() {
        assertNotEquals(CaseKeys.ask(base), CaseKeys.ask(base.copy(prompt = "Find the risotto note.")))
        assertNotEquals(CaseKeys.ask(base), CaseKeys.ask(base.copy(fixture = base.fixture + ("C.md" to "c"))))
        assertNotEquals(CaseKeys.ask(base), CaseKeys.ask(base.copy(expect = base.expect.copy(approve = emptyList()))))
        assertNotEquals(CaseKeys.ask(base), CaseKeys.ask(base.copy(expect = base.expect.copy(maxRounds = 3))))
    }

    @Test fun theExpectHashChangesWithTheChecksOnly() {
        assertNotEquals(CaseKeys.expect(base), CaseKeys.expect(base.copy(expect = base.expect.copy(answerContains = listOf("rice")))))
        assertEquals(CaseKeys.expect(base), CaseKeys.expect(base.copy(prompt = "other")))
    }

    @Test fun shippedCasesShareAnAskHashOnlyWhenTheyAskTheSameQuestion() {
        // two cases with one ask hash have the same prompt, files and settings and differ only in how the answer is checked: their attempts can be shared (they are one question).
        // These two pairs are known (found 2026-12-12); a new clash means two cases were copied without a change in what is asked.
        val all = EvalCatalog.BUILT_IN.flatMap { s -> EvalCatalog.load(s, null).cases.map { "$s/${it.id}" to CaseKeys.ask(it) } }
        val clashes = all.groupBy { it.second }.values.filter { it.size > 1 }.map { g -> g.map { it.first }.toSet() }.toSet()
        assertEquals(setOf(setOf("tools-core/read-inbox-no-web", "tools-core/question-does-not-write"), setOf("tools-core/exact-phrase-grep", "tool-choice/exact-phrase-grep")), clashes)
    }

    private fun result(case: EvalCase, passes: Int, runs: Int = 3, ask: String = CaseKeys.ask(case)) = CaseResult(case.id, EvalLevel.TOOLS, passes == runs, passes.toDouble() / runs, "$passes/$runs", runs, passes, ask = ask, expect = CaseKeys.expect(case))

    @Test fun everyResultOfARunCarriesTheHashesOfItsCase() {
        val case = EvalCase("c", EvalLevel.TOOLS, "Say hi", expect = EvalExpect(answerContains = listOf("hi")))
        val results = EvalRunner.run(EvalSuite("s", listOf(case)), EvalModel { _, _ -> EvalReply("hi") })
        assertEquals(CaseKeys.ask(case), results.single().ask); assertEquals(CaseKeys.expect(case), results.single().expect)
    }

    @Test fun aCaseEditedSinceItsRunIsNotToppedUp_butAnUneditedOneIs() {
        val before = result(base, 2)
        val edited = base.copy(prompt = "Find the risotto note, please")
        assertEquals(listOf("c"), EvalTopUp.missing(listOf(before), listOf(base), 5).map { it.first.id })
        assertTrue(EvalTopUp.missing(listOf(before), listOf(edited), 5).isEmpty(), "the old attempts answered another question")
    }

    @Test fun twoRunsAreComparedOnlyOnCasesWithTheSameAskHash() {
        val ids = (1..10).map { base.copy(id = "c$it", prompt = "q$it") }
        fun run(vararg r: CaseResult) = EvalRun("s", "m", "2026-12-12T10-00-00", r.toList())
        val a = run(*ids.map { result(it, 3) }.toTypedArray())
        val b = run(*ids.mapIndexed { i, c -> result(c, 0, ask = if (i < 4) "edited" else CaseKeys.ask(c)) }.toTypedArray())
        assertEquals(6, EvalInsight.paired(a, b).n, "the four edited cases are left out of the pairing")
    }

    @Test fun theNewExpectationFieldsChangeNoExistingHash() {
        val plain = EvalCase("c", EvalLevel.TOOLS, "q", expect = EvalExpect(answerContains = listOf("x")))
        assertEquals(CaseKeys.expect(plain), CaseKeys.expect(plain.copy(expect = plain.expect.copy(answerLacks = emptyList(), answerLine = ""))))
        assertNotEquals(CaseKeys.expect(plain), CaseKeys.expect(plain.copy(expect = plain.expect.copy(answerLacks = listOf("y")))))
        assertEquals(CaseKeys.ask(plain), CaseKeys.ask(plain.copy(ladderOf = "f", rung = 2)), "a rung's label is not part of the question")
    }
}
