package com.arcana.brain.core.mcp

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.file.Path
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * The browser sign-ins the MCP servers wait for. Nothing here blocks and nothing opens a browser: a transport that needs a sign-in calls [request], the screen
 * shows [current] as a dialog, [start] returns the address to open and listens for the redirect on a local port, and the tokens are saved when it comes back.
 * The exchange is an authorization-code grant with PKCE; a client secret, when the client has one, is added at the token exchange.
 */
class McpSignIn(private val waitMillis: Long = 5 * 60_000L) {
    enum class State { Asking, Waiting, Failed }

    /** What the screen shows: the server, how far its sign-in is, the address once there is one, and why it failed. */
    data class Prompt(val server: String, val state: State, val url: String = "", val error: String = "", val address: String = "")

    private class Pending(val config: McpServerConfig, val tokenFile: Path, val scope: String) {
        var state = State.Asking
        var url = ""
        var error = ""
        var listener: HttpServer? = null
    }

    private val pending = LinkedHashMap<String, Pending>()
    private val dismissed = HashSet<String>()
    private val completed = ArrayList<String>()

    /** A server needs the user: asked once, and not again after "not now" until [reset]. */
    @Synchronized fun request(config: McpServerConfig, tokenFile: Path, scope: String) {
        // mcp.json was edited while a sign-in waited: the old one (its client id, its address) is dropped
        pending[config.name]?.takeIf { !it.config.sameLaunch(config) }?.let { it.listener?.stop(0); pending.remove(config.name); dismissed -= config.name }
        if (config.name !in dismissed) pending.getOrPut(config.name) { Pending(config, tokenFile, config.oauth.scopes.ifBlank { scope }) }
    }

    @Synchronized fun current(): Prompt? = pending.values.firstOrNull()?.let { Prompt(it.config.name, it.state, it.url, it.error, it.config.url) }

    /** The servers signed in since the last call, so they can be connected. */
    @Synchronized fun takeCompleted(): List<String> = completed.toList().also { completed.clear() }

    /** The user said no, or gave up waiting. */
    @Synchronized fun cancel(server: String) {
        pending.remove(server)?.listener?.stop(0)
        dismissed += server
    }

    /** The user asked to connect again: sign-ins put aside are offered once more. */
    @Synchronized fun reset() = dismissed.clear()

    /** Starts (or continues) the sign-in of [server]: the address to open in a browser, or null when it cannot start (the reason is in [current]). */
    @Synchronized fun start(server: String): String? {
        val p = pending[server] ?: return null
        if (p.state == State.Waiting) return p.url
        if (p.scope.isBlank()) { fail(p, "the \"oauth\" block in mcp.json has no \"scopes\""); return null }
        val o = p.config.oauth
        val verifier = random(32)
        val state = random(16)
        val listener = try { HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0) } catch (e: Exception) { fail(p, "no local port for the redirect: ${e.message}"); return null }
        val redirect = "http://127.0.0.1:${listener.address.port}/callback"
        listener.createContext("/callback") { ex ->
            val q = ex.requestURI.rawQuery.orEmpty().split("&").map { it.split("=", limit = 2) }.filter { it.size == 2 }.associate { URLDecoder.decode(it[0], "UTF-8") to URLDecoder.decode(it[1], "UTF-8") }
            val code = q["code"]
            // a request without our state is not the redirect: it is answered and the wait goes on
            val text = if (q["state"] != state) "This is not the sign-in Arcana asked for." else {
                val result = if (code == null) McpOAuth.Result.Fail(q["error"] ?: "no_code", q["error_description"].orEmpty())
                else McpOAuth.exchange(o, mapOf("grant_type" to "authorization_code", "code" to code, "redirect_uri" to redirect, "code_verifier" to verifier))
                finish(p, listener, result)
            }
            val body = "<!doctype html><meta charset=utf-8><p>${text.replace("&", "&amp;").replace("<", "&lt;")}</p>".toByteArray()
            ex.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
            if (q["state"] == state) Thread { listener.stop(1) }.start()
        }
        listener.start()
        p.listener = listener
        p.state = State.Waiting
        p.error = ""
        val google = o.authorizationUrl.isBlank()
        p.url = o.authorizeUrl() + "?" + McpOAuth.form(
            listOfNotNull(
                "response_type" to "code", "client_id" to o.clientId, "redirect_uri" to redirect, "scope" to p.scope, "state" to state,
                "code_challenge" to Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray())),
                "code_challenge_method" to "S256",
                o.resource.takeIf { it.isNotBlank() }?.let { "resource" to it },
                // Google gives a refresh token only for offline access with a fresh consent; other services name what they need in the scopes
                if (google) "access_type" to "offline" else null, if (google) "prompt" to "select_account consent" else null,
            ),
        )
        Thread { Thread.sleep(waitMillis); synchronized(this) { if (p.listener === listener && pending[server] === p && p.state == State.Waiting) { listener.stop(0); fail(p, "no answer from the browser in ${waitMillis / 60_000} minutes") } } }.apply { isDaemon = true }.start()
        return p.url
    }

    /** The redirect came back: saves the tokens or keeps why not; the text is for the browser page. A sign-in cancelled meanwhile saves nothing. */
    @Synchronized private fun finish(p: Pending, listener: HttpServer, result: McpOAuth.Result): String {
        if (pending[p.config.name] !== p || p.listener !== listener) return "This sign-in was cancelled in Arcana."
        return when (result) {
            is McpOAuth.Result.Ok -> {
                McpOAuth.save(p.tokenFile, p.config, result.tokens)
                pending.remove(p.config.name)
                completed += p.config.name
                "Signed in. You can close this page."
            }
            is McpOAuth.Result.Fail -> { fail(p, "${result.error}: ${result.description}".trim().trimEnd(':')); "The sign-in failed: ${p.error}" }
        }
    }

    private fun fail(p: Pending, why: String) { p.state = State.Failed; p.error = why; p.url = "" }

    private fun random(n: Int): String = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(n).also { SecureRandom().nextBytes(it) })

    companion object {
        val shared = McpSignIn()
    }
}
