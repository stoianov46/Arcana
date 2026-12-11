package com.arcana.brain.core

import java.nio.file.Path
import java.util.concurrent.TimeUnit

/**
 * A quick syntax check of a file the model just wrote or edited (proposal 0016, phase 3), so a broken file is reported in the same round as the edit instead of at the end of the task.
 * Only checks that are fast and leave nothing behind: Python (`ast.parse`, no `__pycache__`), JSON (`json.load`), JavaScript (`node --check`). Kotlin, Java and TypeScript are left to the project's
 * own build (a compile takes too long here). A missing interpreter, a timeout or any other trouble means "no verdict", never a failure of the edit.
 */
object PostEditCheck {
    private const val SECONDS = 8L

    private val PY = "import ast,sys; ast.parse(open(sys.argv[1], encoding='utf-8').read(), sys.argv[1])"
    private val JSON = "import json,sys; json.load(open(sys.argv[1], encoding='utf-8'))"

    /** The command for [file], or null when its kind has no quick check. */
    internal fun commandFor(file: Path): List<String>? = when (file.fileName.toString().substringAfterLast('.', "").lowercase()) {
        "py" -> listOf("python3", "-c", PY, file.toString())
        "json" -> listOf("python3", "-c", JSON, file.toString())
        "js", "mjs", "cjs" -> listOf("node", "--check", file.toString())
        else -> null
    }

    /** What is wrong with [file] in a line or two, or null when it is fine, has no check, or the check could not run. */
    fun failure(file: Path, jail: ProcessJail? = null): String? {
        val command = commandFor(file) ?: return null
        return try {
            val process = (if (jail != null) jail.prepare(ProcessBuilder(jail.wrap(command))) else ProcessBuilder(command)).redirectErrorStream(true).redirectInput(ProcessBuilder.Redirect.from(java.io.File("/dev/null"))).start()
            val out = StringBuilder()
            val reader = Thread { runCatching { out.append(process.inputStream.readBytes().toString(Charsets.UTF_8)) } }.apply { isDaemon = true; start() }
            if (!process.waitFor(SECONDS, TimeUnit.SECONDS)) { process.destroyForcibly(); return null }
            reader.join(500)
            if (process.exitValue() == 0) null else summary(out.toString())
        } catch (e: Exception) {
            null
        }
    }

    /** The useful end of an interpreter's complaint: the last few non-empty lines (the error and where), cut short. */
    internal fun summary(text: String): String? =
        text.lines().map { it.trimEnd() }.filter { it.isNotBlank() }.takeLast(4).joinToString("\n").take(400).ifBlank { null }
}
