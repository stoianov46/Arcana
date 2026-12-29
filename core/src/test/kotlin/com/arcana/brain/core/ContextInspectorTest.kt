package com.arcana.brain.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ContextInspectorTest {
    private fun tool(name: String) = buildJsonObject { put("type", "function"); putJsonObject("function") { put("name", name); put("description", "does $name") } }

    @Test
    fun aRequestIsSplitIntoItsPartsWithTheMemoryInsideTheSystemPrompt() {
        val memory = "Always answer in English."
        val system = ChatMessage.system("You are Arcana. Today is Monday.\n\nThe user's memory file:\n$memory")
        val typed = "what is the outbox pattern"
        val sent = "Vault excerpts:\n\n<note path=\"A.md\">\nx\n</note>\n\nQuestion: $typed"
        val request = listOf(system, ChatMessage.user("hi"), ChatMessage.assistant("hello"), ChatMessage("user", sent))
        val snap = ContextInspector.inspect(request, JsonArray(listOf(tool("read_note"), tool("search_vault"))), "qwen", 32_000, memory = memory, typed = typed)
        val titles = snap.parts.map { it.title }
        assertEquals(listOf("System prompt", "Memory file (ARCANA.md)", "Instructions and the date", "Tool definitions", "Earlier conversation", "The message being answered", "What you typed", "Added by Arcana"), titles)
        assertEquals(memory, snap.parts[1].text)
        assertEquals(2, snap.toolCount)
        assertEquals("vault excerpts (1 note)", snap.parts.last().detail)
        assertEquals("2 messages: 1 yours, 1 replies, 0 tool results", snap.parts.first { it.title == "Earlier conversation" }.detail)
        // the pieces of a part add up to it, and nothing was sent before: nothing is cached
        assertEquals(snap.parts[0].tokens, snap.parts[1].tokens + snap.parts[2].tokens)
        assertEquals(0, snap.cachedTokens)
        assertTrue(snap.parts.none { it.reused })
        assertTrue(snap.total > 0 && snap.share > 0.0)
    }

    @Test
    fun whatMatchesTheRequestBeforeIsMarkedAsReusedByOllama() {
        val first = listOf(ChatMessage.system("sys"), ChatMessage.user("one"), ChatMessage.assistant("two"))
        val second = first + ChatMessage.user("three")
        assertEquals(3, ContextInspector.sharedPrefix(second, first))
        val snap = ContextInspector.inspect(second, null, "m", 0, previous = first)
        assertTrue(snap.parts.first { it.title == "System prompt" }.reused)
        assertTrue(snap.parts.first { it.title == "Earlier conversation" }.reused)
        assertTrue(!snap.parts.first { it.title == "The message being answered" }.reused, "the new message is read anew")
        assertTrue(snap.cachedTokens in 1 until snap.total)
        // a changed system prompt makes Ollama read everything again
        assertEquals(0, ContextInspector.sharedPrefix(listOf(ChatMessage.system("other")) + second.drop(1), first))
    }

    @Test
    fun aSummaryAndTheToolRoundsOfThisTurnAreTheirOwnParts() {
        val call = ToolCall(ToolFunction("read_note", buildJsonObject { put("path", JsonPrimitive("A.md")) }))
        val request = listOf(
            ChatMessage.system("sys"), Compaction.summaryMessage("we talked about A"), ChatMessage.user("read A"),
            ChatMessage.assistantCalls("", listOf(call)), ChatMessage.toolResult("read_note", "text of A"),
        )
        val snap = ContextInspector.inspect(request, null, "m", 0)
        val turn = snap.parts.first { it.title == "This turn so far" }
        assertEquals("1 tool call and 1 results since your message", turn.detail)
        assertTrue("→ read_note" in turn.text && "TOOL RESULT (read_note)" in turn.text, turn.text)
        assertTrue(snap.parts.any { it.title == "Summary of the earlier chat" })
        assertTrue(snap.parts.none { it.title == "Earlier conversation" }, "nothing between the summary and the message")
    }

    @Test
    fun theRulesKeptForTheChatAreARowUnderWhateverHoldsThem() {
        val summary = Compaction.summaryMessage(Compaction.withRules("we talked", listOf("do not commit", "answer short")))
        val saved = ChatMessage.toolResult("add_session_rule", Compaction.SESSION_RULE_MARK + "use tabs")
        val snap = ContextInspector.inspect(listOf(ChatMessage.system("sys"), summary, ChatMessage.user("go"), saved), null, "m", 0)
        val rows = snap.parts.map { it.title to it.depth }
        assertEquals(listOf("Summary of the earlier chat" to 0, "Rules for this chat (2)" to 1), rows.subList(1, 3))
        assertEquals(listOf("This turn so far" to 0, "Rules for this chat (1)" to 1), rows.takeLast(2))
        assertTrue("do not commit" in snap.parts[2].text && "we talked" !in snap.parts[2].text)
        assertTrue(ContextInspector.source("Rules for this chat (2)", "m", "s")!!.where.contains("add_session_rule"))
    }

    @Test
    fun theBarShowsAShareAndAlwaysOneCellForSomething() {
        assertEquals("▰▰▰▰▱▱▱▱", ContextInspector.bar(50, 100, 8))
        assertEquals("▰▱▱▱▱▱▱▱", ContextInspector.bar(1, 1000, 8))
        assertEquals("##......", ContextInspector.bar(25, 100, 8, plain = true))
        assertEquals("", ContextInspector.bar(5, 0, 8))
        // a part's share of the request: the parts add up to the whole, a tiny one still shows
        val snap = ContextSnapshot("m", 0, emptyList(), total = 50_100, window = 128_000, cachedTokens = 0, toolCount = 0)
        assertEquals("▰".repeat(13) to "▱▱▱", ContextInspector.shareBar(snap, 40_500, 16))
        assertEquals("▰▰" to "▱".repeat(14), ContextInspector.shareBar(snap, 6_200, 16))
        assertEquals("▰" to "▱".repeat(15), ContextInspector.shareBar(snap, 3, 16))
        assertEquals("" to "▱".repeat(16), ContextInspector.shareBar(snap, 0, 16))
        assertEquals("#" to "...", ContextInspector.shareBar(snap, 3_400, 4, plain = true))
    }

    @Test
    fun theEstimateIsScaledToWhatOllamaCounted() {
        val snap = ContextSnapshot("m", 0, listOf(ContextPart("A", 1000, ""), ContextPart("B", 500, "")), 1500, 256_000, 1000, 0)
        val r = ContextSnapshot.ratio(2400, 1500)
        assertEquals(1.6, r, 0.001)
        val c = snap.calibrated(r)
        assertEquals(2400, c.total); assertEquals(listOf(1600, 800), c.parts.map { it.tokens }); assertEquals(1600, c.cachedTokens)
        assertEquals(snap, snap.calibrated(1.02))            // close enough: unchanged
        assertEquals(1.0, ContextSnapshot.ratio(200, 1500))  // only the uncached part counted: not a size
        assertEquals(1.0, ContextSnapshot.ratio(0, 1500))
    }

    @Test
    fun theUsageGridGivesEachTopLevelPartItsShareOfTheWindowAndLeavesTheRestFree() {
        val parts = listOf(ContextPart("System prompt", 200, ""), ContextPart("Memory", 50, "", depth = 1), ContextPart("Tool definitions", 100, ""), ContextPart("Tiny", 1, ""))
        val snap = ContextSnapshot("m", 0, parts, 301, 1000, 0, 0)
        val grid = ContextInspector.grid(snap, 100)
        assertEquals(100, grid.size)
        assertEquals(20, grid.count { it == 0 })
        assertEquals(10, grid.count { it == 2 })
        assertEquals(1, grid.count { it == 3 })
        assertEquals(0, grid.count { it == 1 })
        assertEquals(69, grid.count { it == -1 })
        // auto-compact at 80 %: the last 20 cells are its zone, free space is what is left before it
        val zoned = ContextInspector.grid(snap, 100, 80)
        assertEquals(20, zoned.count { it == -2 })
        assertEquals(49, zoned.count { it == -1 })
        assertEquals(List(20) { -2 }, zoned.takeLast(20))
    }

    @Test
    fun theLastContextOfAChatIsKeptAndComesBackWithoutTheCacheMarks() {
        val dir = java.nio.file.Files.createTempDirectory("ctx")
        val store = ContextStore(dir)
        assertEquals(null, store.load("c1"))
        val snap = ContextSnapshot("m", 5, listOf(ContextPart("System prompt", 20, "text", "d", reused = true)), 20, 1000, 20, 0)
        store.save("c1", snap)
        val back = store.load("c1")!!
        assertEquals("text", back.parts[0].text)
        assertEquals(20, back.total)
        assertEquals(false, back.parts[0].reused)
        assertEquals(0, back.cachedTokens)
        // an unreadable file is no snapshot, not a crash
        java.nio.file.Files.writeString(store.file("c2"), "{not json")
        assertEquals(null, store.load("c2"))
    }

    @Test
    fun theSkillsListAndProjectNotesHaveRowsOfTheirOwn() {
        val skills = "SKILLS: - a: does a"
        val project = "PROJECT /x with notes"
        val note = "The vault is /v. $project$skills Modes."
        val request = listOf(ChatMessage.system("Base. $note End."), ChatMessage.user("hi"))
        val titles = ContextInspector.inspect(request, null, "m", 0, toolsNote = note, noteParts = listOf("Skills list (1)" to skills, "Project instructions (CLAUDE.md)" to project)).parts.filter { it.depth == 1 }.map { it.title }
        assertEquals(listOf("Skills list (1)", "Project instructions (CLAUDE.md)", "Folders and tool rules", "Instructions and the date"), titles)
        val whole = ContextInspector.inspect(request, null, "m", 0, toolsNote = note).parts.filter { it.depth == 1 }.map { it.title }
        assertEquals("Tools, folders and skills", whole.first())
    }

    @Test
    fun everyRowSaysWhereItsTextIsDeclared() {
        val request = listOf(ChatMessage("system", "base\nmemory text"), ChatMessage("user", "hi"))
        val parts = ContextInspector.inspect(request, null, "m", 0, memory = "memory text").parts
        parts.forEach { assertTrue(ContextInspector.source(it.title, "~/ARCANA.md", "~/skills") != null, it.title) }
        assertEquals("~/ARCANA.md · /memory opens it", ContextInspector.source("Memory file (ARCANA.md)", "~/ARCANA.md", "~/skills")?.where)
        assertEquals(null, ContextInspector.source("Something else", "a", "b"))
        assertEquals("Prompts (code)", ContextInspector.source("Coding rules", "a", "b")?.tag)
        assertEquals("Prompts (yours)", ContextInspector.source("Folders and tool rules", "a", "b", edited = setOf("tools-web-on"))?.tag)
    }
}
