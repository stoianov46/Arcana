package com.arcana.brain.core.eval

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The three levels of an eval (proposal 0010): [RETRIEVAL] needs no model, [TOOLS] runs a model with the real tools, [ANSWER] runs the model like [TOOLS] and has a judge model score the answer against a rubric. */
object EvalLevel {
    const val RETRIEVAL = "retrieval"
    const val TOOLS = "tools"
    const val ANSWER = "answer"
}

/** A tool call the case expects: the tool's [name] (`a|b` accepts either of two equivalent tools) and, for each of [args], a text its argument must contain (any case). */
@Serializable
data class ExpectedCall(val name: String, val args: Map<String, String> = emptyMap())

/** A file (a path relative to the case's vault, or a bare file name found in any folder) that must exist after the run and contain [contains], or (with [absent]) must not exist. */
@Serializable
data class ExpectedFile(val path: String, val contains: String = "", /** True: the file must NOT exist (a refused write left nothing behind). */ val absent: Boolean = false)

/**
 * What a case expects. Retrieval: [notes] (the first is the one that should come first). Tools: [tools] that must be called, [forbid]den tools, [files] that must exist, [answerContains],
 * and [maxRounds]. [approve] names the tools whose approval question is answered *yes*; every other question is answered *no*, as a user who allowed only that would.
 */
@Serializable
data class EvalExpect(
    val notes: List<String> = emptyList(),
    val tools: List<ExpectedCall> = emptyList(),
    val forbid: List<String> = emptyList(),
    val files: List<ExpectedFile> = emptyList(),
    val answerContains: List<String> = emptyList(),
    val approve: List<String> = emptyList(),
    val maxRounds: Int = 8,
    /** The answer level's rubric: one line per thing the answer must do. */
    val rubric: List<String> = emptyList(),
)

/** One case: a [prompt] (or search query) asked in a vault made of [fixture] (path → text), and what is [expect]ed; model runs are repeated [repeat] times. */
@Serializable
data class EvalCase(
    val id: String,
    val level: String = EvalLevel.RETRIEVAL,
    val prompt: String,
    val fixture: Map<String, String> = emptyMap(),
    val expect: EvalExpect = EvalExpect(),
    val repeat: Int = 1,
    /** Retrieval: `keywords` (the default), `meaning` or `both`; the last two need an embedding model (`--embed`). */
    val mode: String = "keywords",
    /** Retrieval: `vault` = search a copy of the user's own vault (the notes and the questions come from it) instead of [fixture]. */
    val source: String = "",
    /** Tools and answer levels: MCP servers started for this case (the same settings as Settings → Tools → MCP servers) so their tools are offered to the model; they are stopped when the case ends. A case calls them by their model-facing names (`mcp__server__tool`) and lists the ones it lets run in `expect.approve`. */
    val mcp: List<com.arcana.brain.core.mcp.McpServerConfig> = emptyList(),
    /** Tools and answer levels: more user messages sent one after another once the model has answered the one before (a conversation); the checks apply to the whole of it and to the last answer. */
    val then: List<String> = emptyList(),
)

@Serializable
data class EvalSuite(val name: String, val cases: List<EvalCase>) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }

        fun parse(text: String): EvalSuite = json.decodeFromString(serializer(), text)
        fun toJson(suite: EvalSuite): String = json.encodeToString(serializer(), suite)

        /** A short fingerprint of [cases] (what is asked and expected): two runs with different ones did not answer the same questions, so the screens warn before comparing them. */
        fun fingerprint(cases: List<EvalCase>): String {
            val text = json.encodeToString(kotlinx.serialization.builtins.ListSerializer(EvalCase.serializer()), cases.sortedBy { it.id })
            return java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(6).joinToString("") { "%02x".format(it) }
        }
    }
}
