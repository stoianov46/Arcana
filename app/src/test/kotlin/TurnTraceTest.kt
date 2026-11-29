package com.arcana.brain.app

import com.arcana.brain.core.AppConfig
import com.arcana.brain.core.ChatStore
import com.arcana.brain.core.ConfigStore
import com.arcana.brain.core.EventStore
import com.arcana.brain.core.ToolUseStore
import com.arcana.brain.core.TraceKind
import com.arcana.brain.core.TraceStatus
import com.arcana.brain.core.TraceStore
import com.arcana.brain.core.UsageStore
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The turn trace and the argument check in the real chat loop against a fake Ollama: each request is a round, each call a span under it with its outcome, a fixed
 * argument is a guard under its call, a refused one never asks the user, the wait for an approval is counted apart, and the turn is kept with the chat.
 */
class TurnTraceTest {
    private fun call(name: String, args: String) = """{"message":{"role":"assistant","content":"","tool_calls":[{"function":{"name":"$name","arguments":$args}}]},"done":true,"prompt_eval_count":50,"eval_count":5}"""
    private val done = """{"message":{"role":"assistant","content":"Done."},"done":true,"prompt_eval_count":60,"eval_count":3}"""

    @Test
    fun aTurnIsTracedRoundByRoundAndKeptWithTheChat() {
        val rounds = listOf(
            call("read_note", """{"file":"Note.md"}"""),          // fixed: file is read as path
            call("read_note", """{"limit":3}"""),                 // refused: path is missing, nothing runs, nobody is asked
            call("create_note", """{"title":"T","content":"x"}"""), // asks (ask mode): the wait is counted apart
            done,
        )
        val n = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        fun reply(e: com.sun.net.httpserver.HttpExchange, text: String) { val b = text.toByteArray(); e.sendResponseHeaders(200, b.size.toLong()); e.responseBody.use { it.write(b) } }
        server.createContext("/api/tags") { e -> reply(e, """{"models":[{"name":"qwen"}]}""") }
        server.createContext("/api/ps") { e -> reply(e, """{"models":[]}""") }
        server.createContext("/api/show") { e -> e.requestBody.readBytes(); reply(e, """{"capabilities":["completion","tools"]}""") }
        server.createContext("/api/chat") { e -> e.requestBody.readBytes(); reply(e, rounds[minOf(n.getAndIncrement(), rounds.size - 1)] + "\n") }
        server.start()
        try {
            val dir = Files.createTempDirectory("arcana-trace")
            val vault = Files.createTempDirectory("vault-trace")
            Files.writeString(vault.resolve("Note.md"), "hello")
            val store = ConfigStore(dir.resolve("config.json"))
            store.save(AppConfig(ollamaUrl = "http://127.0.0.1:${server.address.port}", model = "qwen", keepChats = true, vaultPath = vault.toString(), toolsEnabled = true, toolMode = "ask", toolAutoRead = true, memoryEnabled = false))
            val chats = ChatStore(dir.resolve("chats"))
            val app = AppContext(store, UsageStore(dir.resolve("usage.jsonl")), ToolUseStore(dir.resolve("tool-usage.jsonl")), chats, EventStore(dir.resolve("events.jsonl")))
                .also { it.scope = CoroutineScope(Dispatchers.Default) }
            app.chat.send("read my note and save one")
            waitFor("the approval") { app.chat.approval != null }
            assertTrue(app.chat.trace.active)
            Thread.sleep(150) // the user takes a moment to answer
            app.chat.answer(ChatSession.ApprovalChoice.Allow)
            waitFor("the kept turn") { app.chat.traces.isNotEmpty() }

            val t = app.chat.traces.single()
            assertEquals(1, t.turn)
            assertEquals(TraceStatus.OK, t.status)
            assertEquals("read my note and save one", t.prompt)
            assertEquals(4, t.rounds)
            assertEquals(3, t.toolCalls)
            assertEquals(3 * 50 + 60, t.tokensIn)
            assertTrue(t.waitMillis >= 100, "the wait for the approval is counted: ${t.waitMillis}")
            val tools = t.spans.filter { it.kind == TraceKind.TOOL }
            assertEquals(listOf(TraceStatus.OK, TraceStatus.BLOCKED, TraceStatus.OK), tools.map { it.status })
            assertTrue(tools[1].detail.contains("path is missing"), tools[1].detail)
            // each call hangs under the round that asked for it
            val roundIds = t.spans.filter { it.kind == TraceKind.ROUND }.map { it.id }
            assertEquals(roundIds.take(3), tools.map { it.parent })
            assertTrue(t.spans.any { it.kind == TraceKind.GUARD && it.parent == tools[0].id && "file read as path" in it.detail })
            assertTrue(t.spans.any { it.kind == TraceKind.WAIT && it.parent == tools[2].id })
            assertTrue(tools[2].waitMillis >= 100)
            // the refused call: an error for the model, "invalid" in Usage → Tools, and no dialog was shown for it
            assertTrue(app.chat.messages.toList().any { it.role == "tool" && it.content.startsWith("Error: the arguments of read_note do not fit: path is missing") })
            assertEquals(listOf("ok", "invalid", "ok"), app.toolUsage.toList().map { it.outcome })
            // kept next to the chat, and read back when the chat is opened again
            val kept = TraceStore(chats.dir.resolve(TraceStore.FOLDER)).load(app.chat.id)
            assertEquals(listOf(1), kept.map { it.turn })
            chats.delete(app.chat.id)
            assertTrue(TraceStore(chats.dir.resolve(TraceStore.FOLDER)).load(app.chat.id).isEmpty(), "deleting the chat deletes its traces")
        } finally { server.stop(0) }
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 20_000
        while (!condition() && System.currentTimeMillis() < deadline) Thread.sleep(30)
        assertTrue(condition(), "timed out waiting for $what")
    }
}
