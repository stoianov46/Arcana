package com.arcana.brain.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/**
 * Why Ollama read a request slowly or not (proposal 0026, step 1 of 0028). It keeps what a request looked like **as sent** and compares the next one with it: Ollama reuses what it
 * has read from the start of a prompt up to the first difference, and nothing after it. One instance per chat session; nothing here changes a request.
 */
class RequestCache {
    private class Sent(val role: String, val whole: Int, val withoutThoughts: Int, val summary: Boolean)
    private class Request(val chat: String, val model: String, val tools: Int, val think: String, val context: Int, val messages: List<Sent>, val tokens: Int, val at: Long, val millis: Long)

    private var previous: Request? = null

    /**
     * What to say about the request that just ended with [stats]: `cache used`, `cache lost: <why>`, or `first request, nothing to reuse`. [messages] and [tools] are what was
     * handed to the client; [keepAlive] is the setting (blank = Ollama's five minutes), [think] and [context] the reasoning level and context size asked for.
     */
    fun observe(chat: String, model: String, keepAlive: String, messages: List<ChatMessage>, tools: JsonArray?, stats: ReplyStats, think: String = "", context: Int = 0, keepThinking: Boolean = false): String {
        val sent = messages.filter { !it.displayOnly }
        val wire = OllamaProtocol.wireMessages(sent, keepThinking)
        val now = Request(
            chat, model, tools?.toString().hashCode(), think, context,
            wire.mapIndexed { i, w -> Sent(sent[i].role, w.hashCode(), JsonObject(w - "thinking").hashCode(), Compaction.isSummary(sent[i])) },
            stats.promptTokens, if (stats.at > 0) stats.at else System.currentTimeMillis(), stats.totalMillis,
        )
        val before = previous
        previous = now
        if (before == null) return FIRST
        // the time the new text alone explains; a smaller or equal prompt has none
        val added = (now.tokens - before.tokens).coerceAtLeast(0)
        // Ollama's own count says it outright; without it (an older version) the time does
        val reused = if (stats.cachedTokens >= 0) minOf(before.tokens, now.tokens) - stats.cachedTokens <= MISSED_TOKENS
            else stats.promptMillis <= maxOf(QUICK_MILLIS, added * 1000L / SLOW_READ)
        if (stats.loadMillis < LOADED_MILLIS && reused) return USED
        // the gap is from the end of the earlier request to the start of this one
        // what else this app sent since the earlier request began
        val others = OllamaLog.since(before.at - before.millis).filter { it.purpose != chatPurpose(chat) && it.at <= now.at }
        return LOST + why(before, now, stats, now.at - before.at - stats.totalMillis, keepAliveMillis(keepAlive), others)
    }

    private fun why(before: Request, now: Request, stats: ReplyStats, idle: Long, keepAlive: Long, others: List<OllamaLog.Entry>): String {
        val minutes = "${idle / 60_000} min"
        val differs = before.messages.indices.firstOrNull { it >= now.messages.size || before.messages[it].whole != now.messages[it].whole }
        val ran = others.map { describe(it, now.model) }.distinct().joinToString(", ")
        return when {
            before.model != now.model -> "another model ran before"
            stats.loadMillis >= LOADED_MILLIS -> "the model was loaded again" + when {
                before.context != now.context -> " (the context size changed)"
                idle > keepAlive -> " after $minutes idle"
                others.any { it.model != now.model } -> " (before that ran: $ran)"
                else -> ""
            }
            before.chat != now.chat -> "another chat was sent before"
            before.context != now.context -> "the context size changed"
            before.think != now.think -> "the reasoning level changed (${before.think.ifEmpty { "default" }} → ${now.think.ifEmpty { "default" }})"
            before.tools != now.tools -> "the tool list changed"
            now.messages.any { it.summary } && before.messages.none { it.summary } -> "the chat was compacted"
            differs != null && differs >= now.messages.size -> "messages were removed"
            differs != null && before.messages[differs].role == "system" -> "the system prompt changed"
            differs != null && before.messages[differs].withoutThoughts == now.messages[differs].withoutThoughts -> "earlier thoughts were removed (from message ${differs + 1})"
            differs != null -> "message ${differs + 1} of ${now.messages.size} changed"
            now.tokens < before.tokens -> "the prompt got smaller"
            idle > keepAlive -> "idle for $minutes"
            ran.isNotEmpty() -> "another request took the cache: $ran"
            else -> "from outside this app: nothing here changed or ran in between (another program used Ollama, or Ollama dropped the cache itself)"
        }
    }

    companion object {
        const val USED = "cache used"
        const val LOST = "cache lost: "
        const val FIRST = "first request, nothing to reuse"

        /** How a chat's own requests are marked in [OllamaLog]. */
        fun chatPurpose(chat: String): String = "chat:$chat"

        private fun describe(entry: OllamaLog.Entry, model: String): String =
            (if (entry.purpose.startsWith("chat:")) "another chat" else entry.purpose) + if (entry.model == model) "" else " on ${entry.model}"

        /** Reading this fast or faster (tokens a second) explains the time by the new text alone. */
        private const val SLOW_READ = 100

        /** This many tokens of the earlier prompt read again still counts as used (the end of a prompt is written anew). */
        private const val MISSED_TOKENS = 1_000

        /** A read this short costs nothing worth explaining. */
        private const val QUICK_MILLIS = 3_000L

        /** Ollama reports a few milliseconds of load time for a model already in memory; this much means it was loaded. */
        private const val LOADED_MILLIS = 2_000L

        /** `30m`, `1h`, `90s`, a number of seconds, `-1` (for ever); blank or unreadable = Ollama's default of five minutes. */
        internal fun keepAliveMillis(value: String): Long {
            val v = value.trim()
            val number = v.trimEnd('s', 'm', 'h').toLongOrNull() ?: return 300_000
            if (number < 0) return Long.MAX_VALUE
            return number * when (v.lastOrNull()) { 'h' -> 3_600_000L; 'm' -> 60_000L; else -> 1_000L }
        }
    }
}
