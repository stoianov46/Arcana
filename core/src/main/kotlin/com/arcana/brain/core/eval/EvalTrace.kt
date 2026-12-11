package com.arcana.brain.core.eval

import com.arcana.brain.core.ChatMessage
import java.nio.file.Files
import java.nio.file.Path

/**
 * The whole conversation of a failed case, kept as a Markdown file next to the run (`<vault>/.arcana/evals/traces/<run>/<case>-<n>.md`): every message, the model's thoughts, each tool
 * call with its arguments and what it returned, and why it failed. A failure can then be read instead of run again. Only the last [KEEP] runs keep their traces.
 */
object EvalTrace {
    const val KEEP = 20
    private const val RESULT_LIMIT = 6_000

    fun markdown(case: EvalCase, run: Int, runs: Int, messages: List<ChatMessage>, detail: String, passed: Boolean = false): String = buildString {
        appendLine("# ${case.id}${if (runs > 1) " · run $run of $runs" else ""}")
        appendLine(); appendLine("**${if (passed) "Passed" else "Failed"}:** $detail"); appendLine()
        for (m in messages) {
            when (m.role) {
                "system" -> { appendLine("## System"); appendLine(); appendLine(m.content.trim()) }
                "user" -> { appendLine("## User"); appendLine(); appendLine(m.content.trim()) }
                "assistant" -> {
                    appendLine("## Model")
                    if (m.thinking.isNotBlank()) { appendLine(); appendLine("<details><summary>thinking (${m.thinking.length} characters)</summary>"); appendLine(); appendLine(m.thinking.trim()); appendLine(); appendLine("</details>") }
                    if (m.content.isNotBlank()) { appendLine(); appendLine(m.content.trim()) }
                    m.toolCalls.forEach { c -> appendLine(); appendLine("→ `${c.function.name}` `${c.function.arguments}`") }
                }
                "tool" -> { appendLine("## Tool ${m.toolName.orEmpty()}"); appendLine(); appendLine("```"); appendLine(m.content.let { if (it.length > RESULT_LIMIT) it.take(RESULT_LIMIT) + "\n… (cut)" else it }.trim()); appendLine("```") }
                else -> { appendLine("## ${m.role}"); appendLine(); appendLine(m.content.trim()) }
            }
            appendLine()
        }
    }

    /** Writes the trace of run [run] of [case] into [dir]; the file, or null when it could not be written. */
    fun write(dir: Path, case: EvalCase, run: Int, runs: Int, messages: List<ChatMessage>, detail: String, passed: Boolean = false): Path? = runCatching {
        Files.createDirectories(dir)
        val file = dir.resolve("${case.id.replace(Regex("[^A-Za-z0-9._-]+"), "_")}${if (runs > 1) "-$run" else ""}.md")
        Files.writeString(file, markdown(case, run, runs, messages, detail, passed)); file
    }.getOrNull()

    /** The traces folder of the runs in [root] (`.../traces`): keeps the newest [KEEP] run folders and removes the rest. */
    fun prune(root: Path) {
        if (!Files.isDirectory(root)) return
        val runs = Files.list(root).use { s -> s.filter { Files.isDirectory(it) }.toList() }.sortedByDescending { it.fileName.toString() }
        runs.drop(KEEP).forEach { delete(it) }
    }

    fun delete(dir: Path) { runCatching { Files.walk(dir).use { s -> s.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } } } }
}
