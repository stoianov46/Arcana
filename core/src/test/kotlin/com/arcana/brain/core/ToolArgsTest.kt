package com.arcana.brain.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ToolArgsTest {
    private fun obj(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    private val readFile = obj(
        """{"type":"object","properties":{"path":{"type":"string"},"start_line":{"type":"integer"},"recursive":{"type":"boolean"},
           "mode":{"type":"string","enum":["both","keywords","meaning"]},"options":{"type":"array","items":{"type":"string"}}},"required":["path"]}""",
    )

    @Test
    fun goodArgumentsPassUnchanged() {
        val c = ToolArgs.check("read_file", readFile, obj("""{"path":"a.md","start_line":3,"recursive":true}"""))
        assertTrue(c.ok)
        assertTrue(c.fixes.isEmpty())
        assertEquals(obj("""{"path":"a.md","start_line":3,"recursive":true}"""), c.args)
    }

    @Test
    fun harmlessSlipsAreFixed() {
        val c = ToolArgs.check("read_file", readFile, obj("""{"path":5,"start_line":"12","recursive":"yes","mode":"Keywords","options":"one"}"""))
        assertTrue(c.ok, c.problems.toString())
        assertEquals(JsonPrimitive("5"), c.args["path"])
        assertEquals(JsonPrimitive(12L), c.args["start_line"])
        assertEquals(JsonPrimitive(true), c.args["recursive"])
        assertEquals(JsonPrimitive("keywords"), c.args["mode"])
        assertEquals(JsonArray(listOf(JsonPrimitive("one"))), c.args["options"])
        assertEquals(5, c.fixes.size)
    }

    @Test
    fun aListWhereTextIsWantedBecomesLines() {
        // seen in saved chats: todo(items = [..]) where items is one text, one item per line
        val todo = obj("""{"type":"object","properties":{"items":{"type":"string"}},"required":["items"]}""")
        val c = ToolArgs.check("todo", todo, obj("""{"items":["[x] one","[ ] two"]}"""))
        assertTrue(c.ok)
        assertEquals(JsonPrimitive("[x] one\n[ ] two"), c.args["items"])
    }

    @Test
    fun textWhereAListIsWantedIsSplitOrParsed() {
        assertEquals(JsonArray(listOf(JsonPrimitive("A"), JsonPrimitive("B"))), ToolArgs.check("x", readFile, obj("""{"path":"p","options":"[\"A\",\"B\"]"}""")).args["options"])
        assertEquals(JsonArray(listOf(JsonPrimitive("A"), JsonPrimitive("B"))), ToolArgs.check("x", readFile, obj("""{"path":"p","options":"A\nB"}""")).args["options"])
        assertEquals(JsonArray(listOf(JsonPrimitive("A"), JsonPrimitive("B"))), ToolArgs.check("x", readFile, obj("""{"path":"p","options":"A; B"}""")).args["options"])
    }

    @Test
    fun unknownArgumentsAreDroppedAndARenamedRequiredOneIsTaken() {
        val dropped = ToolArgs.check("read_file", readFile, obj("""{"path":"a","summary":"x"}"""))
        assertTrue(dropped.ok)
        assertFalse("summary" in dropped.args)
        assertTrue(dropped.fixes.any { "summary" in it })
        val renamed = ToolArgs.check("read_file", readFile, obj("""{"file_path":"a.md"}"""))
        assertTrue(renamed.ok)
        assertEquals(JsonPrimitive("a.md"), renamed.args["path"])
    }

    @Test
    fun whatCannotBeFixedIsRejectedWithTheShape() {
        val c = ToolArgs.check("read_file", readFile, obj("""{"start_line":"abc","mode":"fast","recursive":[1]}"""))
        assertFalse(c.ok)
        assertTrue(c.problems.any { it.startsWith("start_line must be a whole number") })
        assertTrue(c.problems.any { it.startsWith("mode must be one of both, keywords, meaning") })
        assertTrue(c.problems.any { it.startsWith("recursive must be true or false") })
        assertTrue(c.problems.any { it == "path is missing" })
        val error = ToolArgs.error("read_file", readFile, c)
        assertTrue(error.startsWith("Error: the arguments of read_file do not fit:"))
        assertTrue("read_file(path: string, start_line?: integer, recursive?: boolean, mode?: both|keywords|meaning, options?: array)" in error, error)
        assertTrue("Nothing ran" in error)
    }

    @Test
    fun anEmptyRequiredTextIsAValueAndTwoCandidatesAreNamedNotGuessed() {
        // edit_file with new = "" deletes the old text: an empty text is not a missing argument
        assertTrue(ToolArgs.check("read_file", readFile, obj("""{"path":""}""")).ok)
        assertEquals(listOf("path is missing"), ToolArgs.check("read_file", readFile, obj("""{"path":null}""")).problems)
        val two = ToolArgs.check("read_file", readFile, obj("""{"file":"a","filename":"b"}"""))
        assertFalse(two.ok)
        assertTrue(two.problems.single().contains("did you mean path"), two.problems.toString())
    }

    @Test
    fun aFloatWithAFractionIsNotAnInteger() {
        assertFalse(ToolArgs.check("read_file", readFile, obj("""{"path":"a","start_line":2.5}""")).ok)
        assertEquals(JsonPrimitive(2L), ToolArgs.check("read_file", readFile, obj("""{"path":"a","start_line":2.0}""")).args["start_line"])
    }

    @Test
    fun theToolboxChecksBeforeRunning() {
        val dir = Files.createTempDirectory("args")
        val vault = Vault(dir)
        Files.writeString(dir.resolve("Note.md"), "hello")
        val box = ToolBox(vault, emptyList(), dir.resolve("backups"))
        val bad = box.execute(ToolCall(ToolFunction("read_note", obj("""{"limit":3}"""))))
        assertTrue(bad.startsWith("Error: the arguments of read_note do not fit: path is missing"), bad)
        val fixed = box.execute(ToolCall(ToolFunction("read_note", obj("""{"file":"Note.md"}"""))))
        assertTrue("hello" in fixed, fixed)
    }

    @Test
    fun everyChatToolHasASchema() {
        for (name in ChatTools.names) assertTrue(ChatTools.parameters(name) != null, name)
    }

    @Test
    fun everyToolSchemaIsReadable() {
        val dir = Files.createTempDirectory("args")
        val box = ToolBox(Vault(dir), emptyList(), dir.resolve("backups"), shell = true, web = true)
        for (spec in box.specs) {
            val sig = ToolArgs.signature(spec.name, spec.parameters)
            assertTrue(sig.startsWith(spec.name + "(") && !sig.contains("any"), sig)
        }
    }
}
