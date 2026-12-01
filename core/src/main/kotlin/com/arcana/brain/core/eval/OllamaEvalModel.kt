package com.arcana.brain.core.eval

import com.arcana.brain.core.ChatMessage
import com.arcana.brain.core.OllamaClient
import com.arcana.brain.core.ToolCall
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray

/** The real model for a tools eval: one Ollama request per round, the streamed reply gathered into text and tool calls. */
class OllamaEvalModel(private val client: OllamaClient) : EvalModel {
    override fun chat(messages: List<ChatMessage>, tools: JsonArray): EvalReply = runBlocking {
        val text = StringBuilder()
        val calls = mutableListOf<ToolCall>()
        val thoughts = StringBuilder(); var reason = ""; var tokens = 0L
        client.chat(messages, tools = tools).collect { chunk -> text.append(chunk.content); thoughts.append(chunk.thinking); calls += chunk.toolCalls; if (chunk.doneReason.isNotEmpty()) reason = chunk.doneReason; if (chunk.done) tokens += chunk.promptTokens + chunk.completionTokens }
        EvalReply(text.toString(), calls, "thought ${thoughts.length} characters and stopped: ${reason.ifEmpty { "(no reason)" }}", thoughts.toString(), tokens)
    }
}
