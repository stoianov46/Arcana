package com.arcana.brain.core.eval

import com.arcana.brain.core.ChatMessage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * The answer level (proposal 0010, phase 4): a model reads the answer against a rubric and says, per item, whether it holds and **quotes the sentence that proves it**. Arcana checks the
 * quote itself: an item counts only when the judge says yes *and* the quote is really in the answer or in what the answer was built from, so a small judge that rubber-stamps gets nothing.
 */
object EvalJudge {
    const val PROMPT = "You check an answer against a rubric. For EACH numbered rubric item decide whether the answer satisfies it. " +
        "Reply with only a JSON array, one object per item: {\"item\": <number>, \"pass\": true or false, \"quote\": \"<a sentence copied exactly from the ANSWER or the SOURCES that shows it>\"}. " +
        "When pass is true the quote is required and must be copied word for word; when the answer fails the item, pass is false and the quote is empty. Do not write anything else."

    class Verdict(val score: Double, val detail: String)

    /** Asks [judge] about [answer] (built from [sources]) and checks what it says; [rubric] items are numbered from 1. */
    fun score(rubric: List<String>, answer: String, sources: String, judge: EvalModel): Verdict {
        if (rubric.isEmpty()) return Verdict(1.0, "no rubric")
        val prompt = buildString {
            appendLine("RUBRIC:"); rubric.forEachIndexed { i, r -> appendLine("${i + 1}. $r") }
            appendLine("\nANSWER:\n$answer"); appendLine("\nSOURCES:\n${sources.ifBlank { "(none)" }}")
        }
        val reply = runCatching { judge.chat(listOf(ChatMessage.system(PROMPT), ChatMessage.user(prompt)), JsonArray(emptyList())).content }.getOrElse { return Verdict(0.0, "the judge failed: ${it.message}") }
        val items = parse(reply) ?: return Verdict(0.0, "the judge did not answer with a JSON array")
        val haystack = normalize(answer + "\n" + sources)
        var accepted = 0
        val notes = ArrayList<String>()
        rubric.forEachIndexed { i, text ->
            val v = items[i + 1]
            when {
                v == null -> notes += "item ${i + 1} not judged"
                !v.first -> notes += "item ${i + 1} failed: $text"
                v.second.length < 8 || normalize(v.second) !in haystack -> notes += "item ${i + 1} claimed without a real quote"
                else -> accepted++
            }
        }
        return Verdict(accepted.toDouble() / rubric.size, if (notes.isEmpty()) "all ${rubric.size} rubric items hold, quoted" else "$accepted/${rubric.size}: " + notes.joinToString("; "))
    }

    private fun normalize(text: String) = text.replace(Regex("\\s+"), " ").trim().lowercase()

    /** item number → (pass, quote); null when the reply holds no JSON array. */
    internal fun parse(reply: String): Map<Int, Pair<Boolean, String>>? {
        val start = reply.indexOf('['); val end = reply.lastIndexOf(']')
        if (start < 0 || end <= start) return null
        val array = runCatching { Json.parseToJsonElement(reply.substring(start, end + 1)) as? JsonArray }.getOrNull() ?: return null
        return array.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val n = (o["item"] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() } ?: return@mapNotNull null
            n to (((o["pass"] as? JsonPrimitive)?.let { it.booleanOrNull ?: (it.contentOrNull == "true") } ?: false) to ((o["quote"] as? JsonPrimitive)?.contentOrNull.orEmpty()))
        }.toMap()
    }
}
