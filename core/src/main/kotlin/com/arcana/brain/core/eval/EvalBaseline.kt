package com.arcana.brain.core.eval

import java.nio.file.Files
import java.nio.file.Path

/**
 * The models the headline set is calibrated for, chosen by the owner (never named in code): a model outside it that reaches the top of the set is a new level of performance ([EvalRange]).
 * Kept as plain text in `<vault>/.arcana/evals/baseline`: the first line is when it was set, then one model name per line (reasoning and sampling are not part of the name).
 */
object EvalBaseline {
    data class Baseline(val models: Set<String>, val at: String)

    private fun file(vaultRoot: Path): Path = EvalCatalog.userFolder(vaultRoot).resolve("baseline")

    fun read(vaultRoot: Path?): Baseline? {
        val lines = runCatching { Files.readAllLines(file(vaultRoot ?: return null)) }.getOrNull()?.map { it.trim() }?.filter { it.isNotEmpty() } ?: return null
        return lines.drop(1).toSet().takeIf { it.isNotEmpty() }?.let { Baseline(it, lines.first()) }
    }

    fun write(vaultRoot: Path, models: Set<String>, at: String) {
        val f = file(vaultRoot)
        Files.createDirectories(f.parent)
        Files.writeString(f, (listOf(at) + models.sorted()).joinToString("\n") + "\n")
    }

    /** The models of the saved runs, as the baseline names them: the model's own name, whatever the reasoning or sampling of the run. */
    fun modelsOf(runs: List<EvalRun>): Set<String> =
        runs.filter { it.model.isNotBlank() && it.model != EvalStats.SEARCH_ONLY && it.model != "none" }.map { it.baseModel.ifBlank { it.model.substringBefore(" · ") } }.toSet()
}
