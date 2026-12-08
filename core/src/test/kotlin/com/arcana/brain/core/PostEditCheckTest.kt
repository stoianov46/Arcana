package com.arcana.brain.core

import java.nio.file.Files
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PostEditCheckTest {
    private fun call(name: String, vararg args: Pair<String, String>) = ToolCall(ToolFunction(name, buildJsonObject { args.forEach { (k, v) -> put(k, JsonPrimitive(v)) } }))
    private val python = runCatching { ProcessBuilder("python3", "--version").redirectErrorStream(true).start().waitFor() == 0 }.getOrDefault(false)

    @Test
    fun onlyFastKindsHaveACheck() {
        val d = Files.createTempDirectory("arcana-pec")
        assertTrue(PostEditCheck.commandFor(d.resolve("a.py")) != null && PostEditCheck.commandFor(d.resolve("a.JSON")) != null && PostEditCheck.commandFor(d.resolve("a.mjs")) != null)
        assertNull(PostEditCheck.commandFor(d.resolve("A.kt")))
        assertNull(PostEditCheck.commandFor(d.resolve("notes.md")))
        assertNull(PostEditCheck.failure(d.resolve("missing.py")).takeIf { !python }, "no interpreter, no verdict")
    }

    @Test
    fun aBrokenPythonOrJsonFileIsReportedInTheSameAnswerAsTheEdit() {
        if (!python) return
        val root = Files.createTempDirectory("arcana-pec2")
        val vault = Files.createDirectories(root.resolve("v"))
        Files.writeString(vault.resolve("a.py"), "def f():\n    return 1\n")
        Files.writeString(vault.resolve("c.json"), "{\"a\": 1}\n")
        val box = ToolBox(Vault(vault), emptyList(), root.resolve("b"))
        box.execute(call("read_file", "path" to "a.py"))
        val bad = box.execute(call("edit_file", "path" to "a.py", "old" to "return 1", "new" to "return (1"))
        assertTrue(bad.startsWith("Edited a.py") && "Syntax check failed" in bad && "line 2" in bad, bad)
        val good = box.execute(call("edit_file", "path" to "a.py", "old" to "return (1", "new" to "return 2"))
        assertTrue("Syntax check" !in good, good)
        val json = box.execute(call("write_file", "path" to "c.json", "content" to "{\"a\": }"))
        assertTrue(json.startsWith("Replaced c.json") && "Syntax check failed" in json, json)
        assertEquals("{\"a\": }", Files.readString(vault.resolve("c.json")), "the file is written either way")
    }
}
