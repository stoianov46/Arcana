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
}
