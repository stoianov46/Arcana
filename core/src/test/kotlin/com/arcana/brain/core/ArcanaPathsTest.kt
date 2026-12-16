package com.arcana.brain.core

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Every path to Arcana's own files comes from [ArcanaPaths] (proposal 0022). */
class ArcanaPathsTest {
    /** The main sources of both modules (the tests run from `core/`). */
    private fun sources(): List<Path> {
        val root = generateSequence(Path.of("").toAbsolutePath()) { it.parent }.first { Files.isDirectory(it.resolve("core/src/main")) }
        return listOf("core/src/main", "app/src/main").map { root.resolve(it) }.filter { Files.isDirectory(it) }.flatMap { dir ->
            Files.walk(dir).use { s -> s.filter { it.extension == "kt" }.toList() }
        }
    }

    @Test
    fun noSourceBuildsAPathToArcanasFilesByItself() {
        val literal = Regex("\"\\.arcana[/\"]")
        val derived = Regex("""ConfigStore\.defaultPath\(\)\s*\.\s*(resolveSibling|parent|toAbsolutePath)""")
        val offenders = sources().filter { it.fileName.toString() != "ArcanaPaths.kt" }.flatMap { file ->
            file.readText().lineSequence().withIndex()
                .filter { (_, line) -> !line.trimStart().startsWith("*") && !line.trimStart().startsWith("//") && (literal.containsMatchIn(line) || derived.containsMatchIn(line)) }
                .map { (i, line) -> "${file.fileName}:${i + 1}: ${line.trim().take(120)}" }.toList()
        }
        assertTrue(offenders.isEmpty(), "Build these paths with ArcanaPaths:\n" + offenders.joinToString("\n"))
    }

    @Test
    fun theDataAreasSitUnderTheRootTheyAreGiven() {
        val root = Files.createTempDirectory("arcana-data")
        assertEquals(root.resolve("chats"), ArcanaPaths.chats(root))
        assertEquals(root.resolve("backups"), ArcanaPaths.backups(root))
        assertEquals(root.resolve("trash"), ArcanaPaths.trash(root))
        assertEquals(root.resolve("usage.jsonl"), ArcanaPaths.usage(root))
        assertEquals(root.resolve("model-profiles.json"), ArcanaPaths.modelProfiles(root))
        val vault = Files.createTempDirectory("vault")
        assertEquals(vault.resolve(".arcana/evals"), ArcanaPaths.evals(vault))
        assertEquals(vault.resolve(".arcana/work"), ArcanaPaths.work(vault))
        assertEquals(vault.resolve(".arcana/skills"), ArcanaPaths.vaultSkills(vault))
    }
}
