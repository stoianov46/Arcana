package com.arcana.brain.core.eval

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EvalRegradeTest {
    /** Runs [case] with a model that answers "hi", saves the run in a temporary vault, then edits the case in the vault's own suite file and grades again. */
    private fun setup(case: EvalCase): Pair<java.nio.file.Path, EvalRun> {
        val vault = java.nio.file.Files.createTempDirectory("vault")
        val suite = EvalSuite("mine", listOf(case))
        java.nio.file.Files.createDirectories(EvalCatalog.userFolder(vault))
        java.nio.file.Files.writeString(EvalCatalog.userFolder(vault).resolve("mine.json"), EvalSuite.toJson(suite))
        val results = EvalRunner.run(suite, EvalModel { _, _ -> EvalReply("hi there") }, recorder = AttemptStore(AttemptStore.folder(vault), "v", "h", "mine"))
        val run = EvalRun("mine", "m", EvalStore.now(), results, setup = "s", suiteHash = CaseKeys.suite(suite.cases))
        EvalCatalog.store(vault)!!.save(run)
        return vault to run
    }
    private fun rewrite(vault: java.nio.file.Path, case: EvalCase) = java.nio.file.Files.writeString(EvalCatalog.userFolder(vault).resolve("mine.json"), EvalSuite.toJson(EvalSuite("mine", listOf(case))))

    @Test fun aChangedExpectationIsGradedAgainWithoutAModel() {
        val case = EvalCase("c", EvalLevel.TOOLS, "Say hi", expect = EvalExpect(answerContains = listOf("bye")), repeat = 2)
        val (vault, run) = setup(case)
        assertEquals(0, run.results.single().passes)
        rewrite(vault, case.copy(expect = case.expect.copy(answerContains = listOf("hi"))))
        val report = EvalRegrade.all(vault, judge = null)
        assertEquals(1, report.regraded)
        assertEquals(2, EvalCatalog.store(vault)!!.all().single().results.single().passes)
    }

    @Test fun aChangedPromptIsStaleNotRegraded() {
        val case = EvalCase("c", EvalLevel.TOOLS, "Say hi", expect = EvalExpect(answerContains = listOf("hi")))
        val (vault, _) = setup(case)
        rewrite(vault, case.copy(prompt = "Say hello"))
        val report = EvalRegrade.all(vault, judge = null)
        assertEquals(0, report.regraded); assertEquals(1, report.stale.size)
    }

    @Test fun nothingChangedNothingIsDone() {
        val case = EvalCase("c", EvalLevel.TOOLS, "Say hi", expect = EvalExpect(answerContains = listOf("hi")))
        val (vault, _) = setup(case)
        assertEquals(0, EvalRegrade.all(vault, judge = null).regraded)
    }

    @Test fun aFileExpectationIsCheckedOnTheKeptWorkspace() {
        val call = com.arcana.brain.core.ToolCall(com.arcana.brain.core.ToolFunction("write_file", kotlinx.serialization.json.buildJsonObject { put("path", kotlinx.serialization.json.JsonPrimitive("Out.md")); put("content", kotlinx.serialization.json.JsonPrimitive("hello world")) }))
        var i = 0
        val case = EvalCase("f", EvalLevel.TOOLS, "Write it", mapOf("A.md" to "a"), EvalExpect(files = listOf(ExpectedFile("Out.md", "nope")), approve = listOf("write_file")))
        val vault = java.nio.file.Files.createTempDirectory("vault")
        java.nio.file.Files.createDirectories(EvalCatalog.userFolder(vault))
        java.nio.file.Files.writeString(EvalCatalog.userFolder(vault).resolve("mine.json"), EvalSuite.toJson(EvalSuite("mine", listOf(case))))
        val results = EvalRunner.run(EvalSuite("mine", listOf(case)), EvalModel { _, _ -> if (i++ == 0) EvalReply("", listOf(call)) else EvalReply("done") }, recorder = AttemptStore(AttemptStore.folder(vault), "v", "h", "mine"))
        EvalCatalog.store(vault)!!.save(EvalRun("mine", "m", EvalStore.now(), results, setup = "s"))
        assertFalse(results.single().passed)
        rewrite(vault, case.copy(expect = case.expect.copy(files = listOf(ExpectedFile("Out.md", "hello")))))
        EvalRegrade.all(vault, null)
        assertTrue(EvalCatalog.store(vault)!!.all().single().results.single().passed)
    }
}
