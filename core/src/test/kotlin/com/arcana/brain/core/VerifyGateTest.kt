package com.arcana.brain.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VerifyGateTest {
    private fun call(name: String, vararg a: Pair<String, String>) = ToolCall(ToolFunction(name, JsonObject(a.associate { (k, v) -> k to JsonPrimitive(v) })))
    private fun turn(c: ToolCall, result: String) = listOf(ChatMessage.assistantCalls("", listOf(c), null), ChatMessage("tool", result, toolName = c.name))
    private val edit = turn(call("edit_file", "path" to "src/a.kt", "old" to "x", "new" to "y"), "Edited src/a.kt: 1 change")

    @Test
    fun aTurnThatChangedFilesAndRanNoCheckGetsOneReminder() {
        val m = listOf(ChatMessage.user("fix the bug")) + edit
        val r = VerifyGate.reminder(m, listOf("./gradlew test"))
        assertNotNull(r)
        assertTrue("(src/a.kt)" in r && "gradlew" !in r && "{files}" !in r, "the files, and no command of one kind of project: $r")
        assertTrue(VerifyGate.isNudge(r) && Oracul.isArcanaPrompt(r))
    }

    @Test
    fun aChangedTextStillGetsTheFilesAndIsRecognised() {
        val m = listOf(ChatMessage.user("fix the bug")) + edit
        try {
            for (own in listOf("Check your work before you finish.", "{files} changed: check them.", "Look at {files} and check it.")) {
                PromptCatalog.overrides = mapOf("verify-reminder" to own)
                val r = VerifyGate.reminder(m, emptyList())!!
                assertTrue("src/a.kt" in r && "{files}" !in r, r)
                assertTrue(VerifyGate.isNudge(r), r)
                assertEquals("verify-reminder", PromptCatalog.nudgeOf(r)?.id)
                assertTrue(!VerifyGate.isNudge("fix the bug") && PromptCatalog.nudgeOf("fix the bug") == null)
            }
        } finally {
            PromptCatalog.overrides = emptyMap()
        }
    }

    @Test
    fun aPassingCheckAfterTheLastChangeSilencesIt_aFailingOrEarlierOneDoesNot() {
        val ok = turn(call("run_command", "command" to "./gradlew test"), "exit code 0\nBUILD SUCCESSFUL")
        val bad = turn(call("run_command", "command" to "./gradlew test"), "exit code 1\nFAILED")
        val user = listOf(ChatMessage.user("fix the bug"))
        assertNull(VerifyGate.reminder(user + edit + ok, listOf("./gradlew test")))
        assertNotNull(VerifyGate.reminder(user + edit + bad, listOf("./gradlew test")))
        assertNotNull(VerifyGate.reminder(user + ok + edit, listOf("./gradlew test")), "a check before the last change does not count")
        assertNull(VerifyGate.reminder(user + edit + turn(call("run_command", "command" to "pytest -q"), "exit code 0\n3 passed"), emptyList()), "a command that looks like a check counts without a known project command")
        assertNotNull(VerifyGate.reminder(user + edit + turn(call("run_command", "command" to "ls"), "exit code 0\na"), emptyList()))
    }

    @Test
    fun nothingChangedOrAFailedEditNeedsNoCheck_andOnlyTheLastTurnCounts() {
        val user = ChatMessage.user("explain it")
        assertNull(VerifyGate.reminder(listOf(user) + turn(call("read_file", "path" to "a"), "text"), emptyList()))
        assertNull(VerifyGate.reminder(listOf(user) + turn(call("edit_file", "path" to "a", "old" to "x", "new" to "y"), "Error: not found"), emptyList()))
        assertNull(VerifyGate.reminder(listOf(ChatMessage.user("fix")) + edit + listOf(ChatMessage.assistant("done")) + listOf(ChatMessage.user("thanks, now explain")), emptyList()), "an earlier turn is not this one")
        assertEquals(null, VerifyGate.reminder(emptyList(), emptyList()))
    }

    @Test
    fun onlyChangesInsideTheWorkingFolderCount() {
        val project = java.nio.file.Path.of("/work/proj")
        val user = listOf(ChatMessage.user("do it"))
        fun editOf(path: String) = turn(call("edit_file", "path" to path, "old" to "x", "new" to "y"), "Edited $path: 1 change")
        assertNotNull(VerifyGate.reminder(user + editOf("src/a.kt"), emptyList(), project), "a relative path is inside the project")
        assertNotNull(VerifyGate.reminder(user + editOf("/work/proj/src/a.kt"), emptyList(), project))
        assertNull(VerifyGate.reminder(user + editOf("/work/other/notes.md"), emptyList(), project), "a file elsewhere needs no project check")
        assertNull(VerifyGate.reminder(user + editOf("/work/proj/../other/a.md"), emptyList(), project))
    }

    @Test
    fun aNoteOfTheVaultNeedsNoProjectCheck() {
        val root = java.nio.file.Files.createTempDirectory("gate")
        val project = java.nio.file.Files.createDirectories(root.resolve("proj/src")).parent
        val vault = java.nio.file.Files.createDirectories(root.resolve("vault/Research/Plans")).parent.parent
        java.nio.file.Files.writeString(vault.resolve("Research/Plans/Trip.md"), "x")
        java.nio.file.Files.writeString(vault.resolve("README.md"), "x")
        java.nio.file.Files.writeString(project.resolve("README.md"), "x")
        val user = listOf(ChatMessage.user("do it"))
        fun nudge(path: String, project: java.nio.file.Path, tool: String = "edit_file") = VerifyGate.reminder(user + turn(call(tool, "path" to path), "Done"), emptyList(), project, vault)
        assertNull(nudge("Research/Plans/Trip.md", project), "the file tool wrote it in the vault")
        assertNull(nudge("Research/Plans/Gone.md", project, "delete_path"), "a deleted note: its folder is only in the vault")
        assertNull(nudge(vault.resolve("README.md").toString(), project))
        assertNotNull(nudge("README.md", project), "the project's own file comes first")
        assertNotNull(nudge("src/new.kt", project))
        assertNotNull(nudge("lib/new.kt", project), "in neither: the project is the base")
        assertNull(nudge("Research/Plans/Trip.md", vault), "the vault itself is the Working folder: a note is still a note")
        assertNotNull(nudge("tools/run.py", vault), "code in it is still checked")
    }
}
