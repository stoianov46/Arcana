package com.arcana.brain.core

import java.nio.file.Files
import java.nio.file.Path

/**
 * What the opt-in checks against the real Ollama share (`RealPrefixCheck`, `RealModelCheck`): a copy of a real vault without its hidden folders, the questions asked of it
 * (per note its title, a section heading and a sentence from its middle; the right answer is that note) and the score of an index on them (top 1, top 5, mean reciprocal rank).
 */
object RealVaultBench {
    /** One question: its kind (`title`, `heading`, `sentence`), the text asked, and the vault path of the note that should come first. */
    data class Question(val kind: String, val query: String, val expected: String)

    data class Score(val top1: Double, val top5: Double, val mrr: Double)

    /** A copy of the Markdown notes of [source] (hidden folders left out); shared with the evals ([com.arcana.brain.core.eval.EvalGenerate]). */
    fun copy(source: Path): Vault = com.arcana.brain.core.eval.EvalGenerate.copyVault(source)

    fun questions(vault: Vault): List<Question> = com.arcana.brain.core.eval.EvalGenerate.questions(vault).map { Question(it.kind, it.query, it.expected) }

    fun score(index: EmbeddingIndex, qs: List<Question>): Score {
        var top1 = 0; var top5 = 0; var rr = 0.0
        for (q in qs) {
            val rank = index.search(q.query, 20).indexOfFirst { it.path == q.expected }
            if (rank == 0) top1++
            if (rank in 0..4) top5++
            if (rank >= 0) rr += 1.0 / (rank + 1)
        }
        return Score(top1 * 100.0 / qs.size, top5 * 100.0 / qs.size, rr / qs.size)
    }

    val KINDS = listOf("title", "heading", "sentence", "all")

    fun of(kind: String, qs: List<Question>) = if (kind == "all") qs else qs.filter { it.kind == kind }
}
