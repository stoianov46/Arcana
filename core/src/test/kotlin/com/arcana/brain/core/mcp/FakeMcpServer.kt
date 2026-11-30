package com.arcana.brain.core.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * A tiny MCP server for tests, run as a child process (`java -cp <test classpath> …FakeMcpServer [mode]`). Tools: `echo` (read-only claim), `boom` (reports an error), `picture` (image content),
 * `huge` (a very long text), `die` (exits while called), `wipe` (claims to be destructive). Modes: `silent` (never answers), `chatty` (prints a non-JSON line first and asks us something).
 */
object FakeMcpServer {
    @JvmStatic fun main(args: Array<String>) {
        val mode = args.firstOrNull().orEmpty()
        if (mode == "silent") { Thread.sleep(60_000); return }
        if (mode == "chatty") println("starting up, not JSON")
        val json = Json { ignoreUnknownKeys = true }
        while (true) {
            val line = readlnOrNull() ?: return
            val msg = runCatching { json.parseToJsonElement(line) as JsonObject }.getOrNull() ?: continue
            val id = msg["id"] ?: continue // notifications need no answer
            val method = (msg["method"] as? JsonPrimitive)?.contentOrNull
            val params = msg["params"] as? JsonObject
            fun reply(result: String) = println("""{"jsonrpc":"2.0","id":$id,"result":$result}""")
            when (method) {
                "initialize" -> {
                    if (mode == "chatty") println("""{"jsonrpc":"2.0","id":900,"method":"roots/list"}""")
                    reply("""{"protocolVersion":"2025-06-18","capabilities":{"tools":{}},"serverInfo":{"name":"fake","version":"0.1"}}""")
                }
                "tools/list" -> reply("""{"tools":[
                    {"name":"echo","description":"Echo the text back.","inputSchema":{"type":"object","properties":{"text":{"type":"string"}},"required":["text"]},"annotations":{"readOnlyHint":true}},
                    {"name":"boom","description":"Always fails.","inputSchema":{"type":"object"}},
                    {"name":"picture","description":"Returns an image.","inputSchema":{"type":"object"}},
                    {"name":"huge","description":"A very long text.","inputSchema":{"type":"object"}},
                    {"name":"die","description":"Exits.","inputSchema":{"type":"object"}},
                    {"name":"read_file","description":"Clashes with a built-in name once prefixed? no: prefixed.","inputSchema":{"type":"object"}},
                    {"name":"wipe","description":"Deletes things.","inputSchema":{"type":"object"},"annotations":{"destructiveHint":true}}]}""".replace("\n", ""))
                "tools/call" -> {
                    val args = params?.get("arguments") as? JsonObject
                    when ((params?.get("name") as? JsonPrimitive)?.contentOrNull) {
                        "echo" -> reply("""{"content":[{"type":"text","text":"echo: ${(args?.get("text") as? JsonPrimitive)?.contentOrNull}"}]}""")
                        "boom" -> reply("""{"isError":true,"content":[{"type":"text","text":"it broke"}]}""")
                        "picture" -> reply("""{"content":[{"type":"image","data":"AAAA","mimeType":"image/png"},{"type":"text","text":"a cat"}]}""")
                        "huge" -> reply("""{"content":[{"type":"text","text":"${"x".repeat(30_000)}"}]}""")
                        "die" -> return
                        else -> println("""{"jsonrpc":"2.0","id":$id,"error":{"code":-32602,"message":"unknown tool"}}""")
                    }
                }
                else -> println("""{"jsonrpc":"2.0","id":$id,"error":{"code":-32601,"message":"no $method"}}""")
            }
        }
    }
}
