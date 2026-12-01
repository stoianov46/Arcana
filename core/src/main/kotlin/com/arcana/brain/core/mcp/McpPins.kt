package com.arcana.brain.core.mcp

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * The tools each MCP server listed the first time it was seen, as a fingerprint per server (`mcp-pins.json`): trust on first use. A later list that differs (a tool added, removed, or
 * its description or input changed) is reported, because what a server says about its tools is read by the model as much as any instruction.
 */
class McpPins(private val file: Path) {
    private val json = Json { prettyPrint = true }
    private val serializer = MapSerializer(String.serializer(), String.serializer())

    private fun load(): MutableMap<String, String> = runCatching { json.decodeFromString(serializer, Files.readString(file)).toMutableMap() }.getOrDefault(mutableMapOf())

    private fun save(map: Map<String, String>) { runCatching { file.parent?.let { Files.createDirectories(it) }; Files.writeString(file, json.encodeToString(serializer, map)) } }

    /** True when [tools] are the ones pinned for [server]; the first list seen is pinned and true. */
    @Synchronized fun check(server: String, tools: List<McpTool>): Boolean {
        val map = load()
        val now = fingerprint(tools)
        val pinned = map[server] ?: run { map[server] = now; save(map); return true }
        return pinned == now
    }

    /** [tools] become the pin of [server]. */
    @Synchronized fun pin(server: String, tools: List<McpTool>) { val map = load(); map[server] = fingerprint(tools); save(map) }

    companion object {
        /** The names, descriptions and inputs of [tools], in name order, hashed. */
        fun fingerprint(tools: List<McpTool>): String {
            val text = tools.sortedBy { it.name }.joinToString("\n") { "${it.name}\u0000${it.description}\u0000${it.inputSchema}" }
            return java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }.take(24)
        }
    }
}
