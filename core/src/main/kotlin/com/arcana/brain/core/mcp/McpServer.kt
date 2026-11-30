package com.arcana.brain.core.mcp

import com.arcana.brain.core.ToolBox
import com.arcana.brain.core.ToolCall
import com.arcana.brain.core.ToolFunction
import com.arcana.brain.core.ToolRisk
import java.io.BufferedReader
import java.io.PrintStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * Arcana as an MCP server (proposal 0009, phase 5): other programs can search and read the second brain. Read-only by design: only the tools in [EXPOSED] (search and read the vault's
 * notes) are offered, whatever else the [box] has, and the box should be built read-only on the vault alone, so no file outside the vault can be reached. Speaks newline-delimited
 * JSON-RPC on stdin/stdout (`arcana --mcp-serve`); everything that is not protocol goes to stderr.
 */
class McpServer(private val box: ToolBox, private val version: String = "1") {
    private val json = Json { ignoreUnknownKeys = true }
    private val tools = box.specs.filter { it.name in EXPOSED && it.risk == ToolRisk.Read }

    /** The answer to one JSON-RPC message, or null when it needs none (a notification). */
    fun handle(message: JsonObject): JsonObject? {
        val id: JsonElement? = message["id"]?.takeIf { it !is JsonNull }
        val method = (message["method"] as? JsonPrimitive)?.contentOrNull
        val params = message["params"] as? JsonObject
        if (id == null) return null // notifications/initialized, cancelled…: nothing to answer
        fun result(body: JsonObject) = buildJsonObject { put("jsonrpc", "2.0"); put("id", id); put("result", body) }
        fun error(code: Int, text: String) = buildJsonObject { put("jsonrpc", "2.0"); put("id", id); putJsonObject("error") { put("code", code); put("message", text) } }
        return when (method) {
            "initialize" -> result(buildJsonObject {
                put("protocolVersion", (params?.get("protocolVersion") as? JsonPrimitive)?.contentOrNull?.takeIf { it in SUPPORTED } ?: McpClient.PROTOCOL)
                putJsonObject("capabilities") { putJsonObject("tools") {} }
                putJsonObject("serverInfo") { put("name", "arcana"); put("version", version) }
                put("instructions", "Read-only access to the user's notes: search_vault finds passages by words and meaning, read_note reads one note, list_notes lists them.")
            })
            "ping" -> result(JsonObject(emptyMap()))
            "tools/list" -> result(buildJsonObject {
                put("tools", buildJsonArray {
                    tools.forEach { t -> add(buildJsonObject { put("name", t.name); put("description", t.description); put("inputSchema", t.parameters); putJsonObject("annotations") { put("readOnlyHint", true) } }) }
                })
            })
            "tools/call" -> {
                val name = (params?.get("name") as? JsonPrimitive)?.contentOrNull
                val tool = tools.firstOrNull { it.name == name } ?: return error(-32602, "Unknown tool: $name")
                val out = box.execute(ToolCall(ToolFunction(tool.name, params?.get("arguments") as? JsonObject ?: JsonObject(emptyMap()))))
                result(buildJsonObject {
                    put("content", buildJsonArray { add(buildJsonObject { put("type", "text"); put("text", out.removePrefix("Error: ").takeIf { out.startsWith("Error:") } ?: out) }) })
                    if (out.startsWith("Error:")) put("isError", true)
                })
            }
            else -> error(-32601, "Method not found: $method")
        }
    }

    /** Answers every line of [input] on [output] until it ends. A line that is not JSON gets a parse error. */
    fun serve(input: BufferedReader, output: PrintStream) {
        while (true) {
            val line = input.readLine() ?: return
            if (line.isBlank()) continue
            val reply = try {
                val message = json.parseToJsonElement(line) as? JsonObject
                if (message == null) parseError() else handle(message)
            } catch (e: Exception) { parseError() }
            if (reply != null) { output.println(reply.toString()); output.flush() }
        }
    }

    private fun parseError() = buildJsonObject { put("jsonrpc", "2.0"); put("id", JsonNull); putJsonObject("error") { put("code", -32700); put("message", "Parse error") } }

    companion object {
        /** The only tools offered: search the notes, read a note, list the notes. */
        val EXPOSED = setOf("search_vault", "search_notes", "read_note", "list_notes")
        val SUPPORTED = setOf("2024-11-05", "2025-03-26", "2025-06-18")
    }
}
