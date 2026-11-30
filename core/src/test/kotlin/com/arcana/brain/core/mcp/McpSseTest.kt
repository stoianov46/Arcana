package com.arcana.brain.core.mcp

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The older HTTP+SSE transport (`"type": "sse"` in `.mcp.json`): a stream to read, a message address to post to, answers on the stream. */
class McpSseTest {
    private val queue = LinkedBlockingQueue<String>()
    private val posted = CopyOnWriteArrayList<Pair<String, String?>>() // method, authorization
    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/sse") { ex ->
            ex.responseHeaders.add("Content-Type", "text/event-stream")
            ex.sendResponseHeaders(200, 0)
            val out = ex.responseBody
            out.write("event: endpoint\ndata: /messages?sid=7\n\n".toByteArray()); out.flush()
            try { while (true) { val m = queue.take(); out.write("event: message\ndata: $m\n\n".toByteArray()); out.flush() } } catch (_: Exception) { ex.close() }
        }
        createContext("/messages") { ex ->
            val msg = Json.parseToJsonElement(ex.requestBody.readBytes().toString(Charsets.UTF_8)) as JsonObject
            val method = (msg["method"] as JsonPrimitive).content
            posted += method to ex.requestHeaders.getFirst("Authorization")
            val id = msg["id"]
            when (method) {
                "initialize" -> queue.put("""{"jsonrpc":"2.0","id":$id,"result":{"protocolVersion":"2025-06-18","serverInfo":{"name":"sse-fake","version":"3"}}}""")
                "tools/list" -> queue.put("""{"jsonrpc":"2.0","id":$id,"result":{"tools":[{"name":"get_design","description":"d","inputSchema":{"type":"object","properties":{"node":{"type":"string"}}}}]}}""")
                "tools/call" -> queue.put("""{"jsonrpc":"2.0","id":$id,"result":{"content":[{"type":"text","text":"node ${(((msg["params"] as JsonObject)["arguments"]) as JsonObject)["node"]?.let { (it as JsonPrimitive).content }}"}]}}""")
            }
            ex.sendResponseHeaders(202, -1); ex.close()
        }
        // the stream handler stays on its thread for the whole session, so the server needs more than the one thread it has by default
        executor = java.util.concurrent.Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
        start()
    }
    @AfterTest fun stop() { server.stop(0); (server.executor as? java.util.concurrent.ExecutorService)?.shutdownNow() }
    private val url get() = "http://127.0.0.1:${server.address.port}/sse"

    @Test fun talksToAnSseServer_streamForAnswers_postForMessages() {
        val c = McpClient(McpServerConfig("figma", url = url, transport = "sse", headers = mapOf("Authorization" to "Bearer k")), null, 5_000, 5_000)
        c.start()
        assertEquals("sse-fake 3", c.serverInfo); assertTrue(c.alive)
        assertEquals(listOf("get_design"), c.listTools().map { it.name })
        assertEquals("node 12:3", c.callTool("get_design", buildJsonObject { put("node", "12:3") }))
        assertEquals(listOf("initialize", "notifications/initialized", "tools/list", "tools/call"), posted.map { it.first })
        assertTrue(posted.all { it.second == "Bearer k" })
        c.close(); assertTrue(!c.alive)
    }

    @Test fun anAddressEndingInSseIsReadAsSseWithoutAType_aTypeSaysSo_otherAddressesAreStreamableHttp() {
        assertTrue(McpServerConfig("a", url = "http://127.0.0.1:3845/sse").sse)
        assertTrue(McpServerConfig("a", url = "http://localhost:3001", transport = "sse").sse)
        assertTrue(!McpServerConfig("a", url = "https://mcp.deepwiki.com/mcp").sse && !McpServerConfig("a", url = "http://h/sse", transport = "http").sse)
        assertTrue(!McpServerConfig("a", command = "x").sse)
        val c = McpClient(McpServerConfig("auto", url = url), null, 5_000, 5_000); c.start()
        assertEquals("sse-fake 3", c.serverInfo); c.close()
    }

    @Test fun aServerThatIsNotSseIsReportedNotHung() {
        val plain = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { createContext("/") { ex -> ex.responseHeaders.add("Content-Type", "text/plain"); val b = "hello".toByteArray(); ex.sendResponseHeaders(200, b.size.toLong()); ex.responseBody.use { it.write(b) } }; start() }
        try {
            val e = assertFailsWith<McpException> { McpClient(McpServerConfig("x", url = "http://127.0.0.1:${plain.address.port}/sse", transport = "sse"), null, 2_000, 2_000).start() }
            assertTrue("endpoint" in e.message!! || "closed" in e.message!!, e.message)
        } finally { plain.stop(0) }
    }

    @Test fun theFileFormatOfClaudeCodeIsReadAndKept() {
        val text = """{"mcpServers": {"figma": {"type": "sse", "url": "http://localhost:3001"}, "Figma2": {"url": "http://127.0.0.1:3845/sse"}, "deepwiki": {"type": "http", "url": "https://mcp.deepwiki.com/mcp"}}}"""
        val servers = McpFile.parse(text)
        assertEquals(listOf("sse", "", "http"), servers.map { it.transport }); assertEquals(listOf(true, true, false), servers.map { it.sse })
        val again = McpFile.toJson(servers)
        assertTrue("\"type\": \"sse\"" in again && "\"type\": \"http\"" in again, again)
        assertEquals(servers, McpFile.parse(again))
        assertTrue("type \"blah\" is not known" in assertFailsWith<IllegalArgumentException> { McpFile.parse("""{"mcpServers": {"a": {"type": "blah", "url": "http://h"}}}""") }.message!!.replace("\\\"", "\""))
        assertTrue("needs a \"url\"" in assertFailsWith<IllegalArgumentException> { McpFile.parse("""{"mcpServers": {"a": {"type": "sse", "command": "x"}}}""") }.message!!)
    }
}
