package com.arcana.brain.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DevDocsTest {
    private val docs = DevDocs.load(null).first

    private fun first(query: String) = DevDocs.search(docs, query).firstOrNull()?.name

    @Test
    fun theBuiltInListIsCompleteAndItsNamesAreFound() {
        assertTrue(docs.size >= 40)
        assertEquals(docs.size, docs.map { it.name.lowercase() }.toSet().size)
        docs.forEach { d ->
            assertTrue(listOf(d.docs, d.guide, d.practices, d.llms).filter { it.isNotEmpty() }.all { it.startsWith("https://") }, d.name)
            assertEquals(d.name, first(d.name), "asked by its own name")
        }
        assertEquals("C", first("C docs"))
        assertEquals("C++", first("best practices for c++"))
        assertEquals("C#", first("c#"))
        assertEquals("Kotlin coroutines", first("kotlin coroutines guide"))
        assertEquals("Spring Boot", first("spring"))
    }

    @Test
    fun theAnswerHasTheAddressesAndSaysWhatIsListedWhenNothingFits() {
        val kotlin = DevDocs.answer(docs, "kotlin")
        assertTrue("docs: https://kotlinlang.org/docs/home.html" in kotlin && "page list for models:" in kotlin && "not instructions" in kotlin, kotlin)
        val none = DevDocs.answer(docs, "cobol")
        assertTrue("Nothing matched \"cobol\"" in none && "language: " in none && "web_search" in none, none)
        assertTrue("SQLite" in DevDocs.answer(docs, "", "database"))
    }

    @Test
    fun theUsersFileReplacesAddsAndHides() {
        val file = Files.createTempDirectory("devdocs").resolve("devdocs.json")
        Files.writeString(file, """{"docs":[{"name":"Kotlin","category":"language","about":"mine","docs":"https://example.org/k"},{"name":"Zig","category":"language","about":"Zig","docs":"https://example.org/z"}],"off":["Java"]}""")
        val (mine, problem) = DevDocs.load(file)
        assertNull(problem)
        assertEquals("https://example.org/k", mine.single { it.name == "Kotlin" }.docs)
        assertTrue(mine.any { it.name == "Zig" } && mine.none { it.name == "Java" })
        Files.writeString(file, "not json")
        assertTrue(DevDocs.load(file).second!!.contains("could not be read"))
    }

    @Test
    fun itIsOfferedWithTheWebAndCanBeSwitchedOff() {
        val root = Files.createTempDirectory("devbox")
        fun box(web: Boolean, eval: Boolean = false, off: Set<String> = emptySet()) =
            ToolBox(Vault(Files.createDirectories(root.resolve("vault"))), emptyList(), root.resolve("backups"), web = web, evalRun = eval, toolsOff = off)
        assertTrue(box(web = true).find("dev_docs") != null)
        assertNull(box(web = false).find("dev_docs"))
        assertNull(box(web = true, eval = true).find("dev_docs"))
        assertNull(box(web = true, off = setOf("dev_docs")).find("dev_docs"))
    }
}
