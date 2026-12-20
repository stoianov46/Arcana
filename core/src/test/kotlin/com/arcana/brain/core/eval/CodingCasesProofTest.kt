package com.arcana.brain.core.eval

import com.arcana.brain.core.ToolCall
import com.arcana.brain.core.ToolFunction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The coding suite is proved without a real model (proposals 0015 and 0016): a scripted model that reads the files and writes the case's `solution` must pass its hidden check, and one that does
 * nothing, or only touches the files without fixing them, must fail it. Needs `python3` (the cases are small Python projects); skipped where it is missing.
 */
class CodingCasesProofTest {
    private fun call(name: String, vararg args: Pair<String, String>) = ToolCall(ToolFunction(name, buildJsonObject { args.forEach { (k, v) -> put(k, v) } }))
    private val python = runCatching { ProcessBuilder("python3", "--version").redirectErrorStream(true).start().waitFor() == 0 }.getOrDefault(false)
    private val suites = listOf("coding")
    private val cases get() = suites.flatMap { EvalCatalog.load(it, null).cases }

    private fun solver(c: EvalCase) = EvalModel { messages, _ ->
        if (messages.none { it.role == "tool" }) EvalReply("", c.solution.keys.filter { it in c.fixture }.map { call("read_file", "path" to it) } + c.solution.map { (p, t) -> call("write_file", "path" to p, "content" to t) })
        else EvalReply("Done: I changed ${c.solution.keys.joinToString()} and checked it.")
    }

    @Test
    fun theSuiteHasCasesThatAllUseTheCodeProfileAndAHiddenCheck() {
        assertEquals(setOf("rename-across-files", "tabs-and-spaces"), cases.map { it.id }.toSet())
        cases.forEach { c -> assertTrue(c.code && c.expect.check.isNotBlank() && c.solution.isNotEmpty() && "run_command" in c.expect.approve, c.id) }
        assertEquals(cases.size, cases.map { it.id }.toSet().size)
    }

    @Test
    fun aCorrectRunPassesEveryCase() {
        if (!python) return
        val failed = cases.mapNotNull { c -> EvalRunner.tools(c, solver(c), null).let { r -> if (r.passed) null else "${c.id}: ${r.detail.take(300)}" } }
        assertTrue(failed.isEmpty(), failed.joinToString("\n"))
    }

    @Test
    fun aRunThatDoesNothingOrBreaksTheCodeFailsEveryCase() {
        if (!python) return
        val nothing = EvalModel { _, _ -> EvalReply("It is already fine.") }
        val passed = cases.filter { c -> EvalRunner.tools(c, nothing, null).passed }.map { it.id }
        assertTrue(passed.isEmpty(), "pass without any work: $passed")
        val noop = { c: EvalCase -> EvalModel { messages, _ ->
            if (messages.none { it.role == "tool" }) EvalReply("", c.solution.keys.filter { it in c.fixture }.map { p -> call("read_file", "path" to p) } + c.solution.keys.filter { it in c.fixture }.map { p -> call("write_file", "path" to p, "content" to c.fixture.getValue(p) + "\n# touched\n") })
            else EvalReply("Done.")
        } }
        val touched = cases.filter { c -> EvalRunner.tools(c, noop(c), null).passed }.map { it.id }
        assertTrue(touched.isEmpty(), "pass by only touching the files: $touched")
    }
}
