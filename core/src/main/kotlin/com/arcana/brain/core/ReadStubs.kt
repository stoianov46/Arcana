package com.arcana.brain.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Stubs for old tool results (proposal 0016, phase 7), the companion of [WriteStubs]. The result of a `read_file`, `grep_files`, `find_files`, `list_dir` or `git_diff` stays in the history and is read
 * again in every later request. In the REQUEST only (the saved chat keeps everything) a big result is replaced by a one-line stub when
 *  - the file it showed was **changed later** by an `edit_file` or `write_file` (the picture is out of date, and the edit's own answer showed the new lines),
 *  - the **same call** was made again later and gave the same text (the newer one stays), or
 *  - it is **old**: all but the newest [keep] big results.
 * The model can always call the tool again.
 */
object ReadStubs {
    /** Only a result this long (characters) is replaced: a short one costs nothing. */
    const val MIN_CHARS = 1_500
    const val KEEP = 4

    private val READS = setOf("read_file", "cat", "grep_files", "find_files", "list_dir", "git_diff", "git_log", "search_files")
    private val CHANGES = setOf("edit_file", "write_file")

    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

    private class Result(val at: Int, val call: ToolCall)

    /** The tool results of [messages] with the call each answers: results follow the assistant message that made the calls, in order. */
    private fun results(messages: List<ChatMessage>): List<Result> {
        val out = ArrayList<Result>()
        var i = 0
        while (i < messages.size) {
            val m = messages[i]
            if (m.role == "assistant" && m.toolCalls.isNotEmpty()) {
                m.toolCalls.forEachIndexed { k, call -> if (i + 1 + k < messages.size && messages[i + 1 + k].role == "tool") out += Result(i + 1 + k, call) }
                i += 1 + m.toolCalls.size
            } else i++
        }
        return out
    }

    private fun subject(call: ToolCall): String {
        val a = call.arguments
        return when (call.name) {
            "read_file", "cat" -> a.text("path") + (if (a.text("start_line").isNotEmpty() || a.text("end_line").isNotEmpty()) " lines ${a.text("start_line").ifEmpty { "1" }}-${a.text("end_line").ifEmpty { "…" }}" else "")
            "grep_files" -> "\"${a.text("pattern")}\"" + (a.text("path").takeIf { it.isNotEmpty() }?.let { " in $it" } ?: "")
            "find_files" -> listOf(a.text("name"), a.text("glob"), a.text("path")).filter { it.isNotEmpty() }.joinToString(" ")
            "list_dir" -> a.text("path")
            "git_diff", "git_log" -> listOf(a.text("path"), a.text("cwd")).filter { it.isNotEmpty() }.joinToString(" ")
            else -> a.text("query")
        }
    }

    private fun key(call: ToolCall) = call.name + call.arguments.toString()

    private fun stub(call: ToolCall, chars: Int, why: String) = "(${call.name} ${subject(call)}: ${chars} characters, left out of this request to save context, $why; call it again if you need it)"

    /** [messages] with the results that are stale, repeated or old replaced by stubs (the same list when nothing qualifies). */
    fun apply(messages: List<ChatMessage>, keep: Int = KEEP): List<ChatMessage> {
        val all = results(messages)
        val big = all.filter { it.call.name in READS && messages[it.at].content.length >= MIN_CHARS }
        if (big.isEmpty()) return messages
        val why = HashMap<Int, String>()
        // changed later: a read of a file before an edit or write of the same path
        val changedAt = HashMap<String, Int>()
        for (r in all) if (r.call.name in CHANGES) changedAt[r.call.arguments.text("path")] = r.at
        for (r in big) if (r.call.name == "read_file" || r.call.name == "cat") {
            val later = changedAt[r.call.arguments.text("path")]
            if (later != null && later > r.at) why[r.at] = "the file was changed afterwards"
        }
        // the same call again later with the same text
        val lastOf = HashMap<String, Result>()
        for (r in big) {
            val earlier = lastOf[key(r.call)]
            if (earlier != null && messages[earlier.at].content == messages[r.at].content) why.putIfAbsent(earlier.at, "the same result comes again below")
            lastOf[key(r.call)] = r
        }
        // old: all but the newest `keep` of the rest
        val rest = big.filter { it.at !in why }
        rest.dropLast(keep.coerceAtLeast(0)).forEach { why[it.at] = "an older result" }
        if (why.isEmpty()) return messages
        val calls = big.associateBy { it.at }
        return messages.mapIndexed { i, m -> why[i]?.let { reason -> m.copy(content = stub(calls.getValue(i).call, m.content.length, reason)) } ?: m }
    }

    /** How many characters the stubs save in [messages]. */
    fun saved(messages: List<ChatMessage>, keep: Int = KEEP): Int = messages.sumOf { it.content.length } - apply(messages, keep).sumOf { it.content.length }
}
