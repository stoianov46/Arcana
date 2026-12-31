package com.arcana.brain.core

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** `.gitignore` for the search tools and the new `grep_files` options (proposal 0016, phase 4). */
class GrepAndGitIgnoreTest {
    private fun call(name: String, vararg args: Pair<String, String>) = ToolCall(ToolFunction(name, buildJsonObject { args.forEach { (k, v) -> put(k, JsonPrimitive(v)) } }))

    @Test
    fun gitignoreRulesFollowGit() {
        val base = Path.of("/p")
        val g = GitIgnore.parse(base, "# c\nnode_modules/\n*.log\n/build\ndocs/*.tmp\n!keep.log\n**/gen/\n")
        assertTrue(g.ignores(base.resolve("node_modules"), true))
        assertFalse(g.ignores(base.resolve("node_modules"), false), "a folder-only rule skips a file of that name")
        assertTrue(g.ignores(base.resolve("a/b/x.log"), false))
        assertFalse(g.ignores(base.resolve("a/keep.log"), false), "negation")
        assertTrue(g.ignores(base.resolve("build"), true) && !g.ignores(base.resolve("src/build"), true), "anchored")
        assertTrue(g.ignores(base.resolve("docs/a.tmp"), false) && !g.ignores(base.resolve("x/docs/a.tmp"), false))
        assertTrue(g.ignores(base.resolve("src/main/gen"), true))
        assertFalse(g.ignores(base.resolve("src/Main.kt"), false))
    }

    @Test
    fun searchSkipsIgnoredFoldersAndGrepHasContextCountAndFiles() {
        val root = Files.createTempDirectory("arcana-grep")
        val vault = Files.createDirectories(root.resolve("vault"))
        val project = Files.createDirectories(root.resolve("p"))
        Files.createDirectories(project.resolve(".git"))
        Files.writeString(project.resolve(".gitignore"), "dist/\n")
        Files.createDirectories(project.resolve("dist"))
        Files.writeString(project.resolve("dist/out.js"), "needle in generated code\n")
        Files.createDirectories(project.resolve("src"))
        Files.writeString(project.resolve("src/a.kt"), "one\ntwo\nNeedle here\nfour\nfive\nsix\nseven\nneedle again\nnine\n")
        Files.writeString(project.resolve("src/b.kt"), "nothing\nneedle\n")
        val box = ToolBox(Vault(vault), emptyList(), root.resolve("b"), project = project)
        val plain = box.execute(call("grep_files", "pattern" to "needle"))
        assertTrue("src/a.kt:3: Needle here" in plain && "dist" !in plain, plain)
        assertTrue("out.js" !in box.execute(call("find_files", "name" to "out")), "an ignored folder is not walked by find_files either")
        val ctx = box.execute(call("grep_files", "pattern" to "needle", "context" to "1", "glob" to "a.kt"))
        assertTrue("a.kt-2- two" in ctx && "a.kt:3: Needle here" in ctx && "a.kt-4- four" in ctx && "--" in ctx && "a.kt-7- seven" in ctx && "a.kt:8: needle again" in ctx, ctx)
        val cs = box.execute(call("grep_files", "pattern" to "Needle", "case_sensitive" to "true", "glob" to "*.kt"))
        assertTrue("a.kt:3:" in cs && "a.kt:8:" !in cs && "b.kt" !in cs, cs)
        val files = box.execute(call("grep_files", "pattern" to "needle", "output" to "files"))
        assertEquals(listOf("a.kt", "b.kt"), files.lines().map { it.substringAfterLast('/') }.sorted())
        val count = box.execute(call("grep_files", "pattern" to "needle", "output" to "count"))
        assertTrue("a.kt: 2" in count && "b.kt: 1" in count, count)
        val per = box.execute(call("grep_files", "pattern" to "needle", "max_per_file" to "1", "glob" to "a.kt"))
        assertTrue("1 more matches in this file" in per, per)
        assertTrue(box.execute(call("grep_files", "pattern" to "x", "output" to "nope")).startsWith("Error:"))
    }

    @Test
    fun grepTakesOneFileAsPath() {
        val root = Files.createTempDirectory("arcana-grep-file")
        val vault = Files.createDirectories(root.resolve("vault"))
        val project = Files.createDirectories(root.resolve("p"))
        Files.writeString(project.resolve("Reports Overview.md"), "[[One]]\nplain\n[[Two]] and [[Three]]\n")
        Files.writeString(project.resolve("other.md"), "[[Four]]\n")
        Files.writeString(project.resolve(".gitignore"), "*.log\n")
        Files.writeString(project.resolve("run.log"), "[[Five]]\n")
        Files.writeString(project.resolve(".env"), "KEY=[[x]]\n")
        Files.writeString(project.resolve("doc.pdf"), "%PDF-1.4 [[x]]\n")
        Files.write(project.resolve("data.bin"), byteArrayOf(0xC3.toByte(), 0x28, 0xFF.toByte()))
        Files.write(project.resolve("big.txt"), ByteArray((TextFiles.MAX_FILE_BYTES + 1).toInt()) { 'a'.code.toByte() })
        val box = ToolBox(Vault(vault), emptyList(), root.resolve("b"), project = project)
        fun grep(path: String, vararg more: Pair<String, String>) = box.execute(call("grep_files", "pattern" to "\\[\\[", "path" to path, *more))
        val lines = grep("Reports Overview.md")
        assertTrue("Overview.md:1: [[One]]" in lines && "Overview.md:3: [[Two]]" in lines && "other.md" !in lines, lines)
        assertTrue(grep("Reports Overview.md", "output" to "count").endsWith("Reports Overview.md: 2"))
        assertTrue(grep("Reports Overview.md", "output" to "files").endsWith("Reports Overview.md"))
        assertTrue("Overview.md:1:" in grep("Reports Overview.md", "glob" to "*.kt"), "a named file is searched whatever the glob")
        assertTrue("run.log:1:" in grep("run.log"), "a named file is searched even when git ignores it")
        val none = box.execute(call("grep_files", "pattern" to "absent", "path" to "other.md"))
        assertEquals("No line matches \"absent\" in other.md.", none)
        for (refused in listOf(".env", "doc.pdf", "data.bin", "big.txt", "missing.md")) assertTrue(grep(refused).startsWith("Error:"), refused)
        assertTrue("is a file, not a folder" in box.execute(call("find_files", "name" to "x", "path" to "other.md")))
    }
}
