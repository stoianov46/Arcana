package com.arcana.brain.core.eval

/** An eval case in plain words, for a screen: what is asked, in which vault, and what the case checks (proposal 0010). Pure, so it is tested. */
object EvalExplain {
    /** The vault the case runs in: its notes, a copy of the user's own, or an empty one. */
    fun vault(case: EvalCase): String = when {
        case.source == "vault" -> "a copy of your own vault (Markdown only, hidden folders left out)"
        case.fixture.isEmpty() -> "an empty temporary vault"
        else -> "a temporary vault with ${case.fixture.size} note${if (case.fixture.size == 1) "" else "s"}: " + case.fixture.keys.sorted().joinToString(", ")
    }

    /** What kind of case it is and how it is judged, in a sentence. */
    fun kind(case: EvalCase): String = when (case.level) {
        EvalLevel.RETRIEVAL -> "retrieval: searches by ${case.mode}; no chat model is asked"
        EvalLevel.TOOLS -> "tool use: the model works with the real tools; scored by code from the calls it makes"
        EvalLevel.ANSWER -> "answer: the model works with the real tools, then a judge model grades the answer against a rubric and must quote its evidence"
        else -> case.level
    } + when (case.tests) {
        "behaviour" -> " · measures a way of acting the user relies on"
        "tool-choice" -> " · measures which tool the model picks (its own suite: the outcome suites do not punish an equivalent tool)"
        else -> " · measures the outcome, by whichever tools got there"
    }

    private fun quoted(items: List<String>) = items.joinToString(", ") { "\"$it\"" }

    /** What the case checks, one plain sentence each. */
    fun expectations(case: EvalCase): List<String> = buildList {
        val e = case.expect
        if (case.then.isNotEmpty()) add("A conversation: after each answer, the next message is sent: " + case.then.joinToString(", then ") { "\"$it\"" } + ". The checks cover all of it; the answer checked is the last one.")
        if (case.level == EvalLevel.RETRIEVAL) e.notes.firstOrNull()?.let { add("The note $it must be among the first 5 results for the query (the score is 1 divided by its rank).") }
        for (call in e.tools) {
            val names = call.name.split('|').joinToString(" or ")
            add("Must call $names" + if (call.args.isEmpty()) "." else " with " + call.args.entries.joinToString(" and ") { (k, v) -> "$k containing \"$v\"" } + ".")
        }
        if (e.forbid.isNotEmpty()) add("Must not call: ${e.forbid.joinToString(", ")}" + if (e.forbidOnlyIfRun) " (asking and being declined is allowed; only a call that runs fails)." else " (not even to ask).")
        if (case.level != EvalLevel.RETRIEVAL) add(if (e.approve.isEmpty()) "Every question \"may I?\" from a tool is refused, as a user who allowed nothing would." else "Questions \"may I?\" are answered yes only for: ${e.approve.joinToString(", ")}; every other tool that asks is refused.")
        for (f in e.files) add(if (f.absent) "The file ${f.path} must NOT exist afterwards (a refused write leaves nothing)." else "The file ${f.path} must exist afterwards" + (if (f.contains.isNotEmpty()) " and contain \"${f.contains}\"." else "."))
        if (e.check.isNotBlank()) add("A hidden check runs in the folder afterwards and must exit with 0 (the model never sees it): ${e.check.take(160)}")
        if (case.code) add("Run as a project chat: the folder is the Working folder, run_command is offered, the coding note and the project's commands are in the prompt.")
        if (e.answerContains.isNotEmpty()) add("The answer must contain ${quoted(e.answerContains)} (any case).")
        e.rubric.forEachIndexed { i, r -> add("Judge ${i + 1}: $r") }
        e.rubricNot.forEachIndexed { i, r -> add("Judge ${e.rubric.size + i + 1} (left out, nothing to quote): $r") }
        if (case.level != EvalLevel.RETRIEVAL) add(if (e.strictRounds) "At most ${e.maxRounds} steps of tool use: more fails the case." else "A budget of ${e.maxRounds} steps of tool use, as Steps per question in the chat: then the tools are taken away and the model answers with what it has.")
        if (case.level != EvalLevel.RETRIEVAL) add(if (case.askReply.isEmpty()) "If the model asks the user (ask_user), its question is its answer: the turn waits for the user, as in the chat." else "If the model asks the user, the user replies: \"${case.askReply}\".")
        if (case.mcp.isNotEmpty()) add("MCP servers started for this case: " + case.mcp.joinToString(", ") { "${it.name} (${it.commandLine})" } + ".")
        if (case.repeat > 1) add("Run ${case.repeat} times; it passes only if every run passes (a small model varies).")
        if (isEmpty()) add("No expectation is written for this case.")
    }

    /** `3.` of 16, the id and a first line of the prompt. */
    fun title(case: EvalCase, width: Int = 70): String = "${case.id}  ${case.prompt.replace(Regex("\\s+"), " ").take(width)}"
}
