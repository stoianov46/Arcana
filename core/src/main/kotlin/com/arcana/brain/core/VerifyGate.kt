package com.arcana.brain.core

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The completion gate (proposal 0016, phase 3; on while a Working folder is set, switch: *Check after changes*). A coding turn that changed files and ends without a passing check after the last change is sent back once with a plain reminder
 * (the model may still say why it cannot run the checks). The harness never trusts "it works"; it only looks at what ran: an edit or write that went through, and a command that looks like a check
 * (the project's own commands, or a word such as test, build, lint, tsc, pytest) that ended with exit code 0.
 */
object VerifyGate {
    /**
     * The whole reminder, changeable in Settings → Prompts; `{files}` is where the changed files go. A changed text without it, or starting with it, gets the files at its end: the
     * reminder is recognised in a chat by its first words, so it must not start with them. No command is named: the text has to fit any project, and the coding rules list its commands.
     */
    val PROMPT: String
        get() {
            val t = PromptCatalog.text("verify-reminder", PROMPT_DEFAULT)
            return if (t.substringBefore(FILES).isNotBlank() && FILES in t) t else t.replace(FILES, "").trim() + " Changed: $FILES."
        }
    const val PROMPT_DEFAULT = "You changed files in this turn, but no check has passed since the last change ({files}). If these changes can affect how the project works, run its checks (tests, build or lint) " +
        "and fix what fails, or say why you can't. If they can't (docs, notes, a script nothing uses), run nothing and say so. Then give your final report."
    private const val FILES = "{files}"

    private val CHANGES = setOf("edit_file", "write_file", "move_path", "delete_path")
    private val CHECKY = Regex("""(?i)\b(test|tests|pytest|jest|vitest|mocha|build|compile|tsc|lint|eslint|ruff|mypy|clippy|check|verify|vet|gradlew?|mvn|cargo\s+(test|build|check)|go\s+(test|build|vet)|make)\b""")

    /**
     * True when [path] as the model wrote it is in [project] and is not a note of the [vault]. A relative path means what it means to the file tools ([FileAccess.resolve]): the project first, then the
     * vault when the file (or, once it was deleted or moved away, its folder) is only there. `~/…` and absolute paths must start with the project.
     */
    internal fun insideProject(path: String, project: java.nio.file.Path, vault: java.nio.file.Path? = null): Boolean {
        val p = path.trim()
        val home = System.getProperty("user.home")
        val abs = when {
            p == "~" || p.startsWith("~/") -> java.nio.file.Path.of(home, p.removePrefix("~").trimStart('/'))
            p.startsWith("/") -> java.nio.file.Path.of(p)
            vault != null && onlyInVault(p, project, vault) -> vault.resolve(p)
            else -> project.resolve(p)
        }.toAbsolutePath().normalize()
        val note = vault != null && abs.startsWith(vault.toAbsolutePath().normalize()) && abs.toString().endsWith(".md", ignoreCase = true)
        return !note && abs.startsWith(project.toAbsolutePath().normalize())
    }

    private fun onlyInVault(path: String, project: java.nio.file.Path, vault: java.nio.file.Path): Boolean {
        fun there(root: java.nio.file.Path, p: java.nio.file.Path) = java.nio.file.Files.exists(root.resolve(p))
        val p = java.nio.file.Path.of(path)
        if (there(project, p)) return false
        return there(vault, p) || p.parent?.let { !there(project, it) && there(vault, it) } == true
    }

    fun isNudge(text: String) = text.startsWith(PROMPT.substringBefore(FILES).take(60))

    fun isCheck(command: String, projectCommands: Collection<String>): Boolean {
        val c = command.trim()
        return projectCommands.any { it.isNotBlank() && c.contains(it) } || CHECKY.containsMatchIn(c)
    }

    /**
     * The reminder for the turn that ends [messages], or null when there is nothing to say: no file was changed in this turn, or a check passed after the last change. The turn starts at the last
     * message of the user that is not one of Arcana's own reminders.
     */
    fun reminder(messages: List<ChatMessage>, projectCommands: Collection<String>, project: java.nio.file.Path? = null, vault: java.nio.file.Path? = null): String? {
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
                            if (project == null || insideProject(path, project, vault)) { changed += path; unverified = true }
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
        return PromptCatalog.fill(PROMPT, "files" to shown)
    }
}
