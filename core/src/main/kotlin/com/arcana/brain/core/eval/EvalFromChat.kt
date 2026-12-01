package com.arcana.brain.core.eval

import com.arcana.brain.core.ChatMessage
import com.arcana.brain.core.Vault

/**
 * An eval case made from a real chat turn: your last question, the notes the answer was built from (copied into the case's fixture, so the case does not depend on your vault changing) and
 * the tools the model used. What a good answer must do is what you say: that becomes the rubric of an answer case (graded by the judge); with nothing said, the case checks the tools and
 * that the answer is not empty of the notes' facts. Saved in `<vault>/.arcana/evals/chat-cases.json`, so a problem you met in real life is checked for ever.
 */
object EvalFromChat {
    const val SUITE = "chat-cases"
    private const val MAX_NOTES = 8
    private const val MAX_CHARS = 12_000
    private val WEB = listOf("web_search", "fetch_url", "http_request", "run_command")
    /** Tools that change things: a case made from a chat never expects them (it would have to say who approves). */
    private val CHANGING = setOf("create_note", "write_file", "edit_file", "delete_path", "move_path", "append_to_note", "set_properties", "add_tags", "remember")

    class Made(val case: EvalCase, val notes: List<String>, val skipped: List<String>)

    /** The case for the last question and answer of [messages]; throws [IllegalArgumentException] saying what is missing. [wanted] is what a good answer must do (may be blank). */
    fun make(messages: List<ChatMessage>, vault: Vault, wanted: String): Made {
        val answerAt = messages.indexOfLast { it.role == "assistant" && it.toolCalls.isEmpty() && it.content.isNotBlank() }
        require(answerAt >= 0) { "There is no answer in this chat yet." }
        val questionAt = messages.subList(0, answerAt).indexOfLast { it.role == "user" }
        require(questionAt >= 0) { "The answer has no question of yours before it." }
        val question = messages[questionAt]; val answer = messages[answerAt]
        val paths = (question.noteNames + answer.sources).distinct()
        val fixture = LinkedHashMap<String, String>(); val skipped = ArrayList<String>()
        for (p in paths) {
            if (fixture.size >= MAX_NOTES) { skipped += p; continue }
            val text = runCatching { vault.read(p) }.getOrNull()
            if (text == null) skipped += p else fixture[p] = text.take(MAX_CHARS)
        }
        val tools = answer.toolsUsed.map { it.trim().substringBefore(' ') }.filter { it.isNotEmpty() && it !in CHANGING && it !in WEB }.distinct()
        val rubric = wanted.trim().takeIf { it.isNotEmpty() }?.let { listOf(it) }.orEmpty()
        val level = if (rubric.isEmpty()) EvalLevel.TOOLS else EvalLevel.ANSWER
        val prompt = question.content.trim()
        val id = "chat-" + prompt.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(32).trim('-').ifEmpty { "turn" }
        val expect = EvalExpect(tools = tools.map { ExpectedCall(it) }, forbid = WEB, rubric = rubric)
        return Made(EvalCase(id, level, prompt, fixture, expect, repeat = if (level == EvalLevel.ANSWER) 1 else 3), fixture.keys.toList(), skipped)
    }
}
