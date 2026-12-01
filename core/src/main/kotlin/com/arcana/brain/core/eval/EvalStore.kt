package com.arcana.brain.core.eval

import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One run of a suite: kept as a file so the next run can be compared with it. */
@Serializable
data class EvalRun(val suite: String, val model: String, val at: String, val results: List<CaseResult>, /** How the model was set up (reasoning, sampling, context): see [EvalSetup]; blank in a run saved before it was kept. */ val setup: String = "") {
    val passed: Int get() = results.count { it.passed }
    /** Cases the model failed (a case skipped by the user is neither passed nor failed). */
    val failed: Int get() = results.count { !it.passed && !it.skipped }
    val skipped: Int get() = results.count { it.skipped }
    /** Every number in words, so `13/16` is never read as three missing: `13 passed · 3 failed` (and `· 1 skipped`). */
    fun tally(): String = "$passed passed · $failed failed" + (if (skipped > 0) " · $skipped skipped" else "")
    val score: Double get() = if (results.isEmpty()) 0.0 else results.sumOf { it.score } / results.size
    val millis: Long get() = results.sumOf { it.millis }
    /** The part of [millis] the judge spent grading (0 in a run saved before this was measured). */
    val judgeMillis: Long get() = results.sumOf { it.judgeMillis }
}

/** The runs of [folder] (`<vault>/.arcana/evals/runs`, or any folder): one JSON file per run, and the comparison of two runs. */
class EvalStore(private val folder: Path) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    private fun fileOf(run: EvalRun): Path {
        val safe = { s: String -> s.replace(Regex("[^A-Za-z0-9._-]+"), "_") }
        return folder.resolve("${run.at.replace(':', '-')}-${safe(run.model)}-${safe(run.suite)}.json")
    }

    /** Removes a saved run; false when its file is not there. */
    fun delete(run: EvalRun): Boolean = runCatching { Files.deleteIfExists(fileOf(run)) }.getOrDefault(false)

    fun save(run: EvalRun): Path {
        Files.createDirectories(folder)
        val file = fileOf(run)
        Files.writeString(file, json.encodeToString(EvalRun.serializer(), run))
        return file
    }

    /** Every saved run of every suite, oldest first. */
    fun all(): List<EvalRun> {
        if (!Files.isDirectory(folder)) return emptyList()
        return Files.list(folder).use { s -> s.filter { it.toString().endsWith(".json") }.toList() }
            .mapNotNull { runCatching { json.decodeFromString(EvalRun.serializer(), Files.readString(it)) }.getOrNull() }.sortedBy { it.at }
    }

    /** Every saved run of [suite] (and [model] when given), oldest first. */
    fun runs(suite: String, model: String? = null): List<EvalRun> {
        if (!Files.isDirectory(folder)) return emptyList()
        return Files.list(folder).use { s -> s.filter { it.toString().endsWith(".json") }.toList() }
            .mapNotNull { runCatching { json.decodeFromString(EvalRun.serializer(), Files.readString(it)) }.getOrNull() }
            .filter { it.suite == suite && (model == null || it.model == model) }.sortedBy { it.at }
    }

    companion object {
        fun now(): String = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH-mm-ss"))

        /** The table of a run: one line per case, then the totals. */
        fun table(run: EvalRun): List<String> = buildList {
            add("${run.suite} · ${run.model} · ${run.at}")
            if (run.setup.isNotBlank()) add("  setup: ${run.setup}")
            run.results.forEach { add("  ${if (it.passed) "pass" else "FAIL"}  ${it.id.padEnd(28)} ${"%.2f".format(java.util.Locale.ROOT, it.score)}  ${it.detail}") }
            add("  ${run.passed}/${run.results.size} passed · mean score ${"%.2f".format(java.util.Locale.ROOT, run.score)} · ${run.millis / 1000.0}s")
        }

        /** What got better or worse from [before] to [after], by case; empty lines mean nothing changed. */
        fun compare(before: EvalRun, after: EvalRun): List<String> = buildList {
            val old = before.results.associateBy { it.id }
            for (now in after.results) {
                val was = old[now.id]
                when {
                    was == null -> add("  new      ${now.id}: ${if (now.passed) "pass" else "FAIL"}")
                    was.passed && !now.passed -> add("  WORSE    ${now.id}: ${now.detail}")
                    !was.passed && now.passed -> add("  better   ${now.id}")
                    kotlin.math.abs(was.score - now.score) > 1e-9 -> add("  ${if (now.score > was.score) "better" else "WORSE "}   ${now.id}: score ${"%.2f".format(java.util.Locale.ROOT, was.score)} → ${"%.2f".format(java.util.Locale.ROOT, now.score)}")
                }
            }
            after.results.map { it.id }.toSet().let { ids -> before.results.filter { it.id !in ids }.forEach { add("  removed  ${it.id}") } }
            add("  passed ${before.passed}/${before.results.size} → ${after.passed}/${after.results.size}; mean score ${"%.2f".format(java.util.Locale.ROOT, before.score)} → ${"%.2f".format(java.util.Locale.ROOT, after.score)}")
        }
    }
}
