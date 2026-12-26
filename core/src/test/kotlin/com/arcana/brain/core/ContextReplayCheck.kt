package com.arcana.brain.core

import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The replay of proposal 0026 (phase 0, step 2 of 0028): what one clearing pass at a threshold **would have done** on saved chats. No model is called and nothing is written
 * to a chat. The clearing rule lives here, in the tests, on purpose: the app cannot call it. It becomes app code only in step 4, which is blocked (see 0028).
 *
 * `ARCANA_REPLAY=<chats folder> ARCANA_CHECK_OUT=<file> ./gradlew :core:test --tests '*ContextReplayCheck*' --rerun` (`ARCANA_WINDOW` = tokens, 131072 when not set).
 * Sizes of requests are Ollama's own counts; sizes of single messages are estimates.
 */
class ContextReplayCheck {
    private data class Rule(val window: Int = 131_072, val gate: Double = 0.60, val protect: Double = 0.10, val minimum: Double = 0.10)

    private class Pass(val request: Int, val results: Int, val freed: Int, val readAgain: Int)

    private class Replay(val requests: Int, val peak: Int, val peakAfter: Int, val overSummary: Int, val overSummaryAfter: Int, val passes: List<Pass>)

    private fun calls(messages: List<ChatMessage>): Map<ChatMessage, ToolCall> {
        val out = IdentityHashMap<ChatMessage, ToolCall>()
        messages.forEachIndexed { i, m ->
            m.toolCalls.forEachIndexed { k, call -> messages.getOrNull(i + 1 + k)?.takeIf { it.role == "tool" }?.let { out[it] = call } }
        }
        return out
    }

    private fun path(call: ToolCall?) = call?.arguments?.get("path")?.toString().orEmpty()

    /** What the message costs once cleared: a result becomes a one-line stub, the big text of a write is replaced. */
    private fun cleared(m: ChatMessage): ChatMessage =
        if (m.role == "tool") m.copy(content = "(${m.toolName}: ${m.content.length} characters, cleared; call it again if you need it)")
        else m.copy(toolCalls = m.toolCalls.map { c -> WriteStubs.stubbed(c)?.let { ToolCall(c.function.copy(arguments = it)) } ?: c })

    private fun gain(m: ChatMessage) = (Compaction.messageTokens(m) - Compaction.messageTokens(cleared(m))).coerceAtLeast(0)

    /** The messages one pass would clear in this request (empty when it would free too little). */
    private fun pick(request: List<ChatMessage>, done: Set<ChatMessage>, rule: Rule): List<ChatMessage> {
        val calls = calls(request)
        val editedAt = HashMap<String, Int>()
        request.forEachIndexed { i, m -> m.toolCalls.filter { it.name == "edit_file" || it.name == "write_file" }.forEach { editedAt[path(it)] = i } }
        var protectedLeft = (rule.window * rule.protect).toInt()
        val picked = ArrayList<ChatMessage>()
        for (i in request.indices.reversed()) {
            val m = request[i]
            val result = m.role == "tool" && m.content.length >= ReadStubs.MIN_CHARS && m.toolName != "use_skill" && m.toolName != "ask_user"
            val write = m.toolCalls.any { WriteStubs.stubbed(it) != null }
            if (!result && !write) continue
            // a read of a file that was edited afterwards is out of date, however new it is
            val stale = result && (m.toolName == "read_file" || m.toolName == "cat") && (editedAt[path(calls[m])] ?: -1) > i
            val size = Compaction.messageTokens(m)
            val keep = !stale && protectedLeft > 0
            if (!stale) protectedLeft -= size
            if (!keep && m !in done) picked += m
        }
        return if (picked.sumOf(::gain) >= rule.window * rule.minimum) picked else emptyList()
    }

    /** Every request of a chat again, in order. A cleared message stays cleared. */
    private fun replay(messages: List<ChatMessage>, rule: Rule): Replay {
        val all = messages.filter { !it.displayOnly }
        val done: MutableSet<ChatMessage> = Collections.newSetFromMap(IdentityHashMap())
        val passes = ArrayList<Pass>()
        var requests = 0; var peak = 0; var peakAfter = 0; var over = 0; var overAfter = 0
        all.forEachIndexed { at, reply ->
            val size = reply.stats?.promptTokens?.takeIf { reply.role == "assistant" && it > 0 } ?: return@forEachIndexed
            val request = Compaction.forModel(all.subList(0, at))
            requests++
            fun now() = (size - request.filter { it in done }.sumOf(::gain)).coerceAtLeast(0)
            if (now() >= rule.window * rule.gate) {
                val picked = pick(request, done, rule)
                if (picked.isNotEmpty()) {
                    done.addAll(picked)
                    val first = request.indexOfFirst { m -> picked.any { it === m } }
                    val readAgain = request.drop(first).sumOf { Compaction.messageTokens(if (it in done) cleared(it) else it) }
                    passes += Pass(requests, picked.size, picked.sumOf(::gain), minOf(readAgain, now()))
                }
            }
            peak = maxOf(peak, size); peakAfter = maxOf(peakAfter, now())
            if (size >= rule.window * 0.80) over++
            if (now() >= rule.window * 0.80) overAfter++
        }
        return Replay(requests, peak, peakAfter, over, overAfter, passes)
    }

    private class Life(val requests: Int, val summaries: Int, val passes: Int, val reRead: Long)

    /**
     * A chat lived again in [rule]'s window, whatever window it really ran in: it grows by its own messages, is summarized at 80% (the newest 10% stays), and with [clearing]
     * gets the passes too. [Life.reRead] = tokens read a second time because of summaries (the summarizer reads everything, then the new start is read) and of passes.
     */
    private fun live(messages: List<ChatMessage>, rule: Rule, clearing: Boolean): Life {
        val all = messages.filter { !it.displayOnly && !Compaction.isSummary(it) }
        // what every request carries besides the messages (system prompt, tool definitions), from the first request's own count
        val first = all.indexOfFirst { it.role == "assistant" && (it.stats?.promptTokens ?: 0) > 0 }
        if (first < 0) return Life(0, 0, 0, 0)
        val overhead = (all[first].stats!!.promptTokens - all.subList(0, first).sumOf { Compaction.messageTokens(it) }).coerceAtLeast(0)
        val done: MutableSet<ChatMessage> = Collections.newSetFromMap(IdentityHashMap())
        val context = ArrayList<ChatMessage>()
        var summary = 0; var summaries = 0; var passes = 0; var requests = 0; var reRead = 0L
        fun cost(m: ChatMessage) = Compaction.messageTokens(if (m in done) cleared(m) else m)
        fun size() = overhead + summary + context.sumOf(::cost)
        for (m in all) {
            if (m.role == "assistant" && m.stats != null) {
                requests++
                if (clearing && size() >= rule.window * rule.gate) {
                    val picked = pick(context, done, rule)
                    if (picked.isNotEmpty()) {
                        done.addAll(picked); passes++
                        reRead += context.dropWhile { c -> picked.none { it === c } }.sumOf(::cost)
                    }
                }
                if (size() >= rule.window * 0.80) {
                    val before = size()
                    var kept = 0
                    var from = context.size
                    while (from > 0 && kept + cost(context[from - 1]) <= rule.window * 0.10) kept += cost(context[--from])
                    context.subList(0, from).clear()
                    summary = SUMMARY
                    summaries++
                    reRead += before + size()
                }
            }
            context += m
        }
        return Life(requests, summaries, passes, reRead)
    }

    private fun lives(chats: List<StoredChat>, window: Int): String = buildString {
        appendLine()
        appendLine("Lived again in this window, with summaries (without → with clearing):")
        val runs = chats.map { Triple(it, live(it.messages, Rule(window), false), live(it.messages, Rule(window), true)) }
        for ((name, group) in listOf("long (100+ requests)" to runs.filter { it.second.requests >= 100 }, "short" to runs.filter { it.second.requests < 100 }))
            appendLine("  $name: ${group.size} chats · summaries ${group.sumOf { it.second.summaries }} → ${group.sumOf { it.third.summaries }} · passes ${group.sumOf { it.third.passes }} · tokens read again ${group.sumOf { it.second.reRead }} → ${group.sumOf { it.third.reRead }}")
        runs.sortedByDescending { it.second.requests }.take(5).forEach { (chat, a, b) ->
            appendLine("  ${chat.id} · ${a.requests} requests · summaries ${a.summaries} → ${b.summaries} · passes ${b.passes} · read again ${a.reRead} → ${b.reRead}")
        }
    }

    private fun percent(n: Int, window: Int) = "${n * 100L / window}%"

    private fun report(chats: List<StoredChat>, window: Int): String = buildString {
        appendLine("${chats.size} saved chats · window $window tokens · reading speed for minutes: $SPEED tokens/s")
        appendLine()
        appendLine("gate keep  min | chats cleared/over gate | passes | freed      | read again | ≈ minutes | requests over 80%: now → with clearing")
        for (gate in listOf(0.60, 0.70)) for (protect in listOf(0.05, 0.10, 0.20)) {
            val rule = Rule(window, gate, protect)
            val runs = chats.map { it to replay(it.messages, rule) }
            val passes = runs.flatMap { it.second.passes }
            val again = passes.sumOf { it.readAgain }
            appendLine("%3d%% %3d%% %3d%% | %6d / %-14d | %6d | %9d  | %9d  | %8d  | %d → %d".format(
                (gate * 100).toInt(), (protect * 100).toInt(), (rule.minimum * 100).toInt(),
                runs.count { it.second.passes.isNotEmpty() }, runs.count { it.second.peak >= window * gate }, passes.size, passes.sumOf { it.freed }, again, again / SPEED / 60,
                runs.sumOf { it.second.overSummary }, runs.sumOf { it.second.overSummaryAfter }))
        }
        appendLine()
        appendLine("Chats over the gate with the proposed rule (60%, keep 10%, min 10%):")
        chats.map { it to replay(it.messages, Rule(window)) }.filter { it.second.peak >= window * 0.60 }.sortedByDescending { it.second.peak }.forEach { (chat, r) ->
            appendLine("  ${chat.id} · ${r.requests} requests · peak ${percent(r.peak, window)} → ${percent(r.peakAfter, window)} · over 80%: ${r.overSummary} → ${r.overSummaryAfter} · " +
                (r.passes.joinToString { "request ${it.request}: ${it.results} cleared, ${it.freed} freed, ${it.readAgain} read again" }.ifEmpty { "no pass (too little to free)" }))
        }
    }

    @Test
    fun savedChats() {
        val folder = System.getenv("ARCANA_REPLAY") ?: return
        val chats = ChatStore(Path.of(folder)).list()
        assertTrue(chats.isNotEmpty(), "no saved chats in $folder")
        val window = System.getenv("ARCANA_WINDOW")?.toIntOrNull() ?: 131_072
        Files.writeString(Path.of(System.getenv("ARCANA_CHECK_OUT")), report(chats, window) + lives(chats, window))
    }

    /** A chat of page reads, each request as big as its messages. */
    private fun fixture(reads: Int, name: String = "fetch_url", chars: Int = 8_000): List<ChatMessage> {
        val out = ArrayList<ChatMessage>()
        out += ChatMessage.user("read them")
        repeat(reads) { n ->
            val call = ToolCall(ToolFunction(name, kotlinx.serialization.json.JsonObject(emptyMap())))
            out += ChatMessage.assistantCalls("", listOf(call), ReplyStats(out.sumOf { Compaction.messageTokens(it) }, 10, 1))
            out += ChatMessage.toolResult(name, "$n".padEnd(chars, 'x'))
        }
        out += ChatMessage.assistant("done", ReplyStats(out.sumOf { Compaction.messageTokens(it) }, 10, 1))
        return out
    }

    @Test
    fun oneRuleOnAFixtureChat() {
        val rule = Rule(window = 20_000)
        assertTrue(replay(fixture(3), rule).passes.isEmpty(), "under the gate nothing happens")
        val r = replay(fixture(10), rule)
        assertTrue(r.passes.isNotEmpty())
        assertTrue(r.peakAfter < r.peak)
        assertTrue(r.passes.all { it.freed >= 2_000 && it.readAgain > 0 })
        val without = live(fixture(30), rule, false); val with = live(fixture(30), rule, true)
        assertTrue(without.summaries > 0 && with.summaries < without.summaries, "clearing puts the summary off")
        assertEquals(0, replay(fixture(10, "use_skill"), rule).passes.size, "a loaded skill's instructions are never cleared")
    }

    private companion object {
        /** Tokens a second Ollama read a first request at, median on the saved chats (proposal 0026). */
        const val SPEED = 460

        /** The size taken for a summary. */
        const val SUMMARY = 3_000
    }
}
