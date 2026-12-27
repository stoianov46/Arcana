package com.arcana.brain.core

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The completion gate (proposal 0016, phase 3; on while a Working folder is set, switch: *Check after changes*). A coding turn that changed files and ends without a passing check after the last change is sent back once with a plain reminder
 * (the model may still say why it cannot run the checks). The harness never trusts "it works"; it only looks at what ran: an edit or write that went through, and a command that looks like a check
 * (the project's own commands, or a word such as test, build, lint, tsc, pytest) that ended with exit code 0.
 */
object VerifyGate {
    /** The start of the reminder; what is left to check follows. Changeable in Settings → Prompts. */
    val PROMPT: String get() = PromptCatalog.text("verify-reminder", PROMPT_DEFAULT)
    const val PROMPT_DEFAULT = "You changed files in this turn, but no check has passed since the last change"

    private val CHANGES = setOf("edit_file", "write_file", "move_path", "delete_path")
    private val CHECKY = Regex("""(?i)\b(test|tests|pytest|jest|vitest|mocha|build|compile|tsc|lint|eslint|ruff|mypy|clippy|check|verify|vet|gradlew?|mvn|cargo\s+(test|build|check)|go\s+(test|build|vet)|make)\b""")

    /** True when [path] as the model wrote it is in [project]: a relative path means inside it (the project is the base of relative paths), `~/…` and absolute ones must start with it. */
    internal fun insideProject(path: String, project: java.nio.file.Path): Boolean {
        val p = path.trim()
        val home = System.getProperty("user.home")
        val abs = when {
            p == "~" || p.startsWith("~/") -> java.nio.file.Path.of(home, p.removePrefix("~").trimStart('/'))
            p.startsWith("/") -> java.nio.file.Path.of(p)
            else -> project.resolve(p)
        }.toAbsolutePath().normalize()
        return abs.startsWith(project.toAbsolutePath().normalize())
    }

    fun isNudge(text: String) = text.startsWith(PROMPT)

    fun isCheck(command: String, projectCommands: Collection<String>): Boolean {
        val c = command.trim()
        return projectCommands.any { it.isNotBlank() && c.contains(it) } || CHECKY.containsMatchIn(c)
    }

    /**
     * The reminder for the turn that ends [messages], or null when there is nothing to say: no file was changed in this turn, or a check passed after the last change. The turn starts at the last
     * message of the user that is not one of Arcana's own reminders.
     */
    fun reminder(messages: List<ChatMessage>, projectCommands: Collection<String>, project: java.nio.file.Path? = null): String? {
        val start = messages.indexOfLast { it.role == "user" && !Oracul.isArcanaPrompt(it.content) && !isNudge(it.content) && PromptCatalog.nudgeOf(it.content) == null && !Compaction.isSummary(it) }
        if (start < 0) return null
        val changed = LinkedHashSet<String>()
        var unverified = false
        var i = start + 1
        while (i < messages.size) {
            val m = messages[i]
            if (m.role == "assistant" && m.toolCalls.isNotEmpty()) {
                m.toolCalls.forEachIndexed { k, call ->
                    val result = messages.getOrNull(i + 1 + k)?.takeIf { it.role == "tool" }?.content.orEmpty()
                    when {
                        call.name in CHANGES && !result.startsWith("Error") -> {
                            val a = call.arguments
                            val path = (a["path"] as? JsonPrimitive)?.contentOrNull ?: (a["to"] as? JsonPrimitive)?.contentOrNull ?: (a["from"] as? JsonPrimitive)?.contentOrNull ?: call.name
                            if (project == null || insideProject(path, project)) { changed += path; unverified = true }
                        }
                        call.name == "run_command" && result.startsWith("exit code 0") &&
                            isCheck((call.arguments["command"] as? JsonPrimitive)?.contentOrNull.orEmpty(), projectCommands) -> unverified = false
                    }
                }
                i += 1 + m.toolCalls.size
            } else i++
        }
        if (changed.isEmpty() || !unverified) return null
        val shown = changed.take(5).joinToString(", ") + if (changed.size > 5) ", … (${changed.size} files)" else ""
        val how = if (projectCommands.isEmpty()) "run the project's build or tests now" else "run " + projectCommands.take(3).joinToString(" or ") { "`$it`" } + " now"
        return "$PROMPT ($shown). If what changed can affect how the project builds, runs or is tested, $how and fix what fails, or, if you cannot run them, say plainly why and what is unverified. " +
            "If only text that nothing runs or reads changed (a README, documentation, notes), do not run anything: just say so. Then give your final report."
    }
}
