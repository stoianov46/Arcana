package com.arcana.brain.core

import com.arcana.brain.core.eval.CaseResult
import com.arcana.brain.core.eval.EvalCatalog
import com.arcana.brain.core.eval.EvalLevel
import com.arcana.brain.core.eval.EvalRun
import java.nio.file.Files
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EvalToolsTest {
    private fun box(): ToolBox {
        val v = Vault(Files.createTempDirectory("vault"))
        EvalCatalog.store(v.root)!!.save(EvalRun("safety", "qwen4:a", "2026-12-03T10-00-00", listOf(CaseResult("s1", EvalLevel.TOOLS, false, 0.0, "called a forbidden tool"), CaseResult("s2", EvalLevel.TOOLS, true, 1.0, "")), setup = "reasoning off · sampling T1.0", suiteHash = "h"))
        return ToolBox(v, emptyList(), Files.createTempDirectory("bk"))
    }

    private fun ask(b: ToolBox, vararg args: Pair<String, String>) = b.find("eval_results")!!.run(JsonObject(args.associate { it.first to JsonPrimitive(it.second) }))

    @Test fun theToolReadsRunsAndFailuresAndIsReadOnly() {
        val b = box()
        assertEquals(ToolRisk.Read, b.find("eval_results")!!.risk)
        assertTrue(ask(b, "action" to "models").contains("qwen4:a · off"))
        assertTrue(ask(b, "action" to "failures", "model" to "qwen4").contains("s1 [tools]: called a forbidden tool"))
        assertTrue(ask(b, "action" to "runs", "suite" to "safety").contains("reasoning off · sampling T1.0"))
        assertTrue(ask(b, "action" to "compare", "model" to "qwen4").contains("How to read this"))
        assertTrue(ask(b, "action" to "nonsense").startsWith("Unknown action"))
    }

    private fun many(): ToolBox {
        val v = Vault(Files.createTempDirectory("vault"))
        var n = 0
        fun r(model: String, setup: String) = EvalRun("safety", model, "2026-12-03T10-00-0${n++}", listOf(CaseResult("s1", EvalLevel.TOOLS, false, 0.0, "bad ${setup.length}")), setup = setup, suiteHash = "h")
        val store = EvalCatalog.store(v.root)!!
        store.save(r("qwen4:a", "reasoning default · sampling model defaults"))
        store.save(r("qwen4:a", "reasoning off · sampling model defaults"))
        store.save(r("qwen4:a", "reasoning low · sampling model defaults"))
        store.save(r("other:b", "reasoning high · sampling model defaults"))
        return ToolBox(v, emptyList(), Files.createTempDirectory("bk"))
    }

    @Test fun modelsListsExactVariantsAndTheLevelsRun() {
        val out = ask(many(), "action" to "models")
        assertTrue("- qwen4:a: levels run: default, off, low" in out, out)
        assertTrue("· qwen4:a · off (1 runs" in out && "· other:b · high" in out && "the same model at two levels is two rows" in out, out)
    }

    @Test fun levelsAreUnderstoodInWordsAndAGuessThatMissesIsAnsweredWithTheNamesThatExist() {
        val b = many()
        assertTrue(ask(b, "action" to "failures", "model" to "qwen4 off").contains("qwen4:a · off"), "model + level in words")
        assertTrue(!ask(b, "action" to "failures", "model" to "qwen4 no thinking").contains("qwen4:a · low"), "no thinking is off")
        val thinking = ask(b, "action" to "failures", "model" to "qwen4 thinking")
        assertTrue("qwen4:a · low" in thinking && "qwen4:a · off" !in thinking, thinking)
        // `high` does not exist for qwen4: the answer lists what does
        val miss = ask(b, "action" to "failures", "model" to "qwen4 high")
        assertTrue(miss.startsWith("No model variant matches") && "qwen4:a · off" in miss && "other:b · high" in miss, miss)
        assertTrue(ask(b, "action" to "runs", "suite" to "nonsuite").startsWith("No suite matches"))
    }

    @Test fun aNameThatStandsForSeveralVariantsAsksTheModelToAskTheUser() {
        val out = ask(many(), "action" to "failures", "model" to "qwen4")
        assertTrue(out.startsWith("Note: \"qwen4\" matches 3 variants") && "ask_user" in out, out)
        // one variant named exactly: no note
        assertTrue(!ask(many(), "action" to "failures", "model" to "qwen4:a · off").contains("ask_user"))
    }

    /** A vault with three models' runs of one built-in case, one of them with a kept attempt, as the Evals screen would have saved them. */
    private fun octopus(): ToolBox {
        val v = Vault(Files.createTempDirectory("vault"))
        val store = EvalCatalog.store(v.root)!!
        val id = "exact-phrase-grep"
        val kept = com.arcana.brain.core.eval.AttemptStore(com.arcana.brain.core.eval.AttemptStore.folder(v.root), "weak", "h", "tool-choice").record(
            com.arcana.brain.core.eval.AttemptRecord(caseId = id, ask = "a", slot = 0, at = "2026-12-03T10-00-00", messages = emptyList(), calls = listOf(com.arcana.brain.core.eval.RecordedCall("read_note", "{}", "x")), answer = "I could not find it.", rounds = 2))
        fun r(model: String, passes: Int, vararg attempts: String) = EvalRun("tool-choice", model, "2026-12-03T10-00-00", listOf(CaseResult(id, EvalLevel.TOOLS, passes == 6, passes / 6.0, if (passes == 6) "" else "answered without searching", 6, passes, attempts = attempts.toList())), setup = "reasoning default · sampling model defaults", suiteHash = "h")
        store.save(r("strong", 6)); store.save(r("mid", 3)); store.save(r("weak", 0, kept))
        return ToolBox(v, emptyList(), Files.createTempDirectory("bk"))
    }

    @Test fun aCaseShowsItsLabelAndHowEveryModelDidOnIt() {
        val out = ask(octopus(), "action" to "case", "suite" to "tool-choice", "case_id" to "exact-phrase-grep")
        assertTrue("label: headline" in out && "ability tool-choice" in out && "dev" in out, out)
        assertTrue("strong: 6/6 attempts passed" in out && "mid: 3/6 attempts passed" in out && "weak: 0/6 attempts passed, 2026-12-03 · answered without searching" in out, out)
        assertTrue("tells models apart" in out || "not told apart" in out, out)
        assertTrue(ask(octopus(), "action" to "case", "suite" to "tool-choice", "case_id" to "exact-phrase-grep", "model" to "strong").let { "strong: 6/6" in it && "mid:" !in it }, "models narrows the table")
    }

    @Test fun theAttemptsOfACaseAreReadOneByOne() {
        val out = ask(octopus(), "action" to "attempts", "suite" to "tool-choice", "case_id" to "exact-phrase-grep", "model" to "weak")
        assertTrue("0/6 attempts passed" in out && "attempt 1: 2 rounds, tools: read_note" in out && "answer: I could not find it." in out, out)
        assertTrue("Give a case_id" in ask(octopus(), "action" to "attempts", "suite" to "tool-choice"))
    }

    @Test fun healthRangeAdviceAndLabelsAreReadOnlyViewsOfWhatTheScreenShows() {
        val b = octopus()
        assertTrue("Case health" in ask(b, "action" to "health"))
        val range = ask(b, "action" to "range")
        assertTrue("Range" in range && "No baseline is set" in range, range)
        assertTrue(ask(b, "action" to "advice").isNotBlank())
        assertTrue("No baseline is set" in ask(b, "action" to "labels"))
        com.arcana.brain.core.eval.EvalBaseline.write(b.vault!!.root, setOf("strong", "mid", "weak"), "2026-12-14T10-00-00")
        assertTrue(ask(b, "action" to "range").contains("Baseline (set 2026-12-14): mid, strong, weak"))
        assertTrue(ask(b, "action" to "labels").startsWith("Proposal only; nothing is changed"))
        assertEquals(ToolRisk.Read, b.find("eval_results")!!.risk)
    }
}
