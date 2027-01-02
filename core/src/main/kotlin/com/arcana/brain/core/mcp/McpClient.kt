package com.arcana.brain.core.mcp

import java.io.BufferedReader
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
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

/** A server's OAuth block in `mcp.json`: which client signs the user in, and where. Blank defaults mean Google (a Gmail MCP server); another service sets all four. */
@Serializable
data class McpOAuthConfig(
    /** The OAuth client id of the *Use this client for an AI-powered agent* kind (Google's hosted servers need exactly that kind). Blank = OAuth is not set up. */
    val clientId: String = "",
    /** The client secret, when the client has one; blank keeps the sign-in public (PKCE only), the usual choice for an agent. */
    val clientSecret: String = "",
    /** Where the sign-in page is. Blank: Google. */
    val authorizationUrl: String = "",
    /** Where tokens are exchanged. Blank: Google. */
    val tokenUrl: String = "",
    /** The scopes asked for; blank takes the ones the server's `WWW-Authenticate` challenge names. */
    val scopes: String = "",
    /** The RFC 8707 `resource` the tokens are for (the server's address), sent when set. */
    val resource: String = "",
) {
    internal fun authorizeUrl(): String = authorizationUrl.ifBlank { "https://accounts.google.com/o/oauth2/v2/auth" }
    internal fun tokenUrl(): String = tokenUrl.ifBlank { "https://oauth2.googleapis.com/token" }
}

/** An MCP server the user added (proposal 0009): the program to start, how, and which of its tools may run without asking or are switched off. */
@Serializable
data class McpServerConfig(
    val name: String,
    /** The program to start (stdio); blank when [url] is set. */
    val command: String = "",
    val args: List<String> = emptyList(),
    /** The address of a server that speaks MCP over HTTP ("streamable HTTP"); a server on another computer needs *Settings → Tools → Web pages* to be on. Blank = start [command] instead. */
    val url: String = "",
    /** How [url] speaks: `sse` (the older HTTP+SSE transport: a stream to read, a message address to post to; what `"type": "sse"` means in `.mcp.json`) or `http` / blank (streamable HTTP). A blank value with an address ending in `/sse` is read as `sse`. */
    val transport: String = "",
    /** Headers sent with every request to [url], for a key (`Authorization: Bearer …`). Kept like the search keys are. */
    val headers: Map<String, String> = emptyMap(),
    val env: Map<String, String> = emptyMap(),
    val enabled: Boolean = true,
    /** Tools (their names at the server) that run without asking; every other tool of the server asks each time. */
    val allow: List<String> = emptyList(),
    /** Tools switched off: not offered to the model at all (a long list hurts small models). */
    val off: List<String> = emptyList(),
    /** How long one tool call may take, in seconds (0 = the default, 60): a slow server (a crawler, a long search) can be given more. */
    val timeoutSeconds: Int = 0,
    /** OAuth for a server reached over HTTP: how a hosted server (Google's Gmail MCP) is signed in to. Blank [McpOAuthConfig.clientId] = no OAuth. */
    val oauth: McpOAuthConfig = McpOAuthConfig(),
    /** The user's own words on what the server is for: shown beside its name and given to the model with each of its tools. */
    val about: String = "",
    /** The user's own tags (without `#`), shown beside the server's name. */
    val tags: List<String> = emptyList(),
) {
    /** [about] and [tags] as one line, the way the user types them: `Flight prices #travel #cheap`. Blank when neither is set ([McpSetup.withNote] reads it back). */
    val note: String get() = (listOf(about) + tags.map { "#$it" }).filter { it.isNotBlank() }.joinToString(" ")

    /** The server is reached with the older HTTP+SSE transport. */
    val sse: Boolean get() = remote && (transport.equals("sse", ignoreCase = true) || (transport.isBlank() && runCatching { java.net.URI(url).path.trimEnd('/').endsWith("/sse") }.getOrDefault(false)))

    /** The same program or address started the same way: what [allow], [off], [enabled], [about] and [tags] change does not need the server restarted. */
    fun sameLaunch(other: McpServerConfig): Boolean = command == other.command && args == other.args && env == other.env && url == other.url && headers == other.headers && transport == other.transport && oauth == other.oauth

    /** What runs or answers, as the approval dialog shows it: the command line, or the address. */
    val commandLine: String get() = if (url.isNotBlank()) url else (listOf(command) + args).joinToString(" ")

    /** The server is reached over the network, not started here. */
    val remote: Boolean get() = url.isNotBlank()

    /** [url] is on this computer (a server you run yourself), so no web switch is needed for it. */
    val local: Boolean get() = remote && runCatching { java.net.URI(url).host?.lowercase() in setOf("localhost", "127.0.0.1", "[::1]", "::1") }.getOrDefault(false)
}

/** A tool a server offers, as `tools/list` describes it; the hints are the *server's claims*, never used to skip a question. */
data class McpTool(val name: String, val description: String, val inputSchema: JsonObject, val readOnlyHint: Boolean? = null, val destructiveHint: Boolean? = null)

class McpException(message: String) : Exception(message)

/** How a client talks to a server: stdio (a child process) or HTTP. One request out, its result back; a failure is an [McpException]. */
internal interface McpTransport : AutoCloseable {
    val alive: Boolean
    fun open()
    fun request(method: String, params: JsonObject, millis: Long): JsonElement
    fun notify(method: String)
    /** The server said its list of tools changed (`notifications/tools/list_changed`): it is listed again before the next use. */
    val toolsChanged: Boolean get() = false
    fun clearToolsChanged() {}
    /** The protocol version the server answered with, used on every later HTTP request. */
    var protocol: String
}

private val rpc = Json { ignoreUnknownKeys = true }

/** The notice that tells a server to stop working on request [id]. */
internal fun cancelled(id: Long, reason: String): JsonObject = buildJsonObject {
    put("jsonrpc", "2.0"); put("method", "notifications/cancelled"); putJsonObject("params") { put("requestId", id); put("reason", reason) }
}

/** What a started server is given of Arcana's environment, and its log kept small. */
internal object McpEnv {
    private val KEEP = setOf(
        "PATH", "HOME", "USER", "LOGNAME", "SHELL", "LANG", "TERM", "TMPDIR", "TMP", "TEMP", "TZ",
        "HTTP_PROXY", "HTTPS_PROXY", "NO_PROXY", "ALL_PROXY", "http_proxy", "https_proxy", "no_proxy", "all_proxy",
        "SSL_CERT_FILE", "SSL_CERT_DIR", "NODE_EXTRA_CA_CERTS", "REQUESTS_CA_BUNDLE", "JAVA_HOME", "NVM_DIR", "NVM_BIN", "PYENV_ROOT", "VIRTUAL_ENV", "CONDA_PREFIX",
        "SYSTEMROOT", "SystemRoot", "WINDIR", "COMSPEC", "PATHEXT", "APPDATA", "LOCALAPPDATA", "USERPROFILE", "PROGRAMFILES", "ProgramFiles", "HOMEDRIVE", "HOMEPATH",
    )

    /** A variable that passes to a started server: the ones a program needs to run, and the language and XDG folders. Keys and tokens do not, unless the server's own `env` names them. */
    fun passes(name: String): Boolean = name in KEEP || name.startsWith("LC_") || name.startsWith("XDG_")

    /** A log over 1 MB is moved to `<name>.1` (the one before is dropped), so a chatty server does not fill the disk. */
    fun rotate(log: Path) {
        runCatching { if (Files.isRegularFile(log) && Files.size(log) > 1_000_000) Files.move(log, log.resolveSibling(log.fileName.toString() + ".1"), java.nio.file.StandardCopyOption.REPLACE_EXISTING) }
    }
}

/** The JSON-RPC answer for [id] in [message]: its result, or the error it carries as an [McpException]; null when [message] is about another request. */
internal fun answerTo(id: Long, message: JsonObject): JsonElement? {
    if ((message["id"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() != id || message["method"] != null) return null
    (message["error"] as? JsonObject)?.let { throw McpException((it["message"] as? JsonPrimitive)?.contentOrNull ?: "the server reported an error") }
    return message["result"] ?: JsonNull
}

/**
 * A client of one MCP server (proposal 0009): `initialize`, `tools/list`, `tools/call`, and nothing else the protocol offers, over stdio (a child process, newline-delimited JSON-RPC;
 * stderr goes to [logFile]) or HTTP ("streamable HTTP": each message is a POST, the answer is JSON or a stream of events). Every request has a time-out, a server that dies fails what is
 * waiting, and a request the server makes of us (roots, sampling…) is answered "not supported".
 */
class McpClient(val config: McpServerConfig, private val logFile: Path? = null, private val startMillis: Long = 15_000, private val callMillis: Long = 60_000, /** Where a server with an `oauth` block keeps its tokens (`mcp-oauth.json`); null = OAuth is not used (evals). */ private val tokenFile: Path? = null, /** Who asks the user to sign in; null = stored tokens are used and refreshed, but nobody is asked. */ private val signIn: McpSignIn? = null) : AutoCloseable {
    private val transport: McpTransport = if (!config.remote) StdioTransport(config, logFile) else if (config.sse) SseTransport(config) else HttpTransport(config, tokenFile, signIn)

    /** The server's own name and version, once started. */
    var serverInfo: String = ""
        private set

    val alive: Boolean get() = transport.alive

    /** The server announced that its tools changed since they were listed. */
    val toolsChanged: Boolean get() = transport.toolsChanged

    /** Starts the program (or connects) and does the handshake; throws [McpException] when it cannot or the server does not answer in time. */
    fun start() {
        transport.open()
        try {
            val init = transport.request("initialize", buildJsonObject {
                put("protocolVersion", PROTOCOL)
                putJsonObject("capabilities") {}
                putJsonObject("clientInfo") { put("name", "arcana"); put("version", "1") }
            }, startMillis)
            ((init as? JsonObject)?.get("protocolVersion") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }?.let { transport.protocol = it }
            val info = (init as? JsonObject)?.get("serverInfo") as? JsonObject
            serverInfo = listOfNotNull((info?.get("name") as? JsonPrimitive)?.contentOrNull, (info?.get("version") as? JsonPrimitive)?.contentOrNull).joinToString(" ")
            transport.notify("notifications/initialized")
        } catch (e: Exception) { close(); throw if (e is McpException) e else McpException(e.message ?: e.javaClass.simpleName) }
    }

    /** Every tool the server lists (following its pages). */
    fun listTools(): List<McpTool> {
        transport.clearToolsChanged()
        val out = ArrayList<McpTool>()
        var cursor: String? = null
        repeat(MAX_PAGES) {
            val result = transport.request("tools/list", buildJsonObject { cursor?.let { put("cursor", it) } }, startMillis) as? JsonObject ?: return out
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
        val result = transport.request("tools/call", buildJsonObject { put("name", name); put("arguments", arguments) }, callMillis) as? JsonObject ?: return ""
        val text = (result["content"] as? JsonArray).orEmpty().joinToString("\n") { c ->
            val o = c as? JsonObject
            when (val type = (o?.get("type") as? JsonPrimitive)?.contentOrNull) {
                "text" -> (o["text"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                // an embedded resource that is text is passed on (its address first); a binary one is named like other content
                "resource" -> ((o["resource"] as? JsonObject)?.let { r -> (r["text"] as? JsonPrimitive)?.contentOrNull?.let { t -> listOfNotNull((r["uri"] as? JsonPrimitive)?.contentOrNull?.let { "[$it]" }, t).joinToString("\n") } }) ?: "[resource content left out: Arcana passes on text only]"
                "resource_link" -> "[link: ${(o["uri"] as? JsonPrimitive)?.contentOrNull.orEmpty()}${(o["name"] as? JsonPrimitive)?.contentOrNull?.let { " ($it)" }.orEmpty()}]"
                null -> ""
                else -> "[$type content left out: Arcana passes on text only]"
            }
        }.ifBlank { (result["structuredContent"] as? JsonObject)?.toString().orEmpty() }
        val cut = if (text.length > RESULT_LIMIT) text.take(RESULT_LIMIT) + "\n… (cut after $RESULT_LIMIT characters; ${text.length - RESULT_LIMIT} left out)" else text
        return if ((result["isError"] as? JsonPrimitive)?.booleanOrNull == true) "Error: " + cut.ifBlank { "the tool failed" } else cut
    }

    override fun close() = transport.close()

    companion object {
        const val PROTOCOL = "2025-06-18"
        const val RESULT_LIMIT = 20_000
        const val MAX_PAGES = 20
    }
}

/** A child process that speaks newline-delimited JSON-RPC on stdin and stdout; killed on [close]. */
internal class StdioTransport(private val config: McpServerConfig, private val logFile: Path?) : McpTransport {
    private val pending = ConcurrentHashMap<Long, CompletableFuture<JsonElement>>()
    @Volatile private var changed = false
    override val toolsChanged: Boolean get() = changed
    override fun clearToolsChanged() { changed = false }
    override var protocol: String = McpClient.PROTOCOL
    private val ids = AtomicLong(1)
    private var process: Process? = null
    private var writer: BufferedWriter? = null

    override val alive: Boolean get() = process?.isAlive == true

    override fun open() {
        val builder = ProcessBuilder(listOf(config.command) + config.args)
        // the server gets what a program needs to run (the path, the home, the language, proxies, certificates) and the variables its settings give, not every key Arcana was started with
        builder.environment().let { env -> val keep = env.filterKeys { McpEnv.passes(it) }; env.clear(); env.putAll(keep); env.putAll(config.env) }
        if (logFile != null) { logFile.toAbsolutePath().parent?.let { runCatching { Files.createDirectories(it) } }; McpEnv.rotate(logFile); builder.redirectError(ProcessBuilder.Redirect.appendTo(logFile.toFile())) } else builder.redirectError(ProcessBuilder.Redirect.DISCARD)
        val p = try { builder.start() } catch (e: Exception) { throw McpException("cannot start ${config.command}: ${(e.message ?: "").substringAfterLast(", ").lineSequence().first()}") }
        process = p
        writer = BufferedWriter(OutputStreamWriter(p.outputStream, Charsets.UTF_8))
        Thread({ read(BufferedReader(InputStreamReader(p.inputStream, Charsets.UTF_8))) }, "mcp-${config.name}").apply { isDaemon = true }.start()
    }

    override fun request(method: String, params: JsonObject, millis: Long): JsonElement {
        if (!alive) throw McpException("the server is not running")
        val id = ids.getAndIncrement()
        val future = CompletableFuture<JsonElement>()
        pending[id] = future
        try {
            send(buildJsonObject { put("jsonrpc", "2.0"); put("id", id); put("method", method); put("params", params) })
            return future.get(millis, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            // the server is told to stop working on it, so a slow tool does not keep running for nothing
            runCatching { send(cancelled(id, "timed out after ${millis / 1000}s")) }
            throw McpException("no answer to $method in ${millis / 1000}s")
        } catch (e: ExecutionException) {
            throw (e.cause as? McpException) ?: McpException(e.cause?.message ?: "failed")
        } finally { pending.remove(id) }
    }

    override fun notify(method: String) = send(buildJsonObject { put("jsonrpc", "2.0"); put("method", method) })

    @Synchronized private fun send(message: JsonObject) {
        val w = writer ?: throw McpException("the server is not running")
        try { w.write(message.toString()); w.write("\n"); w.flush() } catch (e: Exception) { throw McpException("cannot write to the server: ${e.message}") }
    }

    private fun read(reader: BufferedReader) {
        try {
            while (true) {
                val line = reader.readLine() ?: break
                val message = runCatching { rpc.parseToJsonElement(line) as? JsonObject }.getOrNull() ?: continue // not JSON: a server that prints to stdout; skipped
                val id = (message["id"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
                val method = (message["method"] as? JsonPrimitive)?.contentOrNull
                when {
                    method != null && message["id"] != null && message["id"] !is JsonNull -> reply(message["id"]!!, method)
                    method == "notifications/tools/list_changed" -> changed = true
                    method != null -> Unit // a notification (progress, logging…)
                    id != null -> pending[id]?.let { f -> runCatching { answerTo(id, message) }.fold({ f.complete(it ?: JsonNull) }, { f.completeExceptionally(it) }) }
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
}

/**
 * A server reached over HTTP ("streamable HTTP"): every message is a POST to the address; the answer is one JSON message or a stream of events (`data:` lines) that holds it. The session
 * id the server hands out is sent back on every later request, and [close] ends the session. A notification is answered `202` with no body. A server with an `oauth` block
 * sends the token kept in [tokenFile], refreshed when it is old; [signIn] is asked when only the user can get a new one (null: a `401` is then just an error).
 */
internal class HttpTransport(private val config: McpServerConfig, private val tokenFile: java.nio.file.Path? = null, private val signIn: McpSignIn? = null) : McpTransport {
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()
    override var protocol: String = McpClient.PROTOCOL
    private val ids = AtomicLong(1)
    private var session: String? = null
    private var opened = false

    override val alive: Boolean get() = opened

    override fun open() {
        val uri = runCatching { URI(config.url.trim()) }.getOrNull()
        if (uri == null || uri.scheme !in setOf("http", "https") || uri.host == null) throw McpException("${config.url} is not an http(s) address")
        opened = true
    }

    /** Where this server's tokens are, when it signs in with OAuth. */
    private val tokens: java.nio.file.Path? = tokenFile?.takeIf { config.oauth.clientId.isNotBlank() }

    private fun bearer(t: McpOAuth.Tokens?): Map<String, String> = if (t == null) emptyMap() else mapOf("Authorization" to "Bearer ${t.access}")

    private fun storedAuth(): Map<String, String> = bearer(tokens?.let { McpOAuth.load(it, config) })

    /** Only the user can get a token now: asks (when there is someone to ask) and fails the request with what to do. */
    private fun needSignIn(scope: String = ""): Nothing {
        signIn?.request(config, tokens!!, scope)
        throw McpException("${config.name}: sign-in needed (answer the sign-in dialog; /mcp connect asks again)")
    }

    /** A new token from the refresh token; a refused one means signing in again, an unreachable endpoint is only an error. */
    private fun refreshed(old: McpOAuth.Tokens, scope: String = ""): McpOAuth.Tokens = when (val r = McpOAuth.refresh(tokens!!, config, old)) {
        is McpOAuth.Result.Ok -> r.tokens
        is McpOAuth.Result.Fail -> if (r.error == "invalid_grant") needSignIn(scope) else throw McpException("${config.name}: the token could not be refreshed (${r.error}: ${r.description})")
    }

    /** The token to send, refreshed first when it is about to expire. Null without OAuth, or when nobody can be asked and none is stored. */
    private fun token(): McpOAuth.Tokens? {
        val file = tokens ?: return null
        val t = McpOAuth.load(file, config) ?: return if (signIn != null) needSignIn() else null
        return if (t.fresh()) t else if (t.refresh.isNotEmpty()) refreshed(t) else if (signIn != null) needSignIn() else t
    }

    private fun post(body: JsonObject, millis: Long, auth: Map<String, String>): HttpResponse<java.io.InputStream> {
        val b = HttpRequest.newBuilder(URI(config.url.trim())).timeout(Duration.ofMillis(millis))
            .header("Content-Type", "application/json").header("Accept", "application/json, text/event-stream").header("MCP-Protocol-Version", protocol)
        config.headers.forEach { (k, v) -> b.header(k, v) }
        // the OAuth header goes last: it wins over any stale `Authorization` in the settings
        auth.forEach { (k, v) -> b.header(k, v) }
        session?.let { b.header("Mcp-Session-Id", it) }
        return try { http.send(b.POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(), HttpResponse.BodyHandlers.ofInputStream()) }
        catch (e: java.net.http.HttpTimeoutException) { throw McpException("no answer in ${millis / 1000}s") }
        // the server cannot be reached: the connection counts as gone, so the next use connects again (a server that restarted works again without restarting Arcana)
        catch (e: Exception) { opened = false; throw McpException("cannot reach ${config.url}: ${e.message}") }
    }

    override fun request(method: String, params: JsonObject, millis: Long): JsonElement {
        if (!opened) throw McpException("the server is not connected")
        val id = ids.getAndIncrement()
        val body = buildJsonObject { put("jsonrpc", "2.0"); put("id", id); put("method", method); put("params", params) }
        var sent = token()
        var response = post(body, millis, bearer(sent))
        // a refused token is refreshed and the request posted once more; a second refusal asks the user: never a loop
        if (response.statusCode() == 401 && tokens != null) {
            val scope = McpOAuth.challenge(response.headers().firstValue("WWW-Authenticate").orElse(""))["scope"].orEmpty()
            val old = sent
            if (old != null && old.refresh.isNotEmpty()) {
                response.body().close()
                sent = refreshed(old, scope)
                response = post(body, millis, bearer(sent))
            }
            if (response.statusCode() == 401 && signIn != null) { response.body().close(); needSignIn(scope) }
        }
        // 404 on a session: the server forgot it (it restarted); the client starts over on the next use
        if (response.statusCode() == 404 && session != null) { response.body().close(); session = null; opened = false; throw McpException("the server ended the session; it is connected again on the next use") }
        response.headers().firstValue("Mcp-Session-Id").ifPresent { session = it }
        if (response.statusCode() !in 200..299) { val text = response.body().use { it.readNBytes(300).toString(Charsets.UTF_8) }; throw McpException("HTTP ${response.statusCode()} from the server${if (text.isBlank()) "" else ": ${text.trim().take(160)}"}") }
        return readBody(response, method, id)
    }

    /** Reads a `2xx` answer: one JSON message, or the events of a stream until the one that answers [id]. */
    private fun readBody(response: HttpResponse<java.io.InputStream>, method: String, id: Long): JsonElement {
        val type = response.headers().firstValue("Content-Type").orElse("")
        response.body().use { stream ->
            val reader = BufferedReader(InputStreamReader(stream, Charsets.UTF_8))
            if (type.startsWith("text/event-stream")) {
                val data = StringBuilder()
                while (true) {
                    val line = reader.readLine()
                    if (line == null || line.isEmpty()) {
                        if (data.isNotEmpty()) {
                            val message = runCatching { rpc.parseToJsonElement(data.toString()) as? JsonObject }.getOrNull()
                            data.clear()
                            if (message != null) answerTo(id, message)?.let { return it }
                        }
                        if (line == null) throw McpException("the stream ended without an answer to $method")
                    } else if (line.startsWith("data:")) { data.append(line.removePrefix("data:").trimStart()) }
                }
            }
            val message = runCatching { rpc.parseToJsonElement(reader.readText()) as? JsonObject }.getOrNull() ?: throw McpException("the server's answer is not JSON")
            return answerTo(id, message) ?: throw McpException("the server's answer is not about $method")
        }
    }

    override fun notify(method: String) { runCatching { post(buildJsonObject { put("jsonrpc", "2.0"); put("method", method) }, 10_000, storedAuth()).body().close() } }

    override fun close() {
        if (!opened) return
        opened = false
        val auth = storedAuth()
        session?.let { id -> runCatching { http.send(HttpRequest.newBuilder(URI(config.url.trim())).timeout(Duration.ofSeconds(3)).header("Mcp-Session-Id", id).apply { config.headers.forEach { (k, v) -> header(k, v) }; auth.forEach { (k, v) -> header(k, v) } }.DELETE().build(), HttpResponse.BodyHandlers.discarding()) } }
        session = null
    }
}

/**
 * A server on the older HTTP+SSE transport (what `"type": "sse"` means in `.mcp.json`): a stream is opened with a GET and kept (the server's answers and requests arrive on it as events); its
 * first event, `endpoint`, names the address that each message is POSTed to; an answer to a POST comes back on the stream, matched by its id.
 */
internal class SseTransport(private val config: McpServerConfig) : McpTransport {
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()
    @Volatile private var changed = false
    override val toolsChanged: Boolean get() = changed
    override fun clearToolsChanged() { changed = false }
    override var protocol: String = McpClient.PROTOCOL
    private val pending = ConcurrentHashMap<Long, CompletableFuture<JsonElement>>()
    private val ids = AtomicLong(1)
    private val endpoint = CompletableFuture<URI>()
    @Volatile private var stream: java.io.InputStream? = null
    @Volatile private var open = false

    override val alive: Boolean get() = open

    override fun open() {
        val uri = runCatching { URI(config.url.trim()) }.getOrNull()
        if (uri == null || uri.scheme !in setOf("http", "https") || uri.host == null) throw McpException("${config.url} is not an http(s) address")
        val b = HttpRequest.newBuilder(uri).header("Accept", "text/event-stream").GET()
        config.headers.forEach { (k, v) -> b.header(k, v) }
        val response = try { http.send(b.build(), HttpResponse.BodyHandlers.ofInputStream()) } catch (e: Exception) { throw McpException("cannot reach ${config.url}: ${e.message}") }
        if (response.statusCode() !in 200..299) throw McpException("HTTP ${response.statusCode()} from the server")
        stream = response.body()
        open = true
        Thread({ read(BufferedReader(InputStreamReader(response.body(), Charsets.UTF_8)), uri) }, "mcp-sse-${config.name}").apply { isDaemon = true }.start()
        try { endpoint.get(10, TimeUnit.SECONDS) } catch (e: Exception) { close(); throw McpException("the server did not name an address to post to (no endpoint event): is ${config.url} an SSE server?") }
    }

    /** Reads events: `endpoint` names where to post; a message is an answer for a waiting request, or a request of the server's own. */
    private fun read(reader: BufferedReader, base: URI) {
        var event = "message"; val data = StringBuilder()
        try {
            while (true) {
                val line = reader.readLine() ?: break
                when {
                    line.isEmpty() -> {
                        if (data.isNotEmpty()) dispatch(event, data.toString(), base)
                        event = "message"; data.clear()
                    }
                    line.startsWith("event:") -> event = line.removePrefix("event:").trim()
                    line.startsWith("data:") -> { if (data.isNotEmpty()) data.append('\n'); data.append(line.removePrefix("data:").trimStart()) }
                }
            }
        } catch (_: Exception) { }
        open = false
        endpoint.completeExceptionally(McpException("the server closed the stream"))
        pending.values.forEach { it.completeExceptionally(McpException("the server closed the stream")) }
    }

    private fun dispatch(event: String, data: String, base: URI) {
        if (event == "endpoint") { runCatching { endpoint.complete(base.resolve(data.trim())) }; return }
        val message = runCatching { rpc.parseToJsonElement(data) as? JsonObject }.getOrNull() ?: return
        val id = (message["id"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
        val method = (message["method"] as? JsonPrimitive)?.contentOrNull
        when {
            method != null && message["id"] != null && message["id"] !is JsonNull -> runCatching {
                post(buildJsonObject { put("jsonrpc", "2.0"); put("id", message["id"]!!); if (method == "ping") putJsonObject("result") {} else putJsonObject("error") { put("code", -32601); put("message", "Method not found: $method") } }, 10_000).body().close()
            }
            method == "notifications/tools/list_changed" -> changed = true
            method != null -> Unit
            id != null -> pending[id]?.let { f -> runCatching { answerTo(id, message) }.fold({ f.complete(it ?: JsonNull) }, { f.completeExceptionally(it) }) }
        }
    }

    private fun post(body: JsonObject, millis: Long): HttpResponse<java.io.InputStream> {
        val target = runCatching { endpoint.getNow(null) }.getOrNull() ?: throw McpException("the server has not named an address to post to")
        val b = HttpRequest.newBuilder(target).timeout(Duration.ofMillis(millis)).header("Content-Type", "application/json")
        config.headers.forEach { (k, v) -> b.header(k, v) }
        return try { http.send(b.POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(), HttpResponse.BodyHandlers.ofInputStream()) }
        catch (e: java.net.http.HttpTimeoutException) { throw McpException("no answer in ${millis / 1000}s") }
        catch (e: Exception) { throw McpException("cannot post to the server: ${e.message}") }
    }

    override fun request(method: String, params: JsonObject, millis: Long): JsonElement {
        if (!open) throw McpException("the server is not connected")
        val id = ids.getAndIncrement()
        val future = CompletableFuture<JsonElement>()
        pending[id] = future
        try {
            val response = post(buildJsonObject { put("jsonrpc", "2.0"); put("id", id); put("method", method); put("params", params) }, millis)
            if (response.statusCode() !in 200..299) { val text = response.body().use { it.readNBytes(300).toString(Charsets.UTF_8) }; throw McpException("HTTP ${response.statusCode()} from the server${if (text.isBlank()) "" else ": ${text.trim().take(160)}"}") }
            response.body().close()
            return future.get(millis, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) { runCatching { post(cancelled(id, "timed out after ${millis / 1000}s"), 5_000).body().close() }; throw McpException("no answer to $method in ${millis / 1000}s")
        } catch (e: ExecutionException) { throw (e.cause as? McpException) ?: McpException(e.cause?.message ?: "failed")
        } finally { pending.remove(id) }
    }

    override fun notify(method: String) { runCatching { post(buildJsonObject { put("jsonrpc", "2.0"); put("method", method) }, 10_000).body().close() } }

    override fun close() { open = false; runCatching { stream?.close() } }
}
