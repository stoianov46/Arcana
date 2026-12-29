package com.arcana.brain.core

import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import com.arcana.brain.core.ToolBox.Companion.READ_LIMIT
import com.arcana.brain.core.ToolBox.Companion.LIST_LIMIT
import com.arcana.brain.core.ToolBox.Companion.FIND_LIMIT
import com.arcana.brain.core.ToolBox.Companion.GREP_LIMIT
import com.arcana.brain.core.ToolBox.Companion.GREP_LINE
import com.arcana.brain.core.ToolBox.Companion.RANGE_LINES
import com.arcana.brain.core.ToolBox.Companion.HIDDEN_SKIP
import com.arcana.brain.core.ToolBox.Companion.TREE_LIMIT
import com.arcana.brain.core.ToolBox.Companion.TREE_DEPTH
import com.arcana.brain.core.ToolBox.Companion.FIND_DEPTH
import com.arcana.brain.core.ToolBox.Companion.FIND_VISIT_LIMIT
import com.arcana.brain.core.ToolBox.Companion.FIND_SECONDS
import com.arcana.brain.core.ToolBox.Companion.FIND_SKIP
import com.arcana.brain.core.ToolBox.Companion.PREVIEW_LINES
import com.arcana.brain.core.ToolBox.Companion.PROJECT_FILES
import com.arcana.brain.core.ToolBox.Companion.PROJECT_NOTES_LIMIT
import com.arcana.brain.core.ToolBox.Companion.PROJECT_NOISE
import com.arcana.brain.core.ToolBox.Companion.MAX_DIFF_LINES
import com.arcana.brain.core.ToolBox.Companion.MAX_DIFF_BYTES
import com.arcana.brain.core.ToolBox.Companion.PROTECTED
import com.arcana.brain.core.ToolBox.Companion.FILE_TOOLS
import com.arcana.brain.core.ToolBox.Companion.schema
import com.arcana.brain.core.ToolBox.Companion.bool
import com.arcana.brain.core.ToolBox.Companion.str
import com.arcana.brain.core.ToolBox.Companion.int

// run_command and the read-only git tools. Split out of Tools.kt (proposal 0007, phase 3): extension functions of ToolBox, which offers them in `specs`.

internal fun ToolBox.shellTool() = ToolSpec(
    "run_command", "Run a shell command on the user's computer (macOS/Linux, the user's login shell) and get its exit code and output. For builds, tests, git and other tools. The user approves every command; it cannot wait for input, and it is stopped after the timeout. The answer starts with exit code N (0 = success); after a failed test run a digest: line names what failed. Example: run_command(command: \"./gradlew test\").",
    schema(
        *listOfNotNull(
        "command" to ("string" to "The command line, for example: ./gradlew test, or: git log --oneline -5"),
        "cwd" to ("string" to "Folder to run in: absolute, ~/…, or relative to $relativeTo. Must be inside an allowed folder. Default: $relativeTo"),
        "timeout_seconds" to ("integer" to "Stop after this many seconds (default ${ShellPolicy.DEFAULT_SECONDS}, at most ${ShellPolicy.MAX_SECONDS})"),
        "background" to ("boolean" to "true: start it and return at once with a job id, for a server or a watcher that keeps running; read it with job_output, end it with job_stop"),
        // not in an eval: a saved run must be asked with the same tools
        ("tag" to ("string" to "A short name for this try, when you are debugging or trying fixes: fix null check")).takeIf { !evalRun },
        ).toTypedArray(),
        required = listOf("command"),
    ),
    ToolRisk.Shell, { it.str("command") },
    preview = { a ->
        val seconds = (a.int("timeout_seconds") ?: ShellPolicy.DEFAULT_SECONDS).coerceIn(1, ShellPolicy.MAX_SECONDS)
        listOf("$ ${a.str("command")}", "in ${a.str("cwd").ifBlank { base?.toString() ?: "the first allowed folder" }}", "stops after ${seconds}s",
            "It runs with your user's rights and is NOT limited to the allowed folders.")
    },
) { a ->
    val command = a.str("command").trim().let { c -> fence?.let { RunFence.rebaseCommand(c, it) } ?: c }
    require(command.isNotEmpty()) { "Give the command to run." }
    ShellPolicy.blockedReason(command)?.let { throw IllegalArgumentException("Arcana never runs this kind of command: $it.") }
    val raw = a.str("cwd").ifBlank { "." }
    val dir = access.resolve(raw, base)
    requireExists(raw, dir)
    require(Files.isDirectory(dir)) { "$raw is a file, not a folder." }
    // in a git repository the command's own changes are noted, so /undo can take them back (GitCheckpoint)
    if (a.bool("background")) {
        val job = jobs.start(command, dir, jail, Compaction.tagOf(a))
        return@ToolSpec "Started job ${job.id}: $command\nIt keeps running. Read its output with job_output(id: ${job.id}) (wait_seconds: 5 waits for a first line), stop it with job_stop(id: ${job.id})."
    }
    // a jailed run (an eval) takes no git checkpoint: git would run with the real environment, and /undo is a chat feature
    val checkpoint = if (jail != null) null else runCatching { GitCheckpoint.take(dir) }.getOrNull()
    val out = runShell(command, dir, (a.int("timeout_seconds") ?: ShellPolicy.DEFAULT_SECONDS).coerceIn(1, ShellPolicy.MAX_SECONDS), live = { line -> jobs.live(command, line) }, jail = jail)
    jobs.live("", "")
    val changed = checkpoint?.let { runCatching { it.record(command, journal) }.getOrNull() }.orEmpty()
    if (changed.isEmpty()) out else out + "\n(this command changed ${changed.size} file${if (changed.size == 1) "" else "s"}: ${changed.take(5).joinToString(", ")}${if (changed.size > 5) ", …" else ""}; /undo can take that back)"
}

/** The read-only git tools: they run fixed git commands, so they can only look (changes go through run_command, which asks). */
internal fun ToolBox.gitTools(): List<ToolSpec> = listOf(gitDiffTool(), gitStatusTool(), gitLogTool(), gitCommitTool())

internal fun ToolBox.inRepo(a: JsonObject, command: String): String {
    val raw = a.str("cwd").ifBlank { "." }
    val dir = access.resolve(raw, base)
    requireExists(raw, dir)
    require(Files.isDirectory(dir)) { "$raw is a file, not a folder." }
    return runShell(command, dir, 30, jail = jail)
}

internal fun ToolBox.gitStatusTool() = ToolSpec(
    "git_status", "Show the state of a Git repository (`git status --short --branch`): the branch and which files are changed, staged or new. Read-only.",
    schema("cwd" to ("string" to "The repository folder: absolute, ~/…, or relative to $relativeTo. Must be inside an allowed folder. Default: $relativeTo")),
    ToolRisk.Read, { it.str("cwd").ifBlank { "(vault)" } },
) { a -> inRepo(a, "git --no-pager status --short --branch") }

internal fun ToolBox.gitLogTool() = ToolSpec(
    "git_log", "Show the latest commits of a Git repository (`git log`, one line each: short hash, date, author, subject). Read-only.",
    schema(
        "cwd" to ("string" to "The repository folder: absolute, ~/…, or relative to $relativeTo. Must be inside an allowed folder. Default: $relativeTo"),
        "limit" to ("integer" to "How many commits (default 10, at most 50)"),
        "path" to ("string" to "Only commits that touched this file or folder"),
    ),
    ToolRisk.Read, { listOf(it.str("cwd"), it.str("path")).filter { s -> s.isNotBlank() }.joinToString("  ") },
) { a ->
    val limit = (a.int("limit") ?: 10).coerceIn(1, 50)
    val path = a.str("path").trim()
    require('\'' !in path && '\n' !in path) { "That path cannot be used." }
    inRepo(a, "git --no-pager log --no-color -n $limit --date=short --pretty=format:'%h %ad %an  %s'" + (if (path.isEmpty()) "" else " -- '$path'"))
}

internal fun ToolBox.gitDiffTool() = ToolSpec(
    "git_diff", "Show what changed in a Git repository (`git diff`): the full patch, or just a summary or the changed file names. Read-only; use it to review changes before committing or to see what a file looked like before an edit.",
    schema(
        "cwd" to ("string" to "The repository folder: absolute, ~/…, or relative to $relativeTo. Must be inside an allowed folder. Default: $relativeTo"),
        "staged" to ("boolean" to "Show the staged changes (--staged) instead of the unstaged ones"),
        "summary" to ("string" to "Instead of the patch: `stat` (lines changed per file), `names` (only the changed file names) or `status` (names with A/M/D)"),
        "path" to ("string" to "Only this file or folder inside the repository"),
    ),
    ToolRisk.Read, { listOf(it.str("cwd"), it.str("path")).filter { s -> s.isNotBlank() }.joinToString("  ") },
    preview = { a -> listOf(gitDiffCommand(a), "in ${a.str("cwd").ifBlank { base?.toString() ?: "the first allowed folder" }}") },
) { a -> inRepo(a, gitDiffCommand(a)) }

/** The `git diff` command line for [a]. Only fixed flags and one quoted path go in, so it can only look. */
internal fun ToolBox.gitDiffCommand(a: JsonObject): String = buildString {
    append("git --no-pager diff --no-color --no-ext-diff --no-textconv")
    if (a.bool("staged")) append(" --staged")
    when (val summary = a.str("summary").trim()) {
        "" -> {}
        "stat" -> append(" --stat")
        "names" -> append(" --name-only")
        "status" -> append(" --name-status")
        else -> throw IllegalArgumentException("summary must be stat, names or status, not \"$summary\".")
    }
    val path = a.str("path").trim()
    if (path.isNotEmpty()) {
        require('\'' !in path && '\n' !in path) { "That path cannot be used." }
        append(" -- '").append(path).append("'")
    }
}

/**
 * `git_commit` (proposal 0016, phase 5): stage the given files (or all changes) and commit them. Always asks, in every mode. Git runs with an argument list, so the message and paths are never interpreted by a
 * shell. It never amends, never pushes, never skips hooks, and refuses secret files.
 */
internal fun ToolBox.gitCommitTool() = ToolSpec(
    "git_commit", "Commit changes in a Git repository: stages the listed files (or every changed file when none are listed) and commits them with your message. The user is asked every time. " +
        "Run git_diff first and check the tests pass. Write a short message in the imperative (\"Fix average of an empty list\"). It never amends, pushes or skips hooks. Example: git_commit(message: \"Add slugify\", files: [\"slug.py\", \"test_slug.py\"]).",
    commitSchema(relativeTo),
    ToolRisk.Write, { it.str("message").lineSequence().firstOrNull().orEmpty().take(80) },
    preview = { a ->
        val dir = runCatching { access.resolve(a.str("cwd").ifBlank { "." }, base) }.getOrNull()
        val files = filesOf(a)
        val status = dir?.let { Git.run(it, listOf("status", "--short") + if (files.isEmpty()) emptyList() else listOf("--") + files, 10)?.second }.orEmpty().lines().filter { it.isNotBlank() }
        listOf("Commit: ${a.str("message").lineSequence().firstOrNull().orEmpty()}") + trailerText().lines().filter { it.isNotEmpty() }.map { "Adds:   $it" } +
            (if (files.isEmpty()) "All changed files:" else "Files: ${files.joinToString(", ")}") + status.take(15)
    },
    alwaysAsk = true, confirmHeading = "Commit this?",
) { a ->
    val raw = a.str("cwd").ifBlank { "." }
    val dir = access.resolve(raw, base)
    requireExists(raw, dir)
    require(Files.isDirectory(dir)) { "$raw is a file, not a folder." }
    val message = a.str("message").trim()
    require(message.isNotEmpty()) { "Give a commit message." }
    val repo = Git.top(dir) ?: throw IllegalArgumentException("$raw is not inside a Git repository.")
    val files = filesOf(a)
    files.forEach { f -> require(!f.startsWith("-")) { "A file name cannot start with -: $f" }; require(!SecretFiles.isSecret(java.nio.file.Path.of(f))) { SecretFiles.refusal(f) } }
    val changed = Git.changedPaths(repo).orEmpty()
    val secret = changed.filter { SecretFiles.isSecret(java.nio.file.Path.of(it)) }
    val add = if (files.isEmpty()) Git.run(repo, listOf("add", "-A", "--") + listOf(".") + secret.map { ":(exclude)$it" }) else Git.run(repo, listOf("add", "--") + files)
    require(add != null && add.first == 0) { "git add failed: ${add?.second?.trim()?.take(300)}" }
    val commit = Git.run(repo, listOf("commit", "-m", withTrailer(message, trailerText())), 60) ?: throw IllegalArgumentException("git commit did not finish.")
    if (commit.first != 0) return@ToolSpec "git commit failed (exit code ${commit.first}):\n" + OutputDigest.cut(commit.second.trim(), 1500) + (if ("nothing to commit" in commit.second) "" else "\nNothing was pushed. Fix the cause and commit again.")
    val head = Git.run(repo, listOf("log", "-1", "--pretty=format:%h %s"), 5)?.second?.trim().orEmpty()
    "Committed $head" + (if (secret.isNotEmpty()) "\n(left out, secret files: ${secret.joinToString(", ")})" else "") + "\nNot pushed."
}

/** The co-author lines of this run: the setting split at each written `\n`, with `{model}` filled in. */
private fun ToolBox.trailerText(): String = trailerLines(commitTrailer, model)

internal fun trailerLines(setting: String, model: String): String =
    setting.split(Regex("""\\n|\n""")).map { it.replace("{model}", model).trim() }.filter { it.isNotEmpty() }.joinToString("\n")

/** [message] ending with the lines of [trailer] it does not have yet: nothing added when it is blank, and no blank line between them and other trailers. */
internal fun withTrailer(message: String, trailer: String): String {
    val text = message.trimEnd()
    val there = text.lines().map { it.trim().lowercase() }.toSet()
    val add = trailer.lines().filter { it.isNotBlank() && it.trim().lowercase() !in there }.joinToString("\n")
    if (add.isEmpty()) return text
    val last = text.split(Regex("\n\\s*\n"))
    val joins = last.size > 1 && last.last().lines().all { it.matches(Regex("[A-Za-z][A-Za-z-]*: .+")) }
    return text + (if (joins) "\n" else "\n\n") + add
}

private fun filesOf(a: JsonObject): List<String> =
    (a["files"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }.orEmpty()

private fun commitSchema(relativeTo: String): JsonObject {
    val base = schema(
        "message" to ("string" to "The commit message (first line up to about 70 characters)"),
        "cwd" to ("string" to "The repository folder: absolute, ~/…, or relative to $relativeTo. Default: $relativeTo"),
        required = listOf("message"),
    )
    val files = buildJsonObject {
        put("type", "array")
        put("description", "Paths to commit, relative to the repository. Leave empty to commit every changed file")
        putJsonObject("items") { put("type", "string") }
    }
    return JsonObject(base + ("properties" to JsonObject((base["properties"] as JsonObject) + ("files" to files))))
}

internal fun ToolBox.jobOutputTool() = ToolSpec(
    "job_output", "Read what a background job (started with run_command background: true) printed since you last read it, and whether it still runs or how it ended. Example: job_output(id: 1, wait_seconds: 5).",
    schema(
        "id" to ("integer" to "The job id from run_command"),
        "wait_seconds" to ("integer" to "If there is no new output, wait up to this many seconds for some (0 to 30, default 0)"),
        "all" to ("boolean" to "true: everything that is still kept, not only what is new"),
        required = listOf("id"),
    ),
    ToolRisk.Read, { "job ${it.int("id") ?: "?"}" },
) { a -> jobs.output(a.int("id") ?: throw IllegalArgumentException("Give the job id."), a.int("wait_seconds") ?: 0, a.bool("all")) }

internal fun ToolBox.jobStopTool() = ToolSpec(
    "job_stop", "Stop a background job and everything it started. Example: job_stop(id: 1).",
    schema("id" to ("integer" to "The job id from run_command"), required = listOf("id")),
    ToolRisk.Read, { "job ${it.int("id") ?: "?"}" },
) { a ->
    val id = a.int("id") ?: throw IllegalArgumentException("Give the job id.")
    if (jobs.stop(id)) "Stopped job $id.\n" + jobs.output(id) else "Error: there is no job $id."
}
