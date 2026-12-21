package com.arcana.brain.app

import com.arcana.brain.app.screens.casesLines
import com.arcana.brain.app.screens.compareLines
import com.arcana.brain.app.screens.emptyEvalsLines
import com.arcana.brain.app.screens.failureLines
import com.arcana.brain.app.screens.evalCasesHelp
import com.arcana.brain.app.screens.evalDoneHelp
import com.arcana.brain.app.screens.evalDriftHelp
import com.arcana.brain.app.screens.evalListHelp
import com.arcana.brain.app.screens.evalReadyHelp
import com.arcana.brain.app.screens.evalRunningHelp
import com.arcana.brain.app.screens.evalsScreenHelp
import com.arcana.brain.app.screens.evalCompareHelp
import com.arcana.brain.app.screens.evalResultsHelp
import com.arcana.brain.app.screens.helpLines
import com.arcana.brain.app.screens.runDetailLines
import com.arcana.brain.app.screens.runSteps
import com.arcana.brain.app.screens.PlannedStep
import com.arcana.brain.app.screens.modelDetailLines
import com.arcana.brain.app.screens.mcpListHelp
import com.arcana.brain.app.screens.mcpToolsHelp
import com.arcana.brain.app.screens.historyLines
import com.arcana.brain.app.screens.wrapText
import com.arcana.brain.app.screens.trail
import com.arcana.brain.app.screens.passColor
import com.arcana.brain.app.screens.rateBar
import com.arcana.brain.core.eval.CaseResult
import com.arcana.brain.core.eval.EvalLevel
import com.arcana.brain.core.eval.EvalRun
import com.arcana.brain.core.eval.EvalStats
import com.idea.ink.ui.Palette
import com.idea.ink.ui.Run
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The Evals screen's pages are lines of coloured runs; these check what the tables say. */
class EvalsScreenTest {
    private fun r(id: String, ok: Boolean, detail: String = "", level: String = "tools", runs: Int = 3) = CaseResult(id, level, ok, if (ok) 1.0 else 0.0, detail, runs, if (ok) runs else 1, millis = 1000)
    private fun run(suite: String, model: String, at: String, vararg c: CaseResult) = EvalRun(suite, model, at, c.toList())
    private val runs = listOf(
        run("tools-core", "big:27b", "2026-12-01T10-00-00", r("a", true), r("b", true), r("c", false, "more than 8 rounds"), r("d", true)),
        run("tools-core", "mini:26b", "2026-12-01T09-00-00", r("a", true), r("b", false, "missing call read_note"), r("c", false, "more than 8 rounds"), r("d", false, "answer lacks \"x\"")),
        run("tools-core", "mini:26b", "2026-12-01T11-00-00", r("a", true), r("b", true), r("c", false, "more than 8 rounds"), r("d", false, "answer lacks \"x\"")),
        run("retrieval", "none", "2026-12-01T08-00-00", r("x", true, level = "retrieval", runs = 1)),
    )
    private fun text(lines: List<List<Run>>) = lines.map { l -> l.joinToString("") { it.text } }

    @Test fun theCompareHeadlineRanksModelsAndTheMatrixShowsEachSuite() {
        val t = text(compareLines(runs, mapOf("tools-core" to 4, "retrieval" to 1), 100))
        val big = t.indexOfFirst { it.contains("big:27b") && it.contains("75%") }; val mini = t.indexOfFirst { it.contains("mini:26b") && it.contains("50%") }
        assertTrue(big in 0 until mini, "the better model is listed first: $t")
        assertTrue(t.any { it.contains("3/4") && it.contains("big:27b") } && t.any { it.contains("By kind of case") && true } && t.any { it.startsWith("Speed") || it.contains("Speed:") })
        assertTrue(t.any { it.contains("search only") && it.contains("1/1") }, "search-only runs are in the matrix, not among the models")
        assertTrue(t.none { it.startsWith(" 3 ") || it.startsWith("3 ") }, "only two models are ranked")
        assertTrue(text(compareLines(runs, mapOf("tools-core" to 16), 100)).any { it.contains("3/4*") }, "a run of part of the suite is marked")
    }

    @Test fun theCasesPageShowsWhereModelsDisagree_hardestFirst() {
        val t = text(casesLines(runs, "tools-core", 100))
        val c = t.indexOfFirst { it.contains(" c ") || it.contains("c  ") }; val a = t.indexOfFirst { it.contains(" a ") }
        assertTrue(c in 0 until a, "the hardest case first: $t")
        assertTrue(t.first { it.contains(" d ") }.startsWith(" ≠"), "d: one model passes, the other fails"); assertTrue(!t.first { it.contains(" a ") }.startsWith(" ≠"))
        assertTrue(t.any { it.contains("3/3") } && t.any { it.contains("1/3") })
        assertEquals(emptyEvalsLines().size, casesLines(runs, null, 100).size)
    }

    @Test fun theFailuresPageCountsWhyByKindAndModel() {
        val t = text(failureLines(runs, 100))
        assertTrue(t.any { it.contains("too many steps") && it.trimEnd().endsWith("2") }, "c fails for both: $t")
        assertTrue(t.any { it.contains("wrong answer") } && t.any { it.contains("By model") })
        assertTrue(text(failureLines(listOf(run("s", "m", "t", r("a", true))), 100)).first().contains("No failures"))
    }

    @Test fun theHistoryPageShowsATrendAndTheLatestRuns() {
        val t = text(historyLines(runs, 100))
        assertTrue(t.any { it.contains("mini:26b") && it.contains("2 runs") && it.contains("now  50%") && it.contains("points since the first") }, t.toString())
        assertTrue(t.indexOfFirst { it.contains("2026-12-01 11-00-00") } < t.indexOfFirst { it.contains("2026-12-01 09-00-00") }, "the latest first")
        assertTrue(text(emptyEvalsLines()).first().contains("No eval runs yet"))
    }

    @Test fun barsAndColoursSayHowGoodItIs() {
        assertEquals("██████░░░░", rateBar(0.6, 10).joinToString("") { it.text }); assertEquals("█░░░░░░░░░", rateBar(0.01, 10).joinToString("") { it.text }); assertEquals("░░░░░░░░░░", rateBar(0.0, 10).joinToString("") { it.text })
        assertEquals(listOf(Palette.Green, Palette.Blue, Palette.Orange, Palette.Red), listOf(0.95, 0.75, 0.5, 0.1).map { passColor(it) })
    }

    @Test fun trailMarksUseAFixedZeroToHundredScale() {
        assertEquals("█", trail(listOf(1.0)))
        assertEquals("▁▅█", trail(listOf(0.0, 0.5, 1.0)))
    }

    @Test fun compareShowsTheRangeAndHowSearchDid() {
        fun r(id: String, rank: Int) = CaseResult(id, EvalLevel.RETRIEVAL, rank in 1..5, if (rank > 0) 1.0 / rank else 0.0, "", rank = rank)
        val runs = listOf(
            EvalRun("retrieval", EvalStats.SEARCH_ONLY, "2026-12-01T00-00-00", listOf(r("a", 1), r("b", 2))),
            EvalRun("tools-core", "m", "2026-12-01T01-00-00", listOf(CaseResult("x", EvalLevel.TOOLS, true, 1.0, "", runs = 3, passes = 3, millis = 1000, tokens = 3000))),
        )
        val t = text(compareLines(runs, emptyMap(), 120)).joinToString("\n")
        assertTrue("95% range" in t && "%" in t.substringAfter("95% range"), t)
        assertTrue("Search quality" in t && "MRR 0.75" in t && "top5 100%" in t, t)
        assertTrue("1.0k tokens per case" in t || "3.0k tokens per case" in t, t)
    }

    @Test fun theHelpPageFitsTheWidthAndSaysHowToRunReadAndFix() {
        for (width in listOf(40, 80, 120)) text(helpLines(width)).forEach { assertTrue(it.length <= width, "$width: ${it.length} $it") }
        val t = text(helpLines(100)).joinToString("\n")
        for (word in listOf("1. Run a suite", "Run page", "Enter", "pause", "95% range", "n/a", "MRR", "Eval judge", "Your own suites", "K keeps")) assertTrue(word in t, "help mentions $word")
    }

    @Test fun wrapTextBreaksAtSpacesAndIndentsTheRest() {
        assertEquals(listOf("one two", "  three"), wrapText("one two three", 8, "  "))
        assertEquals(listOf("abc"), wrapText("abc", 10))
    }

    @Test fun everyEvalAndMcpScreenHasACompleteKeyMap() {
        val maps = mapOf("evals" to evalsScreenHelp(), "list" to evalListHelp(), "cases" to evalCasesHelp(), "ready" to evalReadyHelp(), "running" to evalRunningHelp(false), "paused" to evalRunningHelp(true),
            "done" to evalDoneHelp(true), "drift" to evalDriftHelp(), "mcp" to mcpListHelp(), "tools" to mcpToolsHelp())
        for ((name, sections) in maps) {
            assertTrue(sections.size >= 2 && sections.any { s -> s.rows.any { it.first.isNotEmpty() } }, "$name has keys")
            sections.forEach { s -> s.rows.forEach { (k, text) -> assertTrue(text.isNotBlank() && text.length <= 80, "$name: $k / $text") } }
        }
        val keys = { n: String -> maps.getValue(n).flatMap { it.rows }.map { it.first } }
        assertTrue("K" in keys("evals") && "K" in keys("list") && "f" !in keys("evals") && "f" !in keys("list"))
        assertTrue(listOf("Enter", "Esc").all { it in keys("ready") } && listOf("p", "s", "x", "c").all { it in keys("running") } && "Esc" !in keys("running"))
        assertTrue(listOf("a", "e", "o", "r", "c", "t", "x", "Space").all { it in keys("mcp") })
        assertEquals("resume", evalRunningHelp(true).first { it.title == "Keys" }.rows.first { it.first == "p" }.second)
    }

    @Test fun aModelIsShownInDepthAgainstTheOthers() {
        fun c(id: String, ok: Boolean, millis: Long = 1000) = CaseResult(id, EvalLevel.TOOLS, ok, if (ok) 1.0 else 0.0, if (ok) "ok" else "missing call read_note{path=Inbox}", runs = 3, passes = if (ok) 3 else 1, millis = millis, tokens = 900)
        val runs = listOf(
            EvalRun("tools-core", "big", "2026-12-01T01-00-00", listOf(c("a", true), c("b", true), c("only-big", true))),
            EvalRun("tools-core", "big", "2026-12-01T02-00-00", listOf(c("a", true), c("b", true), c("only-big", true))),
            EvalRun("tools-core", "small", "2026-12-01T01-00-00", listOf(c("a", true), c("b", false), c("only-big", false, 9000))),
            EvalRun("tools-core", "small", "2026-12-01T02-00-00", listOf(c("a", true), c("b", true), c("only-big", false, 9000))),
        )
        val t = text(modelDetailLines(runs, mapOf("tools-core" to 3), "small", 90)).joinToString("\n")
        assertTrue("small · default (model decides) · rank 2 of 2" in t && "95% range" in t && "tokens per case" in t, t)
        assertTrue("tools-core" in t && "▲ +33 points" in t, t)
        assertTrue("Head to head" in t && "they win by 1" in t && "Failed only by this model" in t && "tools-core › only-big" in t, t)
        assertTrue("What fails (1)" in t && "missing tool call 1" in t && "Slowest cases" in t && "Over time" in t, t)
        assertTrue("we win by 1" in text(modelDetailLines(runs, mapOf("tools-core" to 3), "big", 90)).joinToString("\n"))
        assertTrue(text(modelDetailLines(runs, emptyMap(), "nobody", 90)).joinToString("\n").contains("No eval runs"))
        assertTrue(evalCompareHelp().size >= 2)
        val tagged = runs.map { r -> r.copy(setup = if (r.model == "big") "reasoning high · sampling model defaults · context model default" else "reasoning off · sampling model defaults · context model default") }
        val t2 = text(modelDetailLines(tagged, mapOf("tools-core" to 3), "small", 120)).joinToString("\n")
        assertTrue("setup: reasoning off" in t2 && "not like for like: big ran with reasoning high" in t2, t2)
    }

    @Test fun aSequenceGoesThroughEveryModelThenRunsTheSearchOnlySuitesOnce() {
        val needs = { n: String -> n != "retrieval" }
        assertEquals(listOf("basic" to "a", "tools-core" to "a", "basic" to "b", "tools-core" to "b", "retrieval" to null), runSteps(listOf("basic", "retrieval", "tools-core"), listOf("a", "b"), needs))
        assertEquals(listOf("basic" to null, "retrieval" to null), runSteps(listOf("basic", "retrieval"), emptyList(), needs))
        assertEquals(listOf("retrieval" to null), runSteps(listOf("retrieval"), listOf("a", "b", "c"), needs))
        // several reasoning levels: each model at each level through the chat suites (model by model), the search-only suite once
        assertEquals(
            listOf(PlannedStep("basic", "a", "off"), PlannedStep("basic", "a", "high"), PlannedStep("basic", "b", "off"), PlannedStep("basic", "b", "high"), PlannedStep("retrieval", null, null)),
            runSteps(listOf("basic", "retrieval"), listOf("a", "b"), listOf("off", "high"), needs),
        )
        // `high` is model a's own default: it runs once, as the default; model b has no known default, so `high` is a level of its own
        assertEquals(
            listOf(PlannedStep("basic", "a", "default"), PlannedStep("basic", "a", "off"), PlannedStep("basic", "b", "default"), PlannedStep("basic", "b", "off"), PlannedStep("basic", "b", "high")),
            runSteps(listOf("basic"), listOf("a", "b"), listOf("default", "off", "high"), needs) { m -> if (m == "a") "high" else "" },
        )
    }

    @Test fun aLevelThatWasChosenIsNeverRenamed() {
        val needs = { _: String -> true }
        // only `high` ticked on a model whose default is high: it runs as `high`, what was chosen
        assertEquals(listOf(PlannedStep("basic", "a", "high")), runSteps(listOf("basic"), listOf("a"), listOf("high"), needs) { "high" })
        // `high` ticked before `default`: the first of the two stays
        assertEquals(listOf(PlannedStep("basic", "a", "high")), runSteps(listOf("basic"), listOf("a"), listOf("high", "default"), needs) { "high" })
    }

    @Test fun aLevelAModelDoesNotTakeIsLeftOutOfItsRunsNeverRunAsSomethingElse() {
        val needs = { _: String -> true }
        val takes = { m: String?, level: String -> m == "b" || level in listOf("default", "off") }
        assertEquals(
            listOf(PlannedStep("basic", "a", "off"), PlannedStep("basic", "b", "off"), PlannedStep("basic", "b", "medium")),
            runSteps(listOf("basic"), listOf("a", "b"), listOf("off", "medium"), needs, takes),
        )
    }

    @Test fun theFormOffersWhatTheTickedModelsListAndSaysWhatItLeavesOut() {
        val values = mapOf("a" to listOf("false", "true"), "b" to listOf("false", "low", "medium"))
        val f = com.arcana.brain.app.screens.RunForm(listOf("basic"), emptyList(), null, "basic", listOf("a", "b"), true, com.arcana.brain.app.screens.RunChoice(listOf("a"), listOf("default", "medium"), 0, 1, true), { values[it] })
        assertEquals(listOf("default", "off", "on"), f.chips, "only a is ticked: on/off")
        // past a's sampling and context rows to b
        repeat(3) { f.handle(com.idea.ink.input.Key.Down) }; f.handle(com.idea.ink.input.Key.Text(' '))
        assertEquals(listOf("default", "off", "on", "low", "medium"), f.chips, "b adds its levels")
        assertEquals(listOf("default", "medium"), f.chosenLevels())
        assertEquals(listOf("a" to "medium"), f.skipped(), "a does not list medium: it is left out for a, not run as something else")
    }

    @Test fun aSavedRunIsShownInFullWithWhatFailedAndTheRunBefore() {
        fun c(id: String, ok: Boolean) = CaseResult(id, EvalLevel.TOOLS, ok, if (ok) 1.0 else 0.0, if (ok) "ok" else "missing call read_note{path=Inbox}", runs = 3, passes = if (ok) 3 else 1, millis = 2000, tokens = 600)
        val old = EvalRun("tools-core", "m", "2026-12-01T01-00-00", listOf(c("a", true), c("b", false)))
        val now = EvalRun("tools-core", "m", "2026-12-01T02-00-00", listOf(c("a", true), c("b", true), c("c", false)), setup = "reasoning high · sampling model defaults · context model default")
        val t = text(runDetailLines(listOf(old, now), now, 90)).joinToString("\n")
        assertTrue("tools-core · m" in t && "2/3 cases" in t && "setup: reasoning high" in t && "the run before (2026-12-01 01-00-00): 1/2 → 2/3" in t, t)
        assertTrue("Failed (1)" in t && "✕ c" in t && "missing call read_note" in t && "Passed (2)" in t && "✓ a" in t && "tokens per case" in t, t)
        assertTrue("the first saved run" in text(runDetailLines(listOf(old), old, 90)).joinToString("\n"))
        assertTrue(evalResultsHelp().size >= 2)
    }
}

class EvalRunFormTest {
    @Test fun aLongModelNameIsShownInFullInTheOverviewWhenTheScreenIsWide() {
        val long = "qwen4:35b-a3b-iq3_xxs"
        fun r(model: String, setup: String) = EvalRun("basic", model, "2026-12-05T10-00-00", listOf(CaseResult("a", EvalLevel.ANSWER, true, 1.0, "ok", runs = 1, passes = 1, millis = 1000)), setup = setup)
        val runs = EvalStats.byVariant(listOf(r(long, "reasoning default · sampling model defaults"), r(long, "reasoning off · sampling model defaults")))
        val wide = com.arcana.brain.app.screens.compareLines(runs, emptyMap(), 200).flatten().joinToString("") { it.text + "\n" }
        assertTrue("$long · default (model decides)" in wide, "the whole name and reasoning fit on a wide screen")
        assertTrue("…" !in wide.lines().first { long in it }, "nothing is cut with an ellipsis")
    }

    @Test fun theOverviewDrawsTokensPerSecondAsBarsFastestFirst() {
        fun r(model: String, genTokens: Long) = EvalRun("basic", model, "2026-12-05T10-00-00", listOf(CaseResult("a", EvalLevel.ANSWER, true, 1.0, "ok", runs = 1, passes = 1, millis = 2000, tokens = genTokens, genTokens = genTokens, genMillis = 1000)))
        val out = com.arcana.brain.app.screens.compareLines(listOf(r("slow", 20), r("quick", 80)), emptyMap(), 160).joinToString("\n") { line -> line.joinToString("") { it.text } }
        assertTrue("tokens per second while writing" in out, out)
        val rows = out.lines().filter { "tok/s" in it }
        assertEquals(2, rows.size, out)
        assertTrue(rows[0].contains("quick") && rows[0].contains("80 tok/s") && rows[1].contains("slow") && rows[1].contains("20 tok/s"), rows.joinToString("\n"))
    }

    @Test fun oneCursorTicksModelsAndLevelsAndChangesOptions() {
        var keptTier = ""
        val remembered = mapOf("b" to com.arcana.brain.core.eval.EvalModelChoice("greedy", 32768))
        val f = com.arcana.brain.app.screens.RunForm(listOf("basic"), emptyList(), null, "basic", listOf("a", "b"), true, com.arcana.brain.app.screens.RunChoice(listOf("a"), listOf("default"), 0, 1, true), onTier = { keptTier = it },
            remembered = { m -> remembered[m] ?: com.arcana.brain.core.eval.EvalModelChoice() })
        // rows: a (ticked, with its sampling and context under it), b, the levels row, then the five options (cases to run, attempts, run it n times, cases at once, next run)
        assertEquals(10, f.rows.size)
        assertEquals("headline", f.tier, "the headline cases unless chosen")
        assertEquals(com.arcana.brain.core.eval.EvalModelChoice(), f.choiceOf("a"), "the model's own sampling and 128k unless chosen: never the Chat's")
        // a's sampling and context: ←→ change them for a alone
        f.handle(com.idea.ink.input.Key.Down); f.handle(com.idea.ink.input.Key.Right)
        assertEquals("think", f.choiceOf("a").sampling)
        f.handle(com.idea.ink.input.Key.Down); f.handle(com.idea.ink.input.Key.Left)
        assertEquals(65536, f.choiceOf("a").context)
        // b ticked: it opens with its own last choice
        f.handle(com.idea.ink.input.Key.Down); f.handle(com.idea.ink.input.Key.Text(' '))
        assertEquals(listOf("a", "b"), f.chosenModels())
        assertEquals(12, f.rows.size, "b's sampling and context rows appear under it")
        assertEquals(com.arcana.brain.core.eval.EvalModelChoice("greedy", 32768), f.choiceOf("b"))
        f.handle(com.idea.ink.input.Key.Down); f.handle(com.idea.ink.input.Key.Down); f.handle(com.idea.ink.input.Key.Down); f.handle(com.idea.ink.input.Key.Right); f.handle(com.idea.ink.input.Key.Text(' '))
        assertEquals(listOf("default", "off"), f.chosenLevels())
        f.handle(com.idea.ink.input.Key.Down); f.handle(com.idea.ink.input.Key.Right)
        assertEquals("guard", f.tier); assertEquals("guard", keptTier, "the tier is kept where the run is set up, not in Settings")
        f.handle(com.idea.ink.input.Key.Down); f.handle(com.idea.ink.input.Key.Right)
        assertEquals(1, f.repeat)
        f.handle(com.idea.ink.input.Key.Down); f.handle(com.idea.ink.input.Key.Right)
        assertEquals(2, f.rounds, "run the whole setup twice")
        f.handle(com.idea.ink.input.Key.Down); f.handle(com.idea.ink.input.Key.Left)
        assertEquals(4, f.parallel, "Left from one at a time goes round to the most")
        assertEquals(2, f.choice().rounds, "the number of rounds is kept for the next setup")
        // the choice is kept for the next setup, each model with its own sampling and context
        assertEquals(listOf("a", "b"), f.choice().models)
        assertEquals(mapOf("a" to com.arcana.brain.core.eval.EvalModelChoice("think", 65536), "b" to com.arcana.brain.core.eval.EvalModelChoice("greedy", 32768)), f.choice().choices)
        // a suite that only searches has no model or reasoning rows
        assertEquals(5, com.arcana.brain.app.screens.RunForm(listOf("retrieval"), emptyList(), null, "retrieval", listOf("a"), false, f.choice()).rows.size)
    }
}

class ModelDefaultsTest {
    @kotlin.test.Test
    fun defaultReasoningIsAlwaysSpelledOut() {
        val words = mapOf("qwen3:8b" to "medium", "gemma3:4b" to "off")
        kotlin.test.assertEquals("default (medium)", com.arcana.brain.app.screens.defaultLevel("qwen3:8b", words))
        kotlin.test.assertEquals("default (off)", com.arcana.brain.app.screens.defaultLevel("gemma3:4b · default", words))
        kotlin.test.assertEquals("default (model decides)", com.arcana.brain.app.screens.defaultLevel("unknown:1b", words))
        val cannotThink = com.arcana.brain.core.ModelShow(listOf("completion", "tools"), 0, 0, emptyList())
        kotlin.test.assertEquals("off", com.arcana.brain.app.screens.ModelDefaults.wordOf(cannotThink))
        val levels = com.arcana.brain.core.ModelShow(listOf("completion", "thinking"), 0, 0, listOf("low", "medium", "high"), thinkingDefault = "medium")
        kotlin.test.assertEquals("medium", com.arcana.brain.app.screens.ModelDefaults.wordOf(levels))
        val onOff = com.arcana.brain.core.ModelShow(listOf("completion", "thinking"), 0, 0, listOf("true", "false"), thinkingDefault = "true")
        kotlin.test.assertEquals("on", com.arcana.brain.app.screens.ModelDefaults.wordOf(onOff))
    }
}
