package com.arcana.brain.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The tagged commands of a chat, kept under a compaction's summary. */
class TriesTest {
    private fun run(command: String, tag: String? = null) = ToolCall(ToolFunction("run_command", buildJsonObject { put("command", command); tag?.let { put("tag", it) } }))

    private fun result(text: String) = ChatMessage.toolResult("run_command", text)

    @Test
    fun taggedRunsAreListedWithHowTheyEnded() {
        val chat = listOf(
            ChatMessage.user("fix it"),
            ChatMessage.assistantCalls("", listOf(run("make test", "fix null check"), run("ls"))), result("exit code 1\nboom"), result("exit code 0\na"),
            ChatMessage.assistantCalls("", listOf(run("make test", "reorder\ninit"))), result("exit code 0 (no output)"),
            ChatMessage.assistantCalls("", listOf(run("npm start", "server"))), result("Started job 2: npm start\nIt keeps running."),
            ChatMessage.assistantCalls("", listOf(run("rm x", "clean"))), result("The user denied this action."),
        )
        assertEquals(
            listOf("1. fix null check · make test · failed (exit 1)", "2. reorder init · make test · ok", "3. server · npm start · started as job 2", "4. clean · rm x · not run"),
            Compaction.tries(chat),
        )
        val summary = Compaction.withTries("we worked", Compaction.tries(chat))
        assertTrue(summary.startsWith("we worked\n\nTries so far") && summary.endsWith("not run"))
        // a second compaction writes the list once, and a chat without tags adds nothing
        assertEquals(summary, Compaction.withTries(summary, Compaction.tries(chat)))
        assertEquals("we worked", Compaction.withTries(summary, emptyList()))
    }

    @Test
    fun aNewTagDoesNotMakeARepeatedCommandNew() {
        assertEquals(Compaction.callKey("run_command", run("make test", "a").function.arguments), Compaction.callKey("run_command", run("make test", "b").function.arguments))
        assertEquals(Compaction.callKey("run_command", run("make test").function.arguments), Compaction.callKey("run_command", run("make test", "b").function.arguments))
    }

    @Test
    fun anEvalIsNotOfferedTheTag() {
        val root = Files.createTempDirectory("tries")
        fun offered(eval: Boolean) = "\"tag\"" in ToolBox(Vault(Files.createDirectories(root.resolve("v"))), emptyList(), root.resolve("b"), shell = true, evalRun = eval).definitions().toString()
        assertTrue(offered(eval = false))
        assertTrue(!offered(eval = true))
    }
}
