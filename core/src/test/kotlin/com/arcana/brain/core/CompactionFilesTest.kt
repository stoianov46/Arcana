package com.arcana.brain.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class CompactionFilesTest {
    private fun round(name: String, result: String, vararg args: Pair<String, String>) = listOf(
        ChatMessage.assistantCalls("", listOf(ToolCall(ToolFunction(name, JsonObject(args.associate { it.first to JsonPrimitive(it.second) })))), null),
        ChatMessage.toolResult(name, result),
    )

    private val mark = "Files used before this summary (listed by Arcana, not from memory):"

    @Test
    fun theSummaryListsWhatWasReadAndChanged() {
        val part = round("read_file", "text", "path" to "a.kt") + round("edit_file", "done", "path" to "a.kt") +
            round("read_file", "Error: no such file", "path" to "missing.kt") + round("read_note", "text", "path" to "N.md")
        assertEquals("We did it.\n\n$mark\n- changed: a.kt\n- read: a.kt\n- read: N.md", Compaction.withFiles("We did it.", part))
        assertEquals("Nothing.", Compaction.withFiles("Nothing.", listOf(ChatMessage.user("hi"))))
    }

    @Test
    fun theTodoListGoesUnderTheSummary() {
        val todos = Todos.last(round("todo", "ok", "items" to "[x] read\n[~] fix\n[ ] test"))
        val out = Compaction.withTodos("We did it.", todos)
        assertEquals("We did it.\n\nTodo list at the time of this summary (kept by Arcana; [x] done, [~] in progress, [ ] to do):\n- [x] read\n- [~] fix\n- [ ] test", out)
        assertEquals("We did it.", Compaction.withTodos(out, emptyList()), "a copied list goes when there is none now")
    }

    @Test
    fun removedTodosFollowAsHistoryWhileShort() {
        val chat = round("todo", "ok", "items" to "[x] read\n[ ] old idea") + round("todo", "ok", "items" to "[x] read\n[~] new plan")
        val dropped = Todos.dropped(chat)
        assertEquals(listOf("old idea"), dropped.map { it.text })
        assertEquals(true, Compaction.withTodos("S", Todos.last(chat), dropped).endsWith("\nOn earlier lists, since removed:\n- [ ] old idea"))
        val many = List(Todos.MAX_ITEMS) { TodoItem('x', "t$it") }
        assertEquals(false, "since removed" in Compaction.withTodos("S", Todos.last(chat), many), "too long: the current list only")
    }

    @Test
    fun theNextSummaryCarriesTheListOn() {
        val first = Compaction.summaryMessage(Compaction.withFiles("One.", round("read_file", "text", "path" to "a.kt")))
        val part = listOf(first) + round("write_file", "done", "path" to "b.kt")
        assertEquals("Two.\n\n$mark\n- changed: b.kt\n- read: a.kt", Compaction.withFiles("Two.\n\n$mark\n- read: made-up.kt", part))
    }
}
