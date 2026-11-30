package com.arcana.brain.core.mcp

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** An MCP server the user added (proposal 0009): the program to start, how, and which of its tools may run without asking or are switched off. */
@Serializable
data class McpServerConfig(
    val name: String,
    val command: String,
    val args: List<String> = emptyList(),
    val env: Map<String, String> = emptyMap(),
    val enabled: Boolean = true,
    /** Tools (their names at the server) that run without asking; every other tool of the server asks each time. */
    val allow: List<String> = emptyList(),
    /** Tools switched off: not offered to the model at all (a long list hurts small models). */
    val off: List<String> = emptyList(),
) {
    /** The command line as the approval dialog shows it. */
    val commandLine: String get() = (listOf(command) + args).joinToString(" ")
}

/** A tool a server offers, as `tools/list` describes it; the hints are the *server's claims*, never used to skip a question. */
data class McpTool(val name: String, val description: String, val inputSchema: JsonObject, val readOnlyHint: Boolean? = null, val destructiveHint: Boolean? = null)

class McpException(message: String) : Exception(message)

/**
 * A client of one MCP server over stdio (newline-delimited JSON-RPC): `initialize`, `tools/list`, `tools/call`, and nothing else the protocol offers. The server is a child process that is
 * killed on [close]; its stderr goes to [logFile], not to the screen. Every request has a time-out, a server that dies fails what is waiting, and a request the server makes of us
 * (roots, sampling…) is answered "not supported".
 */
class McpClient(val config: McpServerConfig, private val logFile: Path? = null, private val startMillis: Long = 15_000, private val callMillis: Long = 60_000) : AutoCloseable {
    private val json = Json { ignoreUnknownKeys = true }
    private val pending = ConcurrentHashMap<Long, CompletableFuture<JsonElement>>()
    private val ids = AtomicLong(1)
    private var process: Process? = null
    private var writer: BufferedWriter? = null

    /** The server's own name and version, once started. */
    var serverInfo: String = ""
        private set

    val alive: Boolean get() = process?.isAlive == true

    /** Starts the program and does the handshake; throws [McpException] when it cannot start or does not answer in time. */
    fun start() {
        val builder = ProcessBuilder(listOf(config.command) + config.args)
        builder.environment().putAll(config.env)
        if (logFile != null) { logFile.toAbsolutePath().parent?.let { runCatching { Files.createDirectories(it) } }; builder.redirectError(ProcessBuilder.Redirect.appendTo(logFile.toFile())) } else builder.redirectError(ProcessBuilder.Redirect.DISCARD)
        val p = try { builder.start() } catch (e: Exception) { throw McpException("cannot start ${config.command}: ${e.message}") }
        process = p
        writer = BufferedWriter(OutputStreamWriter(p.outputStream, Charsets.UTF_8))
        Thread({ read(BufferedReader(InputStreamReader(p.inputStream, Charsets.UTF_8))) }, "mcp-${config.name}").apply { isDaemon = true }.start()
        try {
            val init = request("initialize", buildJsonObject {
                put("protocolVersion", PROTOCOL)
                putJsonObject("capabilities") {}
                putJsonObject("clientInfo") { put("name", "arcana"); put("version", "1") }
            }, startMillis)
            val info = (init as? JsonObject)?.get("serverInfo") as? JsonObject
            serverInfo = listOfNotNull((info?.get("name") as? JsonPrimitive)?.contentOrNull, (info?.get("version") as? JsonPrimitive)?.contentOrNull).joinToString(" ")
            notify("notifications/initialized")
        } catch (e: Exception) { close(); throw if (e is McpException) e else McpException(e.message ?: e.javaClass.simpleName) }
    }

    /** Every tool the server lists (following its pages). */
    fun listTools(): List<McpTool> {
        val out = ArrayList<McpTool>()
        var cursor: String? = null
        repeat(MAX_PAGES) {
            val result = request("tools/list", buildJsonObject { cursor?.let { put("cursor", it) } }, startMillis) as? JsonObject ?: return out
            (result["tools"] as? JsonArray)?.forEach { t ->
                val o = t as? JsonObject ?: return@forEach
                val name = (o["name"] as? JsonPrimitive)?.contentOrNull ?: return@forEach
                val ann = o["annotations"] as? JsonObject
                out += McpTool(
                    name, (o["description"] as? JsonPrimitive)?.contentOrNull.orEmpty(), o["inputSchema"] as? JsonObject ?: JsonObject(emptyMap()),
                    (ann?.get("readOnlyHint") as? JsonPrimitive)?.booleanOrNull, (ann?.get("destructiveHint") as? JsonPrimitive)?.booleanOrNull,
                )
            }
            cursor = (result["nextCursor"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() } ?: return out
        }
        return out
    }

    /** Calls tool [name] and returns its text (other kinds of content are named, not passed on); an error the tool reports comes back as `Error: …`. */
    fun callTool(name: String, arguments: JsonObject): String {
        val result = request("tools/call", buildJsonObject { put("name", name); put("arguments", arguments) }, callMillis) as? JsonObject ?: return ""
        val text = (result["content"] as? JsonArray).orEmpty().joinToString("\n") { c ->
            val o = c as? JsonObject
            when (val type = (o?.get("type") as? JsonPrimitive)?.contentOrNull) {
                "text" -> (o["text"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                null -> ""
                else -> "[$type content left out: Arcana passes on text only]"
            }
        }.ifBlank { (result["structuredContent"] as? JsonObject)?.toString().orEmpty() }
        val cut = if (text.length > RESULT_LIMIT) text.take(RESULT_LIMIT) + "\n… (cut after $RESULT_LIMIT characters; ${text.length - RESULT_LIMIT} left out)" else text
        return if ((result["isError"] as? JsonPrimitive)?.booleanOrNull == true) "Error: " + cut.ifBlank { "the tool failed" } else cut
    }

    private fun request(method: String, params: JsonObject, millis: Long): JsonElement {
        if (!alive) throw McpException("the server is not running")
        val id = ids.getAndIncrement()
        val future = CompletableFuture<JsonElement>()
        pending[id] = future
        try {
            send(buildJsonObject { put("jsonrpc", "2.0"); put("id", id); put("method", method); put("params", params) })
            return future.get(millis, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            throw McpException("no answer to $method in ${millis / 1000}s")
        } catch (e: ExecutionException) {
            throw (e.cause as? McpException) ?: McpException(e.cause?.message ?: "failed")
        } finally { pending.remove(id) }
    }

    private fun notify(method: String) = send(buildJsonObject { put("jsonrpc", "2.0"); put("method", method) })

    @Synchronized private fun send(message: JsonObject) {
        val w = writer ?: throw McpException("the server is not running")
        try { w.write(message.toString()); w.write("\n"); w.flush() } catch (e: Exception) { throw McpException("cannot write to the server: ${e.message}") }
    }

    private fun read(reader: BufferedReader) {
        try {
            while (true) {
                val line = reader.readLine() ?: break
                val message = runCatching { json.parseToJsonElement(line) as? JsonObject }.getOrNull() ?: continue // not JSON: a server that prints to stdout; skipped
                val id = (message["id"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
                val method = (message["method"] as? JsonPrimitive)?.contentOrNull
                when {
                    method != null && message["id"] != null && message["id"] !is JsonNull -> reply(message["id"]!!, method)
                    method != null -> Unit // a notification (progress, list changed…)
                    id != null -> pending[id]?.let { f ->
                        val error = message["error"] as? JsonObject
                        if (error != null) f.completeExceptionally(McpException((error["message"] as? JsonPrimitive)?.contentOrNull ?: "the server reported an error"))
                        else f.complete(message["result"] ?: JsonNull)
                    }
                }
            }
        } catch (_: Exception) { }
        pending.values.forEach { it.completeExceptionally(McpException("the server exited")) }
    }

    /** A request from the server: `ping` is answered, everything else (roots, sampling, elicitation) is not supported. */
    private fun reply(id: JsonElement, method: String) {
        runCatching {
            send(buildJsonObject {
                put("jsonrpc", "2.0"); put("id", id)
                if (method == "ping") putJsonObject("result") {} else putJsonObject("error") { put("code", -32601); put("message", "Method not found: $method") }
            })
        }
    }

    override fun close() {
        val p = process ?: return
        runCatching { writer?.close() }
        p.destroy()
        if (!p.waitFor(2, TimeUnit.SECONDS)) p.destroyForcibly()
        process = null
    }

    companion object {
        const val PROTOCOL = "2025-06-18"
        const val RESULT_LIMIT = 20_000
        const val MAX_PAGES = 20
    }
}
