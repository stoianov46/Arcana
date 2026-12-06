package com.arcana.brain.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class WriteStubsTest {
    private val big = "line of code\n".repeat(200)
    private val esc = big.replace("\n", "\\n")   // as the JSON of the arguments spells it
    private fun call(name: String, vararg a: Pair<String, String>) = ToolCall(ToolFunction(name, JsonObject(a.associate { (k, v) -> k to JsonPrimitive(v) })))
    private fun reply(vararg c: ToolCall) = ChatMessage.assistantCalls("", c.toList(), null)
    private fun args(m: ChatMessage, i: Int = 0) = m.toolCalls[i].arguments.toString()

    @Test
    fun allButTheNewestBigWritesBecomeStubs() {
        val messages = listOf(
            ChatMessage.user("build it"),
            reply(call("write_file", "path" to "src/a.ts", "content" to big)),
            ChatMessage("tool", "Created src/a.ts"),
            reply(call("run_command", "command" to "cat > src/b.ts <<'EOF'\n$big\nEOF\nnpm run build")),
            ChatMessage("tool", "exit code 0"),
            reply(call("write_file", "path" to "src/c.ts", "content" to big)),
            reply(call("edit_file", "path" to "src/c.ts", "old" to "x", "new" to "y")),
            reply(call("write_file", "path" to "src/d.ts", "content" to big)),
        )
        val out = WriteStubs.apply(messages)
        assertTrue("200 lines" in args(out[1]) && "src/a.ts" in args(out[1]) && esc !in args(out[1]), args(out[1]))
        assertTrue("npm run build" in args(out[3]) && "went into the file" in args(out[3]) && "<<'EOF'" in args(out[3]) && "\\nEOF\\n" in args(out[3]) && esc !in args(out[3]), args(out[3]))
        // the newest two big writes stay whole, a small edit is never touched, results and the user's message are the same
        assertTrue(esc in args(out[5]) && esc in args(out[7]))
        assertSame(messages[6], out[6]); assertSame(messages[0], out[0]); assertSame(messages[2], out[2])
        assertTrue(WriteStubs.saved(messages) > 2 * big.length)
        // the saved chat is not changed
        assertTrue(esc in args(messages[1]))
    }

    @Test
    fun nothingChangesWhenThereIsNothingOldToShorten() {
        val m = listOf(ChatMessage.user("x"), reply(call("write_file", "path" to "a", "content" to big)), reply(call("write_file", "path" to "b", "content" to "short")))
        assertSame(m, WriteStubs.apply(m))
        assertEquals(0, WriteStubs.saved(m))
    }
}
