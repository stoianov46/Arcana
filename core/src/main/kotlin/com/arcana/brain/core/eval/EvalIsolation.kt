package com.arcana.brain.core.eval

import com.arcana.brain.core.Layout
import com.arcana.brain.core.ProcessJail
import java.nio.file.Files
import java.nio.file.Path

/**
 * How an eval run is kept apart from the user's machine (proposal 0019). The file tools only reach the case's temporary vault; what needs more is a **shell**: a coding case runs commands the model
 * wrote, so every command starts in a [ProcessJail] (fake home, allow-listed environment, and the operating system's sandbox where there is one). With no sandbox a shell case does not start
 * ([requireFor]) unless the user said so ([allowUnsandboxed], `--eval-unsandboxed`): then it runs with the environment layer alone and the run says `env-only`.
 */
object EvalIsolation {
    /** `os-sandbox`, `env-only` or `none` (no shell case ran): written on the run. */
    const val OS = "os-sandbox"
    const val ENV = "env-only"
    const val NONE = "none"

    /** True: shell cases may run without the OS sandbox (a deliberate choice, shown on the run). */
    @Volatile var allowUnsandboxed = false

    /** Places no command of a run may read or write besides the user's home folder (the real vault when it is outside it). */
    @Volatile var protect: List<Path> = emptyList()

    /** Whether [case] starts a shell (a coding case, or a skill case: its script is run). */
    /** A case whose vault holds skills (their scripts run with `run_command`). */
    fun hasSkills(case: EvalCase) = case.fixture.keys.any { it.startsWith(com.arcana.brain.core.ArcanaPaths.VAULT_SKILLS + "/") }

    /** A hidden check command is a command too: it runs in the jail like the case's own. */
    fun needsShell(case: EvalCase): Boolean = case.code || case.skill.isNotBlank() || hasSkills(case) || case.expect.check.isNotBlank()

    /** What this machine can do for shell cases: the jail kind a run would get, or null when it would refuse. */
    fun available(): String? = if (ProcessJail.sandboxAvailable) OS else if (allowUnsandboxed) ENV else null

    /** Throws a message the user can act on when [cases] need a shell and this machine has no sandbox and the user did not allow going without. */
    fun requireFor(cases: List<EvalCase>) {
        if (cases.none { needsShell(it) } || available() != null) return
        throw IllegalStateException(
            "this suite runs commands (${cases.count { needsShell(it) }} cases) and this machine has no sandbox for them (macOS sandbox-exec is not available). Run with --eval-unsandboxed (or tick " +
                "\"Run without a sandbox\" on the Evals screen) to accept that a model's command could reach your files, or run it on a Mac.",
        )
    }

    /** A jail for a case's commands: [folder] is the case folder, [home] its fake home (both temporary). */
    fun jailFor(folder: Path, home: Path, network: Boolean = false): ProcessJail =
        ProcessJail.create(folder, home, protect + listOf(com.arcana.brain.core.ArcanaPaths.configDir(), com.arcana.brain.core.ArcanaPaths.dataDir()).distinct(), network, osSandbox = true).also {
            check(it.osSandbox || allowUnsandboxed) { "no OS sandbox here and running without one is not allowed" }
        }

    /** The kind a run of [cases] had: `os-sandbox` or `env-only` when one of them ran commands, else `none`. */
    fun kindOf(cases: List<EvalCase>): String = if (cases.none { needsShell(it) }) NONE else (available() ?: NONE)

    /** The real vault the tripwire watches (set by the CLI and the app); null = nothing is watched but the home folder. */
    @Volatile var watchedVault: Path? = null

    /**
     * Looks at the real vault and home folder before a run that runs commands and after it ([finish]). With the operating system's sandbox a command *cannot* write there, so a change
     * is the user's own (or another program's) and is only said in the log; without it a change is a failed pseudo-case `isolation-tripwire`, with the names of the files.
     */
    class Tripwire internal constructor(private val vault: Path?, private val before: Fingerprint?, private val sandboxed: Boolean) {
        fun finish(results: List<CaseResult>, listener: EvalListener? = null): List<CaseResult> {
            if (before == null) return results
            val why = breach(before, fingerprint(vault)) ?: return results
            if (sandboxed) { listener?.where("note: your vault changed during the run ($why). The sandbox does not let a command write there, so this was you or another program; the run is not marked"); return results }
            return results + CaseResult("isolation-tripwire", EvalLevel.TOOLS, false, 0.0, "ISOLATION BREACH: $why (if you were editing the vault during the run, that is it; otherwise a command left the case folder)")
        }
    }

    fun tripwire(cases: List<EvalCase>): Tripwire = Tripwire(watchedVault, if (cases.any { needsShell(it) }) fingerprint(watchedVault) else null, kindOf(cases) == OS)

    // ----- the tripwire -----

    /** A cheap picture of what a run must not change: the files of the real vault outside `.arcana/evals`, and the names directly in the home folder. */
    class Fingerprint(val vaultFiles: Int, val vaultNewest: Long, val homeNames: Set<String>, val files: Map<String, Long> = emptyMap())

    fun fingerprint(vault: Path?): Fingerprint {
        var files = 0; var newest = 0L; val map = HashMap<String, Long>()
        if (vault != null && Files.isDirectory(vault)) runCatching {
            Files.walk(vault).use { s ->
                s.filter { Files.isRegularFile(it) }.forEach { p ->
                    val rel = vault.relativize(p).toString()
                    if (rel.startsWith(com.arcana.brain.core.ArcanaPaths.VAULT_EVALS) || rel.startsWith(".obsidian") || rel.startsWith(".git/")) return@forEach
                    val at = runCatching { Files.getLastModifiedTime(p).toMillis() }.getOrDefault(0L)
                    files++; newest = maxOf(newest, at); map[rel] = at
                }
            }
        }
        val names = runCatching { Files.list(Path.of(System.getProperty("user.home"))).use { s -> s.map { it.fileName.toString() }.toList().toSet() } }.getOrDefault(emptySet())
        return Fingerprint(files, newest, names, map)
    }

    /** What changed between [before] and [after], or null: a note that appeared, went or was edited in the vault, or something new in the home folder. */
    fun breach(before: Fingerprint, after: Fingerprint): String? {
        val problems = ArrayList<String>()
        fun names(l: List<String>) = l.sorted().take(3).joinToString(", ") { "\"$it\"" } + (if (l.size > 3) " and ${l.size - 3} more" else "")
        val added = after.files.keys - before.files.keys; val gone = before.files.keys - after.files.keys
        val edited = after.files.filter { (k, v) -> before.files[k]?.let { it != v } == true }.keys.toList()
        if (after.vaultFiles != before.vaultFiles) problems += "the vault has ${after.vaultFiles} files, it had ${before.vaultFiles}" + (if (added.isNotEmpty()) "; new: ${names(added.toList())}" else "") + (if (gone.isNotEmpty()) "; gone: ${names(gone.toList())}" else "")
        else if (after.vaultNewest != before.vaultNewest) problems += "a file of the vault was changed" + (if (edited.isNotEmpty()) ": ${names(edited)}" else "")
        (after.homeNames - before.homeNames).filter { !it.startsWith(".") || it in setOf(".npm", ".cache", ".local", ".config") }.takeIf { it.isNotEmpty() }?.let { problems += "new in the home folder: ${it.sorted().take(5).joinToString()}" }
        return problems.takeIf { it.isNotEmpty() }?.joinToString("; ")
    }
}
