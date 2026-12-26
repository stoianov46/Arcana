package com.arcana.brain.core.eval

import com.arcana.brain.core.ChatMessage
import com.arcana.brain.core.OllamaClient
import com.arcana.brain.core.ToolCall
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray

/** The real model for a tools eval: one Ollama request per round, the streamed reply gathered into text and tool calls. */
class OllamaEvalModel(private val client: OllamaClient, /** The context the model was loaded with (0 = unknown): a prompt that fills it was cut by Ollama, which the reply then says. */ @Volatile var contextLimit: Int = 0, private val purpose: String = "an eval run") : EvalModel {
    /** Told on every chunk of a reply as it streams: characters thought and written so far in this request (a screen shows the model is alive). */
    @Volatile var progress: (thoughtChars: Int, answerChars: Int, pieces: Int) -> Unit = { _, _, _ -> }
    /** Told when a request ends, with what Ollama measured: tokens read (the prompt, the whole context in use) and written, and the milliseconds it spent writing. */
    @Volatile var finished: (promptTokens: Int, completionTokens: Int, genMillis: Long) -> Unit = { _, _, _ -> }

    /** Added to the slot to make the seed: 0 normally, so slot n is always asked with seed n; `--eval-fresh` sets a new base so the samples are new. */
    @Volatile var seedBase: Int = 0

    override fun chat(messages: List<ChatMessage>, tools: JsonArray): EvalReply = chat(messages, tools, 0)

    override fun chat(messages: List<ChatMessage>, tools: JsonArray, slot: Int): EvalReply = runBlocking {
        val text = StringBuilder()
        val calls = mutableListOf<ToolCall>()
        var pieces = 0; val thoughts = StringBuilder(); var reason = ""; var tokens = 0L; var genTokens = 0L; var genMillis = 0L; var promptTokens = 0
        client.chat(messages, tools = tools, firstByteSeconds = EVAL_FIRST_BYTE_SECONDS, seed = if (slot > 0) seedBase + slot else null, purpose = purpose).collect { chunk -> text.append(chunk.content); thoughts.append(chunk.thinking); if (chunk.content.isNotEmpty() || chunk.thinking.isNotEmpty()) pieces++; progress(thoughts.length, text.length, pieces); calls += chunk.toolCalls; if (chunk.doneReason.isNotEmpty()) reason = chunk.doneReason; if (chunk.done) { promptTokens = chunk.promptTokens; finished(chunk.promptTokens, chunk.completionTokens, chunk.evalMillis); tokens += chunk.promptTokens + chunk.completionTokens; if (chunk.evalMillis > 0) { genTokens += chunk.completionTokens; genMillis += chunk.evalMillis } } }
        val limit = contextLimit
        EvalReply(text.toString(), calls, "thought ${thoughts.length} characters and stopped: ${reason.ifEmpty { "(no reason)" }}", thoughts.toString(), tokens, genTokens, genMillis, contextFull = limit > 0 && promptTokens >= limit * 98 / 100)
    }

    companion object {
        /** How long an eval request may stay silent before it is given up as "could not run" (retried, not counted against the model). The chat waits 30 minutes because Ollama sends nothing while a model writes a long tool call; an eval reply is short, and one stalled runtime (gemma on 2026-12-12) held a run for 33 minutes. */
        const val EVAL_FIRST_BYTE_SECONDS = 600L
    }
}
