package com.arcana.brain.core

import java.nio.file.Files
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `/undo` (proposal 0016, phase 5): the journal of the tools' file changes and what reverting does and refuses. */
class ChangeJournalTest {
    private fun call(name: String, vararg args: Pair<String, String>) = ToolCall(ToolFunction(name, buildJsonObject { args.forEach { (k, v) -> put(k, JsonPrimitive(v)) } }))

    @Test
    fun everyKindOfChangeCanBeTakenBack() {
        val root = Files.createTempDirectory("arcana-undo")
        val vault = Files.createDirectories(root.resolve("v"))
        Files.writeString(vault.resolve("a.txt"), "one\ntwo\n")
        Files.writeString(vault.resolve("gone.txt"), "keep me")
        val box = ToolBox(Vault(vault), emptyList(), root.resolve("b"))
        box.execute(call("read_file", "path" to "a.txt"))
        box.execute(call("edit_file", "path" to "a.txt", "old" to "two", "new" to "2"))
        box.execute(call("write_file", "path" to "new.txt", "content" to "hello"))
        box.execute(call("write_file", "path" to "a.txt", "content" to "x\n", "append" to "true"))
        box.execute(call("delete_path", "path" to "gone.txt"))
        assertEquals(4, box.journal.size)
        assertEquals(listOf("gone.txt: restored from the trash"), box.journal.undo(1))
        assertEquals("keep me", Files.readString(vault.resolve("gone.txt")))
        assertEquals(listOf("a.txt: the appended text was removed"), box.journal.undo(1))
        assertEquals("one\n2\n", Files.readString(vault.resolve("a.txt")))
        val rest = box.journal.undo(Int.MAX_VALUE)
        assertEquals(listOf("new.txt: the new file was removed", "a.txt: back to the version before the change"), rest)
        assertEquals("one\ntwo\n", Files.readString(vault.resolve("a.txt")))
        assertTrue(!Files.exists(vault.resolve("new.txt")))
        assertTrue(box.journal.undo(1).single().startsWith("Nothing to undo"))
    }

    @Test
    fun aFileYouChangedSinceIsNeverOverwritten() {
        val root = Files.createTempDirectory("arcana-undo2")
        val vault = Files.createDirectories(root.resolve("v"))
        Files.writeString(vault.resolve("a.txt"), "one\n")
        val box = ToolBox(Vault(vault), emptyList(), root.resolve("b"))
        box.execute(call("read_file", "path" to "a.txt"))
        box.execute(call("edit_file", "path" to "a.txt", "old" to "one", "new" to "two"))
        Files.writeString(vault.resolve("a.txt"), "the user typed this\n")
        val r = box.journal.undo(1).single()
        assertTrue("not reverted" in r && "changed after the tool left it" in r, r)
        assertEquals("the user typed this\n", Files.readString(vault.resolve("a.txt")))
    }

    @Test
    fun theJournalAndTheStampsCanBeSharedByToolboxesOfLaterMessages() {
        val root = Files.createTempDirectory("arcana-undo3")
        val vault = Files.createDirectories(root.resolve("v"))
        Files.writeString(vault.resolve("a.txt"), "one\n")
        val journal = ChangeJournal(); val stamps = FileStamps()
        val first = ToolBox(Vault(vault), emptyList(), root.resolve("b"), stamps = stamps, journal = journal)
        first.execute(call("read_file", "path" to "a.txt"))
        val second = ToolBox(Vault(vault), emptyList(), root.resolve("b"), stamps = stamps, journal = journal)
        assertTrue(second.execute(call("edit_file", "path" to "a.txt", "old" to "one", "new" to "1")).startsWith("Edited"), "the read in an earlier message still counts")
        assertEquals(1, journal.size)
    }
}
