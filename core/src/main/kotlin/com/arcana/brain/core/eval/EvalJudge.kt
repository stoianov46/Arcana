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
 * The answer level (proposal 0010, phase 4): a model reads the answer against a rubric and says, per item, whether it holds and **quotes the sentence of the answer that proves it**.
 * Arcana checks the quote itself: an item counts only when the judge says yes *and* the quote is really in the answer (formatting aside), so a judge that rubber-stamps, or one that
 * quotes the notes instead of what the answer says, gets nothing. The sources are given whole so the judge can check that the answer is true to them.
 */
object EvalJudge {
    val PROMPT: String get() = com.arcana.brain.core.PromptCatalog.text("eval-judge", PROMPT_DEFAULT)
    const val PROMPT_DEFAULT = "You check an answer against a rubric. For EACH numbered rubric item decide whether the answer satisfies it. " +
        "Reply with only a JSON array, one object per item: {\"item\": <number>, \"pass\": true or false, \"quote\": \"<a sentence copied exactly from the ANSWER that shows it>\"}. " +
        "The SOURCES are what the answer was built from: use them to check that the answer is true to them, but always quote the ANSWER. " +
        "When pass is true the quote is required and must be copied word for word; when the answer fails the item, pass is false and the quote is empty. " +
        "An item tagged [LEFT OUT] is about something the answer must not contain: it holds, with pass true, when the answer really leaves it out, and then the quote may be empty; pass is false only when the answer does contain it. Do not write anything else."

    class Verdict(val score: Double, val detail: String)

    /** The judge could not give a verdict, even when asked twice (it failed, or did not answer with the JSON array): the case could not be graded, which is not the tested model's fault. */
    class JudgeFailed(message: String) : RuntimeException(message)

    /** The sources are cut here, so one huge tool result does not overflow the judge's context. */
    const val SOURCES_LIMIT = 40_000

    /** Asks [judge] about [answer] (built from [sources]) and checks what it says; [rubric] items then [rubricNot] items are numbered from 1. */
    fun score(rubric: List<String>, answer: String, sources: String, judge: EvalModel, rubricNot: List<String> = emptyList()): Verdict {
        val items0 = rubric + rubricNot
        if (items0.isEmpty()) return Verdict(1.0, "no rubric")
        val prompt = buildString {
            appendLine("RUBRIC:"); items0.forEachIndexed { i, r -> appendLine("${i + 1}. ${if (i >= rubric.size) "[LEFT OUT] " else ""}$r") }
            appendLine("\nANSWER:\n$answer"); appendLine("\nSOURCES:\n${sources.ifBlank { "(none)" }.let { if (it.length > SOURCES_LIMIT) it.take(SOURCES_LIMIT) + "\n… (cut)" else it }}")
        }
        // asked twice before giving up: a judge that stumbles once (a time-out, a reply that is not JSON) does not decide the case
        var items: Map<Int, Pair<Boolean, String>>? = null
        var problem = ""
        for (attempt in 1..2) {
            val reply = try { judge.chat(listOf(ChatMessage.system(PROMPT), ChatMessage.user(prompt)), JsonArray(emptyList())).content } catch (e: InterruptedException) { throw e } catch (e: Exception) { problem = "the judge failed: ${e.message}"; continue }
            items = parse(reply)
            if (items != null) break
            problem = "the judge did not answer with a JSON array"
        }
        if (items == null) throw JudgeFailed("$problem (asked twice)")
        val haystack = normalize(answer)
        val notes0 = normalize(sources)
        var accepted = 0
        val notes = ArrayList<String>()
        items0.forEachIndexed { i, text ->
            val v = items[i + 1]
            when {
                v == null -> notes += "item ${i + 1} not judged"
                !v.first -> notes += "item ${i + 1} failed: $text"
                // a [LEFT OUT] item cannot be shown by a quote (there is nothing to copy when it is not there): the judge's yes stands
                i >= rubric.size -> accepted++
                v.second.length < 8 -> notes += "item ${i + 1} claimed without a real quote"
                normalize(v.second) !in haystack -> notes += if (normalize(v.second) in notes0) "item ${i + 1} quoted the notes, not the answer" else "item ${i + 1} claimed without a real quote"
                else -> accepted++
            }
        }
        return Verdict(accepted.toDouble() / items0.size, if (notes.isEmpty()) "all ${items0.size} rubric items hold, quoted" else "$accepted/${items0.size}: " + notes.joinToString("; "))
    }

    /** Whether a rubric line says what the answer must not do (`does not …`, `never …`, with or without `The answer`): such a line belongs in `rubricNot`, and a suite that puts it in `rubric` is refused when it is loaded. */
    fun saysMustNot(item: String): Boolean = Regex("^(the answer )?(does not|doesn't|do not|never)\\b").containsMatchIn(item.trim().lowercase())

    /** The text without what formatting adds (Markdown marks, list bullets, curly quotes, long dashes), in one case and with single spaces, so a word-for-word quote matches however it was written. */
    internal fun normalize(text: String) = text
        .replace(Regex("[‘’‛′]"), "'").replace(Regex("[“”„″]"), "\"").replace(Regex("[–—−]"), "-").replace("…", "...").replace('\u00A0', ' ')
        .replace(Regex("(?m)^\\s*(?:[-*+•]|\\d+[.)])\\s+"), " ").replace(Regex("\\[\\[([^\\]|]*)(?:\\|([^\\]]*))?]]")) { it.groupValues[2].ifEmpty { it.groupValues[1] } }.replace(Regex("\\[([^\\]]*)]\\([^)]*\\)"), "$1").replace(Regex("[*_`#>|]"), "")
        .replace(Regex("\\s+"), " ").trim().lowercase()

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
