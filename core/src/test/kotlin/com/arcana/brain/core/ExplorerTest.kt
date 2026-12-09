package com.arcana.brain.core

import com.arcana.brain.core.eval.EvalModel
import com.arcana.brain.core.eval.EvalReply
import java.nio.file.Files
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ExplorerTest {
    private fun call(name: String, vararg args: Pair<String, String>) = ToolCall(ToolFunction(name, buildJsonObject { args.forEach { (k, v) -> put(k, JsonPrimitive(v)) } }))
    private fun scripted(vararg replies: EvalReply, seen: MutableList<List<ChatMessage>> = mutableListOf()): EvalModel {
        val queue = ArrayDeque(replies.toList())
        return EvalModel { messages, _ -> seen += messages.toList(); queue.removeFirstOrNull() ?: EvalReply("(script ended)") }
    }

    private fun project(): Pair<java.nio.file.Path, ToolBox> {
        val root = Files.createTempDirectory("arcana-explore")
        val dir = Files.createDirectories(root.resolve("p"))
        Files.writeString(dir.resolve("login.py"), "def login(user):\n    return check(user)\n")
        return dir to ToolBox(Vault(dir), emptyList(), root.resolve("b"), shell = true, project = dir)
    }

    @Test
    fun theExplorerSearchesReadsAndReturnsOnlyItsReport() {
        val (dir, box) = project()
        val seen = mutableListOf<List<ChatMessage>>()
        val model = scripted(
            EvalReply("", listOf(call("find_symbol", "name" to "login"))),
            EvalReply("", listOf(call("read_file", "path" to "login.py"))),
            EvalReply("login is defined in login.py:1 and calls check."), seen = seen,
        )
        val steps = ArrayList<String>()
        val report = Explorer.run(model, box, "Where is login handled?", onStep = { steps += it })
        assertTrue(report.startsWith("Explorer report (2 tool calls):") && "login.py:1" in report, report)
        assertEquals(listOf("find_symbol login", "read_file login.py"), steps)
        assertTrue(seen.first().first().content.startsWith(Explorer.PROMPT.take(40)), "its own system prompt")
        assertTrue(seen.first().none { it.content.contains("Where is login") && it.role == "assistant" })
    }

    @Test
    fun theExplorerCanOnlyRead() {
        val (dir, box) = project()
        val names = (Explorer.definitions(box)).map { ((it as kotlinx.serialization.json.JsonObject)["function"] as kotlinx.serialization.json.JsonObject)["name"].toString().trim('"') }
        assertTrue(names.isNotEmpty() && names.all { it in Explorer.ALLOWED } && "edit_file" !in names && "run_command" !in names && "write_file" !in names, names.toString())
        val model = scripted(
            EvalReply("", listOf(call("write_file", "path" to "x.py", "content" to "boom"))),
            EvalReply("", listOf(call("run_command", "command" to "touch y"))),
            EvalReply("I could not change anything."),
        )
        val report = Explorer.run(model, box, "Fix it")
        assertTrue(report.startsWith("Explorer report (2 tool calls)"), report)
        assertTrue(!Files.exists(dir.resolve("x.py")) && !Files.exists(dir.resolve("y")), "nothing was written or run")
    }

    @Test
    fun whatTheExplorerReadsIsNotMarkedAsReadByTheMainModel() {
        val (dir, _) = project()
        val mainStamps = FileStamps()
        val main = ToolBox(Vault(dir), emptyList(), dir.resolveSibling("b2"), project = dir, stamps = mainStamps)
        val own = ToolBox(Vault(dir), emptyList(), dir.resolveSibling("b3"), project = dir, stamps = FileStamps())
        Explorer.run(scripted(EvalReply("", listOf(call("read_file", "path" to "login.py"))), EvalReply("done")), own, "look")
        val refused = main.execute(call("edit_file", "path" to "login.py", "old" to "check", "new" to "verify"))
        assertTrue("was not read in this session" in refused, refused)
    }

    @Test
    fun outOfStepsStillEndsWithAReport() {
        val (_, box) = project()
        val loop = EvalReply("", listOf(call("list_dir", "path" to ".")))
        val model = EvalModel { messages, tools ->
            if (tools.isEmpty()) EvalReply("Only the top level was listed; the rest was not reached.") else loop
        }
        val report = Explorer.run(model, box, "everything", maxSteps = 3)
        assertTrue(report.startsWith("Explorer report (3 tool calls)") && "not reached" in report, report)
        assertEquals("explore", PromptCatalog.entry("explore-system").id.let { EXPLORE })
    }
}
