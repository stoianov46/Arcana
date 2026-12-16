package com.arcana.brain.core.mcp

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * The MCP servers as a file in the format other tools use (`.mcp.json`, Claude Desktop): `{"mcpServers": {"name": {"command": …, "args": […], "env": {…}}}}`, or `{"url": …, "headers": {…}}`
 * for a server reached over HTTP. It is Arcana's one place for the servers (`mcp.json` beside `config.json`): the Settings page reads and writes it, and the user can edit it by hand.
 * Arcana's own extras sit in the same entries, where other tools ignore them: `"enabled": false` (also read: `"disabled": true`), `"allow": [tools that run without asking]`, `"off": [tools not offered]`, `"timeout": seconds one tool call may take`.
 */
object McpFile {
    private val json = Json { prettyPrint = true; prettyPrintIndent = "  " }
    private val NAME = Regex("[A-Za-z0-9_-]{1,24}")

    fun fileFor(configPath: Path): Path = com.arcana.brain.core.ArcanaPaths.mcpFile(configPath)

    /** The servers as the file shows them: only what is not the default is written, so an entry reads like the examples in other tools' documentation. */
    fun toJson(servers: List<McpServerConfig>): String = json.encodeToString(JsonObject.serializer(), buildJsonObject {
        put("mcpServers", buildJsonObject {
            servers.forEach { s ->
                put(s.name, buildJsonObject {
                    if (s.remote) { if (s.transport.isNotBlank()) put("type", s.transport); put("url", s.url); if (s.headers.isNotEmpty()) put("headers", strings(s.headers)) }
                    else { put("command", s.command); if (s.args.isNotEmpty()) put("args", buildJsonArray { s.args.forEach { add(JsonPrimitive(it)) } }); if (s.env.isNotEmpty()) put("env", strings(s.env)) }
                    if (!s.enabled) put("enabled", false)
                    if (s.allow.isNotEmpty()) put("allow", buildJsonArray { s.allow.forEach { add(JsonPrimitive(it)) } })
                    if (s.off.isNotEmpty()) put("off", buildJsonArray { s.off.forEach { add(JsonPrimitive(it)) } })
                    if (s.timeoutSeconds > 0) put("timeout", s.timeoutSeconds)
                })
            }
        })
    }) + "\n"

    private fun strings(map: Map<String, String>) = buildJsonObject { map.forEach { (k, v) -> put(k, v) } }

    /** The servers in [text]. Throws [IllegalArgumentException] saying what is wrong and where (a name, a missing command or address, broken JSON), so a hand edit can be corrected. */
    fun parse(text: String): List<McpServerConfig> {
        val root = try { json.parseToJsonElement(text.ifBlank { "{}" }) } catch (e: Exception) { throw IllegalArgumentException("mcp.json is not valid JSON: ${e.message?.lineSequence()?.first()?.take(160)}") }
        val obj = root as? JsonObject ?: throw IllegalArgumentException("mcp.json must be an object: {\"mcpServers\": {…}}")
        val servers = (obj["mcpServers"] ?: return emptyList()) as? JsonObject ?: throw IllegalArgumentException("\"mcpServers\" must be an object of servers by name")
        return servers.map { (name, entry) ->
            require(NAME.matches(name)) { "The server name \"$name\" must be 1 to 24 letters, digits, - or _" }
            val e = entry as? JsonObject ?: throw IllegalArgumentException("$name: the entry must be an object")
            val command = text(e["command"]); val url = text(e["url"] ?: e["serverUrl"])
            require(command.isNotBlank() || url.isNotBlank()) { "$name needs a \"command\" (a program to start) or a \"url\" (a server reached over HTTP)" }
            require(url.isBlank() || url.startsWith("http://") || url.startsWith("https://")) { "$name: the url must start with http:// or https://" }
            val type = text(e["type"]).lowercase()
            val transport = when (type) { "", "stdio" -> ""; "sse" -> "sse"; "http", "streamable-http", "streamablehttp", "streamable_http" -> "http"; else -> throw IllegalArgumentException("$name: the type \"$type\" is not known (use \"sse\", \"http\" or leave it out)") }
            require(transport.isEmpty() || url.isNotBlank()) { "$name: type \"$type\" needs a \"url\"" }
            val disabled = (e["disabled"] as? JsonPrimitive)?.booleanOrNull == true
            McpServerConfig(
                name, command = if (url.isNotBlank()) "" else command, args = list(e["args"], "$name args"), url = url, transport = transport, headers = map(e["headers"], "$name headers"), env = map(e["env"], "$name env"),
                enabled = (e["enabled"] as? JsonPrimitive)?.booleanOrNull ?: !disabled, allow = list(e["allow"], "$name allow"), off = list(e["off"], "$name off"),
                timeoutSeconds = (e["timeout"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()?.coerceIn(0, 3600) ?: 0,
            )
        }
    }

    private fun text(v: JsonElement?) = (v as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun list(v: JsonElement?, what: String): List<String> = when (v) {
        null -> emptyList()
        is JsonArray -> v.map { (it as? JsonPrimitive)?.contentOrNull ?: throw IllegalArgumentException("$what must be a list of texts") }
        else -> throw IllegalArgumentException("$what must be a list of texts")
    }

    private fun map(v: JsonElement?, what: String): Map<String, String> = when (v) {
        null -> emptyMap()
        is JsonObject -> v.mapValues { (_, x) -> (x as? JsonPrimitive)?.contentOrNull ?: throw IllegalArgumentException("$what must be texts by name") }
        else -> throw IllegalArgumentException("$what must be texts by name")
    }

    /** Writes [servers] to [file] without a half-written file ever being seen (a temporary file, then a move); the file is readable by its owner only, because a header may hold a key. */
    fun write(file: Path, servers: List<McpServerConfig>) = writeText(file, toJson(servers))

    /** What is wrong with [text] and on which line (from 0; null when the place is not known): for an editor that marks the line. Null when [text] is a valid file. */
    class Problem(val message: String, val line: Int?)

    fun check(text: String): Problem? {
        val message = try { parse(text); return null } catch (e: IllegalArgumentException) { e.message ?: "invalid" }
        fun lineOf(offset: Int) = text.take(offset.coerceIn(0, text.length)).count { it == '\n' }
        Regex("offset (\\d+)").find(message)?.let { return Problem(message, lineOf(it.groupValues[1].toInt())) }
        // a mistake about one server names it: mark the line that holds its name
        Regex("\"([^\"]+)\"|^([A-Za-z0-9_-]+) ").find(message)?.let { m ->
            val name = m.groupValues[1].ifEmpty { m.groupValues[2] }
            val at = text.indexOf("\"$name\"")
            if (at >= 0) return Problem(message, lineOf(at))
        }
        return Problem(message, null)
    }

    /** Writes [text] as it is (the user's own formatting and extra keys stay) to [file], atomically and owner-only. Check it with [parse] first. */
    fun writeText(file: Path, text: String) {
        Files.createDirectories(file.toAbsolutePath().parent)
        val tmp = file.resolveSibling(file.fileName.toString() + ".tmp")
        Files.writeString(tmp, text)
        runCatching { Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------")) }
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
}
