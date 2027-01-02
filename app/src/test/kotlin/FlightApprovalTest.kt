package com.arcana.brain.app

import com.arcana.brain.core.AppConfig
import com.arcana.brain.core.ChatStore
import com.arcana.brain.core.ConfigStore
import com.arcana.brain.core.EventStore
import com.arcana.brain.core.ToolUseStore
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

/** A flight search has no address: the chat asks with the route and what is sent (not "no host name"), even in Auto mode, and a refusal sends nothing. */
class FlightApprovalTest {
    private fun fake(rounds: List<String>): Pair<HttpServer, AtomicInteger> {
        val n = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        fun reply(e: com.sun.net.httpserver.HttpExchange, text: String) { val b = text.toByteArray(); e.sendResponseHeaders(200, b.size.toLong()); e.responseBody.use { it.write(b) } }
        server.createContext("/api/tags") { e -> reply(e, """{"models":[{"name":"qwen"}]}""") }
        server.createContext("/api/ps") { e -> reply(e, """{"models":[]}""") }
        server.createContext("/api/show") { e -> e.requestBody.readBytes(); reply(e, """{"capabilities":["completion","tools"]}""") }
        server.createContext("/api/chat") { e ->
            e.requestBody.readBytes()
            reply(e, rounds[minOf(n.getAndIncrement(), rounds.size - 1)] + "\n")
        }
        server.start()
        return server to n
    }

    private fun call(name: String, args: String) = """{"message":{"role":"assistant","content":"","tool_calls":[{"function":{"name":"$name","arguments":$args}}]},"done":true,"prompt_eval_count":5,"eval_count":2}"""
    private val done = """{"message":{"role":"assistant","content":"Done."},"done":true,"prompt_eval_count":5,"eval_count":2}"""

    private fun app(server: HttpServer, configure: AppConfig.() -> AppConfig): AppContext {
        val dir = Files.createTempDirectory("arcana-flights")
        val vault = Files.createTempDirectory("vault-flights")
        val store = ConfigStore(dir.resolve("config.json"))
        store.save(AppConfig(ollamaUrl = "http://127.0.0.1:${server.address.port}", model = "qwen", keepChats = false, vaultPath = vault.toString(), toolsEnabled = true, toolMode = "auto",
            toolAutoRead = true).configure())
        return AppContext(store, UsageStore(dir.resolve("usage.jsonl")), ToolUseStore(dir.resolve("tool-usage.jsonl")), ChatStore(dir.resolve("chats")), EventStore(dir.resolve("events.jsonl")))
            .also { it.scope = CoroutineScope(Dispatchers.Default) }
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 20_000
        while (!condition() && System.currentTimeMillis() < deadline) Thread.sleep(30)
        assertTrue(condition(), "timed out waiting for $what")
    }

    @Test
    fun aFlightSearchAsksWithItsRouteAndADenialSendsNothing() {
        val (server, _) = fake(listOf(call("search_flights", """{"from":"LHR","to":"JFK","depart":"2099-03-10"}"""), done))
        try {
            val app = app(server) { copy(toolWeb = true) }
            app.chat.send("find flights")
            waitFor("the question") { app.chat.approval != null }
            val asked = app.chat.approval!!
            assertEquals("Search Google Flights?", asked.heading); assertEquals("Search", asked.yes)
            assertTrue("Flights LHR → JFK" in asked.lines && "Out 2099-03-10, one way" in asked.lines && !asked.always, asked.lines.toString())
            app.chat.answer(ChatSession.ApprovalChoice.Deny)
            waitFor("the answer") { app.chat.messages.toList().any { it.role == "assistant" && it.content == "Done." } }
            assertEquals(listOf("denied"), app.toolUsage.toList().map { it.outcome })
        } finally { server.stop(0) }
    }
}
