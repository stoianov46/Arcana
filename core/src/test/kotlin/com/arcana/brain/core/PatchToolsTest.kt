package com.arcana.brain.core

import java.nio.file.Files
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PatchToolsTest {
    private fun call(name: String, vararg args: Pair<String, String>) = ToolCall(ToolFunction(name, buildJsonObject { args.forEach { (k, v) -> put(k, JsonPrimitive(v)) } }))

    @Test
    fun aDiffIsReadIntoHunks() {
        val p = PatchParse.parse("diff --git a/x.py b/x.py\nindex 1..2 100644\n--- a/x.py\n+++ b/x.py\n@@ -1,3 +1,3 @@\n def f():\n-    return 1\n+    return 2\n \n@@ -9 +9 @@\n-a\n+b\n")
        assertEquals(1, p.size)
        assertEquals("x.py", p[0].path)
        assertEquals(listOf("def f():\n    return 1", "a"), p[0].hunks.map { it.old })
        assertEquals(listOf("def f():\n    return 2", "b"), p[0].hunks.map { it.new })
        assertTrue(PatchParse.parse("--- /dev/null\n+++ b/n.txt\n@@\n+hello\n")[0].create)
        assertFailsWith<IllegalArgumentException> { PatchParse.parse("just some text") }
        assertFailsWith<IllegalArgumentException> { PatchParse.parse("--- a/x\n+++ /dev/null\n@@\n-a\n") }
        assertFailsWith<IllegalArgumentException> { PatchParse.parse("--- a/x\n+++ b/y\n@@\n-a\n+b\n") }
    }

    @Test
    fun theToolPatchesSeveralFilesAllOrNothing_withoutLineNumbers() {
        val root = Files.createTempDirectory("arcana-patch")
        val vault = Files.createDirectories(root.resolve("v"))
        Files.writeString(vault.resolve("a.txt"), "one\ntwo\nthree\nfour\n")
        Files.writeString(vault.resolve("b.txt"), "alpha\nbeta\n")
        val box = ToolBox(Vault(vault), emptyList(), root.resolve("b"))
        box.execute(call("read_file", "path" to "a.txt")); box.execute(call("read_file", "path" to "b.txt"))
        val good = "--- a/a.txt\n+++ b/a.txt\n@@\n one\n-two\n+2\n three\n--- a/b.txt\n+++ b/b.txt\n@@\n alpha\n-beta\n+BETA\n+gamma\n--- /dev/null\n+++ b/c.txt\n@@\n+new file\n"
        val r = box.execute(call("apply_patch", "patch" to good))
        assertTrue(r.startsWith("Patched 3 files"), r)
        assertEquals("one\n2\nthree\nfour\n", Files.readString(vault.resolve("a.txt")))
        assertEquals("alpha\nBETA\ngamma\n", Files.readString(vault.resolve("b.txt")))
        assertEquals("new file\n", Files.readString(vault.resolve("c.txt")))
        assertEquals(3, box.journal.size)
        // one bad hunk: nothing is written, the nearest text is shown
        val bad = "--- a/a.txt\n+++ b/a.txt\n@@\n one\n-2\n+TWO\n--- a/b.txt\n+++ b/b.txt\n@@\n alpha\n-betta\n+x\n"
        val e = box.execute(call("apply_patch", "patch" to bad))
        assertTrue(e.startsWith("Error:") && "b.txt" in e && "Nothing was changed" in e, e)
        assertEquals("one\n2\nthree\nfour\n", Files.readString(vault.resolve("a.txt")), "the first file was not touched")
    }

    @Test
    fun aPatchOfAFileNeverReadOrAlreadyExistingIsRefused() {
        val root = Files.createTempDirectory("arcana-patch2")
        val vault = Files.createDirectories(root.resolve("v"))
        Files.writeString(vault.resolve("a.txt"), "one\ntwo\n")
        val box = ToolBox(Vault(vault), emptyList(), root.resolve("b"))
        assertTrue(box.execute(call("apply_patch", "patch" to "--- a/a.txt\n+++ b/a.txt\n@@\n one\n-two\n+2\n")).contains("was not read in this session"))
        assertTrue(box.execute(call("apply_patch", "patch" to "--- /dev/null\n+++ b/a.txt\n@@\n+x\n")).contains("already exists"))
        assertEquals("apply_patch", box.find("apply_patch")!!.name)
    }
}
