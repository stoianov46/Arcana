package com.arcana.brain.core

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** A backend refused because it is limiting requests (HTTP 429 / 202, a human check): another backend may still answer. */
class SearchLimited(message: String) : IllegalArgumentException(message)

/** One hit of a web search. */
data class SearchResult(val title: String, val url: String, val snippet: String)

/** What a search came to: the backend that answered, its results, and what each backend tried before it said. */
data class SearchFound(val used: String, val results: List<SearchResult>, val failed: List<String> = emptyList())

/**
 * Searching the web for the `web_search` tool, through one of four backends: Exa (no key at a limited rate, or a key), Ollama's hosted search (a key whose account has
 * credits), DuckDuckGo's plain HTML page (no key; it often refuses after a search or two) or the open sources ([OpenSearch], no key, not the whole web).
 * Only the search words leave the computer. The parsers are pure functions so they can be tested without a network.
 */
object WebSearch {
    const val DEFAULT_LIMIT = 5
    const val MAX_LIMIT = 10
    private val client: HttpClient by lazy { HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(WebPolicy.TIMEOUT_SECONDS)).build() }

    /** DuckDuckGo gives no key and no quota: once it answers with a human check, asking again only extends the block, so it is left alone for a while. */
    private const val DUCK_COOLDOWN_MS = 10 * 60_000L
    @Volatile private var duckBlockedUntil = 0L

    internal fun resetCooldown() { duckBlockedUntil = 0L }

    internal fun label(backend: String) = when (backend) { "ollama" -> "Ollama"; "exa" -> "Exa"; "open" -> "Open sources"; else -> "DuckDuckGo" }

    /** The backends in the order they are tried: the chosen one, then Ollama and Exa when their key is set, DuckDuckGo (not while it cools down) and the open sources last. Exa without a key is used only when the user chose it. */
    internal fun order(backend: String, ollamaKey: String = "", exaKey: String = "", now: Long = System.currentTimeMillis()): List<String> {
        val first = backend.ifBlank { "duckduckgo" }
        val rest = listOf("ollama", "exa", "duckduckgo", "open").filter { it != first && (it != "ollama" || ollamaKey.isNotBlank()) && (it != "exa" || exaKey.isNotBlank()) && (it != "duckduckgo" || now >= duckBlockedUntil) }
        return listOf(first) + rest
    }

    /**
     * [search] with a way out: when the chosen backend refuses or cannot be reached, the others that are set up are tried in turn. Returns the backend that
     * answered with its results. When none does, the error says what each one said and which backend to choose.
     */
    fun searchWithFallback(
        query: String, limit: Int, backend: String, ollamaKey: String = "", exaKey: String = "",
        run: (String) -> List<SearchResult> = { b -> search(query, limit, b, ollamaKey, exaKey) },
    ): SearchFound {
        val said = ArrayList<String>()
        for (b in order(backend, ollamaKey, exaKey)) {
            try {
                val results = run(b)
                // nothing in the open sources is not "nothing on the web": the general backends never answered
                if (b == "open" && said.isNotEmpty() && results.isEmpty()) said += "The open sources (${OpenSearch.NAMES}) have nothing on it." else return SearchFound(b, results, said)
            } catch (e: IllegalArgumentException) {
                said += e.message.orEmpty()
            }
        }
        val advice = " Web search is paused, and the wait tool cannot help (it sleeps at most 2 minutes). Do NOT call web_search again, and do NOT guess addresses for fetch_url. You CAN still call fetch_url directly on an address you are certain of: one the user gave you, one written in a vault note, or the official documentation or home page of the very thing asked about; never one built from a guess (a 404 on a guessed address is not an answer). Carry on from the vault (search_notes, read_note), those pages and what you know; mark every claim that needs the web \"unverified\" and say in your answer or report that search was unavailable. Tell the user that Settings → Tools → Search backend fixes this: Exa (works without a key at a limited rate; a free account's key gives more) or Ollama (a key whose account has credits)."
        throw IllegalArgumentException(said.first() + (if (said.size > 1) " Also tried: " + said.drop(1).joinToString(" ") else "") + advice)
    }

    /** Where the query goes, for the confirmation dialog: the backend's name and host. */
    fun describe(backend: String): String = when (backend) {
        "ollama" -> "Ollama web search (ollama.com)"
        "exa" -> "Exa (mcp.exa.ai)"
        "open" -> "the open sources (${OpenSearch.NAMES})"
        else -> "DuckDuckGo (html.duckduckgo.com)"
    }

    /** Who gets the words when [backend] does not answer, in the order they are tried; for the confirmation dialog. */
    fun describeFallback(backend: String, ollamaKey: String, exaKey: String): String =
        order(backend, ollamaKey, exaKey).drop(1).joinToString(", then ") { if (it == "open") describe(it) else label(it) }

    /** The results for [query] (at most [limit]); throws IllegalArgumentException with a user-facing reason when the search cannot be done. */
    fun search(query: String, limit: Int, backend: String, ollamaKey: String = "", exaKey: String = ""): List<SearchResult> {
        require(query.isNotBlank()) { "Give the words to search for." }
        val n = limit.coerceIn(1, MAX_LIMIT)
        val q = URLEncoder.encode(query.trim(), Charsets.UTF_8)
        return when (backend) {
            "ollama" -> {
                require(ollamaKey.isNotBlank()) { "No Ollama API key is set. Add it in Settings → Tools → Ollama API key, or choose another search backend." }
                val body = Json.encodeToString(JsonObject.serializer(), JsonObject(mapOf("query" to JsonPrimitive(query.trim()), "max_results" to JsonPrimitive(n))))
                parseOllama(send(HttpRequest.newBuilder(URI(ollamaAddress)).timeout(Duration.ofSeconds(WebPolicy.TIMEOUT_SECONDS))
                    .header("Authorization", "Bearer ${ollamaKey.trim()}").header("Content-Type", "application/json").header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build(), "Ollama"), n)
            }
            "exa" -> exa(query.trim(), n, exaKey.trim())
            "open" -> OpenSearch.search(query, n)
            else -> {
                val now = System.currentTimeMillis()
                if (now < duckBlockedUntil) throw SearchLimited("DuckDuckGo limited requests from this connection a moment ago; Arcana leaves it alone for ${(duckBlockedUntil - now) / 60_000 + 1} more minute(s), because every new try makes the block longer.")
                try {
                    parseDuckDuckGo(get("https://html.duckduckgo.com/html/?q=$q", "DuckDuckGo"), n)
                } catch (e: SearchLimited) {
                    duckBlockedUntil = System.currentTimeMillis() + DUCK_COOLDOWN_MS
                    throw e
                }
            }
        }
    }

    /** A test points this at its own server. */
    @Volatile private var ollamaAddress = "https://ollama.com/api/web_search"

    private const val EXA_RETRY_MS = 2_000L

    /** Exa's hosted MCP server, one plain call without a session. Its rate limit without a key is short, so a limited search is tried once more. */
    private fun exa(query: String, n: Int, key: String): List<SearchResult> {
        val arguments = JsonObject(mapOf("query" to JsonPrimitive(query), "objective" to JsonPrimitive("Find the pages that best answer: $query".take(4000)), "numResults" to JsonPrimitive(n)))
        val params = JsonObject(mapOf("name" to JsonPrimitive("web_search_exa"), "arguments" to arguments))
        val body = JsonObject(mapOf("jsonrpc" to JsonPrimitive("2.0"), "id" to JsonPrimitive(1), "method" to JsonPrimitive("tools/call"), "params" to params)).toString()
        fun once() = parseExa(send(HttpRequest.newBuilder(URI("https://mcp.exa.ai/mcp")).timeout(Duration.ofSeconds(WebPolicy.TIMEOUT_SECONDS))
            .header("Content-Type", "application/json").header("Accept", "application/json, text/event-stream").apply { if (key.isNotEmpty()) header("x-api-key", key) }
            .POST(HttpRequest.BodyPublishers.ofString(body)).build(), "Exa"), n)
        return try { once() } catch (e: SearchLimited) { Thread.sleep(EXA_RETRY_MS); once() }
    }

    /** Exa's answer: a JSON-RPC message (bare, or in the `data:` line of an event) whose text holds `Title:`, `URL:` … `Highlights:` blocks. Its rate limit comes as HTTP 200 with `ai.exa/rateLimited`. */
    internal fun parseExa(answer: String, limit: Int): List<SearchResult> {
        val json = answer.lineSequence().filter { it.startsWith("data:") }.map { it.removePrefix("data:").trim() }.lastOrNull { "\"result\"" in it || "\"error\"" in it } ?: answer
        val message = runCatching { Json.parseToJsonElement(json) as? JsonObject }.getOrNull()
        val result = message?.get("result") as? JsonObject ?: throw IllegalArgumentException("Exa did not answer with search results" + said(json) + ".")
        if (((result["_meta"] as? JsonObject)?.get("ai.exa/rateLimited") as? JsonPrimitive)?.contentOrNull == "true")
            throw SearchLimited("Exa is limiting searches without a key right now. A free account's key (dashboard.exa.ai, Settings → Tools → Exa API key) gives more.")
        val text = (result["content"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let { o -> text(o, "text") } }.joinToString("\n")
        if ((result["isError"] as? JsonPrimitive)?.contentOrNull == "true") throw IllegalArgumentException("Exa could not search: ${text.replace(Regex("\\s+"), " ").take(200)}")
        return text.split(Regex("(?m)^(?=Title: .*\\nURL: )")).mapNotNull { block ->
            val url = Regex("(?m)^URL: (\\S+)").find(block)?.groupValues?.get(1)?.takeIf { it.startsWith("http") } ?: return@mapNotNull null
            val title = clean(block.lineSequence().first().removePrefix("Title: ")).ifEmpty { url }
            val highlights = Regex("(?ms)^(?:Highlights|Text):(.*)").find(block)?.groupValues?.get(1).orEmpty().trim().removeSuffix("---")
            SearchResult(title, url, clean(highlights).take(500))
        }.take(limit)
    }

    /** What a refusal says in its own words (`: …`), from the usual JSON shapes, short and on one line; empty when it says nothing. */
    internal fun said(body: String): String {
        val o = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return ""
        val inner = o["error"] as? JsonObject
        val words = text(o, "error") ?: inner?.let { text(it, "detail") ?: text(it, "message") } ?: text(o, "message") ?: return ""
        return ": " + clean(words.replace(Regex("\\(ref: [^)]*\\)"), "")).trimEnd('.').take(200)
    }

    private fun get(url: String, name: String): String {
        val request = HttpRequest.newBuilder(URI(url)).timeout(Duration.ofSeconds(WebPolicy.TIMEOUT_SECONDS))
            .header("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 Arcana/1.0").GET().build()
        return send(request, name)
    }

    private fun send(request: HttpRequest, name: String): String {
        val response = try { client.send(request, HttpResponse.BodyHandlers.ofString()) } catch (e: Exception) {
            throw IllegalArgumentException("Could not reach $name: ${e.message ?: e.javaClass.simpleName}")
        }
        val code = response.statusCode()
        val why = if (code in 200..299) "" else said(response.body().take(4000))
        // DuckDuckGo has no key: its 403 is a block like the others
        if (code == 403 && name == "DuckDuckGo") throw SearchLimited("DuckDuckGo is blocking requests from this connection right now (HTTP 403).")
        if (code == 401 || code == 403) throw IllegalArgumentException("$name refused the API key (HTTP $code)$why. Check it in Settings → Tools.")
        if (code == 402) throw SearchLimited("$name wants credits or a plan for web search (HTTP 402)$why. Waiting does not help: add them, or choose another search backend in Settings → Tools.")
        if (code == 429 || code == 202) throw SearchLimited("$name is limiting requests right now (HTTP $code)$why. Try again later or choose another search backend in Settings → Tools.")
        if (code !in 200..299) throw IllegalArgumentException("$name answered HTTP $code$why.")
        return response.body().take(WebPolicy.MAX_BYTES)
    }

    /** The results on a DuckDuckGo HTML result page; ads are skipped. */
    internal fun parseDuckDuckGo(html: String, limit: Int): List<SearchResult> {
        val anchors = Regex("""<a\b[^>]*class="[^"]*result__a[^"]*"[^>]*>(.*?)</a>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)).findAll(html).toList()
        val snippets = Regex("""<a\b[^>]*class="[^"]*result__snippet[^"]*"[^>]*>(.*?)</a>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)).findAll(html).map { clean(it.groupValues[1]) }.toList()
        val results = ArrayList<SearchResult>()
        anchors.forEachIndexed { i, m ->
            val href = Regex("""href="([^"]*)"""").find(m.value)?.groupValues?.get(1) ?: return@forEachIndexed
            val url = realAddress(decode(href)) ?: return@forEachIndexed
            results += SearchResult(clean(m.groupValues[1]), url, snippets.getOrElse(i) { "" })
        }
        if (results.isEmpty() && Regex("anomaly|challenge|captcha|unusual traffic", RegexOption.IGNORE_CASE).containsMatchIn(html)) {
            throw SearchLimited("DuckDuckGo asked for a human check instead of answering. Try again later, or choose Exa in Settings → Tools.")
        }
        return results.take(limit)
    }

    /** The results of Ollama's hosted `web_search`: `{"results":[{"title","url","content"}]}`. */
    internal fun parseOllama(json: String, limit: Int): List<SearchResult> {
        val items = (runCatching { Json.parseToJsonElement(json) as? JsonObject }.getOrNull()?.get("results") as? JsonArray) ?: throw IllegalArgumentException("Ollama did not answer with search results.")
        return items.mapNotNull { it as? JsonObject }.mapNotNull { o ->
            val url = text(o, "url") ?: return@mapNotNull null
            SearchResult(clean(text(o, "title").orEmpty()).ifEmpty { url }, url, clean(text(o, "content").orEmpty()).take(500))
        }.take(limit)
    }

    /** `1. Title`, the address and a snippet for each result. */
    fun format(query: String, backend: String, results: List<SearchResult>): String {
        if (results.isEmpty()) return "No results for \"$query\" (via ${backend.ifBlank { "duckduckgo" }}). Try other words."
        return "Search results for \"$query\" (via ${backend.ifBlank { "duckduckgo" }}). Open one with fetch_url:\n\n" + results.withIndex().joinToString("\n\n") { (i, r) ->
            "${i + 1}. ${r.title}\n   ${r.url}" + if (r.snippet.isBlank()) "" else "\n   ${r.snippet.take(300)}"
        }
    }

    private val VIA = Regex("""^(?:Search results|No results) for ".*" \(via ([a-z]+)\)""")
    private val INSTEAD = Regex("""(?m)^\(The chosen search backend, ([^,\n]+), did not answer""")

    /** What the chat says about a [format]ted answer: who gave it, and how much (`Exa`, `5 results`; a stand-in says whose place it took). Null when [result] is not one. Chats saved before Brave and SearXNG were removed still name them. */
    fun summary(result: String): Pair<String, String>? {
        val id = VIA.find(result.lineSequence().firstOrNull().orEmpty())?.groupValues?.get(1) ?: return null
        val name = when (id) { "brave" -> "Brave"; "searxng" -> "SearXNG"; else -> label(id) }
        val n = Regex("""(?m)^\d+\. .*\n {3}http""").findAll(result).count()
        val instead = INSTEAD.findAll(result).lastOrNull()?.groupValues?.get(1)
        return name to (if (n == 0) "no results" else if (n == 1) "1 result" else "$n results") + (if (instead == null) "" else " · $instead did not answer")
    }

    private fun text(o: JsonObject, key: String) = (o[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    private fun clean(html: String) = decodeEntities(html.replace(Regex("<[^>]+>"), "")).replace(Regex("\\s+"), " ").trim()
    private fun decode(s: String) = decodeEntities(s)

    /** DuckDuckGo wraps results in a redirect (`//duckduckgo.com/l/?uddg=<address>&rut=…`); this is the address behind it, null for ads. */
    private fun realAddress(href: String): String? {
        val target = Regex("""[?&]uddg=([^&]+)""").find(href)?.groupValues?.get(1)?.let { URLDecoder.decode(it, Charsets.UTF_8) } ?: href
        val full = if (target.startsWith("//")) "https:$target" else target
        if (!full.startsWith("http")) return null
        if (full.contains("duckduckgo.com/y.js")) return null
        return full
    }
}
