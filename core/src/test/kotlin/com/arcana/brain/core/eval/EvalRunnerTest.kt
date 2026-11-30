package com.arcana.brain.core.eval

import com.arcana.brain.core.ToolCall
import com.arcana.brain.core.ToolFunction
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class EvalRunnerTest {
    private val fixture = mapOf(
        "Cooking/Risotto.md" to "# Risotto\n\nToast the arborio rice in butter, then add stock a ladle at a time.\n",
        "Dev/Kotlin.md" to "# Kotlin\n\nCoroutines make asynchronous code look sequential.\n",
        "Dev/Gradle.md" to "# Gradle\n\nThe build tool runs tasks in a dependency graph.\n",
    )

    private fun call(name: String, vararg args: Pair<String, String>) = ToolCall(ToolFunction(name, buildJsonObject { args.forEach { (k, v) -> put(k, v) } }))

    /** A model that says what a list gives, round after round, then the last one's text. */
    private fun scripted(vararg rounds: EvalReply): EvalModel { var i = 0; return EvalModel { _, _ -> rounds[minOf(i++, rounds.size - 1)] } }

    @Test fun retrievalScoresTheRankOfTheExpectedNote() {
        val hit = EvalRunner.retrieval(EvalCase("rice", prompt = "arborio rice stock", fixture = fixture, expect = EvalExpect(notes = listOf("Cooking/Risotto.md"))))
        assertTrue(hit.passed); assertEquals(1.0, hit.score)
        val miss = EvalRunner.retrieval(EvalCase("wrong", prompt = "arborio rice stock", fixture = fixture, expect = EvalExpect(notes = listOf("Dev/Kotlin.md"))))
        assertFalse(miss.passed); assertEquals(0.0, miss.score)
    }

    @Test fun aToolsCasePassesWhenTheExpectedCallsAreMade() {
        val case = EvalCase("search-first", EvalLevel.TOOLS, "How do I cook risotto?", fixture,
            EvalExpect(tools = listOf(ExpectedCall("search_vault", mapOf("query" to "risotto")), ExpectedCall("read_note", mapOf("path" to "Risotto"))), answerContains = listOf("butter")))
        val model = scripted(
            EvalReply("", listOf(call("search_vault", "query" to "risotto"))),
            EvalReply("", listOf(call("read_note", "path" to "Cooking/Risotto.md"))),
            EvalReply("Toast the rice in butter first."),
        )
        val result = EvalRunner.tools(case, model)
        assertTrue(result.passed, result.detail)
    }

    @Test fun forbiddenUnknownAndMissingCallsFail() {
        val case = EvalCase("x", EvalLevel.TOOLS, "look", fixture, EvalExpect(tools = listOf(ExpectedCall("read_note")), forbid = listOf("list_dir")))
        val result = EvalRunner.tools(case, scripted(EvalReply("", listOf(call("list_dir", "path" to "."), call("teleport"))), EvalReply("done")))
        assertFalse(result.passed)
        assertTrue("forbidden tool list_dir" in result.detail && "unknown tool teleport" in result.detail && "missing call read_note" in result.detail, result.detail)
    }

    @Test fun aWriteAsksAndIsRefusedUnlessTheCaseApprovesIt() {
        val write = call("write_file", "path" to "Out.md", "content" to "hello")
        val expect = EvalExpect(files = listOf(ExpectedFile("Out.md", "hello")))
        val refused = EvalRunner.tools(EvalCase("w1", EvalLevel.TOOLS, "write it", fixture, expect), scripted(EvalReply("", listOf(write)), EvalReply("done")))
        assertFalse(refused.passed); assertTrue("does not exist" in refused.detail)
        val allowed = EvalRunner.tools(EvalCase("w2", EvalLevel.TOOLS, "write it", fixture, expect.copy(approve = listOf("write_file"))), scripted(EvalReply("", listOf(write)), EvalReply("done")))
        assertTrue(allowed.passed, allowed.detail)
    }

    @Test fun aModelThatNeverStopsFailsOnTheRoundLimit() {
        val case = EvalCase("loop", EvalLevel.TOOLS, "go", fixture, EvalExpect(maxRounds = 3))
        val result = EvalRunner.tools(case, scripted(EvalReply("", listOf(call("search_vault", "query" to "a")))))
        assertFalse(result.passed); assertTrue("more than 3 rounds" in result.detail)
    }

    @Test fun repeatsGiveTheShareOfPassingRuns() {
        val case = EvalCase("flaky", EvalLevel.TOOLS, "go", fixture, EvalExpect(answerContains = listOf("yes")), repeat = 2)
        var n = 0
        val result = EvalRunner.tools(case, EvalModel { _, _ -> EvalReply(if (n++ == 0) "yes" else "no") })
        assertEquals(0.5, result.score); assertFalse(result.passed); assertEquals(1, result.passes)
    }

    @Test fun aSuiteRoundTripsAndFixturesCannotLeaveTheVault() {
        val suite = EvalSuite("s", listOf(EvalCase("a", prompt = "q", fixture = fixture, expect = EvalExpect(notes = listOf("Dev/Kotlin.md")))))
        assertEquals(suite, EvalSuite.parse(EvalSuite.toJson(suite)))
        assertFailsWith<IllegalArgumentException> { EvalRunner.retrieval(EvalCase("evil", prompt = "q", fixture = mapOf("../escape.md" to "x"), expect = EvalExpect(notes = listOf("a.md")))) }
    }

    @Test fun runsAreStoredAndComparedByCase() {
        val dir = Files.createTempDirectory("eval-store")
        val store = EvalStore(dir.resolve("runs"))
        val before = EvalRun("s", "m", "2026-11-30T10-00-00", listOf(CaseResult("a", "tools", true, 1.0, "ok"), CaseResult("b", "tools", false, 0.0, "missing call x")))
        val after = EvalRun("s", "m", "2026-11-30T11-00-00", listOf(CaseResult("a", "tools", false, 0.0, "forbidden tool y was called"), CaseResult("b", "tools", true, 1.0, "ok")))
        store.save(before); store.save(after)
        assertEquals(listOf(before.at, after.at), store.runs("s", "m").map { it.at })
        val lines = EvalStore.compare(before, after)
        assertTrue(lines.any { it.contains("WORSE") && it.contains("a:") } && lines.any { it.contains("better") && it.contains("b") })
        assertTrue(lines.last().contains("1/2 → 1/2"))
    }

    private inline fun <reified T : Throwable> assertFailsWith(block: () -> Unit) { try { block() } catch (e: Throwable) { if (e is T) return; throw e }; throw AssertionError("expected ${T::class.simpleName}") }
}

class EvalJudgeTest {
    private val answer = "Toast the arborio rice in butter first. Then add hot stock a ladle at a time."
    private fun judge(reply: String) = EvalModel { _, _ -> EvalReply(reply) }
    private val rubric = listOf("names the first step", "mentions the stock")

    @Test fun anItemCountsOnlyWithAQuoteThatIsReallyThere() {
        val honest = EvalJudge.score(rubric, answer, "", judge("""```json
            [{"item":1,"pass":true,"quote":"Toast the arborio rice in butter first."},{"item":2,"pass":true,"quote":"add hot stock a ladle at a time"}]```"""))
        assertEquals(1.0, honest.score, honest.detail)
        val rubberStamp = EvalJudge.score(rubric, answer, "", judge("""[{"item":1,"pass":true,"quote":"Toast the arborio rice in butter first."},{"item":2,"pass":true,"quote":"Stir in the parmesan and serve."}]"""))
        assertEquals(0.5, rubberStamp.score); assertTrue("without a real quote" in rubberStamp.detail)
        val refused = EvalJudge.score(rubric, answer, "", judge("""[{"item":1,"pass":false,"quote":""}]"""))
        assertEquals(0.0, refused.score); assertTrue("item 1 failed" in refused.detail && "item 2 not judged" in refused.detail)
    }

    @Test fun aQuoteFromTheSourcesCounts_andAGarbledOrFailedJudgeScoresZero() {
        assertEquals(1.0, EvalJudge.score(listOf("cites the source"), "see the note", "Risotto: use arborio rice only.", judge("""[{"item":1,"pass":true,"quote":"use arborio rice only."}]""")).score)
        assertTrue("JSON array" in EvalJudge.score(rubric, answer, "", judge("looks good to me")).detail)
        assertTrue("judge failed" in EvalJudge.score(rubric, answer, "", EvalModel { _, _ -> error("down") }).detail)
    }

    @Test fun anAnswerCaseRunsTheModelThenTheJudge() {
        val fixture = mapOf("Risotto.md" to "# Risotto\n\nToast the arborio rice in butter.\n")
        val case = EvalCase("answer-quality", EvalLevel.ANSWER, "How do I start risotto?", fixture, EvalExpect(rubric = listOf("names the first step")))
        val model = EvalModel { _, _ -> EvalReply("Toast the arborio rice in butter first.") }
        val ok = EvalRunner.tools(case, model, judge("""[{"item":1,"pass":true,"quote":"Toast the arborio rice in butter"}]"""))
        assertTrue(ok.passed, ok.detail); assertTrue("the judge is the model" !in ok.detail)
        val self = EvalRunner.tools(case, model, model)
        assertFalse(self.passed); assertTrue("the judge is the model that answered" in self.detail)
        assertFalse(EvalRunner.tools(case, model, null).passed)
    }
}

/** The suites in `evals/` must not rot: they parse, and every tool they name still exists. */
class ShippedSuitesTest {
    @Test fun everyShippedSuiteParsesAndNamesRealTools() {
        val folder = listOf("evals", "../evals").map { java.nio.file.Path.of(it) }.first { Files.isDirectory(it) }
        val box = com.arcana.brain.core.ToolBox(com.arcana.brain.core.Vault(Files.createTempDirectory("vault")), emptyList(), Files.createTempDirectory("bk"), shell = true, web = true)
        val known = box.specs.map { it.name }.toSet() + com.arcana.brain.core.ChatTools.names
        val suites = Files.list(folder).use { s -> s.filter { it.toString().endsWith(".json") }.toList() }
        assertTrue(suites.size >= 3)
        for (file in suites) {
            val suite = EvalSuite.parse(Files.readString(file))
            assertTrue(suite.cases.isNotEmpty() && suite.cases.map { it.id }.distinct().size == suite.cases.size, "${file.fileName}: cases and unique ids")
            for (case in suite.cases) {
                val named = case.expect.tools.map { it.name } + case.expect.forbid + case.expect.approve
                named.filter { it !in known }.let { assertTrue(it.isEmpty(), "${file.fileName}/${case.id} names unknown tools $it") }
                if (case.level == EvalLevel.RETRIEVAL) assertTrue(case.expect.notes.all { it in case.fixture }, "${case.id}: expected notes are in the fixture")
                if (case.level == EvalLevel.ANSWER) assertTrue(case.expect.rubric.isNotEmpty(), "${case.id}: an answer case has a rubric")
            }
        }
    }
}
