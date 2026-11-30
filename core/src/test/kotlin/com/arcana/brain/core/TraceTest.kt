package com.arcana.brain.core

import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TraceTest {
    private var now = 1_000L
    private val recorder = TraceRecorder { now }

    @Test
    fun aTurnIsATreeOfRoundsAndTheirTools() {
        recorder.begin("c1", 1, "  how does\n X work  ", "gemma")
        val planner = recorder.open(TraceKind.HELPER, "Planner", model = "qwen")
        now += 1_200; recorder.addTokens(planner, 900, 100); recorder.close(planner)
        val r1 = recorder.open(TraceKind.ROUND, "round 1", model = "gemma")
        now += 2_000; recorder.close(r1, tokensIn = 3_400, tokensOut = 120, detail = "2 calls")
        val tool = recorder.open(TraceKind.TOOL, "search_vault", "x")
        now += 150; recorder.close(tool)
        recorder.point(TraceKind.GUARD, "repeat answered from memory", TraceStatus.REPEAT)
        val fetch = recorder.open(TraceKind.TOOL, "fetch_url", "example.com")
        runBlocking { recorder.waiting("Fetch this web page?", also = fetch) { now += 5_000 } }
        now += 3_400; recorder.close(fetch)
        val r2 = recorder.open(TraceKind.ROUND, "round 2", model = "gemma")
        now += 1_000; recorder.close(r2, tokensIn = 3_600, tokensOut = 400)
        val t = recorder.finish(TraceStatus.OK)!!

        assertEquals("how does X work", t.prompt)
        assertEquals(12_750, t.millis)
        assertEquals(5_000, t.waitMillis)
        assertEquals(2, t.rounds)
        assertEquals(2, t.toolCalls)
        assertEquals(7_900, t.tokensIn)
        // the tools and the guard hang under the round that asked for them, the wait for the user under the call that asked
        val rows = TraceFormat.rows(t)
        assertEquals(listOf(0, 0, 1, 1, 1, 2, 0), rows.map { it.depth })
        assertTrue(rows[0].text.startsWith("Planner  qwen  1.2s  900→100"), rows[0].text)
        // the turn's own model is said once (in the header), not on every round; another model (the planner's) is named
        assertTrue(rows[1].text.startsWith("round 1  2.0s  3.4k→120"), rows[1].text)
        assertTrue(rows.any { it.text.startsWith("fetch_url  3.4s (+5.0s waiting for you)") }, rows.joinToString("\n") { it.text })
        assertTrue(rows.any { it.text.startsWith("repeat answered from memory") && it.kind == TraceKind.GUARD && it.status == TraceStatus.REPEAT })
        assertTrue(TraceFormat.header(t).startsWith("Turn 1 · 12.8s (5.0s waiting for you) · 7.9k in / 620 out · 2 rounds, 2 tool calls · ok"), TraceFormat.header(t))
        // each row knows its model, so the screen can show the planner's round apart from the turn's own
        assertEquals("qwen", rows[0].model)
        assertEquals("gemma", rows[1].model)
        assertEquals("⧗", TraceFormat.glyph(TraceKind.WAIT))
        assertEquals("#", TraceFormat.glyph(TraceKind.TOOL, plain = true))
        assertNull(recorder.snapshot())
    }

    @Test
    fun withoutATurnNothingIsRecorded() {
        assertEquals(0, recorder.open(TraceKind.TOOL, "x"))
        recorder.close(0)
        assertNull(recorder.finish(TraceStatus.OK))
    }

    @Test
    fun aCancelledTurnClosesWhatWasOpen() {
        recorder.begin("c1", 2, "q", "m")
        recorder.open(TraceKind.ROUND, "round 1")
        now += 500
        val live = recorder.snapshot()!!
        assertEquals(500, live.spans.single().millis)
        assertEquals(TraceStatus.RUNNING, live.spans.single().status)
        val t = recorder.finish(TraceStatus.CANCELLED)!!
        assertEquals(TraceStatus.CANCELLED, t.spans.single().status)
    }

    @Test
    fun theStoreKeepsTheTracesWithTheChatAndDeletesThemWithIt() {
        val dir = Files.createTempDirectory("traces")
        val chats = ChatStore(dir)
        val store = TraceStore(dir.resolve(TraceStore.FOLDER))
        repeat(TraceStore.KEEP + 3) { i -> store.save(TurnTrace("a", i + 1, start = i.toLong(), status = TraceStatus.OK)) }
        store.save(TurnTrace("b", 1, start = 10_000, status = TraceStatus.OK))
        val a = store.load("a")
        assertEquals(TraceStore.KEEP, a.size)
        assertEquals(4, a.first().turn)
        // the same turn again replaces it
        store.save(TurnTrace("b", 1, start = 10_000, status = TraceStatus.ERROR))
        assertEquals(listOf(TraceStatus.ERROR), store.load("b").map { it.status })
        assertEquals("b", store.recent(1).single().chat)
        // the chat list does not mistake the traces folder for a chat
        assertTrue(chats.list().isEmpty())
        chats.delete("a")
        assertTrue(store.load("a").isEmpty())
    }

    @Test
    fun markdownCarriesThePromptAndTheTree() {
        recorder.begin("c1", 3, "why", "gemma")
        val r = recorder.open(TraceKind.ROUND, "round 1")
        now += 100; recorder.close(r)
        recorder.open(TraceKind.TOOL, "run_command", "rm -r x").let { now += 10; recorder.close(it, TraceStatus.DENIED) }
        val md = TraceFormat.markdown(recorder.finish(TraceStatus.OK)!!, "My chat")
        assertTrue(md.startsWith("# Arcana trace: turn 3 of “My chat”"))
        assertTrue("- **Asked:** why" in md)
        assertTrue("  - ⚙ run_command  10ms  denied  rm -r x" in md, md)
    }

    @Test
    fun durations() {
        assertEquals("850ms", TraceFormat.duration(850))
        assertEquals("2.1s", TraceFormat.duration(2_100))
        assertEquals("1m 05s", TraceFormat.duration(65_000))
    }
}
