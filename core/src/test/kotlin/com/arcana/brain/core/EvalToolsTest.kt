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
}
