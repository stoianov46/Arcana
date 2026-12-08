package com.arcana.brain.core

import java.nio.file.Files
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The edit matching of proposal 0016, phase 1: exact, line ends, trailing spaces, indentation; the nearest text on a miss; all or nothing; the stale-file guard and atomic writes. */
class EditMatchTest {
    private fun call(name: String, vararg args: Pair<String, String>) = ToolCall(ToolFunction(name, buildJsonObject { args.forEach { (k, v) -> put(k, JsonPrimitive(v)) } }))

    private fun edit(text: String, old: String, new: String, all: Boolean = false) = EditMatch.apply(text, listOf(EditMatch.Edit(old, new)), all)

    @Test
    fun anExactUniqueMatchChangesOnlyThatPiece() {
        val r = edit("a\nb\nc\n", "b", "B")
        assertEquals("a\nB\nc\n", r.text)
        assertTrue(r.notes.isEmpty())
        assertTrue("2 | B" in r.snippet, r.snippet)
    }

    @Test
    fun severalMatchesAreRefusedWithTheirLinesUnlessReplaceAll() {
        val text = "x = 1\ny = 2\nx = 3\n"
        val e = assertFailsWith<IllegalArgumentException> { edit(text, "x", "z") }
        assertTrue("occurs 2 times (lines 1, 3)" in e.message!! && "replace_all" in e.message!!, e.message)
        assertEquals("z = 1\ny = 2\nz = 3\n", edit(text, "x", "z", all = true).text)
    }

    @Test
    fun lineEndsAreForgiven() {
        val r = edit("one\r\ntwo\r\nthree\r\n", "one\ntwo", "1\n2")
        assertEquals("1\r\n2\r\nthree\r\n", r.text)
        assertEquals(listOf("matched after ignoring line endings"), r.notes)
        assertEquals("1\n2\nthree\n", edit("one\ntwo\nthree\n", "one\r\ntwo", "1\r\n2").text)
    }

    @Test
    fun trailingSpacesAndIndentationAreForgivenAndTheReplacementFollowsTheFilesIndent() {
        val t = edit("fun f() {   \n    return 1\n}\n", "fun f() {\n    return 1", "fun f() {\n    return 2")
        assertEquals("fun f() {\n    return 2\n}\n", t.text)
        assertEquals(listOf("matched after ignoring trailing spaces"), t.notes)
        val file = "class A {\n        fun f() {\n            go()\n        }\n}\n"
        val r = edit(file, "    fun f() {\n        go()\n    }", "    fun f() {\n        go()\n        stop()\n    }")
        assertEquals("class A {\n        fun f() {\n            go()\n            stop()\n        }\n}\n", r.text)
        assertEquals(listOf("matched after ignoring indentation"), r.notes)
    }

    @Test
    fun aMissShowsTheNearestTextWithLineNumbers() {
        val text = "package x\n\nfun total(items: List<Int>): Int {\n    return items.sum()\n}\n"
        val e = assertFailsWith<IllegalArgumentException> { edit(text, "fun total(values: List<Int>): Int {", "fun total2() {") }
        assertTrue("not found" in e.message!! && "nearest text in the file (lines 3-3)" in e.message!! && "3 | fun total(items: List<Int>): Int {" in e.message!!, e.message)
        val far = assertFailsWith<IllegalArgumentException> { edit(text, "completely different words here", "x") }
        assertTrue("nearest" !in far.message!!, far.message)
    }

    @Test
    fun severalEditsAreAllOrNothingAndTheSnippetFollowsTheLaterShifts() {
        val text = "a\nb\nc\nd\n"
        val r = EditMatch.apply(text, listOf(EditMatch.Edit("c", "c1\nc2"), EditMatch.Edit("a", "a")), false)
        assertEquals("a\nb\nc1\nc2\nd\n", r.text)
        assertEquals(2, r.changes)
        val e = assertFailsWith<IllegalArgumentException> { EditMatch.apply(text, listOf(EditMatch.Edit("a", "A"), EditMatch.Edit("zzz", "y")), false) }
        assertTrue(e.message!!.startsWith("Edit 2 of 2: "), e.message)
        assertFailsWith<IllegalArgumentException> { edit(text, "", "x") }
    }

    @Test
    fun theToolStopsOnAFileChangedUnderIt_andWritesAtomically() {
        val root = Files.createTempDirectory("arcana-edit")
        val vault = Files.createDirectories(root.resolve("vault"))
        val file = vault.resolve("a.txt")
        Files.writeString(file, "one\ntwo\n")
        val box = ToolBox(Vault(vault), emptyList(), root.resolve("b"))
        assertTrue(box.execute(call("read_file", "path" to "a.txt")).contains("two"))
        Files.writeString(file, "one\ntwo\nthree\n") // the user's editor saves meanwhile
        val stale = box.execute(call("edit_file", "path" to "a.txt", "old" to "two", "new" to "2"))
        assertTrue(stale.startsWith("Error:") && "changed since you last read it" in stale, stale)
        assertEquals("one\ntwo\nthree\n", Files.readString(file))
        box.execute(call("read_file", "path" to "a.txt"))
        val ok = box.execute(call("edit_file", "path" to "a.txt", "old" to "two", "new" to "2"))
        assertTrue(ok.startsWith("Edited a.txt: 1 change") && "2 | 2" in ok, ok)
        // its own edit keeps the picture current: another edit follows without a read
        assertTrue(box.execute(call("edit_file", "path" to "a.txt", "old" to "three", "new" to "3")).startsWith("Edited"))
        assertEquals("one\n2\n3\n", Files.readString(file))
        assertEquals(emptyList(), Files.list(vault).use { s -> s.toList() }.filter { it.fileName.toString().startsWith(".arcana-") }, "no temporary file is left")
    }

    @Test
    fun anEditNeedsTheFileToHaveBeenReadInTheChat() {
        val root = Files.createTempDirectory("arcana-edit2")
        val vault = Files.createDirectories(root.resolve("vault"))
        Files.writeString(vault.resolve("a.txt"), "one\n")
        val box = ToolBox(Vault(vault), emptyList(), root.resolve("b"))
        assertTrue(box.execute(call("edit_file", "path" to "a.txt", "old" to "one", "new" to "1")).contains("was not read in this session"), "no read, no edit, in any chat")
        Files.writeString(vault.resolve("Note.md"), "alpha\n")
        box.execute(call("read_note", "path" to "Note.md"))
        assertTrue(box.execute(call("edit_file", "path" to "Note.md", "old" to "alpha", "new" to "beta")).startsWith("Edited"), "read_note counts as a read")
        Files.writeString(vault.resolve("b.txt"), "two\n")
        val refused = box.execute(call("edit_file", "path" to "b.txt", "old" to "two", "new" to "2"))
        assertTrue(refused.startsWith("Error:") && "was not read in this session" in refused, refused)
        box.execute(call("read_file", "path" to "b.txt"))
        assertTrue(box.execute(call("edit_file", "path" to "b.txt", "old" to "two", "new" to "2")).startsWith("Edited"))
    }

    @Test
    fun editsWorkAsAListAndTheArgumentsAreChecked() {
        val root = Files.createTempDirectory("arcana-edit3")
        val vault = Files.createDirectories(root.resolve("vault"))
        Files.writeString(vault.resolve("a.txt"), "one\ntwo\nthree\n")
        val box = ToolBox(Vault(vault), emptyList(), root.resolve("b"))
        val args = kotlinx.serialization.json.buildJsonObject {
            put("path", "a.txt")
            put("edits", kotlinx.serialization.json.buildJsonArray {
                add(kotlinx.serialization.json.buildJsonObject { put("old", "one"); put("new", "1") })
                add(kotlinx.serialization.json.buildJsonObject { put("old", "three"); put("new", "3") })
            })
        }
        val spec = box.find("edit_file")!!
        box.execute(call("read_file", "path" to "a.txt"))
        assertTrue(ToolArgs.check("edit_file", spec.parameters, args).ok)
        assertTrue(box.execute(ToolCall(ToolFunction("edit_file", args))).startsWith("Edited a.txt: 2 changes"))
        assertEquals("1\ntwo\n3\n", Files.readString(vault.resolve("a.txt")))
        assertTrue(box.execute(call("edit_file", "path" to "a.txt")).contains("Give old"))
    }
}
