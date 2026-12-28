package com.arcana.brain.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Every note Arcana adds says who added it: the software, the model, how, and for which request. */
class NoteStampTest {
    private val root = Files.createTempDirectory("arcana-stamp")
    private val vaultDir = Files.createDirectories(root.resolve("vault"))
    private val vault = Vault(vaultDir)

    private fun box(request: String?) = ToolBox(vault, emptyList(), root.resolve("backups"), outputFolder = "Research", model = "qwen:1b").also { it.request = request }

    private fun run(box: ToolBox, name: String, vararg args: Pair<String, String>) =
        runBlocking { box.execute(ToolCall(ToolFunction(name, JsonObject(args.associate { it.first to JsonPrimitive(it.second) })))) }

    private fun text(path: String) = Files.readString(vaultDir.resolve(path))

    @Test
    fun aNoteTheModelCreatesInAChatSaysWhoAndWhy() {
        run(box("save what we \"found\"\nabout caches"), "create_note", "title" to "Caches", "content" to "---\ntype: reference\ngenerator: someone-else\nmodel: made-up\n---\nbody")
        val note = text("Research/Caches.md")
        listOf("type: reference", "generator: arcana", "model: qwen:1b", "via: create_note", "why: \"save what we \\\"found\\\" about caches\"").forEach { assertTrue(it in note, "$it in $note") }
        assertTrue("someone-else" !in note && "made-up" !in note, note)
    }

    @Test
    fun aSkillIsNamedAndALongRequestIsCut() {
        val box = box("x".repeat(500))
        box.chatSkill = { "save-note" }
        run(box, "create_note", "title" to "N", "content" to "body")
        val note = text("Research/N.md")
        assertTrue("via: save-note" in note && "why: \"" + "x".repeat(200) + "…\"" in note, note)
    }

    @Test
    fun theSkillIsNotNamedTwice() {
        val box = box("make a report")
        box.chatSkill = { "create-explore-report" }
        run(box, "create_note", "title" to "R", "content" to "---\nskill: create-explore-report\nvia: create-explore-report\n---\nbody")
        val note = text("Research/R.md")
        assertTrue("skill: create-explore-report" in note && "via:" !in note && "generator: arcana" in note, note)
    }

    @Test
    fun aNoteWrittenAsAFileIsSignedAndAnEditIsNot() {
        val box = box("write it")
        val path = vaultDir.resolve("Made.md").toString()
        run(box, "write_file", "path" to path, "content" to "# Made\n")
        assertTrue(text("Made.md").startsWith("---\ncreated: ") && "via: write_file" in text("Made.md") && text("Made.md").endsWith("# Made\n"), text("Made.md"))
        Files.writeString(vaultDir.resolve("Mine.md"), "mine\n")
        run(box("append"), "write_file", "path" to vaultDir.resolve("Mine.md").toString(), "content" to "more\n", "append" to "true")
        assertEquals("mine\nmore\n", text("Mine.md"), "a note that was already there keeps its properties as they were")
    }

    @Test
    fun filesOutsideAChatAndFilesThatAreNotNotesAreLeftAsWritten() {
        run(box(null), "write_file", "path" to vaultDir.resolve("Eval.md").toString(), "content" to "exact")
        assertEquals("exact", text("Eval.md"), "an eval compares what the model wrote")
        run(box(null), "create_note", "title" to "Plain", "content" to "body")
        assertTrue("via:" !in text("Research/Plain.md") && "why:" !in text("Research/Plain.md"))
        run(box("make data"), "write_file", "path" to vaultDir.resolve("data.json").toString(), "content" to "{}")
        assertEquals("{}", text("data.json"))
    }
}
