package com.arcana.brain.core

import kotlin.test.Test
import kotlin.test.assertEquals

class RequestCacheTest {
    private val base = listOf(ChatMessage.system("be brief"), ChatMessage.user("hello"))
    private val more = base + ChatMessage.assistant("hi") + ChatMessage.user("again")

    private fun stats(tokens: Int, readMillis: Long, load: Long = 50, at: Long = 1_000_000) = ReplyStats(tokens, 10, readMillis, promptMillis = readMillis, loadMillis = load, at = at)

    /** The verdict for a second request after [base] was sent with 50k tokens. */
    private fun second(messages: List<ChatMessage>, stats: ReplyStats, first: List<ChatMessage> = base, chat: String = "a", model: String = "m"): String {
        val cache = RequestCache()
        assertEquals(RequestCache.FIRST, cache.observe("a", "m", "", first, null, this.stats(50_000, 100_000)))
        return cache.observe(chat, model, "", messages, null, stats)
    }

    private val soon = 1_200_000L

    @Test
    fun aQuickReadOfALongerPromptUsedTheCache() {
        assertEquals("cache used", second(more, stats(52_000, 4_000, at = soon)))
        assertEquals("cache used", second(more, stats(70_000, 150_000, at = soon)), "much new text explains a long read")
    }

    @Test
    fun aSlowReadNamesWhatChanged() {
        val slow = stats(52_000, 120_000, at = soon)
        assertEquals("cache lost: the model was loaded again", second(more, stats(52_000, 120_000, load = 9_000, at = soon)))
        assertEquals("cache lost: the model was loaded again after 18 min idle", second(more, stats(52_000, 120_000, load = 9_000, at = 2_200_000)))
        assertEquals("cache lost: the system prompt changed", second(listOf(ChatMessage.system("be long")) + more.drop(1), slow))
        assertEquals("cache lost: message 2 of 4 changed", second(listOf(more[0], ChatMessage.user("hallo")) + more.drop(2), slow))
        assertEquals("cache lost: another chat was sent before", second(more, slow, chat = "b"))
        assertEquals("cache lost: another model ran before", second(more, slow, model = "n"))
        assertEquals("cache lost: messages were removed", second(base.take(1), stats(40_000, 90_000, at = soon)))
        assertEquals("cache lost: from outside this app: nothing here changed or ran in between (another program used Ollama, or Ollama dropped the cache itself)", second(more, slow))
    }

    @Test
    fun thoughtsDroppedAtANewQuestionAreNamed() {
        val call = ToolCall(ToolFunction("read_file", kotlinx.serialization.json.JsonObject(emptyMap())))
        val round = ChatMessage.assistantCalls("", listOf(call), null, "let me look")
        val first = base + round + ChatMessage.user("tool said").copy(role = "tool")
        assertEquals("cache lost: earlier thoughts were removed (from message 3)", second(first + ChatMessage.assistant("done") + ChatMessage.user("next"), stats(52_000, 120_000, at = soon), first = first))
    }

    @Test
    fun whatRanInBetweenIsNamed() {
        // a time far from the other tests, so only these entries fall between the two requests
        val cache = RequestCache()
        val start = 9_000_000_000_000L
        cache.observe("a", "m", "", base, null, stats(50_000, 100_000, at = start))
        OllamaLog.record("m", RequestCache.chatPurpose("a"), start + 10)
        OllamaLog.record("m", RequestCache.chatPurpose("b"), start + 20)
        OllamaLog.record("judge", "a helper model", start + 30)
        assertEquals("cache lost: another request took the cache: another chat, a helper model on judge", cache.observe("a", "m", "", more, null, stats(52_000, 120_000, at = start + 200_000)))
        assertEquals("cache lost: the reasoning level changed (default → high)", cache.observe("a", "m", "", more, null, stats(52_000, 120_000, at = start + 400_000), think = "high"))
    }

    @Test
    fun ollamasOwnCountDecidesWhenItIsSent() {
        fun counted(cached: Int) = stats(52_000, 120_000, at = soon).copy(cachedTokens = cached)
        assertEquals("cache used", second(more, counted(49_500)), "a slow read of a cached prompt is not a lost cache")
        assertEquals("cache lost: message 2 of 4 changed", second(listOf(more[0], ChatMessage.user("hallo")) + more.drop(2), stats(52_000, 1_000, at = soon).copy(cachedTokens = 300)), "nor is a quick one a used cache")
    }

    @Test
    fun keptThoughtsGoBackWholeAndOtherwiseOnlyThoseOfThisQuestion() {
        val long = "t".repeat(OllamaProtocol.SENT_THINKING + 100)
        val call = ToolCall(ToolFunction("read_file", kotlinx.serialization.json.JsonObject(emptyMap())))
        val chat = base + ChatMessage.assistantCalls("", listOf(call), null, long) + ChatMessage.toolResult("read_file", "x") + ChatMessage.assistant("done", thinking = "so") + ChatMessage.user("next")
        fun thoughts(keep: Boolean) = OllamaProtocol.wireMessages(chat, keep).mapNotNull { (it["thinking"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.length }
        assertEquals(emptyList(), thoughts(false))
        assertEquals(listOf(long.length, 2), thoughts(true))
    }

    @Test
    fun keepAliveIsReadAsOllamaTakesIt() {
        assertEquals(300_000, RequestCache.keepAliveMillis(""))
        assertEquals(1_800_000, RequestCache.keepAliveMillis("30m"))
        assertEquals(3_600_000, RequestCache.keepAliveMillis("1h"))
        assertEquals(90_000, RequestCache.keepAliveMillis("90"))
        assertEquals(Long.MAX_VALUE, RequestCache.keepAliveMillis("-1"))
    }
}
