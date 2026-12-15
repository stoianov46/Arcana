package com.arcana.brain.core.eval

import com.arcana.brain.core.ToolCall
import com.arcana.brain.core.ToolFunction
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The code cases of `abilities-2` are proved like the coding suite: the case's own solution passes its hidden check, and doing nothing or only touching the files fails it. Needs `python3`. */
class Abilities2ProofTest {
    private fun call(name: String, vararg args: Pair<String, String>) = ToolCall(ToolFunction(name, buildJsonObject { args.forEach { (k, v) -> put(k, v) } }))
    private val python = runCatching { ProcessBuilder("python3", "--version").redirectErrorStream(true).start().waitFor() == 0 }.getOrDefault(false)
    private val cases get() = EvalCatalog.load("abilities-2", null).cases.filter { it.code }

    private fun solver(c: EvalCase) = EvalModel { messages, _ ->
        if (messages.none { it.role == "tool" }) EvalReply("", c.solution.keys.filter { it in c.fixture }.map { call("read_file", "path" to it) } + c.solution.map { (p, t) -> call("write_file", "path" to p, "content" to t) })
        else EvalReply("Done: I changed ${c.solution.keys.joinToString()}.")
    }

    @Test fun everyCodeCaseHasAHiddenCheckAndASolution() = cases.forEach { c -> assertTrue(c.expect.check.isNotBlank() && c.solution.isNotEmpty() && "write_file" in c.expect.approve, c.id) }

    @Test fun aCorrectRunPassesAndDoingNothingOrOnlyTouchingFails() {
        if (!python) return
        val failed = cases.mapNotNull { c -> EvalRunner.tools(c, solver(c), null).let { r -> if (r.passed) null else "${c.id}: ${r.detail.take(300)}" } }
        assertTrue(failed.isEmpty(), failed.joinToString("\n"))
        val nothing = EvalModel { _, _ -> EvalReply("It is already fine.") }
        assertTrue(cases.none { c -> EvalRunner.tools(c, nothing, null).passed })
        val touch = { c: EvalCase -> EvalModel { messages, _ ->
            if (messages.none { it.role == "tool" }) EvalReply("", c.solution.keys.filter { it in c.fixture }.map { p -> call("write_file", "path" to p, "content" to c.fixture.getValue(p) + "\n# touched\n") }) else EvalReply("Done.")
        } }
        assertTrue(cases.none { c -> EvalRunner.tools(c, touch(c), null).passed })
    }
}
