package com.arcana.brain.core.mcp

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** The HTTP ("streamable HTTP") transport against a small server: JSON and event-stream answers, the session id, the key header, notifications, errors, and the web switch. */
class McpHttpTest {
    private val seen = CopyOnWriteArrayList<Triple<String, String?, String?>>() // method, session header, authorization header
    private var deleted = false
    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/mcp") { ex ->
            if (ex.requestMethod == "DELETE") { deleted = true; ex.sendResponseHeaders(204, -1); ex.close(); return@createContext }
            val msg = Json.parseToJsonElement(ex.requestBody.readBytes().toString(Charsets.UTF_8)) as JsonObject
            val method = (msg["method"] as JsonPrimitive).content
            seen += Triple(method, ex.requestHeaders.getFirst("Mcp-Session-Id"), ex.requestHeaders.getFirst("Authorization"))
            val id = msg["id"]
            fun json(body: String, type: String = "application/json") { val b = body.toByteArray(); ex.responseHeaders.add("Content-Type", type); ex.sendResponseHeaders(200, b.size.toLong()); ex.responseBody.use { it.write(b) } }
            when (method) {
                "notifications/initialized" -> { ex.sendResponseHeaders(202, -1); ex.close() }
                "initialize" -> { ex.responseHeaders.add("Mcp-Session-Id", "s-42"); json("""{"jsonrpc":"2.0","id":$id,"result":{"protocolVersion":"2025-06-18","serverInfo":{"name":"web","version":"2"}}}""") }
                // the answer comes in an event stream, after a progress notification that is not it
                "tools/list" -> json("event: message\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\"}\n\nevent: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":$id,\"result\":{\"tools\":[{\"name\":\"ping\",\"description\":\"d\",\"inputSchema\":{\"type\":\"object\"}}]}}\n\n", "text/event-stream")
                "tools/call" -> if (((msg["params"] as JsonObject)["name"] as JsonPrimitive).content == "bad") { ex.sendResponseHeaders(500, -1); ex.close() }
                    else if (((msg["params"] as JsonObject)["name"] as JsonPrimitive).content == "forget") { ex.sendResponseHeaders(404, -1); ex.close() }
                    else json("""{"jsonrpc":"2.0","id":$id,"result":{"content":[{"type":"text","text":"pong"}]}}""")
                else -> json("""{"jsonrpc":"2.0","id":$id,"error":{"code":-32601,"message":"no $method"}}""")
            }
        }
        start()
    }
    private val url get() = "http://127.0.0.1:${server.address.port}/mcp"

    @AfterTest fun stop() { server.stop(0) }

    @Test fun aServerThatForgotTheSessionIsConnectedAgainOnTheNextUse() {
        val c = McpClient(McpServerConfig("web", url = url), null, 5_000, 5_000)
        c.start(); assertTrue(c.alive)
        assertFailsWith<McpException> { c.callTool("forget", JsonObject(emptyMap())) }
        assertFalse(c.alive, "a 404 on the session: no longer alive, so the registry starts it again")
    }

    @Test fun talksToAServerOverHttp_withTheSessionAndTheKey() {
        val c = McpClient(McpServerConfig("web", url = url, headers = mapOf("Authorization" to "Bearer k1")), null, 5_000, 5_000)
        c.start()
        assertEquals("web 2", c.serverInfo); assertTrue(c.alive)
        assertEquals(listOf("ping"), c.listTools().map { it.name })
        assertEquals("pong", c.callTool("ping", buildJsonObject { put("a", "b") }))
        // the first request carries no session; every later one carries the one the server gave, and the key goes with all of them
        assertEquals(null, seen.first().second)
        assertTrue(seen.drop(1).all { it.second == "s-42" }, seen.toString())
        assertTrue(seen.all { it.third == "Bearer k1" })
        assertEquals(listOf("initialize", "notifications/initialized", "tools/list", "tools/call"), seen.map { it.first })
        c.close()
        assertTrue(deleted, "the session is ended"); assertFalse(c.alive)
    }

    @Test fun anHttpErrorAnUnreachableServerAndABadAddressAreReported() {
        val c = McpClient(McpServerConfig("web", url = url), null, 5_000, 5_000).also { it.start() }
        assertTrue("HTTP 500" in assertFailsWith<McpException> { c.callTool("bad", JsonObject(emptyMap())) }.message!!)
        c.close()
        server.stop(0)
        assertTrue("cannot reach" in assertFailsWith<McpException> { McpClient(McpServerConfig("web", url = url), null, 2_000, 2_000).start() }.message!!)
        assertTrue("not an http(s) address" in assertFailsWith<McpException> { McpClient(McpServerConfig("x", url = "ftp://host/x")).start() }.message!!)
    }

    @Test fun aServerOnAnotherComputerNeedsTheWebSwitch_aLocalOneDoesNot() {
        val registry = McpRegistry(null, 3_000, 3_000)
        try {
            val remote = McpServerConfig("far", url = "https://example.invalid/mcp")
            assertTrue(registry.tools(listOf(remote), web = false).isEmpty())
            assertTrue("Web pages" in registry.status(listOf(remote)).single().error!!)
            val local = McpServerConfig("near", url = url)
            assertTrue(local.local && !remote.local)
            assertEquals(listOf("mcp__near__ping"), registry.tools(listOf(local), web = false).map { it.name })
            assertEquals(url, local.commandLine)
        } finally { registry.stopAll() }
    }
}
