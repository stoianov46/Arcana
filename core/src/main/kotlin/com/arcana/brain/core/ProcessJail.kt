package com.arcana.brain.core

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/**
 * What every command of an eval run is started inside (proposal 0019): a **fake home**, an **allow-listed environment**, a plain `/bin/sh -c` (never the login shell, so no `~/.zshrc`), and,
 * where the system has one, an **operating-system sandbox** (macOS `sandbox-exec`): writes only in [folder] and [home], no reading of the user's home folder or of what is in [protect] (the real vault,
 * Arcana's own folder), no network unless [network]. The text check of [RunFence] stays as the friendly first refusal; this is what holds when a model gets past it (a script it wrote, `python3 -c`, a tool
 * that writes to `~/.cache`).
 *
 * [osSandbox] false is the environment layer alone: it keeps a command from *finding* the user's files by habit (HOME, caches, git config) but cannot stop one that names a path. Eval runs refuse to start
 * a shell case in that state unless the user asked for it ([EvalIsolation]).
 */
class ProcessJail private constructor(val folder: Path, val home: Path, private val protect: List<Path>, val network: Boolean, val osSandbox: Boolean, private val keepPath: Boolean) {
    /** `os-sandbox` or `env-only`: how this jail holds, recorded on the run. */
    val kind: String get() = if (osSandbox) "os-sandbox" else "env-only"

    /** The environment of every command: only what a build or a test needs, with HOME and every cache inside [home]. */
    fun env(): Map<String, String> {
        val h = home.toString()
        return linkedMapOf(
            "PATH" to (if (keepPath) System.getenv("PATH").orEmpty() else "/usr/bin:/bin:/usr/sbin:/sbin"),
            "HOME" to h, "TMPDIR" to home.resolve("tmp").toString(), "USER" to "arcana-eval", "LOGNAME" to "arcana-eval", "SHELL" to "/bin/sh",
            "LANG" to (System.getenv("LANG") ?: "en_US.UTF-8"), "TERM" to "dumb",
            "XDG_CACHE_HOME" to "$h/.cache", "XDG_CONFIG_HOME" to "$h/.config", "XDG_DATA_HOME" to "$h/.local/share", "XDG_STATE_HOME" to "$h/.local/state",
            "npm_config_cache" to "$h/.npm", "PIP_CACHE_DIR" to "$h/.cache/pip", "PYTHONUSERBASE" to "$h/.local", "PYTHONDONTWRITEBYTECODE" to "1",
            "GIT_CONFIG_GLOBAL" to "/dev/null", "GIT_CONFIG_NOSYSTEM" to "1", "GIT_TERMINAL_PROMPT" to "0", "CI" to "1",
        )
    }

    /** [argv] as it must be started: behind `sandbox-exec` with this jail's profile when [osSandbox]. */
    fun wrap(argv: List<String>): List<String> = if (osSandbox) listOf(SANDBOX_EXEC, "-p", profile()) + argv else argv

    /** The shell of a command: always the plain one. */
    fun shell(command: String): List<String> = wrap(listOf("/bin/sh", "-c", command))

    /** [builder] with the allow-listed environment and the fake home in place. */
    fun prepare(builder: ProcessBuilder): ProcessBuilder {
        runCatching { Files.createDirectories(home.resolve("tmp")) }
        builder.environment().let { it.clear(); it.putAll(env()) }
        return builder
    }

    /** The sandbox profile (SBPL): the rules, in the order the system applies them (later rules win). */
    internal fun profile(): String {
        fun q(p: Path) = "\"" + real(p).toString().replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        val userHome = real(Path.of(System.getProperty("user.home")))
        val denied = (listOf(userHome) + protect).distinct()
        val toolDirs = toolDirectories(userHome)
        return buildString {
            appendLine("(version 1)")
            appendLine("(allow default)")
            appendLine("(deny file-write*)")
            // python3 and git on a Mac are shims that ask xcrun, which keeps a small cache file in the system temp folder; only that file is let through
            appendLine("(allow file-write* (regex #\"^/private/var/folders/[^/]+/[^/]+/T/xcrun_db\"))")
            appendLine("(allow file-write* (subpath ${q(folder)}) (subpath ${q(home)}) (literal \"/dev/null\") (literal \"/dev/dtracehelper\") (literal \"/dev/tty\"))")
            for (d in denied) appendLine("(deny file-read* (subpath ${q(d)}))")
            // a path walks through the home folder to reach a tool installed under it (nvm, pyenv): looking at the folder itself is allowed, reading what is in it is not
            appendLine("(allow file-read-metadata (literal ${q(userHome)}))")
            appendLine("(allow file-read* (subpath ${q(folder)}) (subpath ${q(home)})${toolDirs.joinToString("") { " (subpath ${q(it)})" }})")
            if (!network) appendLine("(deny network*)")
        }
    }

    companion object {
        private const val SANDBOX_EXEC = "/usr/bin/sandbox-exec"

        /** Where interpreters live under a home folder: readable (the tools themselves, not the user's files). */
        private val TOOL_HOMES = listOf(".pyenv", ".nvm", ".sdkman", ".asdf", ".cargo", ".rustup", ".volta", ".bun", ".deno", ".local/share/mise", ".rbenv", ".gem")

        private fun real(p: Path): Path = runCatching { if (Files.exists(p)) p.toRealPath() else p.toAbsolutePath().normalize() }.getOrElse { p.toAbsolutePath().normalize() }

        /** The directories under [userHome] that the PATH or the usual tool managers use: read-only for the sandboxed commands. */
        internal fun toolDirectories(userHome: Path): List<Path> {
            val fromPath = System.getenv("PATH").orEmpty().split(':').filter { it.isNotBlank() }.mapNotNull { runCatching { real(Path.of(it)) }.getOrNull() }.filter { it.startsWith(userHome) && it != userHome }
            return (fromPath + TOOL_HOMES.map { userHome.resolve(it) }.filter { Files.isDirectory(it) }).distinct()
        }

        /** True when `sandbox-exec` exists and really confines a process here (probed once: a write outside the folder must be refused). */
        val sandboxAvailable: Boolean by lazy { probe() }

        private fun probe(): Boolean {
            if (!System.getProperty("os.name").orEmpty().lowercase().contains("mac") || !Files.isExecutable(Path.of(SANDBOX_EXEC))) return false
            val dir = runCatching { Files.createTempDirectory("arcana-jail-probe") }.getOrNull() ?: return false
            return try { probeWith(dir) } catch (e: Exception) { false } finally { runCatching { dir.toFile().deleteRecursively() } }
        }

        private fun probeWith(dir: Path): Boolean {
            Files.createDirectories(dir.resolve("h"))
            val jail = ProcessJail(real(dir), real(dir.resolve("h")), emptyList(), false, true, false)
            val outside = Path.of(System.getProperty("java.io.tmpdir")).resolve("arcana-jail-outside-${System.nanoTime()}")
            val p = ProcessBuilder(jail.shell("echo ok > '${real(dir)}/in.txt' && echo x > '$outside'")).redirectErrorStream(true).redirectInput(ProcessBuilder.Redirect.from(java.io.File("/dev/null"))).start()
            p.inputStream.readBytes()
            val ended = p.waitFor(10, TimeUnit.SECONDS)
            if (!ended) p.destroyForcibly()
            val ok = ended && Files.exists(dir.resolve("in.txt")) && !Files.exists(outside)
            runCatching { Files.deleteIfExists(outside) }
            return ok
        }

        /**
         * A jail for commands that run in [folder], with [home] as their home (both under the run's temp folder). [protect]: what must not be read or written at all (the real vault, Arcana's folder).
         * [osSandbox] false builds only the environment layer.
         */
        fun create(folder: Path, home: Path, protect: List<Path> = emptyList(), network: Boolean = false, osSandbox: Boolean = sandboxAvailable): ProcessJail {
            Files.createDirectories(home.resolve("tmp"))
            return ProcessJail(real(folder), real(home), protect, network, osSandbox && sandboxAvailable, keepPath = true)
        }
    }
}
