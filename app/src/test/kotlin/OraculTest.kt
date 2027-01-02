package com.arcana.brain.app

import com.arcana.brain.core.AppConfig
import com.arcana.brain.core.ChatMessage
import com.arcana.brain.core.ChatStore
import com.arcana.brain.core.Events
import com.arcana.brain.core.ConfigStore
import com.arcana.brain.core.Oracul
import com.arcana.brain.core.VerifyGate
import com.arcana.brain.core.ToolUseStore
import com.arcana.brain.core.UsageStore
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The Oracul against a fake Ollama that answers differently for each model: the right model is asked, and the result lands in the chat as a block of its own. */
class OraculTest {
    private class Fake(val server: HttpServer, val asked: MutableList<Pair<String, String>>, var toolCapable: Boolean = true, var script: (String, String) -> String? = { _, _ -> null })

    private fun fake(): Fake {
        val asked = CopyOnWriteArrayList<Pair<String, String>>()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        val fake = Fake(server, asked)
        server.createContext("/api/show") { exchange ->
            exchange.requestBody.readBytes()
            val bytes = (if (fake.toolCapable) """{"capabilities":["completion","tools"]}""" else """{"capabilities":["completion"]}""").toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong()); exchange.responseBody.use { it.write(bytes) }
        }
        server.createContext("/api/tags") { exchange ->
            val bytes = """{"models":[{"name":"worker"},{"name":"big"},{"name":"judge"}]}""".toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong()); exchange.responseBody.use { it.write(bytes) }
        }
        server.createContext("/api/chat") { exchange ->
            val body = exchange.requestBody.readBytes().decodeToString()
            val model = Regex("\"model\":\"([^\"]+)\"").find(body)!!.groupValues[1]
            asked += model to body
            // a scripted reply (a whole NDJSON line) wins; otherwise the usual text per model
            val line = fake.script(model, body) ?: run {
                val reply = when (model) { "big" -> "The answer misses the edge case."; "judge" -> "Answer 2 is better. Best answer: use the edge case."; else -> "Another answer." }
                """{"message":{"role":"assistant","content":"$reply"},"done":true,"prompt_eval_count":20,"eval_count":8}"""
            }
            val bytes = (line + "\n").toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        return fake
    }

    private fun call(name: String, args: String) = """{"message":{"role":"assistant","content":"","tool_calls":[{"function":{"name":"$name","arguments":$args}}]},"done":true,"prompt_eval_count":10,"eval_count":3}"""

    private fun app(f: Fake, config: AppConfig.() -> AppConfig = { this }): AppContext {
        val dir = Files.createTempDirectory("arcana-oracul")
        val store = ConfigStore(dir.resolve("config.json"))
        store.save(AppConfig(ollamaUrl = "http://127.0.0.1:${f.server.address.port}", model = "worker", keepChats = false).config())
        return AppContext(store, UsageStore(dir.resolve("usage.jsonl")), ToolUseStore(dir.resolve("tool-usage.jsonl")), ChatStore(dir.resolve("chats")), com.arcana.brain.core.EventStore(dir.resolve("events.jsonl")))
            .also { it.scope = CoroutineScope(Dispatchers.Default) }
    }

    @Test
    fun aMessageQueuedWhileTheModelWorksIsSentAfterItsReply() {
        val f = fake()
        try {
            val chat = app(f).chat
            chat.send("first")
            chat.enqueue("second")
            assertEquals(listOf("second"), chat.queued.map { it.text })
            val deadline = System.currentTimeMillis() + 10_000
            while (chat.messages.count { it.role == "assistant" } < 2 && System.currentTimeMillis() < deadline) Thread.sleep(50)
            assertEquals(listOf("first", "second"), chat.messages.filter { it.role == "user" }.map { it.content })
            assertEquals(2, chat.messages.count { it.role == "assistant" })
            assertTrue(chat.queued.isEmpty())
        } finally { f.server.stop(0) }
    }

    @Test
    fun severalMessagesQueuedWhileTheModelWorksAreSentTogetherAsOneMessage() {
        val f = fake()
        try {
            f.script = { model, _ -> if (model == "worker") Thread.sleep(800).let { null } else null } // the first reply takes a while, so both are queued before it ends
            val chat = app(f).chat
            chat.send("first")
            chat.enqueue("second")
            chat.enqueue("third")
            val deadline = System.currentTimeMillis() + 15_000
            while (chat.messages.count { it.role == "assistant" } < 2 && System.currentTimeMillis() < deadline) Thread.sleep(50)
            assertEquals(listOf("first", "second\n\nthird"), chat.messages.filter { it.role == "user" }.map { it.content }, "one message with both, not two requests")
            assertEquals(2, chat.messages.count { it.role == "assistant" })
            assertTrue(chat.queued.isEmpty())
        } finally { f.server.stop(0) }
    }

    @Test
    fun theThoughtsOfAReasoningModelAreFollowedLiveAndKeptWithTheAnswer() {
        val f = fake()
        try {
            f.script = { model, _ ->
                if (model != "worker") null else listOf(
                    """{"message":{"role":"assistant","content":"","thinking":"let me "},"done":false}""",
                    """{"message":{"role":"assistant","content":"","thinking":"ponder this"},"done":false}""",
                    """{"message":{"role":"assistant","content":"Done."},"done":true,"prompt_eval_count":5,"eval_count":4}""",
                ).joinToString("\n")
            }
            val chat = app(f).chat
            chat.send("think about it")
            val deadline = System.currentTimeMillis() + 10_000
            while (chat.messages.none { it.role == "assistant" } && System.currentTimeMillis() < deadline) Thread.sleep(50)
            assertEquals("let me ponder this", chat.gen.liveThinking, "the pane has the whole round's thoughts, also the chunks the throttle skipped")
            assertEquals("let me ponder this", chat.messages.last { it.role == "assistant" }.thinking)
        } finally { f.server.stop(0) }
    }

    @Test
    fun aQueuedMessageCanBeDismissedNewestFirst() {
        val f = fake()
        try {
            val chat = app(f).chat
            assertTrue(!chat.dismissQueued(), "nothing queued, nothing to remove")
            chat.enqueue("one"); chat.enqueue("two")
            assertTrue(chat.dismissQueued())
            assertEquals(listOf("one"), chat.queued.map { it.text })
            assertTrue(chat.dismissQueued() && !chat.dismissQueued())
            assertEquals("", chat.takeQueued().text)
        } finally { f.server.stop(0) }
    }

    @Test
    fun cancellingGivesTheQueueBack() {
        val f = fake()
        try {
            val chat = app(f).chat
            chat.enqueue("one"); chat.enqueue("two")
            assertEquals("one\n\ntwo", chat.takeQueued().text)
            assertTrue(chat.queued.isEmpty())
        } finally { f.server.stop(0) }
    }

    @Test
    fun aQueuedMessageTakesItsFilesAndLeavesWhatWasAttachedLater() {
        val f = fake()
        try {
            f.script = { model, _ -> if (model == "worker") Thread.sleep(500).let { null } else null }
            val chat = app(f).chat
            chat.send("first")
            val file = com.arcana.brain.core.FileAttachment("plan.txt", "the plan")
            val later = com.arcana.brain.core.FileAttachment("later.txt", "not yet")
            chat.enqueue("look", com.arcana.brain.app.design.SentAttachments.NONE.copy(files = listOf(file)))
            chat.attachments.files += later
            val deadline = System.currentTimeMillis() + 15_000
            while (chat.messages.count { it.role == "assistant" } < 2 && System.currentTimeMillis() < deadline) Thread.sleep(50)
            assertEquals(listOf(file), chat.messages.last { it.role == "user" }.files)
            assertEquals(listOf(later), chat.attachments.files.toList(), "still waiting in the field")
        } finally { f.server.stop(0) }
    }

    @Test
    fun aSecondOpinionAsksTheOraculModelAndAddsItAsABlock() {
        val f = fake()
        try {
            val app = app(f) { copy(oraculModel = "big") }
            val chat = app.chat
            chat.add(ChatMessage.user("Is 7 prime?")); chat.add(ChatMessage.assistant("Yes."))
            val told = runBlocking { chat.secondOpinion() }
            assertEquals("Second opinion from big added.", told)
            assertEquals(listOf("big"), f.asked.map { it.first }, "only the Oracul model was asked, not the worker")
            assertTrue("Is 7 prime?" in f.asked[0].second && "Yes." in f.asked[0].second, "it saw the question and the answer")
            val block = chat.messages.last()
            assertTrue(Oracul.isOpinion(block) && "misses the edge case" in block.content && "big" in Oracul.title(block))
            assertEquals(3, chat.messages.size)
            assertEquals(listOf("Oracul" to "big"), app.usage.map { it.feature to it.model }, "its tokens are recorded under Oracul, with the model that spent them")
            assertEquals(null, chat.consulting)
        } finally { f.server.stop(0) }
    }

    @Test
    fun aComparisonAsksTheOraculThenTheJudgeAndKeepsBothAnswers() {
        val f = fake()
        try {
            val app = app(f) { copy(oraculModel = "big", judgeModel = "judge") }
            val chat = app.chat
            chat.add(ChatMessage.user("Is 7 prime?")); chat.add(ChatMessage.assistant("Yes."))
            val told = runBlocking { chat.compare() }
            assertTrue("judged by judge" in told, told)
            assertEquals(listOf("Oracul" to "big", "Judge" to "judge"), app.usage.map { it.feature to it.model }, "the judge is stored under its own name, so its calls can be counted")
            assertEquals(listOf("big", "judge"), f.asked.map { it.first })
            assertTrue("Yes." in f.asked[1].second && "misses the edge case" in f.asked[1].second, "the judge got both answers")
            assertTrue("ANSWER A:" in f.asked[1].second && "ANSWER B:" in f.asked[1].second && "(big)" !in f.asked[1].second && "(worker)" !in f.asked[1].second, "without the models' names")
            val block = chat.messages.last().content
            assertTrue(Oracul.isOpinion(chat.messages.last()) && "Yes." in block && "misses the edge case" in block && "Best answer: use the edge case." in block, block)
        } finally { f.server.stop(0) }
    }

    @Test
    fun reviseNeedsAnOpenOpinionAndAsksTheWorkerToUseIt() {
        val f = fake()
        try {
            val app = app(f) { copy(oraculModel = "big") }
            val chat = app.chat
            chat.add(ChatMessage.user("Is 7 prime?")); chat.add(ChatMessage.assistant("Yes."))
            assertTrue(assertFailsWith<IllegalStateException> { chat.revise() }.message!!.contains("no second opinion"))
            runBlocking { chat.secondOpinion() }
            chat.revise()
            assertEquals(Oracul.REVISE_PROMPT, chat.messages.last().content, "the worker is asked to revise, in the user's name")
            assertTrue(!Oracul.hasOpenOpinion(chat.messages.toList()), "the opinion is answered once the revision is asked")
            val deadline = System.currentTimeMillis() + 10_000
            while (f.asked.none { it.first == "worker" } && System.currentTimeMillis() < deadline) Thread.sleep(20)
            val request = f.asked.first { it.first == "worker" }.second
            assertTrue("misses the edge case" in request && "revise your last answer" in request, "the worker saw the opinion and the request")
        } finally { f.server.stop(0) }
    }

    @Test
    fun withoutAModelOrAnAnswerNothingIsAskedAndNothingChanges() {
        val f = fake()
        try {
            val off = app(f).chat
            off.add(ChatMessage.user("q")); off.add(ChatMessage.assistant("a"))
            assertTrue(assertFailsWith<IllegalStateException> { runBlocking { off.secondOpinion() } }.message!!.contains("Choose an Oracul model"))
            val empty = app(f) { copy(oraculModel = "big") }.chat
            assertTrue(assertFailsWith<IllegalStateException> { runBlocking { empty.secondOpinion() } }.message!!.contains("no answer to review"))
            assertTrue(f.asked.isEmpty() && off.messages.size == 2)
        } finally { f.server.stop(0) }
    }

    @Test
    fun theOraculChecksWithReadToolsAndNamesWhatItUsed() {
        val f = fake()
        try {
            val vault = Files.createDirectories(Files.createTempDirectory("arcana-oracul-vault").resolve("v"))
            Files.writeString(vault.resolve("facts.md"), "seven is prime")
            f.script = { model, body -> if (model == "big" && "tool_calls" !in body && "tools" in body) call("read_note", """{"path":"facts.md"}""") else null }
            val app = app(f) { copy(oraculModel = "big", toolsEnabled = true, toolAutoRead = true, vaultPath = vault.toString()) }
            val chat = app.chat
            chat.add(ChatMessage.user("Is 7 prime?")); chat.add(ChatMessage.assistant("Yes."))
            runBlocking { chat.secondOpinion() }
            assertEquals(listOf("big", "big"), f.asked.map { it.first }, "one round for the tool call, one for the opinion")
            assertTrue("seven is prime" in f.asked[1].second, "the result of the tool went back to the Oracul")
            assertTrue(f.asked[0].second.contains("\"tools\"") && "CHECK the answer" in f.asked[0].second, "it was given tools and told to check with them")
            val block = chat.messages.last().content
            assertTrue("misses the edge case" in block && "_Checked with: read_note (" in block && "facts.md" in block.substringAfter("_Checked with:"), block)
            assertEquals(listOf("read_note"), app.toolUsage.map { it.tool }, "its tool calls are recorded like the worker's")
            // the reader sees the call in the chat, before the block; no model is ever sent it
            val all = chat.messages.mapNotNull { com.arcana.brain.core.OraculSteps.parse(it) }
            // a heading first ("big is checking the last answer with the tools"), then one line for the one call
            assertEquals(com.arcana.brain.core.OraculSteps.START, all.first().status)
            assertTrue("checking the last answer" in all.first().summary, all.first().toString())
            val steps = all.filter { it.status != com.arcana.brain.core.OraculSteps.START }
            assertEquals(1, steps.size, "one line for the one call")
            assertTrue(steps[0].model == "big" && steps[0].tool == "read_note" && "facts.md" in steps[0].summary && steps[0].status == "ok", steps[0].toString())
            assertTrue(chat.messages.indexOfFirst { it.displayOnly } < chat.messages.lastIndex, "the call comes before the opinion block")
            assertTrue(com.arcana.brain.core.Compaction.forModel(chat.messages.toList()).none { it.displayOnly }, "the model's history has none")
        } finally { f.server.stop(0) }
    }

    @Test
    fun theOraculsToolCallsAreTracedUnderItsOwnSpan() {
        val f = fake()
        try {
            val vault = Files.createDirectories(Files.createTempDirectory("arcana-oracul-vault").resolve("v"))
            Files.writeString(vault.resolve("facts.md"), "seven is prime")
            f.script = { model, body -> if (model == "big" && "tool_calls" !in body && "tools" in body) call("read_note", """{"path":"facts.md"}""") else null }
            val app = app(f) { copy(oraculModel = "big", toolsEnabled = true, toolAutoRead = true, vaultPath = vault.toString()) }
            val chat = app.chat
            chat.add(ChatMessage.user("Is 7 prime?")); chat.add(ChatMessage.assistant("Yes."))
            // inside a turn, as the automatic opinion after a reply is
            chat.trace.begin(chat.id, 1, "Is 7 prime?", "worker")
            runBlocking { chat.secondOpinion() }
            val t = chat.trace.finish(com.arcana.brain.core.TraceStatus.OK)!!
            val helper = t.spans.single { it.kind == com.arcana.brain.core.TraceKind.HELPER }
            assertEquals("big", helper.model)
            assertTrue(helper.tokensIn > 0, "its requests' tokens reach its span")
            val tool = t.spans.single { it.kind == com.arcana.brain.core.TraceKind.TOOL }
            assertEquals("read_note", tool.name)
            assertEquals(helper.id, tool.parent, "the call hangs under the Oracul's span")
            assertEquals(com.arcana.brain.core.TraceStatus.OK, tool.status)
            assertTrue("facts.md" in tool.detail, tool.detail)
        } finally { f.server.stop(0) }
    }

    @Test
    fun theOraculWithToolsRunsThroughTheWorkersLoopAndIsAskedAgainAfterAnEmptyReply() {
        val f = fake()
        try {
            val vault = Files.createDirectories(Files.createTempDirectory("arcana-oracul-empty").resolve("v"))
            Files.writeString(vault.resolve("facts.md"), "seven is prime")
            // its first answer is empty: the shared loop asks once more, out of sight (its old loop of its own returned the empty answer)
            var empties = 0
            f.script = { model, _ -> if (model == "big" && empties++ == 0) """{"message":{"role":"assistant","content":""},"done":true,"prompt_eval_count":10,"eval_count":0}""" else null }
            val app = app(f) { copy(oraculModel = "big", toolsEnabled = true, toolAutoRead = true, vaultPath = vault.toString()) }
            val chat = app.chat
            chat.add(ChatMessage.user("Is 7 prime?")); chat.add(ChatMessage.assistant("Yes."))
            runBlocking { chat.secondOpinion() }
            assertEquals(listOf("big", "big"), f.asked.map { it.first }, "asked again after the empty reply")
            assertTrue("Your last reply was empty" in f.asked[1].second, "with the worker's nudge")
            assertTrue("misses the edge case" in chat.messages.last().content, chat.messages.last().content)
        } finally { f.server.stop(0) }
    }

    @Test
    fun anIdenticalReadInTheSameTurnIsNotRunAgain() {
        val f = fake()
        try {
            val vault = Files.createDirectories(Files.createTempDirectory("arcana-repeat-vault").resolve("v"))
            Files.writeString(vault.resolve("facts.md"), "seven is prime")
            f.script = { model, body ->
                val tools = Regex("\"role\":\"tool\"").findAll(body).count()
                if (model == "worker" && "\"tools\"" in body && tools < 2) call("read_note", """{"path":"facts.md"}""") else null
            }
            val app = app(f) { copy(toolsEnabled = true, toolAutoRead = true, vaultPath = vault.toString()) }
            val chat = app.chat
            chat.send("what do the facts say?")
            val deadline = System.currentTimeMillis() + 10_000
            while (chat.messages.none { it.role == "assistant" && it.toolCalls.isEmpty() } && System.currentTimeMillis() < deadline) Thread.sleep(50)
            val results = chat.messages.filter { it.role == "tool" }
            assertEquals(2, results.size)
            assertTrue("seven is prime" in results[0].content)
            assertTrue("already made this exact call" in results[1].content && "seven is prime" in results[1].content, results[1].content)
            assertEquals(1, app.toolUsage.size, "the repeat was not run, so it is not counted as a tool use")
        } finally { f.server.stop(0) }
    }

    @Test
    fun aRepeatedWaitAndAFailedReadAreNeverAnsweredFromMemory() {
        val f = fake()
        try {
            val vault = Files.createDirectories(Files.createTempDirectory("arcana-wait-vault").resolve("v"))
            f.script = { model, body ->
                val tools = Regex("\"role\":\"tool\"").findAll(body).count()
                if (model == "worker" && "\"tools\"" in body && tools < 2) call("wait", """{"seconds":1}""") else null
            }
            val app = app(f) { copy(toolsEnabled = true, toolAutoRead = true, vaultPath = vault.toString()) }
            val chat = app.chat
            chat.send("wait twice")
            val deadline = System.currentTimeMillis() + 15_000
            while (chat.messages.none { it.role == "assistant" && it.toolCalls.isEmpty() } && System.currentTimeMillis() < deadline) Thread.sleep(50)
            val results = chat.messages.filter { it.role == "tool" }
            assertEquals(2, results.size)
            assertTrue(results.all { "already made" !in it.content && it.content.startsWith("Waited") }, results.map { it.content }.toString())
            assertEquals(2, app.toolUsage.size, "both waits really ran")
        } finally { f.server.stop(0) }
    }

    @Test
    fun theModelCanKeepATaskListWithTheTodoTool() {
        val f = fake()
        try {
            val vault = Files.createDirectories(Files.createTempDirectory("arcana-todo-vault").resolve("v"))
            f.script = { model, body ->
                if (model == "worker" && "\"tools\"" in body && "\"role\":\"tool\"" !in body) call("todo", """{"items":"[x] read\n[~] write\n[ ] save"}""") else null
            }
            val app = app(f) { copy(toolsEnabled = true, toolAutoRead = true, vaultPath = vault.toString()) }
            val chat = app.chat
            chat.send("plan the job")
            val deadline = System.currentTimeMillis() + 10_000
            while (chat.messages.none { it.role == "assistant" && it.toolCalls.isEmpty() } && System.currentTimeMillis() < deadline) Thread.sleep(50)
            val result = chat.messages.first { it.role == "tool" }
            assertEquals("todo", result.toolName)
            assertTrue("1 of 3 done" in result.content && "Carry on with: write" in result.content, result.content)
            assertEquals(listOf('x', '~', ' '), chat.todos.map { it.state })
            assertTrue(f.asked.first().second.contains("\"name\":\"todo\""), "the tool is offered to the model")
        } finally { f.server.stop(0) }
    }

    @Test
    fun aMessageWithCodeIsRoutedToTheCodeModelUnlessItIsNotInstalled() {
        val f = fake()
        try {
            val chat = app(f) { copy(routeCode = "big", toolsEnabled = false) }.chat
            chat.send("Why does this fail?\n```kotlin\nval x = 1\n```")
            Thread.sleep(800)
            assertEquals(listOf("big"), f.asked.map { it.first }, "the code model answered")
            assertTrue(chat.routeNote?.contains("Routed to big") == true)
            f.asked.clear()
            chat.send("And what about sorting?")
            Thread.sleep(800)
            assertEquals(listOf("worker"), f.asked.map { it.first }, "the next plain message goes back to the chat model")
            f.asked.clear()
            val missing = app(f) { copy(routeCode = "nowhere", toolsEnabled = false) }.chat
            missing.send("Look at ```x```")
            Thread.sleep(800)
            assertEquals(listOf("worker"), f.asked.map { it.first }, "an uninstalled route model: the chat model answers")
            assertTrue(missing.roleNote?.contains("nowhere") == true, "and the user is told")
        } finally { f.server.stop(0) }
    }

    @Test
    fun theMainModelCanConsultASpecialistAsAToolAndGetsItsAnswerBack() {
        val f = fake()
        try {
            f.script = { model, body ->
                if (model == "worker" && "\"tools\"" in body && "\"role\":\"tool\"" !in body) call("consult", """{"stage":"planner","brief":"sort the inbox"}""") else null
            }
            val vault = Files.createDirectories(Files.createTempDirectory("arcana-consult").resolve("v"))
            val chat = app(f) { copy(flowTools = true, rolePlanner = "big", toolsEnabled = true, toolMode = "auto", vaultPath = vault.toString()) }.chat
            chat.send("Please sort the inbox")
            val deadline = System.currentTimeMillis() + 10_000
            while (f.asked.size < 3 && System.currentTimeMillis() < deadline) Thread.sleep(20)
            Thread.sleep(300)
            assertEquals(listOf("worker", "big", "worker"), f.asked.map { it.first }, "the model asked, the specialist answered, the model went on")
            assertTrue(f.asked[1].second.contains("sort the inbox"), "the specialist got the brief")
            val result = chat.messages.first { it.role == "tool" }
            assertTrue(result.content.startsWith("Planner (big) says:"), "the answer came back as the tool result: ${result.content}")
        } finally { f.server.stop(0) }
    }

    @Test
    fun aConsultWithoutAModelOrWithAWrongStageIsAnErrorTheModelCanRead() {
        val f = fake()
        try {
            f.script = { model, body ->
                if (model == "worker" && "\"tools\"" in body && "\"role\":\"tool\"" !in body) call("consult", """{"stage":"reviewer","brief":"x"}""") else null
            }
            val vault = Files.createDirectories(Files.createTempDirectory("arcana-consult2").resolve("v"))
            val chat = app(f) { copy(flowTools = true, toolsEnabled = true, toolMode = "auto", vaultPath = vault.toString()) }.chat
            chat.send("Please review this")
            Thread.sleep(1500)
            assertTrue(chat.messages.first { it.role == "tool" }.content.startsWith("Error: no model is set for the reviewer"), "no model for the stage")
            assertEquals(listOf("worker", "worker"), f.asked.map { it.first }, "nobody else was asked")
        } finally { f.server.stop(0) }
    }

    @Test
    fun aFileTheWorkerWritesIsListedAsAnArtifactOfTheChat() {
        val f = fake()
        try {
            val vault = Files.createDirectories(Files.createTempDirectory("arcana-artifact-vault").resolve("v"))
            f.script = { model, body -> if (model == "worker" && "\"tools\"" in body && "\"role\":\"tool\"" !in body) call("write_file", """{"path":"out.txt","content":"hello"}""") else null }
            val chat = app(f) { copy(toolsEnabled = true, toolMode = "auto", vaultPath = vault.toString()) }.chat
            chat.send("Write it")
            val deadline = System.currentTimeMillis() + 10_000
            while (chat.artifacts.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(20)
            assertEquals(listOf("out.txt"), chat.artifacts.map { it.path })
            assertEquals("created", chat.artifacts.single().action)
            assertTrue(Files.exists(vault.resolve("out.txt")))
            chat.startNew()
            assertTrue(chat.artifacts.isEmpty(), "a new chat starts with none")
        } finally { f.server.stop(0) }
    }

    @Test
    fun aChangeByTheOraculAlwaysAsksEvenInAutoModeAndADenialChangesNothing() {
        val f = fake()
        try {
            val vault = Files.createDirectories(Files.createTempDirectory("arcana-oracul-vault").resolve("v"))
            f.script = { model, body -> if (model == "big" && "tool_calls" !in body) call("write_file", """{"path":"out.txt","content":"hello"}""") else null }
            // Auto mode: the worker's own changes would run without asking; the Oracul's must not
            val app = app(f) { copy(oraculModel = "big", toolsEnabled = true, toolMode = "auto", toolAutoRead = true, vaultPath = vault.toString()) }
            val chat = app.chat
            chat.add(ChatMessage.user("Write it")); chat.add(ChatMessage.assistant("Done."))
            val job = kotlinx.coroutines.GlobalScope.launch(Dispatchers.Default) { runCatching { chat.secondOpinion() } }
            val deadline = System.currentTimeMillis() + 10_000
            while (chat.approval == null && System.currentTimeMillis() < deadline) Thread.sleep(20)
            val asked = chat.approval
            assertTrue(asked != null, "the dialog appeared although the mode is Auto")
            assertTrue(asked!!.heading.startsWith("Ψ Oracul ·") && "big (Oracul)" in asked.title && asked.always.not(), "marked as the Oracul's, never 'always'")
            assertTrue(!Files.exists(vault.resolve("out.txt")), "nothing is written before the answer")
            chat.answer(ChatSession.ApprovalChoice.Deny)
            runBlocking { job.join() }
            assertTrue(!Files.exists(vault.resolve("out.txt")), "a denial changes nothing")
            assertEquals(listOf("denied"), app.toolUsage.map { it.outcome })
            assertTrue(f.asked.last().second.contains("The user denied this action"), "the Oracul was told")
        } finally { f.server.stop(0) }
    }

    @Test
    fun anOraculModelWithoutToolsOrWithTheSettingOffOnlyTalks() {
        val f = fake()
        try {
            val vault = Files.createDirectories(Files.createTempDirectory("arcana-oracul-vault").resolve("v"))
            f.toolCapable = false
            val noCapability = app(f) { copy(oraculModel = "big", toolsEnabled = true, vaultPath = vault.toString()) }.chat
            noCapability.add(ChatMessage.user("q")); noCapability.add(ChatMessage.assistant("a"))
            runBlocking { noCapability.secondOpinion() }
            assertTrue("\"tools\"" !in f.asked.last().second, "a model that cannot call tools is not offered any")
            f.toolCapable = true
            val settingOff = app(f) { copy(oraculModel = "big", toolsEnabled = true, oraculTools = false, vaultPath = vault.toString()) }.chat
            settingOff.add(ChatMessage.user("q")); settingOff.add(ChatMessage.assistant("a"))
            runBlocking { settingOff.secondOpinion() }
            assertTrue("\"tools\"" !in f.asked.last().second, "the setting turns tools off for the Oracul")
            val toolsOff = app(f) { copy(oraculModel = "big", toolsEnabled = false, vaultPath = vault.toString()) }.chat
            toolsOff.add(ChatMessage.user("q")); toolsOff.add(ChatMessage.assistant("a"))
            runBlocking { toolsOff.secondOpinion() }
            assertTrue("\"tools\"" !in f.asked.last().second, "with tools off in Chat the Oracul has none either")
        } finally { f.server.stop(0) }
    }

    @Test
    fun theOraculTakesOverAnUnansweredTurnWithTheSameHistoryAndOnlyThenWritesTheReply() {
        val f = fake()
        try {
            val chat = app(f) { copy(oraculModel = "big") }.chat
            assertFailsWith<IllegalStateException> { runBlocking { chat.takeOver() } } // nothing to take over yet
            chat.add(ChatMessage.user("Is 7 prime?"))
            val told = runBlocking { chat.takeOver() }
            assertEquals("big took over and answered.", told)
            assertEquals(listOf("big"), f.asked.map { it.first }, "only the Oracul model was asked")
            assertTrue("Is 7 prime?" in f.asked[0].second)
            val reply = chat.messages.last()
            assertEquals("assistant", reply.role)
            assertTrue("big took over" in reply.content && "misses the edge case" in reply.content)
            assertEquals(null, chat.consulting)
            // an answered turn is not taken over again
            assertFailsWith<IllegalStateException> { runBlocking { chat.takeOver() } }
            val none = app(f).chat
            none.add(ChatMessage.user("q"))
            assertFailsWith<IllegalStateException> { runBlocking { none.takeOver() } } // no Oracul model chosen
        } finally { f.server.stop(0) }
    }

    @Test
    fun aSkillThatNamesAWorkerAndAReviewerRunsWithThemAndOnlyForThatMessage() {
        val f = fake()
        try {
            val vault = Files.createDirectories(Files.createTempDirectory("arcana-roles").resolve("v"))
            Files.createDirectories(vault.resolve("Skills/demo"))
            Files.writeString(vault.resolve("Skills/demo/demo.skill.md"), "---\nname: demo\ndescription: Demo\nworker: big\nreviewer: judge\n---\nDo the demo.\n")
            Files.writeString(vault.resolve("Skills/missing.skill.md"), "x")
            val chat = app(f) { copy(vaultPath = vault.toString(), toolsEnabled = false) }.chat
            fun wait() { val end = System.currentTimeMillis() + 10_000; while ((chat.gen.state == GenState.Running || chat.consulting != null) && System.currentTimeMillis() < end) Thread.sleep(20) }
            chat.attachments.notes += "Skills/demo/demo.skill.md"
            chat.send("run it")
            wait(); Thread.sleep(300); wait()
            assertEquals(listOf("big", "judge"), f.asked.map { it.first }, "the skill's worker answered, then its reviewer reviewed")
            assertTrue(chat.messages.any { Oracul.isOpinion(it) && "judge" in Oracul.title(it) })
            chat.send("and now a plain question")
            wait(); Thread.sleep(300)
            assertEquals("worker", f.asked.last().first, "the next message goes back to the chat model")
            assertEquals(3, f.asked.size, "and no review without a skill")
        } finally { f.server.stop(0) }
    }

    @Test
    fun theOraculAndTheJudgeCanLiveOnAnotherOllamaServer() {
        val main = fake(); val other = fake()
        try {
            val app = app(main) { copy(oraculModel = "big", judgeModel = "judge", oraculUrl = "http://127.0.0.1:${other.server.address.port}/") }
            val chat = app.chat
            chat.add(ChatMessage.user("q")); chat.add(ChatMessage.assistant("a"))
            runBlocking { chat.secondOpinion(); chat.compare() }
            assertEquals(emptyList(), main.asked.map { it.first }, "the main server is never asked")
            assertEquals(listOf("big", "big", "judge"), other.asked.map { it.first })
            assertEquals("http://x:1", Oracul.serverConfig(AppConfig(oraculUrl = " http://x:1/ "), "m").ollamaUrl)
            assertEquals(AppConfig().ollamaUrl, Oracul.serverConfig(AppConfig(), "m").ollamaUrl)
        } finally { main.server.stop(0); other.server.stop(0) }
    }

    @Test
    fun aComparisonCanHaveMoreThanTwoAnswersAndSkipsAnExtraModelThatCannotAnswer() {
        val f = fake()
        try {
            f.script = { model, _ -> if (model == "mute") """{"message":{"role":"assistant","content":""},"done":true}""" else null }
            val app = app(f) { copy(oraculModel = "big", oraculExtra = " other , mute, big", judgeModel = "judge") }
            assertEquals(listOf("big", "other", "mute"), Oracul.models(app.config))
            val chat = app.chat
            chat.add(ChatMessage.user("Is 7 prime?")); chat.add(ChatMessage.assistant("Yes."))
            val told = runBlocking { chat.compare() }
            assertTrue("big, other against worker" in told && "Left out: mute" in told, told)
            assertEquals(listOf("big", "other", "mute", "judge"), f.asked.map { it.first })
            val judged = f.asked.last().second
            assertTrue("ANSWER A:" in judged && "ANSWER B:" in judged && "ANSWER C:" in judged && "ANSWER D" !in judged, "the judge saw every answer that exists")
            assertTrue("Yes." in judged && "(worker)" !in judged && "(big)" !in judged, "and no model's name")
            val block = chat.messages.last().content
            assertTrue("## other" in block && "## mute" !in block && "Left out: mute" in block, block)
            // the first Oracul model must answer: otherwise nothing is added
            f.script = { model, _ -> if (model == "big") """{"message":{"role":"assistant","content":""},"done":true}""" else null }
            val before = chat.messages.size
            assertFailsWith<IllegalStateException> { runBlocking { chat.compare() } }
            assertEquals(before, chat.messages.size)
        } finally { f.server.stop(0) }
    }

    private fun skillVault(properties: String): java.nio.file.Path {
        val vault = Files.createDirectories(Files.createTempDirectory("arcana-roles").resolve("v"))
        Files.createDirectories(vault.resolve("Skills/demo"))
        Files.writeString(vault.resolve("Skills/demo/demo.skill.md"), "---\nname: demo\ndescription: Demo\n$properties---\nDo the demo.\n")
        return vault
    }

    private fun runSkill(f: Fake, vault: java.nio.file.Path, config: AppConfig.() -> AppConfig): ChatSession {
        val chat = app(f) { copy(vaultPath = vault.toString(), toolsEnabled = false).config() }.chat
        chat.attachments.notes += "Skills/demo/demo.skill.md"
        chat.send("run it")
        val end = System.currentTimeMillis() + 10_000
        while ((chat.gen.state == GenState.Running || chat.consulting != null) && System.currentTimeMillis() < end) Thread.sleep(20)
        Thread.sleep(300)
        return chat
    }

    @Test
    fun aPlannerWritesAPlanThatTheWorkerSeesAndItIsNoReview() {
        val f = fake()
        try {
            val chat = runSkill(f, skillVault("planner: judge\nworker: big\n")) { this }
            assertEquals(listOf("judge", "big"), f.asked.map { it.first }, "the planner first, then the skill's worker")
            val plan = chat.messages.first { Oracul.isPlan(it) }
            assertTrue(Oracul.isOpinion(plan) && !Oracul.isReview(plan) && "judge" in Oracul.title(plan))
            assertTrue("A planner (another model) wrote this plan" in f.asked[1].second, "the worker was given the plan")
            assertTrue("Do the demo" in f.asked[0].second, "the planner read the skill's instructions")
            assertTrue(!Oracul.hasOpenOpinion(chat.messages.toList()), "a plan does not offer /revise")
        } finally { f.server.stop(0) }
    }

    @Test
    fun theRoleTableInTheSettingsFillsInWhatASkillDoesNotNameAndTheSkillWins() {
        val f = fake()
        try {
            runSkill(f, skillVault("")) { copy(roleWorker = "big", roleReviewer = "judge", rolePlanner = "") }
            assertEquals(listOf("big", "judge"), f.asked.map { it.first }, "the table's worker answered, then its reviewer")
            f.asked.clear()
            runSkill(f, skillVault("worker: judge\n")) { copy(roleWorker = "big") }
            assertEquals(listOf("judge"), f.asked.map { it.first }, "the skill's own worker wins over the table")
            f.asked.clear()
            val noSkill = app(f) { copy(roleWorker = "big", roleReviewer = "judge", toolsEnabled = false) }.chat
            noSkill.send("plain question")
            Thread.sleep(500)
            assertEquals(listOf("worker"), f.asked.map { it.first }, "outside a skill the table is not used")
        } finally { f.server.stop(0) }
    }

    @Test
    fun withRolesForEveryMessageAPlainQuestionIsPlannedAnsweredAndReviewed() {
        val f = fake()
        try {
            val long = "Please explain in some detail how the two sorting algorithms differ in practice"
            val chat = app(f) { copy(roleWorker = "big", roleReviewer = "worker", rolePlanner = "judge", rolesScope = "all", toolsEnabled = false) }.chat
            chat.send(long)
            Thread.sleep(800)
            assertEquals(listOf("judge", "big", "worker"), f.asked.map { it.first }, "plan, then the worker, then the review")
            f.asked.clear()
            val short = app(f) { copy(roleWorker = "big", rolePlanner = "judge", rolesScope = "all", toolsEnabled = false) }.chat
            short.send("thanks")
            Thread.sleep(500)
            assertEquals(listOf("big"), f.asked.map { it.first }, "a short message gets the worker but no plan")
        } finally { f.server.stop(0) }
    }

    @Test
    fun theCarefulFlowAnalysesPlansWorksAndReviewsInThatOrder() {
        val f = fake()
        try {
            val long = "Please explain in some detail how the two sorting algorithms differ in practice"
            val chat = app(f) { copy(flow = "careful", flowAnalyst = "judge", rolePlanner = "big", roleReviewer = "big", toolsEnabled = false) }.chat
            chat.send(long)
            Thread.sleep(1000)
            assertEquals(listOf("judge", "big", "worker", "big"), f.asked.map { it.first }, "analyst, planner, worker (the chat model), reviewer")
            assertTrue("ANALYSIS OF THE TASK" in f.asked[1].second, "the planner was given the analysis")
            val analysis = chat.messages.first { Oracul.isAnalysis(it) }
            assertTrue(Oracul.isOpinion(analysis) && !Oracul.isReview(analysis) && !Oracul.isPlan(analysis), "an analysis is advice, not a review or a plan")
            assertTrue(chat.messages.indexOf(analysis) < chat.messages.indexOfFirst { Oracul.isPlan(it) }, "the analysis comes before the plan")
            f.asked.clear()
            val short = app(f) { copy(flow = "careful", flowAnalyst = "judge", rolePlanner = "big", toolsEnabled = false) }.chat
            short.send("thanks")
            Thread.sleep(600)
            assertEquals(listOf("worker"), f.asked.map { it.first }, "a short message skips the analyst and the planner")
        } finally { f.server.stop(0) }
    }

    private fun controllerSays(vararg verdicts: String): (String, String) -> String? {
        var n = 0
        return { _, body ->
            if ("controller of a team" in body) """{"message":{"role":"assistant","content":"${verdicts[minOf(n++, verdicts.size - 1)]}"},"done":true,"prompt_eval_count":5,"eval_count":5}""" else null
        }
    }

    private val longQuestion = "Please explain in some detail how the two sorting algorithms differ in practice"

    @Test
    fun theControllerSendsTheWorkerBackOnceAndThenAcceptsTheAnswer() {
        val f = fake()
        f.script = controllerSays("VERDICT: REDO\\n- name the edge case", "VERDICT: DONE")
        try {
            val chat = app(f) { copy(flow = "careful", flowAnalyst = "judge", flowController = "judge", rolePlanner = "big", roleReviewer = "big", toolsEnabled = false) }.chat
            chat.send(longQuestion)
            Thread.sleep(2500)
            assertEquals(listOf("judge", "big", "worker", "big", "judge", "worker", "big", "judge"), f.asked.map { it.first }, "analyst, plan, answer, review, REDO, a second answer, review, DONE (no second analysis or plan)")
            val verdicts = chat.messages.filter { Oracul.isControl(it) }
            assertEquals(2, verdicts.size)
            assertTrue(verdicts[0].content.contains("Verdict: redo") && verdicts[0].content.contains("name the edge case"))
            assertTrue(verdicts[1].content.contains("Verdict: done"))
            assertTrue(chat.messages.any { it.content.startsWith(Oracul.REDO_PROMPT) }, "the worker was told to redo")
            assertTrue(Oracul.isControl(verdicts[0]) && !Oracul.isReview(verdicts[0]), "a verdict is not a review")
            assertTrue(f.asked.last().second.contains("REQUEST:\\n$longQuestion"), "the controller sees the original request, not the redo prompt")
        } finally { f.server.stop(0) }
    }

    @Test
    fun aFailingCheckCommandSendsTheWorkerBackAndAPassingOneIsToldToTheController() {
        val f = fake()
        f.script = controllerSays("VERDICT: DONE")
        try {
            val project = Files.createTempDirectory("arcana-check")
            val command = "if [ -f flag ]; then echo all-good; exit 0; else touch flag; echo needs-fixing; exit 1; fi"
            val chat = app(f) { copy(flow = "careful", flowAnalyst = "judge", flowController = "judge", rolePlanner = "big", roleReviewer = "big", flowCheckCommand = command, toolShell = true, toolAutoShell = true, projectFolder = project.toString(), toolsEnabled = false) }.chat
            chat.send(longQuestion)
            Thread.sleep(3500)
            assertEquals(listOf("judge", "big", "worker", "big", "worker", "big", "judge"), f.asked.map { it.first }, "the failing check redid the work without asking the controller; the passing one went to it")
            val verdicts = chat.messages.filter { Oracul.isControl(it) }
            assertTrue(verdicts[0].content.contains("Verdict: redo") && verdicts[0].content.contains("exit code 1") && verdicts[0].content.contains("needs-fixing"), "the output is the notes")
            assertTrue(f.asked.last().second.contains("CHECK COMMAND") && f.asked.last().second.contains("passed (exit code 0)"), "the controller is told the command passed")
            f.asked.clear()
            val other = Files.createTempDirectory("arcana-check2")
            val off = app(f) { copy(flow = "careful", flowAnalyst = "judge", flowController = "judge", rolePlanner = "big", roleReviewer = "big", flowCheckCommand = "touch ran", toolShell = true, toolAutoShell = false, projectFolder = other.toString(), toolsEnabled = false) }.chat
            off.send(longQuestion)
            Thread.sleep(2500)
            assertTrue(!Files.exists(other.resolve("ran")), "without auto-run the command is not run")
            assertTrue(off.roleNote?.contains("auto-run") == true, "and the user is told why")
        } finally { f.server.stop(0) }
    }

    @Test
    fun aFlowRecordsItsEventsAndTheLogoStopsBeingBusyWhenEveryHelperIsDone() {
        val f = fake()
        f.script = controllerSays("VERDICT: REDO\\n- fix it", "VERDICT: DONE")
        try {
            val a = app(f) { copy(flow = "careful", flowAnalyst = "judge", flowController = "judge", rolePlanner = "big", roleReviewer = "big", toolsEnabled = false) }
            a.chat.send(longQuestion)
            Thread.sleep(2500)
            val kinds = a.events.map { it.kind + ":" + it.detail }
            assertTrue(kinds.first() == "flow:" && "control:redo" in kinds && "redo:" in kinds && "control:done" in kinds, "the run, the verdicts and the redo were recorded: $kinds")
            assertEquals(2, a.events.count { it.kind == Events.OPINION }, "a review after each of the two answers")
            assertEquals(0, a.busy, "nothing is busy once the worker and every helper are done, so the logo stops")
        } finally { f.server.stop(0) }
    }

    @Test
    fun theControllerCannotSendTheWorkerBackMoreOftenThanTheLimit() {
        val f = fake()
        f.script = controllerSays("VERDICT: REDO\\nstill wrong")
        try {
            val chat = app(f) { copy(flow = "careful", flowAnalyst = "judge", flowController = "judge", rolePlanner = "big", roleReviewer = "big", flowRedos = 1, toolsEnabled = false) }.chat
            chat.send(longQuestion)
            Thread.sleep(2500)
            assertEquals(2, f.asked.count { it.first == "worker" }, "the answer and one redo")
            assertEquals(2, chat.messages.count { Oracul.isControl(it) })
            assertTrue(chat.roleNote?.contains("still wanted a redo") == true, "the user is told the last answer stands")
            f.asked.clear()
            val none = app(f) { copy(flow = "careful", flowAnalyst = "judge", flowController = "judge", rolePlanner = "big", roleReviewer = "big", flowRedos = 0, toolsEnabled = false) }.chat
            none.send(longQuestion)
            Thread.sleep(2000)
            assertEquals(1, f.asked.count { it.first == "worker" }, "redos = 0: the controller only gives its verdict")
            assertEquals(1, none.messages.count { Oracul.isControl(it) })
        } finally { f.server.stop(0) }
    }

    @Test
    fun aShortMessageOfAFlowGetsNoReviewAndNoCheck() {
        val f = fake()
        try {
            val chat = app(f) { copy(flow = "careful", flowAnalyst = "judge", flowController = "judge", rolePlanner = "big", roleReviewer = "big", toolsEnabled = false) }.chat
            chat.send("thanks")
            Thread.sleep(1200)
            assertEquals(listOf("worker"), f.asked.map { it.first })
        } finally { f.server.stop(0) }
    }

    private fun goalCheckSays(vararg verdicts: String): (String, String) -> String? {
        var n = 0
        return { _, body ->
            if ("check whether a goal has been reached" in body) """{"message":{"role":"assistant","content":"${verdicts[minOf(n++, verdicts.size - 1)]}"},"done":true,"prompt_eval_count":5,"eval_count":5}""" else null
        }
    }

    @Test
    fun theJudgeGivesAVerdictOnEveryAutomaticOpinionWhenItHasItsOwnModel() {
        val f = fake()
        try {
            val chat = app(f) { copy(oraculModel = "big", oraculAuto = "always", judgeModel = "judge", toolsEnabled = false) }.chat
            chat.send("Is 7 prime?")
            Thread.sleep(1500)
            assertEquals(listOf("worker", "big", "judge"), f.asked.map { it.first }, "answer, opinion, then the judge's verdict on the opinion")
            val verdict = chat.messages.first { Oracul.isVerdict(it) }
            assertTrue(Oracul.isOpinion(verdict) && !Oracul.isReview(verdict), "a verdict is advice, not a review")
            f.asked.clear()
            val off = app(f) { copy(oraculModel = "big", oraculAuto = "always", judgeModel = "judge", oraculVerdict = false, toolsEnabled = false) }.chat
            off.send("Is 7 prime?")
            Thread.sleep(1200)
            assertEquals(listOf("worker", "big"), f.asked.map { it.first }, "the setting off: no verdict")
            f.asked.clear()
            val noJudge = app(f) { copy(oraculModel = "big", oraculAuto = "always", toolsEnabled = false) }.chat
            noJudge.send("Is 7 prime?")
            Thread.sleep(1200)
            assertEquals(listOf("worker", "big"), f.asked.map { it.first }, "no judge model of its own: no verdict")
        } finally { f.server.stop(0) }
    }

    @Test
    fun aGoalKeepsTheWorkGoingUntilTheCheckerSaysItIsMet() {
        val f = fake()
        f.script = goalCheckSays("VERDICT: NOT MET\\n- the tags are missing", "VERDICT: MET")
        try {
            val chat = app(f) { copy(oraculModel = "judge", toolsEnabled = false) }.chat
            chat.startGoal("every note is tagged")
            Thread.sleep(2500)
            assertEquals(listOf("worker", "judge", "worker", "judge"), f.asked.map { it.first }, "work, check (not met), work again, check (met)")
            assertTrue(chat.messages.any { it.content.startsWith(Oracul.GOAL_PROMPT) }, "the worker was sent on")
            assertTrue(chat.messages.filter { Oracul.isGoal(it) }.let { it.size == 2 && it[0].content.contains("Goal not met yet") && it[1].content.contains("Goal met.") })
            assertEquals(null, chat.goal, "a met goal is cleared")
            assertTrue(f.asked.last().second.contains("GOAL:\\nevery note is tagged"), "the checker sees the goal")
        } finally { f.server.stop(0) }
    }

    @Test
    fun aGoalThatIsNeverMetStopsAfterTheTurnLimit() {
        val f = fake()
        f.script = goalCheckSays("VERDICT: NOT MET\\nstill missing")
        try {
            val chat = app(f) { copy(oraculModel = "judge", goalTurns = 1, toolsEnabled = false) }.chat
            chat.startGoal("impossible")
            Thread.sleep(2500)
            assertEquals(2, f.asked.count { it.first == "worker" }, "the first answer and one automatic turn")
            assertEquals(null, chat.goal)
            assertTrue(chat.roleNote?.contains("not met after 1 automatic") == true, "the user is told it stopped")
        } finally { f.server.stop(0) }
    }

    @Test
    fun anAnalystThatIsNotInstalledOnlyLeavesTheAnalysisOut() {
        val f = fake()
        try {
            val chat = app(f) { copy(flow = "careful", flowAnalyst = "missing", rolePlanner = "big", toolsEnabled = false) }.chat
            chat.send("Please explain in some detail how the two sorting algorithms differ in practice")
            Thread.sleep(800)
            assertEquals(listOf("big", "worker"), f.asked.map { it.first }, "no analyst; the planner and the worker still ran")
            assertTrue(chat.roleNote?.contains("missing") == true, "the user is told")
        } finally { f.server.stop(0) }
    }

    @Test
    fun anAgreeingVerdictRevisesTheAnswerOnceWhenThatIsSwitchedOn() {
        val f = fake()
        f.script = { model, _ -> if (model == "judge") """{"message":{"role":"assistant","content":"AGREE\\nit is right"},"done":true,"prompt_eval_count":5,"eval_count":5}""" else null }
        try {
            val a = app(f) { copy(oraculModel = "big", oraculAuto = "always", judgeModel = "judge", verdictAction = "auto", toolsEnabled = false) }
            a.chat.send("Is 7 prime?")
            Thread.sleep(3500)
            assertEquals(1, a.chat.messages.count { it.content.startsWith(Oracul.REVISE_PROMPT) }, "revised once, and the revised answer's own opinion does not start another")
            assertEquals(2, f.asked.count { it.first == "worker" }, "the answer and the revision")
            assertEquals(1, a.events.count { it.kind == Events.REVISE })
            f.asked.clear()
            val off = app(f) { copy(oraculModel = "big", oraculAuto = "always", judgeModel = "judge", verdictAction = "advice", toolsEnabled = false) }
            off.chat.send("Is 7 prime?")
            Thread.sleep(2500)
            assertEquals(1, f.asked.count { it.first == "worker" }, "off by default: the opinion is advice and waits for /revise")
            assertTrue(AppConfig().verdictAction == "ask" && AppConfig().todoGuard)
        } finally { f.server.stop(0) }
    }

    @Test
    fun anAgreeingVerdictAsksWhatToDoAndTheChoiceIsCarriedOut() {
        val f = fake()
        f.script = { model, _ -> if (model == "judge") """{"message":{"role":"assistant","content":"AGREE\\nit is right"},"done":true,"prompt_eval_count":5,"eval_count":5}""" else null }
        try {
            fun waitForQuestion(chat: ChatSession): ChatSession.Question? {
                val end = System.currentTimeMillis() + 8_000
                while (chat.question == null && System.currentTimeMillis() < end) Thread.sleep(20)
                return chat.question
            }
            val a = app(f) { copy(oraculModel = "big", oraculAuto = "always", judgeModel = "judge", toolsEnabled = false) }   // verdictAction = "ask" by default
            a.chat.send("Is 7 prime?")
            val q = waitForQuestion(a.chat)
            assertTrue(q != null, "a dialog appears after the verdict")
            assertEquals(listOf(Oracul.CHOICE_REVISE, Oracul.CHOICE_LEAVE, Oracul.CHOICE_ALWAYS), q!!.options)
            assertTrue("judge" in q.text && "agrees" in q.text)
            q.answer.complete("check the edge case")           // a note of your own on the last row
            Thread.sleep(2500)
            val revise = a.chat.messages.single { it.content.startsWith(Oracul.REVISE_PROMPT) }
            assertTrue("The user adds: check the edge case" in revise.content, "the note went to the model: ${revise.content}")
            f.asked.clear()
            val b = app(f) { copy(oraculModel = "big", oraculAuto = "always", judgeModel = "judge", toolsEnabled = false) }
            b.chat.send("Is 7 prime?")
            waitForQuestion(b.chat)!!.answer.complete(Oracul.CHOICE_LEAVE)
            Thread.sleep(1500)
            assertTrue(b.chat.messages.none { it.content.startsWith(Oracul.REVISE_PROMPT) }, "leave it: nothing is revised")
            f.asked.clear()
            val c = app(f) { copy(oraculModel = "big", oraculAuto = "always", judgeModel = "judge", toolsEnabled = false) }
            c.chat.send("Is 7 prime?")
            waitForQuestion(c.chat)!!.answer.complete(Oracul.CHOICE_ALWAYS)
            Thread.sleep(2500)
            assertEquals("auto", c.config.verdictAction, "from now on it revises by itself")
            assertEquals(1, c.chat.messages.count { it.content.startsWith(Oracul.REVISE_PROMPT) })
        } finally { f.server.stop(0) }
    }

    @Test
    fun aModelThatEndsItsTurnWithOpenTodoStepsIsSentBackOnce() {
        val f = fake()
        f.script = { model, body -> if (model == "worker" && "\"tools\"" in body && "\"role\":\"tool\"" !in body) call("todo", """{"items":"[x] read\n[ ] write\n[~] check"}""") else null }
        try {
            val vault = Files.createDirectories(Files.createTempDirectory("arcana-todo").resolve("v"))
            val a = app(f) { copy(toolsEnabled = true, toolMode = "auto", vaultPath = vault.toString()) }
            a.chat.send("Please do three things")
            Thread.sleep(3000)
            val nudges = a.chat.messages.filter { it.content.startsWith(Oracul.TODO_PROMPT) }
            assertEquals(1, nudges.size, "sent back once, not again when it stops with the steps still open")
            assertTrue("write" in nudges[0].content && "check" in nudges[0].content && "read" !in nudges[0].content.substringAfter(":"), "it names the open steps only: ${nudges[0].content}")
            assertEquals(1, a.events.count { it.kind == Events.TODO_NUDGE })
            f.asked.clear()
            val off = app(f) { copy(toolsEnabled = true, toolMode = "auto", vaultPath = vault.toString(), todoGuard = false) }
            off.chat.send("Please do three things")
            Thread.sleep(2000)
            assertTrue(off.chat.messages.none { it.content.startsWith(Oracul.TODO_PROMPT) }, "switched off: it may stop with steps open")
        } finally { f.server.stop(0) }
    }

    @Test
    fun aWorkingFolderSendsAModelBackOnceThatChangedFilesAndRanNoCheck() {
        val f = fake()
        f.script = { model, body ->
            if (model != "worker" || "\"tools\"" !in body) null
            else when (Regex("\"role\":\"tool\"").findAll(body).count()) {
                0 -> call("read_file", """{"path":"a.txt"}""")
                1 -> call("edit_file", """{"path":"a.txt","old":"one","new":"two"}""")
                else -> null
            }
        }
        try {
            val root = Files.createTempDirectory("arcana-gate")
            val vault = Files.createDirectories(root.resolve("v"))
            val project = Files.createDirectories(root.resolve("p"))
            Files.writeString(project.resolve("a.txt"), "one\n")
            Files.writeString(project.resolve("package.json"), """{"scripts": {"test": "jest"}}""")
            val a = app(f) { copy(toolsEnabled = true, toolMode = "auto", vaultPath = vault.toString(), projectFolder = project.toString()) }
            a.chat.send("Change one to two in a.txt")
            Thread.sleep(3500)
            assertEquals("two\n", Files.readString(project.resolve("a.txt")))
            val nudges = a.chat.messages.filter { VerifyGate.isNudge(it.content) }
            assertEquals(1, nudges.size, "sent back once")
            assertTrue("a.txt" in nudges[0].content && "npm" !in nudges[0].content, nudges[0].content)
        } finally { f.server.stop(0) }
    }

    @Test
    fun aChangedVaultNoteSendsNobodyBackToRunChecks() {
        val f = fake()
        f.script = { model, body ->
            if (model != "worker" || "\"tools\"" !in body) null
            else when (Regex("\"role\":\"tool\"").findAll(body).count()) {
                0 -> call("read_file", """{"path":"Plans/Trip.md"}""")
                1 -> call("edit_file", """{"path":"Plans/Trip.md","old":"one","new":"two"}""")
                else -> null
            }
        }
        try {
            val root = Files.createTempDirectory("arcana-gate-note")
            val vault = Files.createDirectories(root.resolve("v"))
            val project = Files.createDirectories(root.resolve("p"))
            val note = Files.createDirectories(vault.resolve("Plans")).resolve("Trip.md")
            Files.writeString(note, "one\n")
            val a = app(f) { copy(toolsEnabled = true, toolMode = "auto", vaultPath = vault.toString(), projectFolder = project.toString()) }
            a.chat.send("Change one to two in my trip note")
            Thread.sleep(3500)
            assertEquals("two\n", Files.readString(note))
            assertTrue(a.chat.messages.none { VerifyGate.isNudge(it.content) }, "a note needs no project check")
        } finally { f.server.stop(0) }
    }

    @Test
    fun theHelperSwitchAndTheSkillRolesSwitchWorkApart() {
        val f = fake()
        try {
            // helpers off, skill roles on: one model for chat, the skill still gets its worker and reviewer
            runSkill(f, skillVault("")) { copy(roleWorker = "big", roleReviewer = "judge", oraculModel = "judge", oraculEnabled = false) }
            assertEquals(listOf("big", "judge"), f.asked.map { it.first }, "skill roles apply although the helper models are off")
            f.asked.clear()
            // both off: the chat model alone
            runSkill(f, skillVault("")) { copy(roleWorker = "big", roleReviewer = "judge", oraculEnabled = false, skillRolesEnabled = false) }
            assertEquals(listOf("worker"), f.asked.map { it.first }, "one model only")
            f.asked.clear()
            // helpers on, skill roles off: the skill is run by the chat model, but the flow still works
            val chat = app(f) { copy(flow = "careful", flowAnalyst = "judge", rolePlanner = "big", roleReviewer = "big", skillRolesEnabled = false, toolsEnabled = false) }.chat
            chat.send(longQuestion)
            Thread.sleep(1500)
            assertTrue(f.asked.map { it.first }.let { it.first() == "judge" && "worker" in it }, "the flow's stages still run: ${f.asked.map { it.first }}")
            f.asked.clear()
            // a flow selected while the helpers are off does nothing
            val off = app(f) { copy(flow = "careful", flowAnalyst = "judge", rolePlanner = "big", oraculModel = "big", oraculAuto = "always", judgeModel = "judge", oraculEnabled = false, toolsEnabled = false) }.chat
            off.send(longQuestion)
            Thread.sleep(1200)
            assertEquals(listOf("worker"), f.asked.map { it.first }, "no analyst, plan, review, verdict or control")
        } finally { f.server.stop(0) }
    }

    @Test
    fun reviseTakesAnExtraNoteAndCompareCanUseOneModelForOneCall() {
        val f = fake()
        try {
            val app = app(f) { copy(oraculModel = "big", oraculExtra = "other") }
            val chat = app.chat
            chat.add(ChatMessage.user("Is 7 prime?")); chat.add(ChatMessage.assistant("Yes."))
            runBlocking { chat.compare("judge") }
            assertEquals(listOf("judge", "big"), f.asked.map { it.first }, "the named model answered instead of the configured ones; the judge is still the configured one")
            chat.add(Oracul.opinionMessage("big", "wrong"))
            chat.revise("focus on the edge case")
            val end = System.currentTimeMillis() + 10_000
            while (f.asked.none { it.first == "worker" } && System.currentTimeMillis() < end) Thread.sleep(20)
            assertTrue(f.asked.any { it.first == "worker" && "The user adds: focus on the edge case" in it.second })
        } finally { f.server.stop(0) }
    }

    @Test
    fun theOraculStepsIntoAWorkerThatKeepsFailingAndItsAdviceJoinsTheLoop() {
        val f = fake()
        try {
            val vault = Files.createDirectories(Files.createTempDirectory("arcana-stuck").resolve("v"))
            // the worker keeps reading a note that does not exist, until it is given advice
            f.script = { model, body ->
                if (model == "worker") {
                    if ("which keep failing" in body) """{"message":{"role":"assistant","content":"Found it: wrong name."},"done":true,"prompt_eval_count":10,"eval_count":3}"""
                    else call("read_note", """{"path":"nope-${f.asked.size}"}""")
                } else null
            }
            val app = app(f) { copy(oraculModel = "big", oraculTools = false, toolsEnabled = true, toolAutoRead = true, toolSteps = 10, vaultPath = vault.toString()) }
            val chat = app.chat
            chat.send("fix the bug")
            val end = System.currentTimeMillis() + 15_000
            while ((chat.gen.state == GenState.Running || chat.consulting != null) && System.currentTimeMillis() < end) Thread.sleep(20)
            Thread.sleep(300)
            assertEquals(listOf("worker", "worker", "worker", "worker", "big", "worker"), f.asked.map { it.first }, "after the 4th failed call the Oracul read the attempts, then the worker went on")
            val advice = chat.messages.first { Oracul.isReview(it) }
            assertTrue("misses the edge case" in advice.content && "keep failing" in advice.content, advice.content)
            assertTrue("CALL read_note" in f.asked[4].second && "(FAILED)" in f.asked[4].second && "fix the bug" in f.asked[4].second, "the Oracul saw the task and the failed attempts")
            assertEquals("Found it: wrong name.", chat.messages.last { it.role == "assistant" }.content)
            assertEquals(6, f.asked.size, "no further review after the finished reply: once per turn is enough")
            assertEquals("Oracul" to "big", app.usage.last { it.feature == "Oracul" }.let { it.feature to it.model })
        } finally { f.server.stop(0) }
    }

    @Test
    fun noAdviceWithoutAnOraculModelOrWhenTheAutomaticSettingIsOff() {
        val f = fake()
        try {
            val vault = Files.createDirectories(Files.createTempDirectory("arcana-stuck2").resolve("v"))
            f.script = { model, body -> if (model == "worker" && "keep failing" !in body && f.asked.count { it.first == "worker" } < 5) call("read_note", """{"path":"nope-${f.asked.size}"}""") else null }
            for (config in listOf<AppConfig.() -> AppConfig>({ copy(oraculModel = "") }, { copy(oraculModel = "big", oraculAuto = "off") })) {
                f.asked.clear()
                val chat = app(f) { copy(oraculTools = false, toolsEnabled = true, toolAutoRead = true, toolSteps = 10, vaultPath = vault.toString()).config() }.chat
                chat.send("fix it")
                val end = System.currentTimeMillis() + 15_000
                while (chat.gen.state == GenState.Running && System.currentTimeMillis() < end) Thread.sleep(20)
                Thread.sleep(200)
                assertTrue(f.asked.none { it.first == "big" }, "the Oracul was not asked")
            }
        } finally { f.server.stop(0) }
    }
}
