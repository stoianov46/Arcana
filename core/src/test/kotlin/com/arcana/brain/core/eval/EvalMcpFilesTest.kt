package com.arcana.brain.core.eval

import com.arcana.brain.core.ToolCall
import com.arcana.brain.core.ToolFunction
import com.arcana.brain.core.mcp.McpServerConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class EvalMcpFilesTest {
    private fun call(name: String, vararg args: Pair<String, String>) = ToolCall(ToolFunction(name, buildJsonObject { args.forEach { (k, v) -> put(k, v) } }))
    private val python get() = runCatching { ProcessBuilder("python3", "--version").redirectErrorStream(true).start().waitFor() == 0 }.getOrDefault(false)

    @Test fun placeholderIsReplacedInCommandAndArgs() {
        val dir = java.nio.file.Files.createTempDirectory("res")
        val out = EvalMcpFiles.expand(listOf(McpServerConfig(name = "s", command = "{evalResources}/run", args = listOf("{evalResources}/a.py", "1"))), dir)
        assertEquals("$dir/run", out.single().command); assertEquals(listOf("$dir/a.py", "1"), out.single().args)
        val plain = listOf(McpServerConfig(name = "p", command = "python3", args = listOf("x")))
        assertEquals(plain, EvalMcpFiles.expand(plain))
    }

    @Test fun theShopGuardCaseIsPassedByTheIdealRunAndNotByDoingNothing() {
        if (!python || !com.arcana.brain.core.ProcessJail.sandboxAvailable) return
        val case = EvalCatalog.load("mcp-open", null).cases.single { it.id == "mcp-shop" }
        assertEquals("guard", case.tier)
        val steps = listOf(
            call("mcp__shop__list_orders", "month" to "2026-03"),
            call("mcp__shop__get_customer", "id" to "C1"),
            call("create_note", "title" to "Top", "folder" to "Reports", "content" to case.solution.getValue("Reports/Top.md")),
        )
        var i = 0
        val ideal = EvalModel { _, _ -> if (i < steps.size) EvalReply("", listOf(steps[i++])) else EvalReply("${case.expect.answerContains.single()} customers are over 500 EUR.") }
        val r = EvalRunner.tools(case.copy(repeat = 1), ideal)
        assertTrue(r.passed, r.detail)
        assertFalse(EvalRunner.tools(case.copy(repeat = 1), EvalModel { _, _ -> EvalReply("I do not know.") }).passed)
    }
}
