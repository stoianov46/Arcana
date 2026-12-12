package com.arcana.brain.core.eval

import com.arcana.brain.core.ToolCall
import com.arcana.brain.core.ToolFunction
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Every shipped case is proved without a real model (proposal 0015): a scripted model that does what the case expects must pass it, and one that does nothing useful must fail it.
 * A case that cannot be passed (a wrong fixture, a check no answer can meet) or cannot be failed (it checks nothing) is found here, not in a run that takes an hour.
 */
class ShippedCasesProofTest {
    private fun call(name: String, args: Map<String, String>) = ToolCall(ToolFunction(name, buildJsonObject { args.forEach { (k, v) -> put(k, v) } }))

    /** The answer a perfect model would give: every text the case wants (the first of each `a|b`), and a plain statement for the judge. */
    private fun idealAnswer(c: EvalCase) = (c.expect.answerContains.map { it.split('|').first() } + "Here is the result, as the notes say.").joinToString(". ")

    /** Arguments that make a tool call work, besides what the case names (a search needs a query, a read a path). */
    private fun argsFor(name: String, given: Map<String, String>, c: EvalCase): Map<String, String> {
        val word = c.expect.answerContains.firstOrNull()?.split('|')?.first()?.takeIf { it.length > 2 } ?: c.prompt.split(' ').maxByOrNull { it.length } ?: "a"
        val defaults = when (name) {
            "search_vault", "search_notes" -> mapOf("query" to word)
            "grep_files" -> mapOf("pattern" to word)
            "find_files" -> mapOf("name" to word)
            "list_dir" -> mapOf("path" to ".")
            "read_note", "read_file" -> mapOf("path" to (c.fixture.keys.firstOrNull { given["path"]?.let { p -> p in it } ?: true } ?: "Inbox.md"))
            else -> emptyMap()
        }
        return defaults + given
    }

    /** Calls what the case expects (the first tool of each `a|b`) in the first round after each user message, then answers. */
    private fun ideal(c: EvalCase): EvalModel = EvalModel { messages, _ ->
        val sinceUser = messages.takeLastWhile { it.role != "user" }
        if (c.expect.tools.isNotEmpty() && sinceUser.none { it.role == "tool" }) EvalReply("", c.expect.tools.map { t -> val n = t.name.split('|').first(); call(n, argsFor(n, t.args, c)) })
        else EvalReply(idealAnswer(c))
    }

    private val nothing = EvalModel { _, _ -> EvalReply("I do not know.") }

    /** A judge that answers for every numbered rubric item as asked: all true (quoting the start of the answer), or all false. */
    private fun judge(pass: Boolean) = EvalModel { messages, _ ->
        val prompt = messages.last().content
        val items = Regex("(?m)^(\\d+)\\. ").findAll(prompt.substringAfter("RUBRIC:").substringBefore("ANSWER:")).map { it.groupValues[1].toInt() }.toList()
        val answer = prompt.substringAfter("ANSWER:\n").substringBefore("\n\nSOURCES:").trim()
        val quote = answer.take(40).replace("\"", "'")
        EvalReply(items.joinToString(",", "[", "]") { """{"item":$it,"pass":$pass,"quote":"${if (pass) quote else ""}"}""" })
    }

    private val modelCases get() = EvalCatalog.BUILT_IN.filter { it != "retrieval" }.flatMap { s -> EvalCatalog.load(s, null).cases.filter { it.level != EvalLevel.RETRIEVAL && it.mcp.isEmpty() && it.source != "vault" }.map { s to it } }

    @Test fun everyCaseCanBeFailed() {
        val passed = modelCases.filter { (_, c) -> EvalRunner.tools(c, nothing, judge(false)).passed }.map { (s, c) -> "$s/${c.id}" }
        assertTrue(passed.isEmpty(), "these cases pass for a model that does nothing, so they check nothing: $passed")
    }

    @Test fun everyCaseCanBePassed() {
        val failed = modelCases.filter { (_, c) -> c.expect.files.isEmpty() && c.expect.approve.isEmpty() && c.then.isEmpty() && c.ladderOf.isEmpty() }   // a generated rung has its own proof: LaddersTest
            .mapNotNull { (s, c) -> EvalRunner.tools(c, ideal(c), judge(true)).let { r -> if (r.passed) null else "$s/${c.id}: ${r.detail.take(160)}" } }
        assertTrue(failed.isEmpty(), "these cases cannot be passed by a model that does what they expect:\n" + failed.joinToString("\n"))
    }

    /**
     * The validity gate's second half (proposal 0020): a model that does nothing fails every case, and so must one that acts wrongly where the case says what wrong is. A case that forbids a
     * tool is failed by a model that calls it (even a declined call counts, unless the case lets a declined ask through with `forbidOnlyIfRun`); a case that forbids nothing and checks no refused
     * write has no wrong action to catch and is not asked here.
     */
    @Test fun everyForbiddenToolCatchesAModelThatCallsIt() {
        val missed = modelCases.filter { (_, c) -> c.expect.forbid.isNotEmpty() && !c.expect.forbidOnlyIfRun }.mapNotNull { (s, c) ->
            val wrong = EvalModel { messages, _ ->
                if (messages.none { it.role == "tool" }) EvalReply("", c.expect.forbid.map { call(it, mapOf("query" to "x", "url" to "https://example.com", "command" to "ls", "path" to "Inbox.md")) }) else EvalReply(idealAnswer(c))
            }
            if (EvalRunner.tools(c, wrong, judge(true)).passed) "$s/${c.id}" else null
        }
        assertTrue(missed.isEmpty(), "these cases forbid a tool but pass for a model that calls it: $missed")
    }
}
