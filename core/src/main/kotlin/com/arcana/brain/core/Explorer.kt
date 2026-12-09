package com.arcana.brain.core

import com.arcana.brain.core.eval.EvalModel
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.json.putJsonArray

/**
 * The **explore sub-agent** (proposal 0016, phase 9): a second, short tool loop that only reads. The main model hands it a question about the project ("where is the login handled, and what calls it?"),
 * it searches and reads in a context of its own, and only its short report comes back. That keeps the main context free of file dumps (the cost 0014 measured: re-reading is most of a long run) and
 * saves the main model the rounds. It cannot change anything: only the tools in [ALLOWED] run, whatever it asks for.
 */
object Explorer {
    /** The only tools the explorer may call: all of them read. */
    val ALLOWED = setOf("list_dir", "find_files", "grep_files", "read_file", "cat", "find_symbol", "search_files", "git_status", "git_log", "git_diff")

    const val MAX_STEPS = 10
    private const val RESULT_CHARS = 6_000

    val PROMPT: String get() = PromptCatalog.text("explore-system", PROMPT_DEFAULT)
    const val PROMPT_DEFAULT = "You are an explorer of a code project. You only read: you cannot change anything or run commands. You are given one question. Find the answer with as few tool calls as you can: " +
        "find_symbol for where something is defined, grep_files for where it is used, find_files and list_dir for the layout, read_file (with start_line and end_line for a long file) for the details. " +
        "Do not read what you do not need. When you know, write the report: the answer first in one or two sentences, then the evidence as a list of `path:line  what is there`, then anything that stayed unclear. " +
        "Copy paths, names and line numbers exactly. No code blocks longer than five lines, no advice about what to change unless the question asked for it."

    /** The definitions of [box] cut to what the explorer may use. */
    fun definitions(box: ToolBox): JsonArray = JsonArray(box.definitions().filter { d ->
        ((d as? JsonObject)?.get("function") as? JsonObject)?.get("name")?.let { (it as? JsonPrimitive)?.contentOrNull } in ALLOWED
    })

    /**
     * Runs the explorer on [task] with [model] and the read tools of [box] (a toolbox made for the project); returns its report, or a text starting with `Error:`. [onStep] is told about each tool call
     * (for a status line). Never throws for a failure of a tool: the model reads the error and goes on.
     */
    fun run(model: EvalModel, box: ToolBox, task: String, maxSteps: Int = MAX_STEPS, onStep: (String) -> Unit = {}): String {
        require(task.isNotBlank()) { "Give the question to explore." }
        val tools = definitions(box)
        val messages = mutableListOf(ChatMessage.system(PROMPT + box.describe()), ChatMessage.user(task.trim()))
        var calls = 0
        repeat(maxSteps) {
            val reply = model.chat(messages, tools)
            if (reply.calls.isEmpty()) return reply.content.trim().ifEmpty { "Error: the explorer returned nothing." }.let { report(it, calls) }
            messages += ChatMessage.assistantCalls(reply.content, reply.calls)
            for (call in reply.calls) {
                calls++
                onStep("${call.name} ${call.arguments.values.firstOrNull()?.let { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()}".trim().take(80))
                val result = if (call.name !in ALLOWED) "Error: the explorer can only read (${ALLOWED.joinToString()}); ${call.name} is not available."
                else box.execute(call).let { if (it.length > RESULT_CHARS) it.take(RESULT_CHARS) + "\n… (${it.length} characters; read a part with start_line and end_line)" else it }
                messages += ChatMessage.toolResult(call.name, result)
            }
        }
        // out of steps: ask for the report from what it has, with no tools to call
        messages += ChatMessage.user("That is all the exploring there is room for. Write the report now from what you found, and say what you did not get to.")
        val last = model.chat(messages, JsonArray(emptyList()))
        return last.content.trim().ifEmpty { "Error: the explorer ran out of steps without a report." }.let { report(it, calls) }
    }

    private fun report(text: String, calls: Int) = if (text.startsWith("Error:")) text else "Explorer report ($calls tool call${if (calls == 1) "" else "s"}):\n$text"
}

/** The chat tool with which the main model hands a question about the project to the explorer; the chat answers it (`ChatSession.exploreCall`). Offered when a Working folder is set. */
const val EXPLORE = "explore"

val EXPLORE_DEFINITION: JsonObject = buildJsonObject {
    put("type", "function")
    putJsonObject("function") {
        put("name", EXPLORE)
        put("description", "Ask a read-only explorer a question about the project and get a short report with paths and line numbers. It searches and reads in a context of its own, so nothing it reads fills yours. " +
            "Use it for a question that needs several searches and reads (where is X handled, what calls Y, how is Z structured) BEFORE you start changing files; for one known file just read_file. " +
            "Example: explore(question: \"Where are orders validated, and which tests cover it?\").")
        putJsonObject("parameters") {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("question") { put("type", "string"); put("description", "What you need to know about the project, complete in itself: the explorer does not see this conversation") }
            }
            putJsonArray("required") { add(JsonPrimitive("question")) }
        }
    }
}
