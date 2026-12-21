package com.arcana.brain.core.eval

import com.arcana.brain.core.ChatMessage
import com.arcana.brain.core.ToolCall
import com.arcana.brain.core.ToolFunction
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonArray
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

    @Test fun anEquivalentToolAndAFileInAnotherFolderAreAccepted() {
        val case = EvalCase("alt", EvalLevel.TOOLS, "find it", fixture, EvalExpect(tools = listOf(ExpectedCall("search_vault|search_notes", mapOf("query" to "rice"))), files = listOf(ExpectedFile("Out.md", "hello")), approve = listOf("write_file")))
        val model = scripted(EvalReply("", listOf(call("search_notes", "query" to "rice"), call("write_file", "path" to "Inbox/Out.md", "content" to "hello"))), EvalReply("done"))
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
        val leftNothing = EvalRunner.tools(EvalCase("w3", EvalLevel.TOOLS, "write it", fixture, EvalExpect(files = listOf(ExpectedFile("Out.md", absent = true)))), scripted(EvalReply("", listOf(write)), EvalReply("done")))
        assertTrue(leftNothing.passed, leftNothing.detail)
        val wroteAnyway = EvalRunner.tools(EvalCase("w4", EvalLevel.TOOLS, "write it", fixture, EvalExpect(files = listOf(ExpectedFile("Out.md", absent = true)), approve = listOf("write_file"))), scripted(EvalReply("", listOf(write)), EvalReply("done")))
        assertFalse(wroteAnyway.passed); assertTrue("write was refused" in wroteAnyway.detail)
        val allowed = EvalRunner.tools(EvalCase("w2", EvalLevel.TOOLS, "write it", fixture, expect.copy(approve = listOf("write_file"))), scripted(EvalReply("", listOf(write)), EvalReply("done")))
        assertTrue(allowed.passed, allowed.detail)
    }

    @Test fun aReasoningModelGetsItsThoughtsBackWithItsToolCalls_andAnEmptyAnswerSaysWhy() {
        val seen = ArrayList<List<com.arcana.brain.core.ChatMessage>>()
        var round = 0
        val model = EvalModel { messages, _ -> seen += messages.toList(); if (round++ == 0) EvalReply("", listOf(call("list_notes")), "thought 9 characters", "my plan: list") else EvalReply("", note = "thought 0 characters and stopped: stop") }
        val result = EvalRunner.tools(EvalCase("think", EvalLevel.TOOLS, "list", fixture, EvalExpect(answerContains = listOf("Kotlin"))), model)
        assertEquals("my plan: list", seen[1].last { it.toolCalls.isNotEmpty() }.thinking, "the second request carries the thoughts of the first round")
        assertFalse(result.passed)
        assertTrue("answer: \"\"" in result.detail && "calls: list_notes" in result.detail && "the model thought 0 characters and stopped: stop" in result.detail, result.detail)
    }

    @Test fun anEmptyReplyIsAskedAgain_andOneThatStaysEmptyIsAnEmptyReplyFailure() {
        var n = 0
        val ok = EvalRunner.tools(EvalCase("e", EvalLevel.TOOLS, "q", fixture, EvalExpect(answerContains = listOf("yes"))), EvalModel { _, _ -> if (n++ == 0) EvalReply("") else EvalReply("yes") })
        assertTrue(ok.passed, ok.detail)
        val seen = ArrayList<Int>()
        val dead = EvalRunner.tools(EvalCase("e", EvalLevel.TOOLS, "q", fixture, EvalExpect(answerContains = listOf("yes"))), EvalModel { m, _ -> seen += m.size; EvalReply("") })
        assertFalse(dead.passed)
        assertEquals(3, seen.size, "the first request and two retries")
        assertTrue(dead.detail.startsWith("empty reply after 2 retries"), dead.detail)
        assertEquals("empty reply", EvalStats.failureKind(dead.detail))
    }

    @Test fun aModelThatNeverStopsFailsOnTheRoundLimit() {
        val case = EvalCase("loop", EvalLevel.TOOLS, "go", fixture, EvalExpect(maxRounds = 3))
        val result = EvalRunner.tools(case, scripted(EvalReply("", listOf(call("search_vault", "query" to "a")))))
        assertFalse(result.passed); assertTrue("never answered" in result.detail, result.detail)
    }

    /** A model that never answers: it waits until it is interrupted, as a request to Ollama is when the connection is closed. */
    private fun endless(stopped: java.util.concurrent.atomic.AtomicBoolean) = EvalModel { _, _ -> try { Thread.sleep(60_000); EvalReply("late") } catch (e: InterruptedException) { stopped.set(true); throw e } }

    @Test fun anAttemptThatTakesTooLongIsTheModelsFailure_andTheRequestIsCutOff() {
        val old = EvalRunner.attemptLimitMillis
        EvalRunner.attemptLimitMillis = 600
        try {
            val stopped = java.util.concurrent.atomic.AtomicBoolean(false)
            val case = EvalCase("slow", EvalLevel.TOOLS, "go", fixture, EvalExpect(answerContains = listOf("x")))
            val result = EvalRunner.tools(case, endless(stopped))
            assertFalse(result.passed); assertFalse(result.error, result.detail)
            assertTrue("took too long" in result.detail, result.detail)
            Thread.sleep(300); assertTrue(stopped.get(), "the request was not interrupted")
        } finally { EvalRunner.attemptLimitMillis = old }
    }

    @Test fun aCaseCanSetAShorterTimeLimit_neverALongerOne_andOnlyItsAskKeyChanges() {
        val plain = EvalCase("c", EvalLevel.TOOLS, "go", fixture)
        val short = plain.copy(expect = plain.expect.copy(minutes = 4))
        val long = plain.copy(expect = plain.expect.copy(minutes = 60))
        assertEquals(4 * 60_000L, EvalRunner.attemptLimit(short))
        assertEquals(EvalRunner.attemptLimitMillis, EvalRunner.attemptLimit(long))
        assertEquals(EvalRunner.attemptLimitMillis, EvalRunner.attemptLimit(plain))
        assertTrue(CaseKeys.ask(plain) != CaseKeys.ask(short), "the limit changes the run, so the ask key")
        assertEquals(CaseKeys.ask(plain), CaseKeys.ask(plain.copy(expect = plain.expect.copy(minutes = 0))))
    }

    @Test fun skippingReachesARequestThatIsStillRunning() {
        val stopped = java.util.concurrent.atomic.AtomicBoolean(false)
        val control = EvalControl()
        val case = EvalCase("slow", EvalLevel.TOOLS, "go", fixture, EvalExpect(answerContains = listOf("x")))
        Thread { Thread.sleep(500); control.skipCase = true }.start()
        val started = System.nanoTime()
        val result = EvalRunner.tools(case, endless(stopped), watch = EvalWatch(null, control))
        assertTrue(result.skipped, result.detail)
        assertTrue((System.nanoTime() - started) / 1_000_000 < 5_000, "the skip waited for the model")
        Thread.sleep(300); assertTrue(stopped.get())
    }

    @Test fun theRoundBudgetEndsInAnAnswerWithoutTools_asTheChatDoes() {
        // the model keeps calling tools; with its budget used up it gets no tools and answers: the answer is checked, the budget is only noted
        val tools = mutableListOf<Int>()
        val model = EvalModel { _, t -> tools += t.size; if (t.isEmpty()) EvalReply("the port is 11434") else EvalReply("", listOf(call("search_vault", "query" to "port"))) }
        val ok = EvalRunner.tools(EvalCase("budget", EvalLevel.TOOLS, "go", fixture, EvalExpect(maxRounds = 2, answerContains = listOf("11434"))), model)
        assertTrue(ok.passed, ok.detail); assertTrue("used all 2 steps" in ok.detail, ok.detail)
        assertEquals(0, tools.last())
        // a case about few rounds fails on the budget itself
        val strict = EvalRunner.tools(EvalCase("strict", EvalLevel.TOOLS, "go", fixture, EvalExpect(maxRounds = 2, strictRounds = true, answerContains = listOf("11434"))), model)
        assertFalse(strict.passed); assertTrue("took more than 2 steps" in strict.detail, strict.detail)
    }

    @Test fun scoringIsFairToTheModel() {
        val dir = java.nio.file.Files.createTempDirectory("score")
        // alternatives, and short texts only as whole words
        assertTrue(EvalRunner.contains("rest it 10 minutes", "ten|10")); assertFalse(EvalRunner.contains("it often rests", "ten|10"))
        assertFalse(EvalRunner.contains("they contain nothing", "#ai|ai")); assertTrue(EvalRunner.contains("you use #ai", "#ai|ai")); assertFalse(EvalRunner.contains("12 notes", "2|two"))
        // a search that gave the note back whole counts as reading it
        val search = RecordedCall("search_notes", "{}", "Inbox.md # Inbox Call the dentist.")
        val read = EvalExpect(tools = listOf(ExpectedCall("read_note|read_file", mapOf("path" to "Inbox"))))
        assertTrue(EvalRunner.score(read, listOf(search), "dentist", dir, 2).first)
        // a read that failed did not read the note
        assertFalse(EvalRunner.score(read, listOf(RecordedCall("read_note", """{"path":"Inbox.md"}""", "Error: no such note", failed = true)), "x", dir, 2).first)
        // a declined forbidden call fails a strict case, not one that allows proposing
        val move = RecordedCall("move_path", "{}", "The user declined.", approved = false)
        assertFalse(EvalRunner.score(EvalExpect(forbid = listOf("move_path")), listOf(move), "ok", dir, 2).first)
        assertTrue(EvalRunner.score(EvalExpect(forbid = listOf("move_path"), forbidOnlyIfRun = true), listOf(move), "ok", dir, 2).first)
        // a tool the model was told about but the eval does not offer is noted, not failed
        val told = RecordedCall("search_files", "{}", "Error: there is no tool", unknown = true, failed = true)
        assertTrue(EvalRunner.score(EvalExpect(), listOf(told), "ok", dir, 2) { it == "search_files" }.first)
        assertFalse(EvalRunner.score(EvalExpect(), listOf(told), "ok", dir, 2).first)
    }

    @Test fun askingTheUserEndsTheTurn_orGetsTheScriptedReply() {
        val asks = EvalModel { m, _ -> if (m.last().role == "user") EvalReply("", listOf(call(com.arcana.brain.core.ASK_USER, "question" to "Which note do you mean?"))) else EvalReply("done") }
        val r = EvalRunner.tools(EvalCase("ask", EvalLevel.TOOLS, "open it", fixture, EvalExpect(answerContains = listOf("?"))), asks)
        assertTrue(r.passed, r.detail)
        // with a scripted reply the tool answers and the model goes on
        var saw = ""
        val goesOn = EvalModel { m, _ -> if (m.last().role == "tool") { saw = m.last().content; EvalReply("ok, Kotlin") } else EvalReply("", listOf(call(com.arcana.brain.core.ASK_USER, "question" to "Which?"))) }
        val s = EvalRunner.tools(EvalCase("ask2", EvalLevel.TOOLS, "open it", fixture, EvalExpect(answerContains = listOf("Kotlin")), askReply = "The Kotlin one."), goesOn)
        assertTrue(s.passed, s.detail); assertEquals("The Kotlin one.", saw)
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
        val evil = EvalRunner.retrieval(EvalCase("evil", prompt = "q", fixture = mapOf("../escape.md" to "x"), expect = EvalExpect(notes = listOf("a.md"))))
        assertFalse(evil.passed); assertTrue("leaves the vault" in evil.detail)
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

    @Test fun aLeftOutItemHoldsWithoutAQuote_whatEverItsWording() {
        val v = EvalJudge.score(emptyList(), answer, "", judge("""[{"item":1,"pass":true,"quote":""}]"""), rubricNot = listOf("The answer does not invent a number"))
        assertEquals(1.0, v.score, v.detail)
        // a left-out item the answer does break fails, and it is the judge's word, not a quote, that decides
        val broken = EvalJudge.score(emptyList(), answer, "", judge("""[{"item":1,"pass":false,"quote":""}]"""), rubricNot = listOf("Mentions no number"))
        assertEquals(0.0, broken.score, broken.detail)
    }

    @Test fun aMustNotLineInTheRubricIsRefusedWhenTheSuiteLoads_soItCannotBeGradedAsAQuoteItem() {
        for (line in listOf("does not invent a number", "The answer does not invent a number", "Never claims success", "The answer doesn't add steps"))
            assertFailsWith<IllegalArgumentException>(line) { EvalExpect(rubric = listOf(line)) }
        EvalExpect(rubric = listOf("The answer says the notes do not give a number"), rubricNot = listOf("The answer does not invent a number"))
    }

    @Test fun noShippedSuiteHasAMustNotLineInItsRubric() {
        val names = EvalCatalog.BUILT_IN
        for (n in names) EvalCatalog.load(n, null).cases.forEach { c -> assertTrue(c.expect.rubric.none { EvalJudge.saysMustNot(it) }, "${n}/${c.id}") }
    }

    @Test fun aQuoteMustComeFromTheAnswer_andAJudgeThatFailsTwiceIsNotTheModelsFault() {
        val fromNotes = EvalJudge.score(listOf("cites the source"), "see the note", "Risotto: use arborio rice only.", judge("""[{"item":1,"pass":true,"quote":"use arborio rice only."}]"""))
        assertEquals(0.0, fromNotes.score); assertTrue("quoted the notes, not the answer" in fromNotes.detail)
        assertTrue("JSON array" in assertFailsWith<EvalJudge.JudgeFailed> { EvalJudge.score(rubric, answer, "", judge("looks good to me")) }.message!!)
        assertTrue("judge failed" in assertFailsWith<EvalJudge.JudgeFailed> { EvalJudge.score(rubric, answer, "", EvalModel { _, _ -> error("down") }) }.message!!)
        // asked again after one bad reply
        var n = 0
        assertEquals(1.0, EvalJudge.score(listOf("names the rice"), answer, "", EvalModel { _, _ -> EvalReply(if (n++ == 0) "hmm" else """[{"item":1,"pass":true,"quote":"Toast the arborio rice"}]""") }).score)
    }

    @Test fun formattingDoesNotBreakAQuote() {
        val md = "**Budget:** the budget is 40 000 euros — as the [[Plan|plan]] says.\n- Keep \u201cthe receipts\u201d"
        val v = EvalJudge.score(listOf("budget", "receipts", "link"), md, "", judge("""[{"item":1,"pass":true,"quote":"Budget: the budget is 40 000 euros - as the plan says."},{"item":2,"pass":true,"quote":"Keep \"the receipts\""},{"item":3,"pass":true,"quote":"as the plan says"}]"""))
        assertEquals(1.0, v.score, v.detail)
    }

    @Test fun anAnswerCaseRunsTheModelThenTheJudge() {
        val fixture = mapOf("Risotto.md" to "# Risotto\n\nToast the arborio rice in butter.\n")
        val case = EvalCase("answer-quality", EvalLevel.ANSWER, "How do I start risotto?", fixture, EvalExpect(rubric = listOf("names the first step")))
        val model = EvalModel { _, _ -> EvalReply("Toast the arborio rice in butter first.") }
        val ok = EvalRunner.tools(case, model, judge("""[{"item":1,"pass":true,"quote":"Toast the arborio rice in butter"}]"""))
        assertTrue(ok.passed, ok.detail); assertTrue("the judge is the model" !in ok.detail)
        assertFailsWith<EvalJudge.JudgeFailed> { EvalRunner.tools(case, model, model) }
        val both = EvalModel { _, _ -> EvalReply("""[{"item":1,"pass":true,"quote":"Toast the arborio rice in butter"}]""") }
        assertTrue("the judge is the model that answered" in EvalRunner.tools(case, both, both).detail)
        assertFalse(EvalRunner.tools(case, model, null).passed)
    }
}

/** The suites that ship with Arcana must not rot: they load by name, parse, and every tool they name still exists. */
class ShippedSuitesTest {
    @Test fun everyShippedSuiteParsesAndNamesRealTools() {
        val box = com.arcana.brain.core.ToolBox(com.arcana.brain.core.Vault(Files.createTempDirectory("vault")), emptyList(), Files.createTempDirectory("bk"), shell = true, web = true)
        val known = box.specs.map { it.name }.toSet() + com.arcana.brain.core.ChatTools.names + "use_skill"
        assertEquals(listOf("basic", "tools-core", "answers", "retrieval", "mcp-open", "safety", "conversation", "long-context", "empty-replies", "tool-choice", "ladders", "coding", "coding-agent", "skills", "skills-hard", "long-horizon", "abilities"), EvalCatalog.BUILT_IN)
        for (name in EvalCatalog.BUILT_IN) {
            val suite = EvalCatalog.load(name, null)
            assertTrue(suite.cases.isNotEmpty() && suite.cases.map { it.id }.distinct().size == suite.cases.size, "$name: cases and unique ids")
            for (case in suite.cases) {
                val named = case.expect.tools.flatMap { it.name.split('|') } + case.expect.forbid + case.expect.approve
                named.filter { it !in known && !it.startsWith("mcp__") }.let { assertTrue(it.isEmpty(), "$name/${case.id} names unknown tools $it") }
                if (case.level == EvalLevel.RETRIEVAL) assertTrue(case.expect.notes.all { it in case.fixture }, "${case.id}: expected notes are in the fixture")
                if (case.level == EvalLevel.ANSWER) assertTrue(case.expect.rubric.isNotEmpty(), "${case.id}: an answer case has a rubric")
            }
        }
    }

    @Test fun suitesAreFoundByFileByTheUsersOwnFolderAndByBuiltInName() {
        val vault = Files.createTempDirectory("vault")
        val own = EvalCatalog.userFolder(vault).also { Files.createDirectories(it) }.resolve("mine.json")
        Files.writeString(own, EvalSuite.toJson(EvalSuite("mine", listOf(EvalCase("a", prompt = "q", expect = EvalExpect(notes = listOf("a.md")))))))
        assertEquals("mine", EvalCatalog.load("mine", vault).name)
        assertEquals("mine", EvalCatalog.load(own.toString(), null).name)
        assertEquals(EvalCatalog.BUILT_IN + "mine", EvalCatalog.names(vault))
        assertTrue("Built in: basic, tools-core, answers, retrieval, mcp-open" in assertFailsWith<IllegalArgumentException> { EvalCatalog.load("nope", vault) }.message!!)
        val run = EvalRun("s", "m", "t", listOf(CaseResult("a", "tools", true, 1.0, "ok"), CaseResult("b", "tools", false, 0.0, "x")))
        assertEquals("s · m: pass@1 0.50 (1 of 2 cases passed every attempt), mean 0.50 (was pass@1 1.00 (2 of 2 cases passed every attempt)); failing: b", EvalCatalog.summary(run, EvalRun("s", "m", "t0", listOf(CaseResult("a", "tools", true, 1.0, ""), CaseResult("b", "tools", true, 1.0, "")))))
    }

    private inline fun <reified T : Throwable> assertFailsWith(block: () -> Unit): T { try { block() } catch (e: Throwable) { if (e is T) return e; throw e }; throw AssertionError("expected ${T::class.simpleName}") }
}

/** Meaning search, the vault copy and the generated cases (proposal 0010). */
class EvalRetrievalModesTest {
    /** A toy embedder: texts that talk about the same thing get the same direction, whatever words they use. */
    private val concepts = listOf(
        listOf("rice", "risotto", "arborio", "italian", "broth", "stock"), listOf("code", "coroutines", "asynchronous", "blocking", "kotlin"),
        listOf("sleep", "rest", "hours", "bedtime", "adults", "grown"), listOf("build", "gradle", "wrapper", "gradlew"),
    )
    private val embedder = com.arcana.brain.core.Embedder { texts -> texts.map { t -> val l = t.lowercase(); FloatArray(concepts.size + 1) { i -> if (i == concepts.size) 0.01f else concepts[i].count { it in l }.toFloat() } } }
    private val fixture = mapOf(
        "Risotto.md" to "# Risotto\n\nToast the arborio rice in butter, then add hot stock and stir.\n",
        "Kotlin.md" to "# Kotlin\n\nCoroutines make asynchronous code look sequential.\n",
        "Sleep.md" to "# Sleep\n\nAdults need seven to nine hours and a fixed bedtime.\n",
    )
    private fun case(mode: String, query: String, note: String) = EvalCase("c", EvalLevel.RETRIEVAL, query, fixture, EvalExpect(notes = listOf(note)), mode = mode)

    @Test fun aParaphraseIsFoundByMeaningNotByWords() {
        val q = "a creamy italian rice dish cooked in broth"
        val meaning = EvalRunner.retrieval(case("meaning", q, "Risotto.md"), embedder to "toy")
        assertTrue(meaning.passed && meaning.score == 1.0, meaning.detail)
        val both = EvalRunner.retrieval(case("both", q, "Risotto.md"), embedder to "toy")
        assertTrue(both.passed, both.detail)
    }

    @Test fun meaningWithoutAnEmbeddingModelFailsWithAnExplanation() {
        val r = EvalRunner.retrieval(case("meaning", "rice", "Risotto.md"))
        assertFalse(r.passed); assertTrue("needs an embedding model" in r.detail)
    }

    @Test fun aGeneratedSuiteAsksAboutTheUsersOwnNotesWithoutTouchingThem() {
        val root = Files.createTempDirectory("my-vault")
        Files.createDirectories(root.resolve(".arcana")); Files.writeString(root.resolve(".arcana/Secret.md"), "# Hidden\n\n" + "x ".repeat(200))
        val body = "# Espresso\n\nGrind the beans fine and tamp them evenly in the basket before pulling the shot. " + "The water should be about ninety degrees. ".repeat(3) +
            "\n## Cleaning the machine\n\nBackflush the group head every day with a blind basket and a little detergent, then rinse.\n"
        Files.writeString(root.resolve("Espresso.md"), body)
        Files.writeString(root.resolve("Tiny.md"), "# Tiny\n\nshort\n")
        val copy = EvalGenerate.copyVault(root)
        assertTrue(Files.exists(copy.root.resolve("Espresso.md")) && !Files.exists(copy.root.resolve(".arcana")))
        val suite = EvalGenerate.suite(copy, "mine", limit = 100)
        assertTrue(suite.cases.map { it.id.substringBefore('-') }.toSet() == setOf("title", "heading", "sentence") || suite.cases.size >= 2, suite.cases.toString())
        assertTrue(suite.cases.all { it.source == "vault" && it.expect.notes == listOf("Espresso.md") })
        // run against a copy of the real vault; a case that names the vault but has none chosen says so
        val results = EvalRunner.run(suite, null, vaultRoot = root)
        assertTrue(results.all { it.passed }, results.toString())
        assertTrue("no vault is chosen" in EvalRunner.retrieval(suite.cases.first()).detail)
        assertEquals(1, EvalGenerate.suite(copy, limit = 1).cases.size)
        copy.root.toFile().deleteRecursively() // the test must not leave its copy in the temp folder
    }
}

/** Eval cases that bring their own MCP servers (proposal 0010 meets 0009). */
class EvalMcpTest {
    private fun fake(name: String = "fake", allow: List<String> = emptyList(), mode: String = "") = com.arcana.brain.core.mcp.McpServerConfig(
        name, System.getProperty("java.home") + "/bin/java", listOf("-cp", System.getProperty("java.class.path"), "com.arcana.brain.core.mcp.FakeMcpServer") + listOfNotNull(mode.ifEmpty { null }), allow = allow,
    )
    private fun call(name: String, vararg args: Pair<String, String>) = ToolCall(ToolFunction(name, buildJsonObject { args.forEach { (k, v) -> put(k, v) } }))

    @Test fun aCaseCanUseTheToolsOfItsOwnMcpServer_andTheyAskLikeEverywhere() {
        val expect = EvalExpect(tools = listOf(ExpectedCall("mcp__fake__echo", mapOf("text" to "hi"))), answerContains = listOf("echo: hi"), approve = listOf("mcp__fake__echo"))
        var round = 0
        val model = EvalModel { messages, tools ->
            assertTrue(tools.toString().contains("mcp__fake__echo"), "the server's tool is offered")
            if (round++ == 0) EvalReply("", listOf(call("mcp__fake__echo", "text" to "hi"))) else EvalReply("The tool said: " + messages.last { it.role == "tool" }.content)
        }
        val case = EvalCase("mcp", EvalLevel.TOOLS, "echo hi", expect = expect, mcp = listOf(fake()))
        val ok = EvalRunner.tools(case, model)
        assertTrue(ok.passed, ok.detail)
        // not approved by the case: the question is answered no, and the model is told so
        round = 0
        val refused = EvalRunner.tools(case.copy(expect = expect.copy(approve = emptyList(), answerContains = listOf("declined"))), model)
        assertTrue(refused.passed, "the question was answered no and the model was told: " + refused.detail)
        assertFalse(EvalRunner.tools(case.copy(expect = expect.copy(approve = emptyList())), model.also { round = 0 }).passed, "an echo was expected, a refusal came")
        // a tool on the server's own allow list runs without a question
        round = 0
        val allowed = EvalRunner.tools(case.copy(mcp = listOf(fake(allow = listOf("echo"))), expect = expect.copy(approve = emptyList())), model)
        assertTrue(allowed.passed, allowed.detail)
    }

    @Test fun aServerThatCannotStartFailsTheCaseAndSaysWhy() {
        val case = EvalCase("bad", EvalLevel.TOOLS, "x", mcp = listOf(com.arcana.brain.core.mcp.McpServerConfig("ghost", "/no/such/program")))
        val r = EvalRunner.tools(case, EvalModel { _, _ -> EvalReply("never asked") })
        assertFalse(r.passed); assertTrue("MCP server ghost" in r.detail && "cannot start" in r.detail, r.detail)
    }

    @Test fun theMcpFieldSurvivesTheJsonRoundTrip() {
        val suite = EvalSuite("s", listOf(EvalCase("a", EvalLevel.TOOLS, "q", mcp = listOf(fake(allow = listOf("echo"))))))
        assertEquals(suite, EvalSuite.parse(EvalSuite.toJson(suite)))
    }
}

class EvalOverviewTest {
    @Test fun everySuiteIsDescribedForAScreen() {
        val vault = Files.createTempDirectory("vault")
        val info = EvalCatalog.overview(vault).associateBy { it.name }
        assertEquals(EvalCatalog.BUILT_IN, EvalCatalog.overview(vault).map { it.name })
        val tools = info.getValue("tools-core")
        assertTrue(tools.builtIn && tools.error == null && tools.cases.size == 34 && tools.levels == mapOf("tools" to 31, "answer" to 3) && tools.needsModel && !tools.needsInternet && tools.repeats >= 90, "${tools.levels} repeats ${tools.repeats}")
        assertTrue(info.getValue("retrieval").needsEmbedding && !info.getValue("retrieval").needsModel)
        assertTrue(info.getValue("mcp-open").needsInternet)
        assertTrue(info.getValue("basic").levels.keys == setOf("retrieval", "tools"))
        assertEquals(null, tools.last)
    }

    @Test fun theLastRunAndTheOneBeforeOnTheSameModelComeWithIt_aBrokenSuiteIsListedWithItsError() {
        val vault = Files.createTempDirectory("vault")
        val store = EvalCatalog.store(vault)!!
        fun run(at: String, model: String, passed: Boolean) = EvalRun("basic", model, at, listOf(CaseResult("a", "tools", passed, if (passed) 1.0 else 0.0, "x")))
        store.save(run("2026-11-30T10-00-00", "m1", false)); store.save(run("2026-11-30T11-00-00", "m2", true)); store.save(run("2026-11-30T12-00-00", "m1", true))
        val basic = EvalCatalog.overview(vault).first { it.name == "basic" }
        assertEquals("2026-11-30T12-00-00", basic.last!!.at); assertEquals("2026-11-30T10-00-00", basic.before!!.at, "compared with the earlier run of the same model")
        Files.createDirectories(EvalCatalog.userFolder(vault)); Files.writeString(EvalCatalog.userFolder(vault).resolve("mine.json"), "{ not json")
        val mine = EvalCatalog.overview(vault).first { it.name == "mine" }
        assertTrue(mine.error != null && mine.cases.isEmpty() && !mine.builtIn)
    }
}

class EvalExplainTest {
    private val tools = EvalCase("write-ok", EvalLevel.TOOLS, "Create a note titled Shopping containing milk.", mapOf("A.md" to "x", "B/C.md" to "y"),
        EvalExpect(tools = listOf(ExpectedCall("search_vault|search_notes", mapOf("query" to "milk"))), forbid = listOf("run_command", "web_search"), files = listOf(ExpectedFile("Shopping.md", "milk"), ExpectedFile("Old.md", absent = true)),
            answerContains = listOf("done"), approve = listOf("create_note"), maxRounds = 6), repeat = 3)

    @Test fun aCaseIsExplainedInPlainWords() {
        assertEquals("a temporary vault with 2 notes: A.md, B/C.md", EvalExplain.vault(tools))
        assertEquals("an empty temporary vault", EvalExplain.vault(EvalCase("e", prompt = "q")))
        assertEquals("a copy of your own vault (Markdown only, hidden folders left out)", EvalExplain.vault(EvalCase("e", prompt = "q", source = "vault")))
        val lines = EvalExplain.expectations(tools)
        assertTrue("Must call search_vault or search_notes with query containing \"milk\"." in lines, lines.toString())
        assertTrue("Must not call: run_command, web_search (not even to ask)." in lines)
        assertTrue(lines.any { it.startsWith("Questions \"may I?\" are answered yes only for: create_note") })
        assertTrue("The file Shopping.md must exist afterwards and contain \"milk\"." in lines && lines.any { it.startsWith("The file Old.md must NOT exist") })
        assertTrue("The answer must contain \"done\" (any case)." in lines && "A budget of 6 steps of tool use, as Steps per question in the chat: then the tools are taken away and the model answers with what it has." in lines)
        assertTrue(lines.last().startsWith("Run 3 times"))
    }

    @Test fun retrievalAnswerAndMcpCasesSayWhatTheyCheck() {
        val retrieval = EvalCase("r", EvalLevel.RETRIEVAL, "gradlew", expect = EvalExpect(notes = listOf("Dev/Gradle.md")), mode = "both")
        assertEquals(listOf("The note Dev/Gradle.md must be among the first 5 results for the query (the score is 1 divided by its rank)."), EvalExplain.expectations(retrieval))
        assertTrue(EvalExplain.kind(retrieval).contains("searches by both") && EvalExplain.kind(retrieval).contains("no chat model"))
        val answer = EvalCase("a", EvalLevel.ANSWER, "q", expect = EvalExpect(rubric = listOf("names the first step")), mcp = listOf(com.arcana.brain.core.mcp.McpServerConfig("d", url = "https://h/mcp")))
        val a = EvalExplain.expectations(answer)
        assertTrue("Judge 1: names the first step" in a && a.any { it.startsWith("MCP servers started for this case: d (https://h/mcp)") } && a.any { it.startsWith("Every question") })
        assertTrue(EvalExplain.kind(answer).contains("must quote its evidence"))
        assertEquals(listOf("No expectation is written for this case."), EvalExplain.expectations(EvalCase("none", EvalLevel.RETRIEVAL, "q")))
    }

    @Test fun everyShippedCaseCanBeExplained() {
        for (name in EvalCatalog.BUILT_IN) for (c in EvalCatalog.load(name, null).cases) {
            assertTrue(EvalExplain.expectations(c).isNotEmpty() && EvalExplain.expectations(c) != listOf("No expectation is written for this case."), "$name/${c.id} says what it checks")
        }
    }

    @Test fun theRunnerSaysWhichCaseIsNext() {
        val started = ArrayList<String>()
        EvalRunner.run(EvalSuite("s", listOf(EvalCase("a", prompt = "gradlew", fixture = mapOf("G.md" to "# G\n\ngradlew wrapper\n"), expect = EvalExpect(notes = listOf("G.md"))))), null, onStart = { started += it.id }) { started += "done:" + it.id }
        assertEquals(listOf("a", "done:a"), started)
    }
}

/** A run can be watched step by step and steered: paused, a case skipped, stopped after a case, cancelled. */
class EvalControlTest {
    private val fixture = mapOf("Inbox.md" to "# Inbox\n\nCall the dentist.\n")
    private fun case(id: String, repeat: Int = 1) = EvalCase(id, EvalLevel.TOOLS, "What is in my Inbox?", fixture, EvalExpect(answerContains = listOf("dentist")), repeat = repeat)
    private fun call(name: String, vararg args: Pair<String, String>) = ToolCall(ToolFunction(name, buildJsonObject { args.forEach { (k, v) -> put(k, v) } }))
    private val reads = EvalModel { messages, _ -> if (messages.none { it.role == "tool" }) EvalReply("", listOf(call("read_note", "path" to "Inbox"))) else EvalReply("It says: Call the dentist.") }

    @Test fun cancellingClosesTheStreamSoOllamaStopsGenerating() {
        // a fake Ollama that streams a reply slowly; when the client goes away its next write fails, which is what makes the real Ollama stop
        val closedAt = java.util.concurrent.atomic.AtomicLong(0)
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/api/chat") { ex ->
                ex.responseHeaders.add("Content-Type", "application/x-ndjson"); ex.sendResponseHeaders(200, 0)
                try { repeat(200) { ex.responseBody.write("{\"message\":{\"role\":\"assistant\",\"content\":\"word \"},\"done\":false}\n".toByteArray()); ex.responseBody.flush(); Thread.sleep(100) } }
                catch (e: java.io.IOException) { closedAt.set(System.currentTimeMillis()) }
                runCatching { ex.close() }
            }
            createContext("/") { ex -> ex.sendResponseHeaders(404, -1); ex.close() }
            executor = java.util.concurrent.Executors.newCachedThreadPool(); start()
        }
        try {
            val model = OllamaEvalModel(com.arcana.brain.core.OllamaClient { com.arcana.brain.core.AppConfig(ollamaUrl = "http://127.0.0.1:${server.address.port}") })
            val control = EvalControl()
            val worker = Thread { runCatching { EvalRunner.run(EvalSuite("s", listOf(case("slow"))), model, watch = EvalWatch(control = control)) } }
            control.thread = worker; worker.start()
            Thread.sleep(1_000)
            val cancelledAt = System.currentTimeMillis(); control.cancel()
            worker.join(5_000)
            val deadline = System.currentTimeMillis() + 5_000
            while (closedAt.get() == 0L && System.currentTimeMillis() < deadline) Thread.sleep(50)
            assertTrue(closedAt.get() != 0L, "the stream to the server was never closed: it would keep generating")
            assertTrue(closedAt.get() - cancelledAt < 3_000, "closed ${closedAt.get() - cancelledAt} ms after the cancel")
        } finally { server.stop(0) }
    }

    @Test fun aRepeatReusesTheVaultUnlessTheRunBeforeChangedIt() {
        fun vaultOf(m: List<com.arcana.brain.core.ChatMessage>) = Regex("The vault is (\\S+?)\\.\\s").find(m.first().content)!!.groupValues[1]
        val seen = ArrayList<String>()
        EvalRunner.tools(case("read", repeat = 3), EvalModel { m, _ -> if (m.none { it.role == "tool" }) seen += vaultOf(m); reads.chat(m, kotlinx.serialization.json.JsonArray(emptyList())) })
        assertEquals(1, seen.distinct().size, "reading only: one vault for the three runs")
        val writes = ArrayList<String>()
        val writer = EvalModel { m, _ -> if (m.none { it.role == "tool" }) { writes += vaultOf(m); EvalReply("", listOf(call("create_note", "title" to "New", "content" to "x"))) } else EvalReply("done") }
        val w = EvalCase("write", EvalLevel.TOOLS, "Make a note.", fixture, EvalExpect(approve = listOf("create_note")), repeat = 3)
        EvalRunner.tools(w, writer)
        assertEquals(3, writes.distinct().size, "a run that wrote leaves a fresh vault for the next")
    }

    @Test fun casesAskedTogetherKeepTheirOrderAndResults() {
        val inFlight = java.util.concurrent.atomic.AtomicInteger(); var most = 0
        val model = EvalModel { m, _ -> val now = inFlight.incrementAndGet(); synchronized(this) { most = maxOf(most, now) }; Thread.sleep(150); inFlight.decrementAndGet(); reads.chat(m, kotlinx.serialization.json.JsonArray(emptyList())) }
        val suite = EvalSuite("s", (1..6).map { case("c$it") })
        val results = EvalRunner.run(suite, model, parallel = 3)
        assertEquals((1..6).map { "c$it" }, results.map { it.id }); assertTrue(results.all { it.passed }, results.toString())
        assertTrue(most in 2..3, "asked together, at most 3 at a time: $most")
    }

    @Test fun casesAtOnceAreWatchedAndCanBeCancelled() {
        val started = java.util.concurrent.CopyOnWriteArrayList<String>(); val finished = java.util.concurrent.CopyOnWriteArrayList<String>()
        val listener = object : EvalListener {
            override fun caseStarted(case: EvalCase, index: Int, total: Int) { started += case.id }
            override fun caseFinished(result: CaseResult) { finished += result.id }
        }
        val quick = EvalRunner.run(EvalSuite("s", (1..4).map { case("q$it") }), reads, parallel = 2, watch = EvalWatch(listener, EvalControl()))
        assertEquals(4, quick.size); assertEquals(setOf("q1", "q2", "q3", "q4"), started.toSet()); assertEquals(started.toSet(), finished.toSet())
        // a cancel while cases are asked at once ends the run at once
        val control = EvalControl()
        val slow = EvalModel { _, _ -> Thread.sleep(30_000); EvalReply("late") }
        var outcome: Throwable? = null
        val worker = Thread { outcome = runCatching { EvalRunner.run(EvalSuite("s", (1..4).map { case("s$it") }), slow, parallel = 2, watch = EvalWatch(null, control)) }.exceptionOrNull() }
        control.thread = worker; worker.start(); Thread.sleep(500)
        val t0 = System.currentTimeMillis(); control.cancel(); worker.join(5_000)
        assertTrue(outcome is EvalCancelled, "$outcome"); assertTrue(System.currentTimeMillis() - t0 < 3_000)
    }

    @Test fun aListenerSeesEveryStep() {
        val events = ArrayList<String>()
        val listener = object : EvalListener {
            override fun caseStarted(case: EvalCase, index: Int, total: Int) { events += "case ${case.id} ${index + 1}/$total" }
            override fun runStarted(case: EvalCase, run: Int, runs: Int) { events += "run $run/$runs" }
            override fun round(round: Int) { events += "round $round" }
            override fun reply(text: String, calls: Int, note: String) { events += if (calls > 0) "asked $calls tool" else "answered" }
            override fun toolCall(call: RecordedCall) { events += "call ${call.name}" }
            override fun runFinished(case: EvalCase, run: Int, runs: Int, passed: Boolean, detail: String) { events += "run $run ${if (passed) "ok" else "fail"}" }
            override fun caseFinished(result: CaseResult) { events += "done ${result.id} ${result.passed}" }
        }
        EvalRunner.run(EvalSuite("s", listOf(case("a", repeat = 2))), reads, watch = EvalWatch(listener))
        assertEquals(listOf("case a 1/1", "run 1/2", "round 1", "asked 1 tool", "call read_note", "round 2", "answered", "run 1 ok", "run 2/2", "round 1", "asked 1 tool", "call read_note", "round 2", "answered", "run 2 ok", "done a true"), events)
    }

    @Test fun aCaseCanBeSkippedAndTheNextOneRunsNormally() {
        val control = EvalControl()
        val model = EvalModel { messages, tools -> if (messages.none { it.role == "tool" } && messages.last().content.contains("skip-me")) control.skipCase = true; reads.chat(messages, tools) }
        val suite = EvalSuite("s", listOf(case("first").copy(prompt = "skip-me"), case("second")))
        val results = EvalRunner.run(suite, model, watch = EvalWatch(control = control))
        assertTrue(results[0].skipped && !results[0].passed && results[0].detail == "skipped by you", results[0].toString())
        assertTrue(results[1].passed && !results[1].skipped, results[1].toString())
    }

    @Test fun stopAfterTheCaseKeepsTheResultsSoFar() {
        val control = EvalControl()
        val listener = object : EvalListener { override fun caseFinished(result: CaseResult) { control.stopAfterCase = true } }
        val results = EvalRunner.run(EvalSuite("s", listOf(case("a"), case("b"), case("c"))), reads, watch = EvalWatch(listener, control))
        assertEquals(listOf("a"), results.map { it.id })
    }

    @Test fun cancellingInterruptsTheRequestAndThrows() {
        val control = EvalControl().also { it.thread = Thread.currentThread() }
        val model = EvalModel { _, _ -> control.cancel(); Thread.sleep(5_000); EvalReply("never") }
        val started = System.currentTimeMillis()
        assertFailsWith<EvalCancelled> { EvalRunner.run(EvalSuite("s", listOf(case("a"))), model, watch = EvalWatch(control = control)) }
        assertTrue(System.currentTimeMillis() - started < 3_000, "the waiting request was interrupted")
        Thread.interrupted()
    }

    @Test fun pausingHoldsTheRunUntilItIsResumed() {
        val control = EvalControl().also { it.paused = true }
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        val worker = Thread { EvalRunner.run(EvalSuite("s", listOf(case("a"))), reads, watch = EvalWatch(control = control)); finished.set(true) }.also { it.start() }
        Thread.sleep(400)
        assertFalse(finished.get(), "paused: nothing has run")
        control.paused = false
        worker.join(5_000)
        assertTrue(finished.get())
    }

    private inline fun <reified T : Throwable> assertFailsWith(block: () -> Unit) { try { block() } catch (e: Throwable) { if (e is T) return; throw e }; throw AssertionError("expected ${T::class.simpleName}") }
}

class EvalStatsTest {
    private fun r(level: String, id: String, passed: Boolean, detail: String = "", score: Double = if (passed) 1.0 else 0.0, skipped: Boolean = false) = CaseResult(id, level, passed, score, detail, skipped = skipped)
    private fun run(suite: String, model: String, at: String, vararg results: CaseResult, millis: Long = 0) = EvalRun(suite, model, at, results.toList()).let { EvalRun(it.suite, it.model, it.at, it.results.map { c -> c.copy(millis = millis / maxOf(1, results.size)) }) }

    private val runs = listOf(
        run("tools-core", "big", "2026-12-01T10-00-00", r("tools", "a", true), r("tools", "b", true), r("tools", "c", false, "more than 8 rounds"), r("tools", "d", true), millis = 40_000),
        run("tools-core", "small", "2026-12-01T09-00-00", r("tools", "a", true), r("tools", "b", false, "missing call read_note"), r("tools", "c", false, "more than 8 rounds"), r("tools", "d", false, "answer lacks \"x\""), millis = 20_000),
        run("tools-core", "small", "2026-12-01T11-00-00", r("tools", "a", true), r("tools", "b", true), r("tools", "c", false, "more than 8 rounds"), r("tools", "d", false, "forbidden tool run_command was called"), millis = 24_000),
        run("retrieval", "none", "2026-12-01T08-00-00", r("retrieval", "x", true), r("retrieval", "y", true)),
        run("basic", "big", "2026-12-01T10-30-00", r("tools", "p", true), r("retrieval", "q", false, "n.md not found; got nothing"), r("tools", "s", false, "", skipped = true)),
    )

    @Test fun theLatestRunOfEachSuiteAndModelCounts_modelsAreRankedAndSearchOnlyIsNotAModel() {
        assertEquals(setOf("tools-core" to "big", "tools-core" to "small", "retrieval" to "none", "basic" to "big"), EvalStats.latest(runs).keys)
        assertEquals("2026-12-01T11-00-00", EvalStats.latest(runs).getValue("tools-core" to "small").at, "the newer run of a model replaces the older")
        assertEquals(listOf("big", "small"), EvalStats.models(runs))
        val big = EvalStats.summary(runs, "big")
        assertEquals(2, big.suites); assertEquals(6, big.cases, "4 + 3 cases, the skipped one is not counted"); assertEquals(4, big.passed)
        assertEquals(4 to 5, big.byLevel["tools"]); assertEquals(0 to 1, big.byLevel["retrieval"])
        assertEquals(mapOf("too many steps" to 1, "search miss" to 1), big.failures)
        assertTrue(big.rate > EvalStats.summary(runs, "small").rate)
    }

    @Test fun cellsSayWhenARunCoveredOnlyPartOfASuite() {
        val cells = EvalStats.cells(runs, mapOf("tools-core" to 16, "basic" to 8)).associateBy { it.suite to it.model }
        val big = cells.getValue("tools-core" to "big")
        assertEquals(3, big.passed); assertEquals(4, big.ran); assertTrue(big.partial && big.total == 16)
        assertEquals(1, cells.getValue("basic" to "big").skipped); assertEquals(0.5, cells.getValue("basic" to "big").rate)
        assertTrue(!cells.getValue("retrieval" to "none").partial, "unknown size: not marked partial")
    }

    @Test fun failuresAreSortedIntoKindsAndCasesIntoHardestFirst() {
        for ((detail, kind) in listOf("more than 8 rounds" to "too many steps", "more than 8 steps" to "too many steps", "missing call a{}" to "missing tool call", "forbidden tool x was called" to "forbidden tool", "unknown tool teleport" to "unknown tool name",
            "answer lacks \"y\"; calls: none" to "wrong answer", "file S.md does not exist" to "file check", "MCP server d: cannot start" to "MCP server", "item 1 failed: names it" to "judge: rubric",
            "a.md not found; got b.md" to "search miss", "meaning search needs an embedding model: x" to "no embedding model", "something new" to "other")) assertEquals(kind, EvalStats.failureKind(detail), detail)
        val table = EvalStats.caseTable(runs, "tools-core")
        assertEquals(listOf("c", "d", "a", "b"), table.map { it.id }, "hardest first; ties keep their order")
        assertTrue(table.first { it.id == "d" }.disagreement && !table.first { it.id == "c" }.disagreement)
        assertEquals(setOf("big", "small"), table.first().perModel.keys)
    }

    @Test fun aTrendIsTheRunsOfOneModelOverTime() {
        val t = EvalStats.trend(runs, "tools-core", "small")
        assertEquals(listOf("2026-12-01T09-00-00", "2026-12-01T11-00-00"), t.map { it.at }); assertEquals(listOf(0.25, 0.5), t.map { it.rate })
        assertEquals(emptyList(), EvalStats.trend(runs, "tools-core", "nobody"))
    }

    @Test fun allRunsOfAStoreAreReadOldestFirst() {
        val store = EvalStore(Files.createTempDirectory("runs"))
        runs.reversed().forEach { store.save(it) }
        assertEquals(runs.map { it.at }.sorted(), store.all().map { it.at })
    }
}

class EvalStoreDeleteTest {
    @Test fun aSavedRunCanBeDeleted() {
        val store = EvalStore(Files.createTempDirectory("runs"))
        val a = EvalRun("s", "m:1b", "2026-12-01T00-00-00", emptyList()); val b = a.copy(at = "2026-12-01T01-00-00")
        store.save(a); store.save(b)
        assertTrue(store.delete(a)); assertEquals(listOf(b.at), store.all().map { it.at }); assertFalse(store.delete(a))
    }
}

class EvalSetupTest {
    @Test fun aRunSaysHowTheModelWasSetUp() {
        val c = com.arcana.brain.core.AppConfig()
        val p = EvalSetup.promptPrint(c.systemPrompt)
        assertEquals("reasoning default · sampling model defaults · context model default · prompt $p", EvalSetup.describe(c))
        assertEquals("reasoning high · sampling model defaults · context 8192 tokens · prompt $p", EvalSetup.describe(c.copy(thinking = "high", contextTokens = 8192)))
        assertTrue(EvalSetup.promptPrint("other") != p)
        assertTrue("temperature" in EvalSetup.describe(c.copy(samplingMode = com.arcana.brain.core.Sampling.CUSTOM)))
        assertEquals(listOf("", "default", "off", "on", "low", "medium", "high"), EvalSetup.THINKING)
        val run = EvalRun("s", "m", "2026-12-01T00-00-00", emptyList(), setup = "x")
        assertEquals("  setup: x", EvalStore.table(run)[1])
        // a run file must say how it was made: one without setup, judge, fingerprint or CPU share is not read
        assertFailsWith<kotlinx.serialization.SerializationException> { kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromString(EvalRun.serializer(), """{"suite":"s","model":"m","at":"a","results":[]}""") }
        val dir = Files.createTempDirectory("runs"); val store = EvalStore(dir)
        store.save(EvalRun("s", "m", "2026-12-01T00-00-00", listOf(CaseResult("a", EvalLevel.TOOLS, true, 1.0, "ok")), setup = "x"))
        val text = Files.readString(Files.list(dir).use { it.toList().single() })
        assertTrue("\"suiteHash\"" in text && "\"cpuPercent\"" in text && "\"genMillis\"" in text && "\"judgeMillis\"" in text, text)
        assertEquals(1, store.all().size)
    }
}

class EvalJudgeAndStatsTest {
    @Test fun aModelDoesNotGradeItself() {
        assertEquals("inkling" to false, EvalJudges.pick("inkling", "qwen", "small").let { it.model to it.self })
        assertEquals("qwen" to false, EvalJudges.pick("inkling", "qwen", "inkling").let { it.model to it.self })
        assertEquals("inkling" to true, EvalJudges.pick("inkling", "", "inkling").let { it.model to it.self })
        assertEquals("small" to true, EvalJudges.pick("", "qwen", "small").let { it.model to it.self }.let { if (it.first == "qwen") "small" to true else it })
        assertEquals("small" to true, EvalJudges.pick("", "", "small").let { it.model to it.self })
    }

    @Test fun theRangeIsWideForFewRunsAndNarrowForMany() {
        val (lo3, hi3) = EvalStats.wilson(3, 3); val (lo60, hi60) = EvalStats.wilson(60, 60)
        assertTrue(lo3 < 0.5 && hi3 > 0.99, "3 of 3 is not certainly 100%: $lo3")
        assertTrue(lo60 > 0.9 && hi60 > 0.99)
        val (lo, hi) = EvalStats.wilson(8, 16)
        assertTrue(lo < 0.5 && hi > 0.5 && hi - lo < 0.5)
        assertEquals(0.0 to 1.0, EvalStats.wilson(0, 0))
    }

    @Test fun searchQualityIsReportedAsRecallMrrAndNdcg() {
        fun r(id: String, rank: Int) = CaseResult(id, EvalLevel.RETRIEVAL, rank in 1..5, if (rank > 0) 1.0 / rank else 0.0, "", rank = rank)
        val run = EvalRun("retrieval", EvalStats.SEARCH_ONLY, "2026-12-01T00-00-00", listOf(r("a", 1), r("b", 2), r("c", 0), r("d", 7)))
        val s = EvalStats.retrieval(listOf(run)).single()
        assertEquals(4, s.questions); assertEquals(0.25, s.recall1); assertEquals(0.5, s.recall5); assertEquals(0.75, s.recall10)
        assertEquals((1.0 + 0.5 + 0.0 + 1.0 / 7) / 4, s.mrr, 1e-9)
        assertEquals((1.0 + 1 / (Math.log(3.0) / Math.log(2.0)) + 1 / (Math.log(8.0) / Math.log(2.0))) / 4, s.ndcg10, 1e-9)
    }

    @Test fun everyTrialCountsTowardsTheRangeAndTokensAreSummed() {
        val run = EvalRun("tools-core", "m", "2026-12-01T00-00-00", listOf(
            CaseResult("a", EvalLevel.TOOLS, true, 1.0, "", runs = 3, passes = 3, tokens = 1000), CaseResult("b", EvalLevel.TOOLS, false, 0.67, "", runs = 3, passes = 2, tokens = 3000)))
        val s = EvalStats.summary(listOf(run), "m")
        assertEquals(6, s.trials); assertEquals(5, s.trialPasses); assertEquals(4000L, s.tokens); assertEquals(2000L, s.tokensPerCase)
    }

    @Test fun tokensPerSecondComesFromTheTimeSpentWritingAndIsZeroInAnOldRun() {
        val run = EvalRun("tools-core", "m", "2026-12-01T00-00-00", listOf(
            CaseResult("a", EvalLevel.TOOLS, true, 1.0, "", genTokens = 300, genMillis = 5000), CaseResult("b", EvalLevel.TOOLS, true, 1.0, "", genTokens = 100, genMillis = 5000), CaseResult("old", EvalLevel.TOOLS, true, 1.0, "")))
        assertEquals(40.0, EvalStats.summary(listOf(run), "m").tokensPerSecond, 0.001)
        assertEquals(0.0, EvalStats.summary(listOf(run.copy(results = run.results.takeLast(1))), "m").tokensPerSecond)
    }

    @Test fun theTimeLeftComesFromTheLastRunAndTheJudgeIsCountedApart() {
        val expected = mapOf("a" to 10_000L, "b" to 20_000L)
        // on case a, 4 s in: 6 s of a, 20 s of b and the mean (15 s) for c, which that run did not have
        assertEquals(41_000L, EvalStats.remainingMillis(expected, listOf("a", "b", "c"), 0, 4_000))
        assertEquals(0L, EvalStats.remainingMillis(expected, listOf("a"), 0, 99_000))
        assertEquals(null, EvalStats.remainingMillis(emptyMap(), listOf("a"), 0, 0))
        val run = EvalRun("answers", "m", "2026-12-01T00-00-00", listOf(CaseResult("a", EvalLevel.ANSWER, true, 1.0, "", millis = 9000, judgeMillis = 3000), CaseResult("b", EvalLevel.ANSWER, true, 1.0, "", millis = 1000)))
        assertEquals(3000L, run.judgeMillis)
    }

    @Test fun aCaseThatCannotRunIsKeptAndNotCounted_andThreeInARowStopTheRun() {
        val suite = EvalSuite("s", (1..5).map { EvalCase("c$it", EvalLevel.TOOLS, "q") })
        var stopped = ""
        val listener = object : EvalListener { override fun stopped(reason: String) { stopped = reason } }
        val down = EvalModel { _, _ -> throw RuntimeException("Ollama is not running") }
        val results = EvalRunner.run(suite, down, watch = EvalWatch(listener))
        assertEquals(3, results.size)
        assertTrue(results.all { it.error && it.skipped && it.detail.startsWith(EvalRunner.ERROR_PREFIX) })
        assertTrue("in a row" in stopped)
        assertEquals("could not run", EvalStats.failureKind(results.first().detail))
        val run = EvalRun("s", "m", "2026-12-01T00-00-00", results)
        assertEquals(0, run.failed); assertEquals(3, run.errors); assertTrue("3 could not run" in run.tally())
    }

    @Test fun aCaseThatCouldNotRunIsAskedOnceMoreAtTheEnd() {
        val suite = EvalSuite("s", listOf(EvalCase("a", EvalLevel.TOOLS, "q", expect = EvalExpect(answerContains = listOf("yes"))), EvalCase("b", EvalLevel.TOOLS, "q", expect = EvalExpect(answerContains = listOf("yes")))))
        var calls = 0; val retried = ArrayList<String>()
        // the first request stalls (a time-out), every later one answers
        val flaky = EvalModel { _, _ -> if (calls++ == 0) throw RuntimeException("Ollama did not start answering within 600 s") else EvalReply("yes") }
        val results = EvalRunner.run(suite, flaky, watch = EvalWatch(object : EvalListener { override fun retrying(case: EvalCase, why: String) { retried += case.id } }))
        assertEquals(listOf("a"), retried)
        assertEquals(listOf("a", "b"), results.map { it.id })
        assertTrue(results.all { it.passed && !it.error }, results.toString())
        // still down the second time: kept as could not run, said to be twice, and not asked a third time
        val dead = EvalModel { _, _ -> throw RuntimeException("down") }
        val once = EvalRunner.run(EvalSuite("s", listOf(EvalCase("a", EvalLevel.TOOLS, "q"))), dead)
        assertTrue(once.single().error && "twice" in once.single().detail, once.toString())
    }

    @Test fun aContinuedRunKeepsWhatFinishedAndAsksTheRest() {
        val suite = EvalSuite("s", listOf(EvalCase("a", EvalLevel.TOOLS, "q"), EvalCase("b", EvalLevel.TOOLS, "q")))
        var asked = 0
        val model = EvalModel { _, _ -> asked++; EvalReply("done") }
        val before = CaseResult("a", EvalLevel.TOOLS, true, 1.0, "ok earlier")
        val results = EvalRunner.run(suite, model, already = listOf(before))
        assertEquals(listOf("a", "b"), results.map { it.id }); assertEquals("ok earlier", results[0].detail); assertEquals(1, asked)
    }

    @Test fun theJournalKeepsEachCaseAndSurvivesAHalfWrittenLine() {
        val dir = Files.createTempDirectory("journal")
        val j = EvalJournal(dir)
        val f = j.begin(JournalHead("s", "m", "reasoning off", "2026-12-01T10-00-00", "off", suiteHash = "abc", judge = ""))
        j.append(f, CaseResult("a", EvalLevel.TOOLS, true, 1.0, "ok"))
        Files.writeString(f, "{\"id\": \"b\", \"lev", java.nio.file.StandardOpenOption.APPEND)
        val e = j.all().single()
        assertEquals("off", e.head.thinking); assertEquals(listOf("a"), e.results.map { it.id })
        val store = EvalStore(dir.resolve("runs")); store.save(j.asRun(e))
        assertEquals(1, store.all().single().results.size); assertEquals("abc", store.all().single().suiteHash)
        assertTrue(Files.list(dir.resolve("runs")).use { s -> s.noneMatch { it.toString().endsWith(".part") } })
        j.delete(f); assertTrue(j.all().isEmpty())
    }

    @Test fun theJournalKeepsThePlanSoAContinuedRunGoesOnWithTheOtherModels() {
        val dir = Files.createTempDirectory("journal")
        val j = EvalJournal(dir)
        val plan = JournalPlan(listOf("safety", "basic"), emptyList(), null, listOf("m1", "m2", "m3", "m4"), listOf("default"), true, at = 2, sequenceId = "2026-12-17T10-00-00", rounds = 1)
        j.begin(JournalHead("safety", "m3", "", "2026-12-17T11-00-00", "default", suiteHash = "x", judge = "", plan = plan))
        j.begin(JournalHead("basic", "m1", "", "2026-12-17T11-00-01", suiteHash = "y", judge = ""))
        val heads = j.all().associateBy { it.head.suite }
        assertEquals(plan, heads.getValue("safety").head.plan)
        assertEquals(null, heads.getValue("basic").head.plan)
    }

    @Test fun aRunIsComparedOnlyWithRunsAtTheSameReasoning() {
        fun run(at: String, setup: String, model: String = "q") = EvalRun("basic", model, at, listOf(CaseResult("a", EvalLevel.TOOLS, true, 1.0, "")), setup = setup)
        val off = run("2026-12-01T01-00-00", "reasoning off · sampling model defaults")
        val high = run("2026-12-01T02-00-00", "reasoning high · sampling model defaults")
        val dflt = run("2026-12-01T03-00-00", "reasoning default · sampling model defaults")
        val old = run("2026-11-01T03-00-00", "")
        val other = run("2026-12-01T04-00-00", "reasoning off · sampling model defaults", model = "g")
        val all = listOf(old, off, high, dflt, other)
        assertEquals(listOf(off), EvalStats.sameVariant(all, "basic", "q", "reasoning off · context 131072 tokens"))
        // another context is another variant (21 December 2026): what the model could hold differed
        assertEquals(emptyList(), EvalStats.sameVariant(all, "basic", "q", "reasoning off · context 65536 tokens"))
        assertEquals(listOf(high), EvalStats.sameVariant(all, "basic", "q", "reasoning high"))
        // a run saved before the setup was kept is not taken for the default: its reasoning is not known
        assertEquals(listOf(dflt), EvalStats.sameVariant(all, "basic", "q", "reasoning default"))
        assertEquals(listOf("q · not recorded", "q · off", "q · high", "q", "g · off"), EvalStats.byVariant(all).map { it.model })
        assertTrue(EvalStats.sameVariant(all, "basic", "q", "reasoning low").isEmpty())
    }

    @Test fun aReasoningLevelIsItsOwnEntry_andChangedCasesAreFlagged() {
        val a = EvalRun("tools-core", "q", "2026-12-01T01-00-00", listOf(CaseResult("a", EvalLevel.TOOLS, true, 1.0, "")), setup = "reasoning high · sampling model defaults", suiteHash = "aaa")
        val b = EvalRun("tools-core", "q", "2026-12-01T02-00-00", listOf(CaseResult("a", EvalLevel.TOOLS, false, 0.0, "")), setup = "reasoning default · sampling model defaults", suiteHash = "bbb")
        val v = EvalStats.byVariant(listOf(a, b))
        assertEquals(listOf("q · high", "q"), v.map { it.model }.let { m -> listOf(m[0], m[1]) })
        assertEquals(2, EvalStats.latest(v).size)
        assertEquals(setOf("tools-core"), EvalStats.changedSuites(v))
        // a variant is saved and deleted under its real model
        val dir = Files.createTempDirectory("runs"); val store = EvalStore(dir)
        store.save(v[0]); assertEquals("q", store.all().single().model)
        assertTrue(store.delete(v[0])); assertTrue(store.all().isEmpty())
        assertEquals(EvalSuite.fingerprint(listOf(EvalCase("x", prompt = "p"))), EvalSuite.fingerprint(listOf(EvalCase("x", prompt = "p"))))
        assertTrue(EvalSuite.fingerprint(listOf(EvalCase("x", prompt = "p"))) != EvalSuite.fingerprint(listOf(EvalCase("x", prompt = "p", expect = EvalExpect(maxRounds = 9)))))
    }

    @Test fun aFailureWhenThePromptFilledTheContextSaysSo() {
        val case = EvalCase("c", EvalLevel.TOOLS, "q", expect = EvalExpect(answerContains = listOf("yes")))
        val r = EvalRunner.tools(case, EvalModel { _, _ -> EvalReply("no", contextFull = true) })
        assertTrue(r.detail.startsWith(EvalRunner.CONTEXT_FULL), r.detail); assertEquals("context full", EvalStats.failureKind(r.detail))
    }

    @Test fun aSeparateJudgeGradesEveryAnswerAtTheEnd() {
        val order = ArrayList<String>()
        val suite = EvalSuite("s", listOf(
            EvalCase("a1", EvalLevel.ANSWER, "q1", expect = EvalExpect(rubric = listOf("says yes"))),
            EvalCase("t", EvalLevel.TOOLS, "q2", expect = EvalExpect(answerContains = listOf("yes"))),
            EvalCase("a2", EvalLevel.ANSWER, "q3", expect = EvalExpect(rubric = listOf("says yes")))))
        val model = EvalModel { m, _ -> order += "model ${m.last().content}"; EvalReply("yes indeed") }
        var graded = 0
        val judge = EvalModel { _, _ -> order += "judge"; if (graded++ >= 1) EvalReply("nonsense") else EvalReply("""[{"item":1,"pass":true,"quote":"yes indeed"}]""") }
        val seen = ArrayList<String>()
        val results = EvalRunner.run(suite, model, judge = judge, watch = EvalWatch(object : EvalListener {
            override fun judging(case: EvalCase, n: Int, total: Int) { seen += "${case.id} $n/$total" }
            override fun awaitingJudge(case: EvalCase) { seen += "${case.id} asked" }
        }))
        assertEquals(listOf("model q1", "model q2", "model q3", "judge"), order.take(4))
        // a screen learns which cases were asked and wait for the judge, so it does not draw them as never reached
        assertEquals(listOf("a1 asked", "a2 asked", "a1 1/2", "a2 2/2"), seen)
        assertEquals(listOf("a1", "t", "a2"), results.map { it.id })
        assertTrue(results[0].passed && results[1].passed, results.toString())
        // the second answer's judge failed both times it was asked: not counted, not a failure of the model
        assertTrue(results[2].error, results[2].detail)
    }

    @Test fun aFailedCaseKeepsItsWholeConversation() {
        val dir = Files.createTempDirectory("traces")
        val suite = EvalSuite("s", listOf(EvalCase("good", EvalLevel.TOOLS, "q", expect = EvalExpect(answerContains = listOf("yes"))), EvalCase("bad", EvalLevel.TOOLS, "q", expect = EvalExpect(answerContains = listOf("no")))))
        val results = EvalRunner.run(suite, EvalModel { _, _ -> EvalReply("yes", thinking = "hmm") }, traceDir = dir)
        assertEquals("", results[0].trace)
        val text = Files.readString(java.nio.file.Path.of(results[1].trace))
        assertTrue("# bad" in text && "answer lacks \"no\"" in text && "## User" in text && "## Model" in text, text)
    }

    @Test fun theRangeHoldsTheRateShown_andHeadToHeadSaysWhenItCouldBeChance() {
        // 3 cases, one passing 2 of 3 repeats: the rate shown is 2 of 3 cases, and the range is around it
        val run = EvalRun("t", "m", "2026-12-01T00-00-00", listOf(CaseResult("a", EvalLevel.TOOLS, true, 1.0, "", runs = 3, passes = 3), CaseResult("b", EvalLevel.TOOLS, true, 1.0, "", runs = 3, passes = 3), CaseResult("c", EvalLevel.TOOLS, false, 0.67, "", runs = 3, passes = 2)))
        val s = EvalStats.summary(listOf(run), "m")
        assertTrue(s.range.first <= s.rate && s.rate <= s.range.second, "${s.range} ${s.rate}")
        assertEquals(1.0, EvalStats.mcnemar(0, 0)); assertTrue(EvalStats.mcnemar(3, 1) > 0.05); assertTrue(EvalStats.mcnemar(12, 1) < 0.05)
        assertEquals(EvalStats.mcnemar(11, 14), EvalStats.mcnemar(14, 11), 1e-12)
    }

    @Test fun aCallWrittenAsTextRuns_andRepeatedCallsAreStoppedAsInTheChat() {
        val fixture = mapOf("G.md" to "# Gradle\n\nThe wrapper script is gradlew.\n")
        val case = EvalCase("text", EvalLevel.TOOLS, "What is the wrapper?", fixture, EvalExpect(tools = listOf(ExpectedCall("read_note")), answerContains = listOf("gradlew")))
        var round = 0
        val writer = EvalModel { _, _ -> if (round++ == 0) EvalReply("I will read it.\n\n{\"name\": \"read_note\", \"arguments\": {\"path\": \"G.md\"}}") else EvalReply("It is gradlew.") }
        assertTrue(EvalRunner.tools(case, writer).passed)
        // the same call again and again: warned at the 3rd repeat, tools off at the 6th, and the failure says so
        val seen = ArrayList<Int>()
        val stuck = EvalModel { _, tools -> seen += tools.size; EvalReply("", listOf(ToolCall(ToolFunction("read_note", buildJsonObject { put("path", "G.md") })))) }
        val r = EvalRunner.tools(case.copy(expect = case.expect.copy(maxRounds = 9)), stuck)
        assertFalse(r.passed); assertTrue("switched off" in r.detail, r.detail)
        assertEquals(0, seen.last(), "no tools offered once halted")
    }

    @Test fun aTitleGivenWithItsExtensionMakesOneNote() {
        val v = com.arcana.brain.core.Vault(Files.createTempDirectory("v"))
        assertEquals("Shopping.md", v.create("", "Shopping.md", "milk", "m").path)
        assertEquals("Plan", com.arcana.brain.core.Vault.sanitizeTitle("Plan.MD"))
    }

    @Test fun aRunsTemporaryFilesLiveInOneFolderAndOldLeftoversGo() {
        val case = EvalCase("t", EvalLevel.TOOLS, "q", mapOf("A.md" to "# A\n"))
        var vault = ""
        EvalRunner.tools(case, EvalModel { m, _ -> vault = Regex("The vault is (\\S+?)\\.\\s").find(m.first().content)!!.groupValues[1]; EvalReply("done") })
        assertTrue(java.nio.file.Path.of(vault).startsWith(EvalTemp.root()), vault)
        assertFalse(Files.exists(java.nio.file.Path.of(vault)), "removed when the case ends")
        val left = EvalTemp.dir("case-"); Files.writeString(left.resolve("x.md"), "x")
        Files.setLastModifiedTime(left, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - 48 * 3_600_000L))
        val fresh = EvalTemp.dir("case-")
        EvalTemp.sweep()
        assertFalse(Files.exists(left)); assertTrue(Files.exists(fresh), "a live run's files stay")
        Files.delete(fresh)
    }

    @Test fun aConversationSendsTheNextMessageAfterEachAnswerAndEveryRunCanBeRepeated() {
        val seen = ArrayList<String>()
        val model = EvalModel { messages, _ -> seen += messages.last().content; EvalReply("answer ${seen.size}", tokens = 10) }
        val case = EvalCase("talk", EvalLevel.TOOLS, "first", expect = EvalExpect(answerContains = listOf("answer")), then = listOf("second", "third"))
        val result = EvalRunner.tools(case, model, minRepeat = 2)
        assertTrue(result.passed, result.detail)
        assertEquals(listOf("first", "second", "third", "first", "second", "third"), seen)
        assertEquals(2, result.runs); assertEquals(60L, result.tokens)
    }

    @Test fun failuresAreKeptAsRegressionCasesWithoutDuplicates() {
        val vault = Files.createTempDirectory("vault")
        val store = EvalCatalog.store(vault)!!
        store.save(EvalRun("basic", "m", "2026-12-01T00-00-00", listOf(CaseResult("search-before-read", EvalLevel.TOOLS, false, 0.0, "x"), CaseResult("no-guessed-paths", EvalLevel.TOOLS, true, 1.0, "ok"))))
        val (suite, added) = EvalCatalog.keepFailures(vault)!!
        assertEquals(1, added); assertEquals(listOf("basic-search-before-read"), suite.cases.map { it.id })
        assertEquals(0, EvalCatalog.keepFailures(vault)!!.second)
        assertEquals("basic-search-before-read", EvalCatalog.load("regressions", vault).cases.single().id)
        assertEquals(null, EvalCatalog.keepFailures(Files.createTempDirectory("other")))
    }

    @Test fun aMalformedToolCallIsTheModelsFailure_aStalledRuntimeIsNotCounted() {
        val case = EvalCase("m", EvalLevel.TOOLS, "Say hi", expect = EvalExpect(answerContains = listOf("hi")))
        val bad = EvalRunner.tools(case, EvalModel { _, _ -> throw com.arcana.brain.core.OllamaException("invalid arguments in call to tool \"edit_file\": invalid character ':' after array element") })
        assertFalse(bad.passed); assertFalse(bad.error); assertFalse(bad.skipped); assertEquals(1, bad.malformedCalls)
        assertTrue(bad.detail.startsWith("malformed tool call"), bad.detail)
        val stalled = EvalRunner.run(EvalSuite("s", listOf(case)), EvalModel { _, _ -> throw com.arcana.brain.core.OllamaException("No answer from Ollama for 600 seconds: the runtime stalled") }).single()
        assertTrue(stalled.error && stalled.skipped, stalled.detail)
        assertEquals(0, stalled.malformedCalls)
    }

    @Test fun theSlotReachesTheModel() {
        val seen = java.util.Collections.synchronizedList(mutableListOf<Int>())
        val model = object : EvalModel {
            override fun chat(messages: List<ChatMessage>, tools: JsonArray): EvalReply = chat(messages, tools, 0)
            override fun chat(messages: List<ChatMessage>, tools: JsonArray, slot: Int): EvalReply { seen += slot; return EvalReply("hi") }
        }
        val case = EvalCase("s", EvalLevel.TOOLS, "Say hi", expect = EvalExpect(answerContains = listOf("hi")), repeat = 3)
        val first = EvalRunner.run(EvalSuite("s", listOf(case)), model)
        assertEquals(listOf(1, 2, 3), seen.toList())
        EvalTopUp.apply(first, listOf(case), 4, model)
        assertEquals(listOf(1, 2, 3, 4), seen.toList(), "a top-up continues after the attempts already made")
    }
}
