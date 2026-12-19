package com.arcana.brain.core.eval

import com.arcana.brain.core.ToolCall
import com.arcana.brain.core.ToolFunction
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class EvalNoToolsNudgeTest {
    private fun call(name: String, vararg args: Pair<String, String>) = ToolCall(ToolFunction(name, buildJsonObject { args.forEach { (k, v) -> put(k, v) } }))

    /** When the steps are used up the tools are off: an empty reply is not told to call a tool (2026-12-18), it is told that none are left and to answer. */
    @Test fun anEmptyReplyAfterTheStepsAreUsedIsNotToldToCallATool() {
        val case = EvalCase("budget", EvalLevel.TOOLS, "Where is the flight number?", mapOf("A.md" to "# A\n\nnothing here\n"), EvalExpect(maxRounds = 1, answerContains = listOf("not")))
        val nudges = ArrayList<String>()
        var asked = 0
        val model = EvalModel { messages, tools ->
            asked++
            messages.lastOrNull()?.takeIf { it.role == "user" && it.content.startsWith("Your last reply was empty") || it.content.startsWith("You have no tools left") }?.let { nudges += it.content }
            when {
                asked == 1 -> EvalReply("", listOf(call("search_notes", "query" to "flight")))
                tools.isEmpty() && nudges.isEmpty() -> EvalReply("")
                else -> EvalReply("It is not in your notes.")
            }
        }
        val r = EvalRunner.tools(case, model)
        assertTrue(nudges.isNotEmpty(), "the empty reply with no tools left must be nudged")
        assertFalse(nudges.any { "call a tool" in it }, nudges.toString())
        assertTrue(r.passed, r.detail)
    }
}
