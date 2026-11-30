package com.arcana.brain.core.eval

import com.arcana.brain.core.Vault
import java.nio.file.Files
import java.nio.file.Path

/** Retrieval cases made from a real vault: for each note its title, a section heading and a sentence from its middle, with that note as the right answer (proposal 0010). */
object EvalGenerate {
    /** One question: its kind (`title`, `heading`, `sentence`), the text asked, and the vault path of the note that should come first. */
    data class Question(val kind: String, val query: String, val expected: String)

    /** A copy of the Markdown notes of [source] (hidden folders left out), so an index built for a check never touches the real vault. The caller deletes the folder. */
    fun copyVault(source: Path): Vault {
        val copy = Files.createTempDirectory("eval-vault")
        Files.walk(source).use { paths ->
            paths.filter { Files.isRegularFile(it) && it.toString().endsWith(".md") && source.relativize(it).none { p -> p.toString().startsWith(".") } }.forEach {
                val target = copy.resolve(source.relativize(it).toString()); Files.createDirectories(target.parent); Files.copy(it, target)
            }
        }
        return Vault(copy)
    }

    fun questions(vault: Vault): List<Question> {
        val out = ArrayList<Question>()
        for (note in vault.notes()) {
            val path = note.path
            val text = runCatching { Vault.splitFrontmatter(vault.read(path)).second }.getOrDefault("")
            if (text.length < 200) continue
            out += Question("title", note.title, path)
            text.lines().drop(1).firstOrNull { it.startsWith("## ") && it.length in 8..80 }?.let { out += Question("heading", it.removePrefix("## ").trim(), path) }
            val sentences = text.replace('\n', ' ').split(Regex("(?<=[.!?])\\s+")).map { it.trim() }.filter { it.length in 50..220 && !it.startsWith("|") && !it.startsWith("#") }
            if (sentences.size >= 3) out += Question("sentence", sentences[sentences.size / 2], path)
        }
        return out
    }

    /** A suite of retrieval cases over a copy of the user's vault ([EvalCase.source] = `vault`): at most [limit] questions, spread evenly over the notes, asked in [mode]. */
    fun suite(vault: Vault, name: String = "generated", limit: Int = 100, mode: String = "keywords"): EvalSuite {
        val all = questions(vault)
        val step = if (all.size <= limit) 1.0 else all.size.toDouble() / limit
        val picked = if (all.size <= limit) all else (0 until limit).map { all[(it * step).toInt()] }
        return EvalSuite(name, picked.mapIndexed { i, q -> EvalCase("${q.kind}-${i + 1}", EvalLevel.RETRIEVAL, q.query, source = "vault", mode = mode, expect = EvalExpect(notes = listOf(q.expected))) })
    }
}
