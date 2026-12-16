package com.arcana.brain.core

import java.nio.file.Path
import java.util.concurrent.TimeUnit

/**
 * What may run without asking, and what never runs. Approval is the real protection: this only spares the user a prompt for
 * commands that cannot change anything, and refuses a few that are never a good idea.
 */
object ShellPolicy {
    /** Programs that only report facts about the machine. They take no path, so they cannot read files outside the allowed folders. */
    private val SAFE_PROGRAMS = setOf("pwd", "date", "whoami", "uname", "hostname", "which")

    /** git subcommands that only look. */
    private val SAFE_GIT = setOf("status", "log", "diff", "show", "branch", "rev-parse", "remote", "tag", "describe", "blame", "shortlog")

    /** Anything that can chain, redirect or substitute makes a command more than the one thing it appears to be. */
    private val COMPLEX = Regex("""[;&|<>`\n\r]|\$\(|\$\{""")

    /** True when [command] is a single simple command from the safe lists. */
    fun isSafe(command: String): Boolean {
        val text = command.trim()
        if (text.isEmpty() || COMPLEX.containsMatchIn(text)) return false
        val words = text.split(Regex("\\s+"))
        return when (words[0]) {
            in SAFE_PROGRAMS -> true
            "git" -> words.getOrNull(1) in SAFE_GIT && words.none { it == "-c" || it.startsWith("--output") || it.startsWith("--exec") }
            else -> false
        }
    }

    private val BLOCKED = listOf(
        Regex("""(^|[\s;&|(])sudo(\s|$)""") to "sudo (commands that need administrator rights)",
        Regex("""(^|[\s;&|(])(shutdown|reboot|halt|poweroff)(\s|$)""") to "shutting the computer down",
        Regex("""(^|[\s;&|(])(mkfs\S*|fdisk|diskutil\s+(erase|partition|reformat)\S*)(\s|$)""") to "formatting or partitioning disks",
        Regex("""\bdd\b.*\bof=/dev/""") to "writing to a disk device",
        Regex(""">\s*/dev/(sd|disk|nvme|rdisk)""") to "writing to a disk device",
        Regex(""":\(\)\s*\{""") to "a fork bomb",
        Regex("""(?i)\b(cat|less|more|head|tail|bat|nl|xxd|strings|base64|cp|scp|rsync|grep|rg|awk|sed|source|\.)\s+[^;&|\n]*?(\.env(\.(?!example|sample|template|dist)[\w.-]+)?|id_(rsa|dsa|ecdsa|ed25519)(?!\.pub)\S*|\.pem|\.p12|\.pfx|\.jks|\.kdbx|\.aws/credentials|\.netrc|\.npmrc|\.pypirc|\.ssh/|\.gnupg/)(\s|$|["'])""") to "printing or copying a secret file (environment values, keys, credentials)",
        Regex("""\b(curl|wget)\b[^|;&\n]*\|\s*(sudo\s+)?(sh|bash|zsh|python\d*)\b""") to "piping a download straight into a shell",
        Regex("""\brm\s+(-[a-zA-Z]*\s+)*-[a-zA-Z]*[rR][a-zA-Z]*\s+(-[a-zA-Z]*\s+)*(/|~|[$]HOME|/\*|~/\*|\*|\.\.?)(\s|/?$)""") to "deleting a whole folder tree (rm -r on /, ~, * or ..)",
    )

    private const val REMOTE = "network requests to other machines from a shell (use fetch_url to read a page or http_request to send a request: they check the address, show you the whole request and ask first; curl and wget to localhost are fine, to test a dev server you started)"

    private val DOWNLOADER = Regex("""(^|[\s;&|(])(curl|wget)(\s|$)""")

    /** curl and wget options that take a value as the next word (a file, a header, a number): that word is not an address. */
    private val TAKES_VALUE = setOf("-o", "-O", "-H", "-d", "-X", "-m", "-u", "-A", "-e", "-b", "-c", "-w", "-T", "-F", "-K", "-P", "-t", "-U",
        "--output", "--header", "--data", "--data-raw", "--data-binary", "--request", "--max-time", "--connect-timeout", "--user", "--user-agent",
        "--cookie", "--cookie-jar", "--write-out", "--retry", "--form", "--upload-file", "--output-document", "--tries", "--timeout", "--directory-prefix", "--post-data")

    private val LOCAL_HOST = Regex("""^(https?://)?(localhost|127(\.\d{1,3}){3}|0\.0\.0\.0|\[::1\])(:\d+)?([/?#].*)?$""", RegexOption.IGNORE_CASE)

    /** True when every curl or wget in [command] asks only this machine (an address word there is localhost, 127.x, 0.0.0.0 or [::1]) and asks for at least one. */
    private fun onlyLocalDownloads(command: String): Boolean {
        var found = false
        for (segment in command.split(Regex("""[;&|\n\r]+"""))) {
            val words = segment.trim().split(Regex("\\s+")).map { it.trim('\'', '"') }
            val at = words.indexOfFirst { it == "curl" || it == "wget" }
            if (at < 0) continue
            var skipNext = false
            for (w in words.drop(at + 1)) {
                if (skipNext) { skipNext = false; continue }
                if (w.isEmpty() || w.startsWith("$") || w.contains('`')) return false     // an address built by the shell cannot be checked
                if (w in TAKES_VALUE) { skipNext = true; continue }
                if (w.startsWith("-")) continue
                val addressLike = w.contains("://") || w.contains('.') || w.contains(':') || w.equals("localhost", ignoreCase = true)
                if (!addressLike) continue
                if (!LOCAL_HOST.matches(w)) return false
                found = true
            }
        }
        return found
    }

    private val HEREDOC = Regex("""(<<-?\s*(['"]?)(\w+)\2[^\n]*)\n.*?\n[ \t]*\3[ \t]*(?=\n|$)""", RegexOption.DOT_MATCHES_ALL)
    private val FEEDS_SHELL = Regex("""(^|[\s;&|(])(sh|bash|zsh|dash|eval|python\d*|node|ruby|perl)\b[^\n<]*$""")

    /** [command] without the text of heredocs that only go into a file (`cat > f <<'EOF' … EOF`): source code that mentions curl is not a request. A heredoc fed to a shell or an interpreter stays. */
    private fun withoutFileText(command: String): String =
        HEREDOC.replace(command) { m ->
            val before = command.substring(0, m.range.first).substringAfterLast('\n')
            if (FEEDS_SHELL.containsMatchIn(before)) m.value else m.groupValues[1]
        }

    /** Why [command] is never run, or null. */
    fun blockedReason(command: String): String? {
        BLOCKED.firstOrNull { it.first.containsMatchIn(command) }?.let { return it.second }
        val code = withoutFileText(command)
        if (DOWNLOADER.containsMatchIn(code) && !onlyLocalDownloads(code)) return REMOTE
        return null
    }

    /**
     * True when [command] is allowed by one of the user's [rules] (proposal 0016, phase 5): a single simple command (nothing that chains, redirects or substitutes, so `npm test && rm x` never matches `npm test*`),
     * not one Arcana never runs, whose words are the rule's words; a rule that ends in `*` matches any ending (`git status*`, `./gradlew test*`). A rule that is only `*` matches nothing.
     */
    fun allowedByRule(command: String, rules: List<String>): Boolean {
        val text = command.trim().replace(Regex("\\s+"), " ")
        if (rules.isEmpty() || text.isEmpty() || COMPLEX.containsMatchIn(text) || blockedReason(text) != null) return false
        return rules.any { raw ->
            val rule = raw.trim().replace(Regex("\\s+"), " ")
            when {
                rule.isEmpty() || rule == "*" -> false
                rule.endsWith("*") -> rule.dropLast(1).trimEnd().let { p -> text == p || text.startsWith("$p ") || (!rule.dropLast(1).endsWith(" ") && text.startsWith(p)) }
                else -> text == rule
            }
        }
    }

    private val BUILD_TOOLS = setOf("./gradlew", "gradle", "npm", "pnpm", "yarn", "cargo", "go", "mvn", "./mvnw", "pytest", "python3 -m pytest", "python -m pytest", "make", "tsc", "npx tsc", "eslint", "npx eslint", "ruff", "mypy")

    /**
     * The rule "Always in this project" saves for [command], or null when none is safe to save: not a single simple command, blocked, or one that always asks. A build or test tool (`./gradlew test --tests X`)
     * becomes `./gradlew test*` (the tool and its first word), anything else is saved exactly as it is.
     */
    fun ruleFor(command: String): String? {
        val text = command.trim().replace(Regex("\\s+"), " ")
        if (text.isEmpty() || COMPLEX.containsMatchIn(text) || blockedReason(text) != null || needsAsk(text)) return null
        val words = text.split(" ")
        val tool = BUILD_TOOLS.firstOrNull { text == it || text.startsWith("$it ") } ?: return text
        val rest = text.removePrefix(tool).trim().split(" ").firstOrNull().orEmpty()
        return if (rest.isEmpty() || rest.startsWith("-") || words.size == 1) text else "$tool $rest*"
    }

    /**
     * Commands that always ask, even in Auto-run mode and after a web page was never involved: they change history, publish, discard work or touch a remote. A rule the user wrote in *Commands without asking*
     * that names the command (`git push*`) is the user's own decision and wins.
     */
    private val ALWAYS_ASK = Regex("""(?i)(^|[\s;&|(])(git\s+(push|pull|fetch|merge|rebase|reset|clean|checkout\s+--|restore|stash\s+(drop|clear)|branch\s+-[dD]|tag\s+-d|commit\s+.*--amend|filter-branch|gc|remote\s+(add|set-url|remove))|npm\s+(publish|unpublish|login|adduser)|yarn\s+publish|pnpm\s+publish|cargo\s+(publish|login)|twine\s+upload|docker\s+(push|login|system\s+prune|rm|rmi)|kubectl\s+(apply|delete|exec|rollout)|terraform\s+(apply|destroy)|brew\s+(install|uninstall|upgrade)|pip3?\s+install|npm\s+(install|i|ci|add|update)|yarn\s+(add|install)|pnpm\s+(add|install)|chmod\s+-R|chown|rm\s+-[a-zA-Z]*[rf]|rm\s+\S+)(\s|$)""")

    /** True when [command] must ask whatever the Auto-run setting says (see [ALWAYS_ASK]). */
    fun needsAsk(command: String): Boolean = ALWAYS_ASK.containsMatchIn(command)

    const val DEFAULT_SECONDS = 60
    const val MAX_SECONDS = 600
    const val OUTPUT_LIMIT = 20_000
}

/**
 * The shell commands run in: the user's login shell (`$SHELL -lc`, so tools put on the `PATH` by nvm, sdkman or pyenv are found), or `/bin/sh` when `SHELL` is not set to an executable file.
 * `ARCANA_SHELL=/bin/sh` forces the plain shell (a heavy profile, a test).
 */
internal fun shellFor(): String {
    val chosen = System.getenv("ARCANA_SHELL")?.takeIf { it.isNotBlank() } ?: System.getenv("SHELL")?.takeIf { it.isNotBlank() }
    return chosen?.takeIf { java.nio.file.Files.isExecutable(java.nio.file.Path.of(it)) } ?: "/bin/sh"
}

/**
 * Where Arcana's own folders are, for a script a skill runs (proposal 0022): the settings folder, the data folder, the skills, the reference notes, the
 * user's vault and its eval store. A script finds the vault from `ARCANA_VAULT`, never from where the script itself lies (skills are not in the vault). Never inside an eval's jail, whose environment is an allow-list ([ProcessJail.env]).
 */
internal fun arcanaEnv(): Map<String, String> = buildMap {
    put("ARCANA_CONFIG_DIR", ArcanaPaths.configDir().toString())
    put("ARCANA_DATA", ArcanaPaths.dataDir().toString())
    put("ARCANA_SKILLS", ArcanaPaths.globalSkills().toString())
    put("ARCANA_REFERENCE", ArcanaPaths.reference().toString())
    ArcanaPaths.userVault()?.let { put("ARCANA_VAULT", it.toString()) }
    ArcanaPaths.userEvals()?.let { put("ARCANA_EVALS", it.toString()) }
}

internal fun withArcanaEnv(builder: ProcessBuilder): ProcessBuilder = builder.also { b -> runCatching { b.environment().putAll(arcanaEnv()) } }

/**
 * Runs [command] with the login shell (see [shellFor]) in [cwd]: stdin closed (nothing can wait for input), stdout and stderr together, stopped after [seconds].
 * Returns the exit code and the output; a long output keeps its start and end. Interrupting the thread (a cancelled reply) stops the process.
 */
internal fun runShell(command: String, cwd: Path, seconds: Int, live: ((String) -> Unit)? = null, jail: ProcessJail? = null): String {
    val process = (if (jail != null) jail.prepare(ProcessBuilder(jail.shell(command))) else withArcanaEnv(ProcessBuilder(shellFor(), if (shellFor() == "/bin/sh") "-c" else "-lc", command)))
        .directory(cwd.toFile())
        .redirectErrorStream(true)
        .redirectInput(ProcessBuilder.Redirect.from(java.io.File("/dev/null")))
        .start()
    val buffer = java.io.ByteArrayOutputStream()
    val reader = Thread {
        runCatching {
            if (live == null) process.inputStream.copyTo(buffer)
            else process.inputStream.bufferedReader().forEachLine { line -> buffer.write((line + "\n").toByteArray()); live(line.trim().take(160)) }
        }
    }.apply { isDaemon = true; start() }
    val finished = try {
        process.waitFor(seconds.toLong(), TimeUnit.SECONDS)
    } catch (e: InterruptedException) {
        killTree(process)
        throw e
    }
    if (!finished) killTree(process)
    reader.join(2_000)
    val full = buffer.toString(Charsets.UTF_8)
    val text = shorten(full)
    // a failed run of a known test runner or build tool gets a one-line digest on top (OutputDigest)
    val digest = if (finished && process.exitValue() != 0) OutputDigest.digest(full) else null
    return if (finished) "exit code ${process.exitValue()}" + (if (digest != null) "\n$digest" else "") + (if (text.isBlank()) " (no output)" else "\n$text")
    else "Timed out after ${seconds}s and was stopped." + (if (text.isBlank()) "" else "\nOutput so far:\n$text")
}

private fun killTree(process: Process) {
    process.descendants().forEach { it.destroyForcibly() }
    process.destroyForcibly()
}

private fun shorten(text: String): String = OutputDigest.cut(text, ShellPolicy.OUTPUT_LIMIT)

/** What a check command (a flow's objective check, `flowCheckCommand`) did: its exit code (null = it timed out) and its output. */
data class CheckRun(val code: Int?, val output: String) {
    val passed: Boolean get() = code == 0
}

object CheckCommand {
    /** Why [command] may not run as a check, or null: the same commands [ShellPolicy] never runs are refused here too. */
    fun refusal(command: String): String? = ShellPolicy.blockedReason(command)?.let { "Arcana never runs this kind of command: $it." }

    /** Runs [command] in [cwd] for at most [seconds]; the output keeps its start and end when it is long. */
    fun run(command: String, cwd: Path, seconds: Int = 120, jail: ProcessJail? = null): CheckRun {
        val text = runShell(command, cwd, seconds.coerceIn(1, ShellPolicy.MAX_SECONDS), jail = jail)
        val code = Regex("^exit code (-?\\d+)").find(text)?.groupValues?.get(1)?.toIntOrNull()
        return CheckRun(code, text.substringAfter('\n', "").trim())
    }
}
