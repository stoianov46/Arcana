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

    /** The prefix that marks a tool as coming from MCP, as in other agents (`mcp__server__tool`). */
    const val PREFIX = "mcp__"
    private const val MAX_NAME = 64

    /** The name the model sees: `mcp__server__tool`, in the characters models accept and at most 64 long (a long server name is cut first, so the tool's name stays recognisable). */
    fun specName(server: String, tool: String): String {
        val s = clean(server); val t = clean(tool)
        val full = "$PREFIX$s" + "__" + t
        if (full.length <= MAX_NAME) return full
        val shortServer = s.take(20)
        return ("$PREFIX$shortServer" + "__" + t).take(MAX_NAME)
    }

    /** How the screens show an outside tool's name: `mcp:server › tool`; null for a name that is not one (a built-in tool keeps its own). */
    fun display(name: String): String? {
        if (!name.startsWith(PREFIX)) return null
        val rest = name.removePrefix(PREFIX)
        val at = rest.indexOf("__")
        return if (at > 0 && at + 2 < rest.length) "mcp:${rest.take(at)} › ${rest.drop(at + 2)}" else null
    }

    /** What each wrapped tool's server says it does: true = only reads. A tool whose server says nothing is not in it. */
    private val readOnly = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    /** [display] with what the server says the tool does (`◎ read` / `✎ write`, the marks of the "/" menu); no mark when it says nothing or is not connected yet. */
    fun label(name: String): String? = display(name)?.let { shown -> shown + when (readOnly[name]) { true -> " ◎ read"; false -> " ✎ write"; null -> "" } }

    /** The tools of [client] that are not switched off ([McpServerConfig.off]) and whose names are free ([taken] are the built-in names; the built-in wins). */
    fun wrap(client: McpClient, tools: List<McpTool>, taken: Set<String> = emptySet(), server: McpServerConfig = client.config): List<ToolSpec> {
        return tools.filter { it.name !in server.off }.map { it to specName(server.name, it.name) }.filter { it.second !in taken }.distinctBy { it.second }.map { (tool, name) ->
            val reads = if (tool.destructiveHint == true) false else tool.readOnlyHint
            if (reads == null) readOnly.remove(name) else readOnly[name] = reads
            val schema = if (tool.inputSchema["properties"] is JsonObject) tool.inputSchema else buildJsonObject { put("type", "object"); put("properties", JsonObject(emptyMap())) }
            ToolSpec(
                name, describe(server, tool), schema, ToolRisk.Outside,
                summary = { a -> a.entries.firstOrNull()?.let { (k, v) -> "$k: ${text(v).take(60)}" }.orEmpty() },
                preview = { a -> preview(server, tool, a) },
            ) { a ->
                val result = client.callTool(tool.name, a)
                if (result.startsWith("Error:")) result else WebTaint.wrap("MCP server ${server.name}, tool ${tool.name}", result)
            }
        }
    }

    /** What one outside tool costs in the context of every request: its definition as the model is sent it, in tokens (the estimate the context inspector uses). */
    fun tokens(spec: ToolSpec): Int = definitionTokens(spec.name, spec.description, spec.parameters)

    /** The same for a tool a server listed, before it is wrapped (what it would cost if it were offered). */
    fun tokens(server: McpServerConfig, tool: McpTool): Int = definitionTokens(specName(server.name, tool.name), describe(server, tool), tool.inputSchema)

    private fun definitionTokens(name: String, description: String, schema: JsonObject): Int = com.arcana.brain.core.Compaction.tokens(buildJsonObject {
        put("type", "function")
        put("function", buildJsonObject { put("name", name); put("description", description); put("parameters", schema) })
    }.toString())

    private fun describe(server: McpServerConfig, tool: McpTool) =
        "(Outside tool from the MCP server ${server.name}${if (server.about.isBlank()) "" else ": ${server.about.take(McpSetup.MAX_NOTE).trimEnd('.')}"}.) ${tool.description}".take(700)

    private fun text(v: kotlinx.serialization.json.JsonElement) = (v as? JsonPrimitive)?.content ?: v.toString()

    /** The lines of the approval dialog: whose tool it is, what the server runs, the server's own claim about it, and the arguments in full. */
    internal fun preview(server: McpServerConfig, tool: McpTool, args: JsonObject): List<String> = buildList {
        add("Outside tool ${tool.name} on the MCP server ${server.name}.")
        if (server.note.isNotBlank()) add("Your note: ${server.note}")
        add("The server runs as: ${server.commandLine}")
        if (tool.destructiveHint == true) add("The server says this tool may destroy data (its claim, not checked by Arcana).")
        else if (tool.readOnlyHint == true) add("The server says this tool only reads (its claim, not checked by Arcana).")
        args.forEach { (k, v) -> add("$k: ${text(v).take(300)}") }
    }
}
