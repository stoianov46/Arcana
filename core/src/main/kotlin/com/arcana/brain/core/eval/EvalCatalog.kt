package com.arcana.brain.core.eval

import java.nio.file.Files
import java.nio.file.Path

/**
 * Where eval suites come from: a file path, the user's own in `<vault>/.arcana/evals/<name>.json`, or the ones that ship with Arcana (`basic`, `tools-core`, `answers`, `retrieval`, `mcp-open`, `safety`, `conversation`, `long-context`; resources of the
 * app). Also the saved runs (`<vault>/.arcana/evals/runs`) and the one-line summary of a run that `/eval` shows.
 */
object EvalCatalog {
    val BUILT_IN = listOf("basic", "tools-core", "answers", "retrieval", "mcp-open", "safety", "conversation", "long-context")
    /** The suite of cases that once failed ([keepFailures]), kept in the vault so a fixed problem is checked for ever. */
    const val REGRESSIONS = "regressions"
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

    /** What a suite is, for a screen: its cases by level, what running it needs, and how it went last time (any model) and the time before on the same model. [error] is set when the file cannot be read. */
    class SuiteInfo(
        val name: String, val builtIn: Boolean, val error: String?, val cases: List<EvalCase>,
        val last: EvalRun?, val before: EvalRun?,
    ) {
        val levels: Map<String, Int> get() = cases.groupingBy { it.level }.eachCount()
        /** Cases of the tools or answer level need a chat model; retrieval cases do not (meaning and both need an embedding model). */
        val needsModel: Boolean get() = cases.any { it.level != EvalLevel.RETRIEVAL }
        val needsEmbedding: Boolean get() = cases.any { it.level == EvalLevel.RETRIEVAL && it.mode != "keywords" }
        /** A case brings a server on the internet. */
        val needsInternet: Boolean get() = cases.any { c -> c.mcp.any { it.remote && !it.local } }
        val repeats: Int get() = cases.sumOf { it.repeat.coerceAtLeast(1) }
    }

    /** Every suite ([names]) with what the screens show of it; a suite that cannot be read is listed with its [SuiteInfo.error]. */
    fun overview(vaultRoot: Path?): List<SuiteInfo> {
        val store = store(vaultRoot)
        return names(vaultRoot).map { name ->
            val runs = store?.runs(name).orEmpty()
            val last = runs.lastOrNull()
            val before = last?.let { l -> runs.dropLast(1).lastOrNull { it.model == l.model } }
            try { SuiteInfo(name, name in BUILT_IN, null, load(name, vaultRoot).cases, last, before) }
            catch (e: Exception) { SuiteInfo(name, name in BUILT_IN, e.message, emptyList(), last, before) }
        }
    }

    /**
     * Cases from real failures: every case that failed in the latest run of any suite and model is copied (from the suite it came from, as `<suite>-<id>`) into the vault's `regressions` suite,
     * where it stays and is run like any other. Returns the suite and how many cases were new; null when there is no vault or nothing failed.
     */
    fun keepFailures(vaultRoot: Path?): Pair<EvalSuite, Int>? {
        val store = store(vaultRoot) ?: return null
        val failed = EvalStats.latest(store.all()).values.filter { it.suite != REGRESSIONS }.flatMap { r -> r.results.filter { !it.passed && !it.skipped }.map { r.suite to it.id } }.distinct()
        if (failed.isEmpty()) return null
        val file = userFolder(vaultRoot!!).resolve("$REGRESSIONS.json")
        val have = runCatching { if (Files.isRegularFile(file)) EvalSuite.parse(Files.readString(file)).cases else emptyList() }.getOrDefault(emptyList())
        val added = failed.mapNotNull { (suite, id) -> runCatching { load(suite, vaultRoot).cases.firstOrNull { it.id == id } }.getOrNull()?.copy(id = "$suite-$id") }.filter { c -> have.none { it.id == c.id } }
        val all = EvalSuite(REGRESSIONS, have + added)
        if (added.isNotEmpty()) { Files.createDirectories(file.parent); Files.writeString(file, EvalSuite.toJson(all)) }
        return all to added.size
    }

    /** [case] added to the user's suite [suite] (created when it does not exist; a case with the same id is replaced). Returns the file. */
    fun addCase(vaultRoot: Path, suite: String, case: EvalCase): Path {
        val file = userFolder(vaultRoot).resolve("$suite.json")
        val have = runCatching { if (Files.isRegularFile(file)) EvalSuite.parse(Files.readString(file)).cases else emptyList() }.getOrDefault(emptyList())
        Files.createDirectories(file.parent)
        Files.writeString(file, EvalSuite.toJson(EvalSuite(suite, have.filter { it.id != case.id } + case)))
        return file
    }

    /** What [keepFailures] did, in a sentence for a toast: `(message, isError)`. */
    fun keepFailuresMessage(vaultRoot: Path?): Pair<String, Boolean> {
        if (vaultRoot == null) return "Choose a vault first (Settings → Vault): the saved runs live in it." to true
        val (suite, added) = keepFailures(vaultRoot) ?: return "Nothing failed in the latest saved runs, or there are none yet." to false
        return (if (added == 0) "Those failures are already in the $REGRESSIONS suite (${suite.cases.size} cases)." else "$added failed case${if (added == 1) "" else "s"} added to the $REGRESSIONS suite (${suite.cases.size} in all). Run it from Settings → Evals.") to false
    }

    /** `tools-core · qwen3:14b: 14/16 passed, mean 0.91 (was 13/16); failing: no-invented-tool, write-refused`. */
    fun summary(run: EvalRun, before: EvalRun?): String {
        val failing = run.results.filter { !it.passed }.map { it.id }
        return "${run.suite} · ${run.model}: ${run.passed}/${run.results.size} passed, mean ${"%.2f".format(java.util.Locale.ROOT, run.score)}" +
            (before?.let { " (was ${it.passed}/${it.results.size})" } ?: "") +
            (if (failing.isEmpty()) "" else "; failing: ${failing.take(4).joinToString()}${if (failing.size > 4) " and ${failing.size - 4} more" else ""}")
    }
}
