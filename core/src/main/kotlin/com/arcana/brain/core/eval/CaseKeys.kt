package com.arcana.brain.core.eval

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.security.MessageDigest

/**
 * The two hashes of a case (proposal 0021). [ask] covers everything that changes what the model is asked or what happens around it: the prompt, the files, the follow-up messages, the
 * reply to `ask_user`, the approvals, the round budget, the skill, the MCP servers. Two runs with the same [ask] asked the same question, so their attempts can be compared and reused.
 * [expect] covers how an attempt is checked: the expectations and the grader's own version. A change there needs no model: the kept attempts are graded again ([EvalRegrade]).
 *
 * Both are built from an explicit list of fields, never from the whole serialized case, so a field added to [EvalCase] later changes no hash until it is added here on purpose.
 */
object CaseKeys {
    /**
     * The version of the grading code: [EvalGrader], [EvalRunner.score], [EvalRunner.skillResult], [EvalJudge]'s prompt. Raise it when the same attempt would get another verdict.
     * Saved runs are then graded again from their attempts, not deleted.
     */
    const val GRADER_VERSION = 1

    private val json = Json { encodeDefaults = true }
    /** For [expect]: a field at its default is left out, so a new expectation field (such as `answerLacks`) changes the hash only of the cases that use it. */
    private val sparse = Json { encodeDefaults = false }

    fun ask(case: EvalCase): String = sha(buildJsonObject {
        put("level", case.level)
        put("prompt", case.prompt)
        put("fixture", JsonArray(case.fixture.entries.sortedBy { it.key }.map { JsonArray(listOf(JsonPrimitive(it.key), JsonPrimitive(it.value))) }))
        put("then", JsonArray(case.then.map { JsonPrimitive(it) }))
        put("askReply", case.askReply)
        put("code", case.code)
        put("skill", case.skill)
        put("attach", case.attach)
        put("network", case.network)
        put("mode", case.mode)
        put("source", case.source)
        put("mcp", json.encodeToJsonElement(ListSerializer(com.arcana.brain.core.mcp.McpServerConfig.serializer()), case.mcp))
        // these two live in `expect` but change the run itself: the approvals answer the model's questions, the budget takes its tools away
        put("approve", JsonArray(case.expect.approve.sorted().map { JsonPrimitive(it) }))
        put("maxRounds", case.expect.maxRounds)
        // the time limit cuts the run off too; left out at its default, so the cases without one keep their hash
        if (case.expect.minutes > 0) put("minutes", case.expect.minutes)
    }.toString())

    fun expect(case: EvalCase): String = sha(sparse.encodeToString(EvalExpect.serializer(), case.expect) + "|minCalls ${case.minCalls}|grader $GRADER_VERSION")

    /** The cases' fingerprint for a run ([EvalRun.suiteHash]): both hashes of every case, in id order. Replaces the old whole-case hash and its list of fields left out. */
    fun suite(cases: List<EvalCase>): String = sha(cases.sortedBy { it.id }.joinToString("\n") { "${it.id} ${ask(it)} ${expect(it)}" })

    internal fun sha(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(8).joinToString("") { "%02x".format(it) }
}
