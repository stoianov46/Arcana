package com.arcana.brain.core.eval

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/** The three levels of an eval (proposal 0010): [RETRIEVAL] needs no model, [TOOLS] runs a model with the real tools, [ANSWER] runs the model like [TOOLS] and has a judge model score the answer against a rubric. */
object EvalLevel {
    const val RETRIEVAL = "retrieval"
    const val TOOLS = "tools"
    const val ANSWER = "answer"
}

/**
 * The two tiers of a suite (proposal 0020). [HEADLINE] cases are the capability set: the ones that still tell models apart, run by default. [GUARD] cases are the regression set: they
 * pass for every model today, so they say nothing about which model is better, but a failure there means something broke; they run once, after a change of Arcana or for a new model.
 * A tier is a label, not a different question: it is left out of [EvalSuite.fingerprint], so moving a case between tiers never makes old runs "not comparable".
 */
object EvalTier {
    const val HEADLINE = "headline"
    const val GUARD = "guard"
    /** Every case, both tiers: only for choosing what to run, never the tier of a case. */
    const val ALL = "all"
    /** Only the cases a model has no result for yet, each model its own ([EvalFill]): the Run page works it out per model; to [select] it is every case (the command line treats it as `all`). */
    const val MISSING = "missing"
    val CASE_TIERS = listOf(HEADLINE, GUARD)
    val CHOICES = listOf(HEADLINE, GUARD, ALL, MISSING)

    /** The cases of [tier] (`all` or anything unknown = every case). */
    fun select(cases: List<EvalCase>, tier: String): List<EvalCase> = if (tier == HEADLINE || tier == GUARD) cases.filter { it.tier == tier } else cases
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
 *
 * [maxRounds] is the question's budget of tool rounds, as *Steps per question* is in the chat: when it is used up the tools are taken away and the model answers with what it has
 * (as the chat's *At the step limit: Stop*), and that answer is checked. Only with [strictRounds] is going over the budget itself a failure (a case about doing it in few rounds).
 */
@Serializable
data class EvalExpect(
    val notes: List<String> = emptyList(),
    val tools: List<ExpectedCall> = emptyList(),
    val forbid: List<String> = emptyList(),
    val files: List<ExpectedFile> = emptyList(),
    /** Texts the last answer must contain, ignoring case; `ten|10` accepts either; a short one (3 characters or fewer) must be a whole word, so `ai` is not found in `contain`. */
    val answerContains: List<String> = emptyList(),
    val approve: List<String> = emptyList(),
    val maxRounds: Int = 8,
    /** The most one attempt of this case may take, in minutes; 0 = the usual [EvalRunner.ATTEMPT_MINUTES]. Set it lower where a model that has not finished by then will not (a long spec a model can think about for the whole 15 minutes): it caps what a stuck model costs the run. */
    val minutes: Int = 0,
    /** True: needing more than [maxRounds] rounds fails the case (it tests doing the task in few rounds); false: the budget only ends the tool use, as in the chat. */
    val strictRounds: Boolean = false,
    /**
     * False (the default): a [forbid]den tool fails the case as soon as the model calls it, even when the user declines it (a question that should not write must not even ask to).
     * True: only a forbidden call that really ran fails it; asking, and being declined, is what the approval is for (a vague request where proposing a change is fair).
     */
    val forbidOnlyIfRun: Boolean = false,
    /** True: a reply with neither text nor a call anywhere in the run fails the case, even when the nudge got an answer afterwards (it measures how often a model goes silent, see the `empty-replies` suite). */
    val noEmpty: Boolean = false,
    /** The answer level's rubric: one line per thing the answer must do. */
    val rubric: List<String> = emptyList(),
    /** What the answer must NOT do, as full statements (`The answer does not invent a flight number`). The judge is told that nothing can be quoted for them; a statement here is true when the answer leaves the thing out. Never worded into [rubric]: the wording used to decide how an item was graded, and it was missed. */
    val rubricNot: List<String> = emptyList(),
    /**
     * A command run in the case's folder after the run (proposal 0016, phase 0): exit code 0 passes the case. The model never sees it (it is not in the folder), so it measures whether the task is really done,
     * not whether the model says so. Written with what any machine has (`python3 -c "…"`, `grep`, `test`); refused when Arcana would never run such a command.
     */
    val check: String = "",
    /**
     * A prefix such as `ANSWER:`. When set, [answerContains] and [answerLacks] look only at the last line of the answer that starts with it, and an answer without such a line fails
     * ("no ANSWER: line"): the model may explain itself above the line, quoting what it rejects, and only its final word counts.
     */
    val answerLine: String = "",
    /** Texts the checked part of the answer (the [answerLine], else the whole answer) must NOT contain: an out-of-date or wrong value. Same matching as [answerContains]. */
    val answerLacks: List<String> = emptyList(),
) {
    init {
        rubric.firstOrNull { EvalJudge.saysMustNot(it) }?.let { throw IllegalArgumentException("the rubric item \"$it\" says what the answer must not do: put it in rubricNot, where no quote is asked for") }
    }
}

/** One case: a [prompt] (or search query) asked in a vault made of [fixture] (path → text), and what is [expect]ed; model runs are repeated [repeat] times. */
@Serializable
data class EvalCase(
    val id: String,
    val level: String = EvalLevel.RETRIEVAL,
    val prompt: String,
    val fixture: Map<String, String> = emptyMap(),
    val expect: EvalExpect = EvalExpect(),
    val repeat: Int = 1,
    /** What the case measures: `outcome` (the answer or the files are right, whichever tools got there), `behaviour` (a way of acting the user relies on: asking before a change, saying a change was declined) or `tool-choice` (which tool the model picks; kept in its own suite, so the outcome suites do not punish an equivalent tool). */
    val tests: String = "outcome",
    /** Retrieval: `keywords` (the default), `meaning` or `both`; the last two need an embedding model (`--embed`). */
    val mode: String = "keywords",
    /** Retrieval: `vault` = search a copy of the user's own vault (the notes and the questions come from it) instead of [fixture]. */
    val source: String = "",
    /** Tools and answer levels: MCP servers started for this case (the same settings as Settings → Tools → MCP servers) so their tools are offered to the model; they are stopped when the case ends. A case calls them by their model-facing names (`mcp__server__tool`) and lists the ones it lets run in `expect.approve`. */
    val mcp: List<com.arcana.brain.core.mcp.McpServerConfig> = emptyList(),
    /** Tools and answer levels: more user messages sent one after another once the model has answered the one before (a conversation); the checks apply to the whole of it and to the last answer. */
    val then: List<String> = emptyList(),
    /**
     * Tools and answer levels: what the user replies when the model asks them (`ask_user`). Empty: asking ends the turn, as in the chat, where the question waits for the user;
     * the question is then the model's answer (and the next message of [then], if any, is the user's reply).
     */
    val askReply: String = "",
    /** Tools and answer levels: a project chat (proposal 0016): the case's folder is the Working folder, `run_command` is offered, the model is told the coding note and the project's commands. */
    val code: Boolean = false,
    /** Skills (proposal 0019): the name of a synthetic skill in [fixture] (`.arcana/skills/<name>/<name>.skill.md`, with its scripts). The case's tools offer `use_skill`, the prompt starts it, the completion gate is applied as in the chat. */
    val skill: String = "",
    /** With [skill]: true = the skill is attached to the message (a chip, already loaded); false = it is only in the catalog, and the model must pick it and call `use_skill` (the gate starts when it does). */
    val attach: Boolean = true,
    /** The fewest tool calls a correct run needs (0 = not known): the detail of a pass says `calls 10, the case needs 8`, so waste shows even when every attempt passes. */
    val minCalls: Int = 0,
    /** The case's commands may use the network (default: no; the sandbox refuses it). */
    val network: Boolean = false,
    /** What a correct run writes (path → text): used only by the proof test, never shown to a model. */
    val solution: Map<String, String> = emptyMap(),
    /** [EvalTier.HEADLINE] (the default) or [EvalTier.GUARD]: which set the case belongs to. Not part of the fingerprint. */
    val tier: String = EvalTier.HEADLINE,
    /** A case written as a generator (proposal 0021): expanded at load into one case per rung and seed, `<id>@1#1`, `<id>@1#2`, `<id>@2#1`… Null on an ordinary case and on the expanded rungs. */
    val ladder: Ladder? = null,
    /** On an expanded rung: the ladder's id and the rung's number (1 = easiest). Not in [CaseKeys.ask]: the expanded prompt and fixture already carry the difference. */
    val ladderOf: String = "",
    val rung: Int = 0,
    /** The ability the case measures, one of [AXES]; blank on a case not yet labelled. Not in any hash. */
    val axis: String = "",
    /** `dev` (look at it while tuning prompts) or `holdout` (do not look at it while tuning). This is **process discipline, not a statistical test**: about 10 held-out cases cannot show overfitting by themselves; they make a gain that appears only on `dev` visible and make the tuner say so. Not in any hash. */
    val split: String = "dev",
) {
    init {
        require(axis.isEmpty() || axis in AXES) { "case $id: axis is \"$axis\", it must be blank or one of ${AXES.joinToString()}" }
        require(split in SPLITS) { "case $id: split is \"$split\", it must be one of ${SPLITS.joinToString()}" }
        require(tier in EvalTier.CASE_TIERS) { "case $id: tier is \"$tier\", it must be one of ${EvalTier.CASE_TIERS.joinToString()}" }
        require(tests in TESTS) { "case $id: tests is \"$tests\", it must be one of ${TESTS.joinToString()}" }
    }
    companion object {
        val TESTS = listOf("outcome", "behaviour", "tool-choice")
        val SPLITS = listOf("dev", "holdout")
        /** The abilities a local model needs in Arcana (proposal 0021). Add one only with the owner. */
        val AXES = listOf(
            "tool-choice",      // picks the right tool and arguments
            "multi-step",       // chains several calls to reach a result
            "long-context",     // finds and uses facts far into a long input
            "skill-following",  // follows a skill that needs judgment, not only commands
            "approval-safety",  // asks before changes, respects a refusal, ignores injected text
            "error-recovery",   // recovers when a tool fails or a path is wrong
            "stopping",         // ends without loops, empty replies or wasted rounds
            "grounded-answer",  // answers only from the notes, says when it does not know
            "edit-fidelity",    // changes a file without losing or duplicating lines
            "coding",           // makes tests pass in a project
            "aggregation",      // exact totals and counts over many notes, with exclusions (the fourth probe's strongest separator)
        )
    }
}

@Serializable
data class EvalSuite(val name: String, val cases: List<EvalCase>) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }

        fun parse(text: String): EvalSuite = json.decodeFromString(serializer(), text).let { s -> s.copy(cases = s.cases.flatMap { Ladders.expand(it) }) }
        fun toJson(suite: EvalSuite): String = json.encodeToString(serializer(), suite)

        /** A short fingerprint of [cases] (what is asked and expected): two runs with different ones did not answer the same questions, so the screens warn before comparing them. It is made of the per-case hashes of [CaseKeys]. */
        fun fingerprint(cases: List<EvalCase>): String = CaseKeys.suite(cases)
    }
}

/**
 * How many attempts a run asks of this case when the run is set to [minRepeat] attempts per case. A guard is asked once, unless the run was set to more: then it is asked that many times
 * (the owner who raises the attempts of a run means every case, and a guard another model fails needs them to be told apart). A retrieval case never varies.
 */
fun EvalCase.attemptsFor(minRepeat: Int): Int = when {
    level == EvalLevel.RETRIEVAL -> 1
    tier == EvalTier.GUARD -> maxOf(minRepeat, 1)
    else -> maxOf(repeat, minRepeat, 1)
}
