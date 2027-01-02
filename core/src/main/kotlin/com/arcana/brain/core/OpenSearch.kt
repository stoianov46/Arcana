package com.arcana.brain.core

import java.io.ByteArrayInputStream
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The open sources: the official search APIs of five sites that need no key (Wikipedia, Stack Overflow, Hacker News, arXiv, Crossref), asked together and put in
 * one list. Not the whole web: it is what `web_search` still has when every general backend refuses ([WebSearch.order] tries it last), and a backend of its own
 * ("open"). A source that refuses is left alone for a while; one that fails never fails the search.
 */
internal object OpenSearch {
    const val NAMES = "Wikipedia, Stack Overflow, Hacker News, arXiv, Crossref"
    private const val TIMEOUT_SECONDS = 10L
    private const val COOLDOWN_MS = 10 * 60_000L
    /** arXiv asks for at most one request every three seconds. */
    private const val ARXIV_GAP_MS = 3_000L

    /** [strict] = the site wants every word to match, so a search that finds nothing is tried once more with fewer words. */
    private class Source(val name: String, val strict: Boolean, val address: (words: List<String>, query: String) -> String, val parse: (String) -> List<SearchResult>)

    private fun enc(s: String) = URLEncoder.encode(s, Charsets.UTF_8)

    private val sources = listOf(
        Source("Wikipedia", true, { w, _ -> "https://en.wikipedia.org/w/api.php?action=query&list=search&format=json&srlimit=5&srsearch=${enc(w.joinToString(" "))}" }, ::parseWikipedia),
        Source("Stack Overflow", true, { w, _ -> "https://api.stackexchange.com/2.3/search/advanced?site=stackoverflow&order=desc&sort=relevance&pagesize=5&q=${enc(w.joinToString(" "))}" }, ::parseStackOverflow),
        Source("Hacker News", true, { w, _ -> "https://hn.algolia.com/api/v1/search?tags=story&hitsPerPage=5&query=${enc(w.joinToString(" "))}" }, ::parseHackerNews),
        Source("arXiv", false, { w, _ -> "https://export.arxiv.org/api/query?max_results=5&sortBy=relevance&search_query=${enc(w.joinToString(" AND ") { "all:$it" })}" }, ::parseArxiv),
        Source("Crossref", false, { _, q -> "https://api.crossref.org/works?rows=5&select=title,URL,abstract&query=${enc(q.take(300))}" }, ::parseCrossref),
    )

    private val blockedUntil = ConcurrentHashMap<String, Long>()
    @Volatile private var arxivAt = 0L
    private val client: HttpClient by lazy { HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(TIMEOUT_SECONDS)).build() }
    private val pool by lazy { Executors.newCachedThreadPool { r -> Thread(r, "open-search").apply { isDaemon = true } } }

    /** How a page is read; a test puts its own here, so nothing reaches the network. */
    @Volatile internal var read: (String) -> String = ::download

    internal fun reset() { blockedUntil.clear(); arxivAt = 0L; read = ::download }

    /** What the sources found for [query], the results with most of its words first. Throws [SearchLimited] when no source answered at all. */
    fun search(query: String, limit: Int): List<SearchResult> {
        val words = keywords(query)
        val now = System.currentTimeMillis()
        val asked = sources.filter { s -> now >= (blockedUntil[s.name] ?: 0L) && (s.name != "arXiv" || now - arxivAt >= ARXIV_GAP_MS) }
        if (asked.any { it.name == "arXiv" }) arxivAt = now
        val answers = pool.invokeAll(asked.map { s -> Callable { runCatching { ask(s, words, query) }.getOrNull() } }, 2 * TIMEOUT_SECONDS + 2, TimeUnit.SECONDS)
            .map { f -> runCatching { f.get() }.getOrNull() }
        if (answers.all { it == null }) throw SearchLimited("The open sources ($NAMES) did not answer.")
        return merge(answers.map { it.orEmpty() }, words, limit)
    }

    private fun ask(source: Source, words: List<String>, query: String): List<SearchResult> {
        fun once(w: List<String>) = source.parse(read(source.address(w, query))).map { it.copy(title = "${it.title} · ${source.name}") }
        return try {
            once(words).ifEmpty { if (source.strict && words.size > 3) once(words.take(3)) else emptyList() }
        } catch (e: SearchLimited) {
            blockedUntil[source.name] = System.currentTimeMillis() + COOLDOWN_MS
            throw e
        }
    }

    /** One list of the sources' [answers]: a result must hold at least two of the [words] (one when there is only one); most words first, then a turn for each source. */
    internal fun merge(answers: List<List<SearchResult>>, words: List<String>, limit: Int): List<SearchResult> {
        val turns = (0 until (answers.maxOfOrNull { it.size } ?: 0)).flatMap { i -> answers.mapNotNull { it.getOrNull(i) } }
        fun hits(r: SearchResult) = "${r.title} ${r.snippet}".lowercase().let { text -> words.count { it.lowercase() in text } }
        return turns.distinctBy { it.url }.map { it to hits(it) }.filter { it.second >= minOf(2, words.size) }.sortedByDescending { it.second }.map { it.first }.take(limit)
    }

    private val STOP = setOf("a", "an", "and", "are", "as", "at", "be", "best", "by", "can", "do", "does", "for", "from", "how", "in", "into", "is", "it", "latest", "of", "on", "or", "that", "the", "their", "this", "to", "used", "using", "vs", "what", "when", "where", "which", "who", "why", "with")

    /** The words worth searching for: at most five, without filler words and years (these sites look for every word, so one too many finds nothing). */
    internal fun keywords(query: String): List<String> {
        val all = query.split(Regex("[^\\p{L}\\p{N}+#.-]+")).map { it.trim('.', '-') }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
        return all.filter { it.lowercase() !in STOP && !Regex("(19|20)\\d\\d").matches(it) }.ifEmpty { all }.take(5)
    }

    private fun download(url: String): String {
        val request = HttpRequest.newBuilder(URI(url)).timeout(Duration.ofSeconds(TIMEOUT_SECONDS)).header("User-Agent", "Arcana/1.0").header("Accept-Encoding", "gzip").GET().build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofInputStream())
        response.body().use { body ->
            val code = response.statusCode()
            if (code == 403 || code == 429 || code == 503) throw SearchLimited("HTTP $code")
            require(code in 200..299) { "HTTP $code" }
            val bytes = body.readNBytes(WebPolicy.MAX_BYTES)
            // Stack Exchange answers gzip whatever was asked for
            val zipped = bytes.size > 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()
            return String(if (zipped) GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readNBytes(WebPolicy.MAX_BYTES) } else bytes, Charsets.UTF_8)
        }
    }

    private fun obj(json: String) = Json.parseToJsonElement(json) as JsonObject
    private fun JsonObject.list(key: String) = (this[key] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    private fun clean(html: String) = decodeEntities(html.replace(Regex("<[^>]+>"), "")).replace(Regex("\\s+"), " ").trim()

    internal fun parseWikipedia(json: String): List<SearchResult> = (obj(json)["query"] as? JsonObject)?.list("search").orEmpty().mapNotNull { o ->
        val title = o.text("title") ?: return@mapNotNull null
        SearchResult(title, "https://en.wikipedia.org/wiki/" + enc(title.replace(' ', '_')), clean(o.text("snippet").orEmpty()))
    }

    internal fun parseStackOverflow(json: String): List<SearchResult> = obj(json).list("items").mapNotNull { o ->
        val tags = (o["tags"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        SearchResult(clean(o.text("title") ?: return@mapNotNull null), o.text("link") ?: return@mapNotNull null, "${o.text("answer_count") ?: "0"} answers, tags: ${tags.joinToString(", ")}")
    }

    internal fun parseHackerNews(json: String): List<SearchResult> = obj(json).list("hits").mapNotNull { o ->
        val talk = "https://news.ycombinator.com/item?id=${o.text("objectID") ?: return@mapNotNull null}"
        SearchResult(clean(o.text("title") ?: return@mapNotNull null), o.text("url") ?: talk, "${o.text("created_at").orEmpty().take(10)}, ${o.text("points") ?: "0"} points, discussion: $talk")
    }

    internal fun parseArxiv(xml: String): List<SearchResult> = Regex("<entry>(.*?)</entry>", RegexOption.DOT_MATCHES_ALL).findAll(xml).mapNotNull { m ->
        fun tag(name: String) = Regex("<$name>(.*?)</$name>", RegexOption.DOT_MATCHES_ALL).find(m.groupValues[1])?.groupValues?.get(1)?.let(::clean)
        SearchResult(tag("title") ?: return@mapNotNull null, (tag("id") ?: return@mapNotNull null).replace("http://", "https://"), tag("summary").orEmpty())
    }.toList()

    internal fun parseCrossref(json: String): List<SearchResult> = (obj(json)["message"] as? JsonObject)?.list("items").orEmpty().mapNotNull { o ->
        val title = ((o["title"] as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
        SearchResult(clean(title), o.text("URL") ?: return@mapNotNull null, clean(o.text("abstract").orEmpty()))
    }
}
