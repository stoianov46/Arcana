package com.arcana.brain.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ReadStubsTest {
    private val big = "some line of code here\n".repeat(120)
    private fun call(name: String, vararg a: Pair<String, String>) = ToolCall(ToolFunction(name, JsonObject(a.associate { (k, v) -> k to JsonPrimitive(v) })))
    private fun turn(c: ToolCall, result: String) = listOf(ChatMessage.assistantCalls("", listOf(c), null), ChatMessage("tool", result, toolName = c.name))

    @Test
    fun aReadOfAFileThatWasEditedLaterBecomesAStub() {
        val m = listOf(ChatMessage.user("fix it")) + turn(call("read_file", "path" to "a.kt"), big) + turn(call("edit_file", "path" to "a.kt", "old" to "x", "new" to "y"), "Edited a.kt: 1 change") +
            turn(call("read_file", "path" to "b.kt"), big)
        val out = ReadStubs.apply(m)
        assertTrue("the file was changed afterwards" in out[2].content && "a.kt" in out[2].content && out[2].content.length < 200, out[2].content)
        assertSame(m[4], out[4], "an edit's own answer is never touched")
        assertSame(m[6], out[6], "a read of another file stays")
        assertTrue(m[2].content.length > 1000, "the saved chat is not changed")
    }

    @Test
    fun aRepeatedIdenticalReadKeepsOnlyTheNewest_andOldOnesBeyondTheKeptCountGo() {
        val same = turn(call("grep_files", "pattern" to "foo"), big)
        val m = listOf(ChatMessage.user("x")) + same + same
        val out = ReadStubs.apply(m)
        assertTrue("comes again below" in out[2].content && out[4].content == big)
        val many = listOf(ChatMessage.user("x")) + (1..7).flatMap { turn(call("read_file", "path" to "f$it.kt"), big + it) }
        val o = ReadStubs.apply(many, keep = 4)
        assertEquals(3, o.count { "an older result" in it.content })
        assertTrue(o.last().content.startsWith("some line"), "the newest stay whole")
        assertTrue(ReadStubs.saved(many, 4) > 2 * big.length)
    }

    @Test
    fun smallResultsAndOtherToolsAreNeverTouched() {
        val m = listOf(ChatMessage.user("x")) + turn(call("read_file", "path" to "a"), "short") + turn(call("run_command", "command" to "ls"), big)
        assertSame(m, ReadStubs.apply(m, keep = 0))
    }
}
