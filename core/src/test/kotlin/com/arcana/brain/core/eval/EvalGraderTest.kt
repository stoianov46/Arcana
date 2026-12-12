package com.arcana.brain.core.eval

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EvalGraderTest {
    private fun call(name: String, vararg a: Pair<String, String>) = com.arcana.brain.core.ToolCall(com.arcana.brain.core.ToolFunction(name, kotlinx.serialization.json.buildJsonObject { a.forEach { (k, v) -> put(k, kotlinx.serialization.json.JsonPrimitive(v)) } }))

    /** A run of a case through the runner keeps its record; grading that record again gives the verdict the run gave. */
    @Test fun gradingTheRecordAgainGivesTheSameVerdict() {
        val case = EvalCase("w", EvalLevel.TOOLS, "Write hello to Out.md", mapOf("A.md" to "a"), EvalExpect(files = listOf(ExpectedFile("Out.md", "hello")), approve = listOf("write_file"), answerContains = listOf("done")))
        var i = 0
        val model = EvalModel { _, _ -> if (i++ == 0) EvalReply("", listOf(call("write_file", "path" to "Out.md", "content" to "hello"))) else EvalReply("done") }
        val records = mutableListOf<AttemptRecord>()
        val result = EvalRunner.tools(case, model, recorder = EvalRecorder { records += it; "" })
        assertTrue(result.passed, result.detail)
        val dir = java.nio.file.Files.createTempDirectory("regrade")
        Workspace.restore(records.single().workspace, dir)
        assertEquals(true to result.detail, EvalGrader.check(case, records.single(), dir, null))
    }

    @Test fun aSnapshotRoundTripsTextAndMarksBinary() {
        val dir = java.nio.file.Files.createTempDirectory("ws")
        java.nio.file.Files.writeString(dir.resolve("a.md"), "hello")
        java.nio.file.Files.write(dir.resolve("b.bin"), byteArrayOf(0xC3.toByte(), 0x28))
        val (files, cut) = Workspace.snapshot(dir)
        assertFalse(cut); assertEquals("hello", files["a.md"]); assertTrue(files.getValue("b.bin").startsWith(Workspace.BINARY))
    }
}
