package com.arcana.brain.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Stubs for stale file writes (proposal 0014, phase 1). The text of a file the model wrote stays in the history as the arguments of its `write_file`, `edit_file` or
 * `run_command` (a heredoc) call and is read again in every later request, though the file is on disk. In the REQUEST only (the saved chat keeps everything) the arguments of all
 * but the newest [keep] big writes are replaced by a line that says what was written, where, and how to see it.
 */
object WriteStubs {
    /** Only a text this long (characters) is replaced: a short command or edit costs nothing. */
    const val MIN_CHARS = 800
    const val KEEP = 2

    private val HEREDOC = Regex("""(<<-?\s*(['"]?)(\w+)\2[^\n]*)\n(.*?)\n([ \t]*\3[ \t]*)(?=\n|$)""", RegexOption.DOT_MATCHES_ALL)

    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun lines(s: String) = if (s.isEmpty()) 0 else s.trimEnd('\n').count { it == '\n' } + 1

    /** The arguments with the big text replaced, or null when this call writes nothing big. */
    internal fun stubbed(call: ToolCall): JsonObject? {
        val a = call.arguments
        fun with(vararg pairs: Pair<String, String>) = JsonObject(a + pairs.associate { (k, v) -> k to JsonPrimitive(v) })
        return when (call.name) {
            "write_file" -> a.text("content").takeIf { it.length >= MIN_CHARS }?.let { with("content" to "(${lines(it)} lines, ${it.length} characters, ${if (a.text("append") == "true") "added to the end of" else "written to"} ${a.text("path")}; read_file shows the file now)") }
            "edit_file" -> if (a.text("old").length + a.text("new").length >= MIN_CHARS) with("old" to "(${a.text("old").length} characters)", "new" to "(${a.text("new").length} characters, put into ${a.text("path")}; read_file shows the file now)") else null
            "run_command" -> {
                val c = a.text("command")
                var changed = false
                val out = HEREDOC.replace(c) { m ->
                    if (m.groupValues[4].length < MIN_CHARS) m.value else { changed = true; "${m.groupValues[1]}\n(${lines(m.groupValues[4])} lines of text, ${m.groupValues[4].length} characters, went into the file; read_file shows it)\n${m.groupValues[5]}" }
                }
                if (changed) with("command" to out) else null
            }
            else -> null
        }
    }

    /** [messages] with the arguments of every big write but the newest [keep] replaced by stubs (the same list when there is nothing to replace). */
    fun apply(messages: List<ChatMessage>, keep: Int = KEEP): List<ChatMessage> {
        val writes = ArrayList<Pair<Int, Int>>()
        messages.forEachIndexed { i, m -> m.toolCalls.forEachIndexed { j, c -> if (stubbed(c) != null) writes += i to j } }
        if (writes.size <= keep) return messages
        val old = writes.dropLast(keep).groupBy({ it.first }, { it.second })
        return messages.mapIndexed { i, m ->
            val idx = old[i] ?: return@mapIndexed m
            m.copy(toolCalls = m.toolCalls.mapIndexed { j, c -> if (j in idx) stubbed(c)?.let { ToolCall(c.function.copy(arguments = it)) } ?: c else c })
        }
    }

    /** How many characters the stubs save in [messages] (for the Context pane and the tests). */
    fun saved(messages: List<ChatMessage>, keep: Int = KEEP): Int =
        messages.sumOf { m -> m.toolCalls.sumOf { it.arguments.toString().length } } - apply(messages, keep).sumOf { m -> m.toolCalls.sumOf { it.arguments.toString().length } }
}
