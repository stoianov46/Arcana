package com.arcana.brain.core.mcp

import com.arcana.brain.core.ToolRisk
import com.arcana.brain.core.ToolSpec
import com.arcana.brain.core.WebTaint
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** An MCP server's tools as the chat's [ToolSpec]s (proposal 0009): they ask like every outside tool, and what they return is marked as material, never instructions. */
object McpTools {
    private fun clean(text: String) = text.replace(Regex("[^A-Za-z0-9_-]+"), "_").trim('_')

    /** The name the model sees: `server__tool`, in the characters models accept and at most 64 long. */
    fun specName(server: String, tool: String): String = "${clean(server)}__${clean(tool)}".take(64)

    /** The tools of [client] that are not switched off ([McpServerConfig.off]) and whose names are free ([taken] are the built-in names; the built-in wins). */
    fun wrap(client: McpClient, tools: List<McpTool>, taken: Set<String> = emptySet(), server: McpServerConfig = client.config): List<ToolSpec> {
        return tools.filter { it.name !in server.off }.map { it to specName(server.name, it.name) }.filter { it.second !in taken }.map { (tool, name) ->
            val schema = if (tool.inputSchema["properties"] is JsonObject) tool.inputSchema else buildJsonObject { put("type", "object"); put("properties", JsonObject(emptyMap())) }
            ToolSpec(
                name, "(Outside tool from the MCP server ${server.name}.) ${tool.description}".take(700), schema, ToolRisk.Outside,
                summary = { a -> a.entries.firstOrNull()?.let { (k, v) -> "$k: ${text(v).take(60)}" }.orEmpty() },
                preview = { a -> preview(server, tool, a) },
            ) { a ->
                val result = client.callTool(tool.name, a)
                if (result.startsWith("Error:")) result else WebTaint.wrap("MCP server ${server.name}, tool ${tool.name}", result)
            }
        }
    }

    private fun text(v: kotlinx.serialization.json.JsonElement) = (v as? JsonPrimitive)?.content ?: v.toString()

    /** The lines of the approval dialog: whose tool it is, what the server runs, the server's own claim about it, and the arguments in full. */
    internal fun preview(server: McpServerConfig, tool: McpTool, args: JsonObject): List<String> = buildList {
        add("Outside tool ${tool.name} on the MCP server ${server.name}.")
        add("The server runs as: ${server.commandLine}")
        if (tool.destructiveHint == true) add("The server says this tool may destroy data (its claim, not checked by Arcana).")
        else if (tool.readOnlyHint == true) add("The server says this tool only reads (its claim, not checked by Arcana).")
        args.forEach { (k, v) -> add("$k: ${text(v).take(300)}") }
    }
}
