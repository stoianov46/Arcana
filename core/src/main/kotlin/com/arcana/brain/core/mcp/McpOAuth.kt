package com.arcana.brain.core.mcp

import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * OAuth for the MCP HTTP transport, so a hosted server (Google's Gmail MCP, …) works through `mcp.json` with no service-specific code: the token endpoint and the
 * owner-only token store `<data>/mcp-oauth.json` (one entry per server name). The browser sign-in itself is [McpSignIn]. A stored token belongs to one server
 * address and one client: change either and it is not used, so a token is never sent to a host it was not signed in for.
 */
object McpOAuth {
    /** What the token endpoint answered: new tokens, or why it refused; never a crash. */
    sealed interface Result {
        data class Ok(val tokens: Tokens) : Result
        data class Fail(val error: String, val description: String) : Result
    }

    /** One server's tokens; [expiresAt] is in epoch seconds. */
    data class Tokens(val access: String, val refresh: String = "", val expiresAt: Long = 0) {
        /** Good for at least another minute. */
        fun fresh(nowMillis: Long = System.currentTimeMillis()): Boolean = expiresAt * 1000 - nowMillis > 60_000
    }

    private val HTTP: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build()

    /** The fields of a `WWW-Authenticate: Bearer scope="…"` challenge (names lower-case, quoted values unquoted). */
    internal fun challenge(header: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        Regex("""([A-Za-z0-9_]+)\s*=\s*("([^"\\]|\\.)*"|[^\s,]+)""").findAll(header).forEach { m ->
            val v = m.groupValues[2]
            out[m.groupValues[1].lowercase()] = if (v.startsWith("\"")) v.substring(1, v.length - 1).replace("""\\(.)""".toRegex(), "$1") else v
        }
        return out
    }

    private fun root(file: Path): JsonObject = runCatching { Json.parseToJsonElement(Files.readString(file)) as? JsonObject }.getOrNull() ?: JsonObject(emptyMap())

    /** The tokens saved for [server], or null when there are none for this address and client (a file that cannot be read counts as none). */
    @Synchronized fun load(file: Path, server: McpServerConfig): Tokens? {
        val e = root(file)[server.name] as? JsonObject ?: return null
        fun f(k: String) = (e[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
        if (f("server_url") != server.url.trim() || f("client_id") != server.oauth.clientId) return null
        val access = f("access_token")
        return if (access.isBlank()) null else Tokens(access, f("refresh_token"), f("expires_at").toLongOrNull() ?: 0)
    }

    /** Saves [tokens] for [server], keeping every other server's entry; written atomically and owner-only, like `mcp.json`. */
    @Synchronized fun save(file: Path, server: McpServerConfig, tokens: Tokens) {
        val all = root(file).toMutableMap()
        all[server.name] = buildJsonObject {
            put("server_url", server.url.trim())
            put("client_id", server.oauth.clientId)
            put("access_token", tokens.access)
            if (tokens.refresh.isNotEmpty()) put("refresh_token", tokens.refresh)
            if (tokens.expiresAt > 0) put("expires_at", tokens.expiresAt)
        }
        McpFile.writeText(file, Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), JsonObject(all)) + "\n")
    }

    /** Removes the sign-in saved for the server [name], keeping every other entry. True when there was one. */
    @Synchronized fun forget(file: Path, name: String): Boolean {
        val all = root(file).toMutableMap()
        if (all.remove(name) == null) return false
        McpFile.writeText(file, Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), JsonObject(all)) + "\n")
        return true
    }

    internal fun form(pairs: List<Pair<String, String>>): String = pairs.joinToString("&") { (k, v) -> URLEncoder.encode(k, Charsets.UTF_8) + "=" + URLEncoder.encode(v, Charsets.UTF_8) }

    /** One token request: a form-encoded POST with the client id, the secret when there is one, and `resource` when one is named (RFC 8707). */
    internal fun exchange(o: McpOAuthConfig, fields: Map<String, String>): Result {
        val pairs = fields.toList() + ("client_id" to o.clientId) +
            listOfNotNull(o.clientSecret.takeIf { it.isNotBlank() }?.let { "client_secret" to it }, o.resource.takeIf { it.isNotBlank() }?.let { "resource" to it })
        val response = try {
            val request = HttpRequest.newBuilder(URI(o.tokenUrl())).timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/x-www-form-urlencoded").header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(form(pairs))).build()
            HTTP.send(request, HttpResponse.BodyHandlers.ofString())
        } catch (e: Exception) { return Result.Fail("unreachable", e.message ?: "the token endpoint cannot be reached") }
        val text = response.body().orEmpty()
        val answer = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
        fun f(k: String) = (answer?.get(k) as? JsonPrimitive)?.contentOrNull
        if (response.statusCode() !in 200..299 || answer?.get("error") != null) return Result.Fail(f("error") ?: "HTTP ${response.statusCode()}", f("error_description") ?: text.trim().take(160))
        val access = f("access_token") ?: return Result.Fail("invalid_response", "the answer carries no access_token")
        return Result.Ok(Tokens(access, f("refresh_token").orEmpty(), Instant.now().epochSecond + (f("expires_in")?.toLongOrNull() ?: 3600)))
    }

    /** New tokens from the stored refresh token, saved. An answer without a new refresh token (Google's usual one) keeps the old one. */
    @Synchronized internal fun refresh(file: Path, server: McpServerConfig, old: Tokens): Result {
        val r = exchange(server.oauth, mapOf("grant_type" to "refresh_token", "refresh_token" to old.refresh))
        if (r !is Result.Ok) return r
        val tokens = if (r.tokens.refresh.isEmpty()) r.tokens.copy(refresh = old.refresh) else r.tokens
        save(file, server, tokens)
        return Result.Ok(tokens)
    }
}
