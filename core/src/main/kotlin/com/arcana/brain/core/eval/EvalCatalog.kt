package com.arcana.brain.core.eval

import java.nio.file.Files
import java.nio.file.Path

/**
 * Where eval suites come from: a file path, the user's own in `<vault>/.arcana/evals/<name>.json`, or the ones that ship with Arcana (`basic`, `tools-core`, `answers`, `retrieval`, `mcp-open`; resources of the
 * app). Also the saved runs (`<vault>/.arcana/evals/runs`) and the one-line summary of a run that `/eval` shows.
 */
object EvalCatalog {
    val BUILT_IN = listOf("basic", "tools-core", "answers", "retrieval", "mcp-open")
    private const val FOLDER = ".arcana/evals"

    fun userFolder(vaultRoot: Path): Path = vaultRoot.resolve(FOLDER)

    /** The store of saved runs of the vault; null when there is no vault. */
    fun store(vaultRoot: Path?): EvalStore? = vaultRoot?.let { EvalStore(userFolder(it).resolve("runs")) }

    /** The suite named [ref]: an existing file, then the user's own, then a built-in one. Throws [IllegalArgumentException] naming what exists. */
    fun load(ref: String, vaultRoot: Path?): EvalSuite {
        val file = runCatching { Path.of(ref.replaceFirst(Regex("^~(?=/|$)"), System.getProperty("user.home"))) }.getOrNull()
        if (file != null && Files.isRegularFile(file)) return parse(file.toString(), Files.readString(file))
        val name = ref.removeSuffix(".json")
        val own = vaultRoot?.let { userFolder(it).resolve("$name.json") }
        if (own != null && Files.isRegularFile(own)) return parse(own.toString(), Files.readString(own))
        if (name in BUILT_IN) EvalCatalog::class.java.getResourceAsStream("/evals/$name.json")?.use { return parse(name, it.readBytes().toString(Charsets.UTF_8)) }
        throw IllegalArgumentException("No eval suite \"$ref\". Built in: ${BUILT_IN.joinToString()}${vaultRoot?.let { "; your own go in ${userFolder(it)}" }.orEmpty()}.")
    }

    private fun parse(where: String, text: String): EvalSuite =
        try { EvalSuite.parse(text) } catch (e: Exception) { throw IllegalArgumentException("Cannot read the suite $where: ${e.message?.lineSequence()?.first()}") }

    /** The suites to choose from: the built-in ones, then the user's own (their file names without `.json`). */
    fun names(vaultRoot: Path?): List<String> {
        val own = vaultRoot?.let { userFolder(it) }?.takeIf { Files.isDirectory(it) }?.let { dir ->
            Files.list(dir).use { s -> s.filter { it.toString().endsWith(".json") }.map { it.fileName.toString().removeSuffix(".json") }.sorted().toList() }
        }.orEmpty()
        return BUILT_IN + own.filter { it !in BUILT_IN }
    }

    /** `tools-core · qwen3:14b: 14/16 passed, mean 0.91 (was 13/16); failing: no-invented-tool, write-refused`. */
    fun summary(run: EvalRun, before: EvalRun?): String {
        val failing = run.results.filter { !it.passed }.map { it.id }
        return "${run.suite} · ${run.model}: ${run.passed}/${run.results.size} passed, mean ${"%.2f".format(java.util.Locale.ROOT, run.score)}" +
            (before?.let { " (was ${it.passed}/${it.results.size})" } ?: "") +
            (if (failing.isEmpty()) "" else "; failing: ${failing.take(4).joinToString()}${if (failing.size > 4) " and ${failing.size - 4} more" else ""}")
    }
}
