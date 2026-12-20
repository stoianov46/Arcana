package com.arcana.brain.core.eval

import com.arcana.brain.core.ToolCall
import com.arcana.brain.core.ToolFunction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class LaddersTest {
    private fun call(name: String, vararg args: Pair<String, String>) = ToolCall(ToolFunction(name, buildJsonObject { args.forEach { (k, v) -> put(k, v) } }))
    private val sandbox get() = com.arcana.brain.core.ProcessJail.sandboxAvailable
    private val suite get() = EvalCatalog.load("ladders", null)

    @Test fun aLadderExpandsIntoRungsThatAreOrdinaryCases() {
        val ids = suite.cases.map { it.id }
        // the rungs that separated the baseline models (collect-status 1, aggregate 1-2, triage 1-2, needle-depth 1) and the harder guard rungs (aggregate 3, triage 3 with traps) × 2 seeds: `<id>@<rung>#<seed>`.
        // collect-status 2 and needle-depth 2 were removed on 2026-12-19: every top model passed them
        val rungs = linkedMapOf("collect-status" to 1, "aggregate" to 3, "triage" to 3, "needle-depth" to 1)
        val expected = rungs.flatMap { (l, n) -> (1..n).flatMap { r -> (1..2).map { k -> "$l@$r#$k" } } }
        assertEquals(expected, ids)
        assertTrue(suite.cases.all { it.ladder == null && it.ladderOf in rungs.keys })
        assertEquals(ids.size, suite.cases.map { CaseKeys.ask(it) }.distinct().size, "every instance is its own question")
    }

    /** 2026-12-13: the first proving runs showed rungs 3 and 4 of triage that no model could pass: titles repeated by accident (every dup pair "Offsite ideas", "Renew 6" twice), so the models were right and the key was wrong. */
    @Test fun inTriageANoteIsADuplicateExactlyWhenItsTitleRepeatsAnEarlierOne() {
        val base = EvalCase("x", EvalLevel.TOOLS, "(generated)")
        for (seed in 1..6) for (notes in listOf(8, 14, 22, 30, 45)) for (rules in 3..6) for (dups in listOf(-1, 0, 1, 2, 3)) for (traps in listOf(0, 4, 8)) {
            if (traps > 0 && (rules < 6 || dups == 0 || traps > notes / 2)) continue
            val c = Ladders.triage(base, notes, rules, dups, seed, traps)
            val expected = String(java.util.Base64.getDecoder().decode(Regex("b64decode\\('([^']+)'\\)").find(c.expect.check)!!.groupValues[1])).lines()
            val label = expected.associate { it.substringBefore(": ") to it.substringAfter(": ") }
            val titles = c.fixture.filterKeys { it.startsWith("Inbox/") }.toSortedMap().map { (path, text) -> path.removePrefix("Inbox/").removeSuffix(".md").lowercase() to text.lineSequence().first().removePrefix("# ").trim().lowercase() }
            val seen = HashSet<String>()
            for ((name, title) in titles) {
                val repeated = !seen.add(title)
                val l = label.getValue(name)
                // finance and meeting come before the duplicate rule, and a note that links takes its target's label
                if (l == "finance" || l == "meeting" || title.startsWith("see also")) continue
                assertEquals(l == "duplicate", repeated, "seed $seed, $notes notes, $rules rules, $dups dups: $name \"$title\" is labelled $l")
            }
        }
    }

    @Test fun theSameSeedGivesTheSameFiles_anotherSeedOthers() {
        val base = EvalCase("x", EvalLevel.TOOLS, "(generated)")
        assertEquals(Ladders.collectStatus(base, 12, 2, 0, seed = 1).fixture, Ladders.collectStatus(base, 12, 2, 0, seed = 1).fixture)
        assertNotEquals(Ladders.collectStatus(base, 12, 2, 0, seed = 1).fixture, Ladders.collectStatus(base, 12, 2, 0, seed = 2).fixture)
    }

    @Test fun aNeedleRungIsAboutAsLongAsItSays_andTheOldCodeFails() {
        for (c in suite.cases.filter { it.ladderOf == "needle-depth" }) {
            val tokens = c.prompt.length / 4   // about four characters per token
            assertTrue(tokens in 3_000..90_000, "${c.id}: about $tokens tokens")
            val (unit, code) = c.expect.answerContains
            val old = c.expect.answerLacks.single()
            assertTrue(EvalRunner.tools(c.copy(repeat = 1), EvalModel { _, _ -> EvalReply("The code changed from $old to $code.\nANSWER: $unit, $code") }).passed, "${c.id}: quoting the old code while explaining is fine")
            assertFalse(EvalRunner.tools(c.copy(repeat = 1), EvalModel { _, _ -> EvalReply("ANSWER: $unit, $old") }).passed, "${c.id}: the old code must fail")
            assertFalse(EvalRunner.tools(c.copy(repeat = 1), EvalModel { _, _ -> EvalReply("Unit $unit, code $code.") }).passed, "${c.id}: no ANSWER line must fail")
            assertFalse(EvalRunner.tools(c.copy(repeat = 1), EvalModel { _, _ -> EvalReply("I do not know.") }).passed)
        }
    }

    @Test fun everyRungCanBePassedAndFailed() {
        for (c in suite.cases.filter { it.ladderOf == "collect-status" }) {
            val projects = c.fixture.keys.filter { it.matches(Regex("Projects/Project \\d+\\.md")) }.sorted()
            val steps = listOf(call("grep_files", "pattern" to "^status:", "path" to "Projects", "output" to "lines")) + call("write_file", "path" to "Reports/Status.md", "content" to c.solution.getValue("Reports/Status.md"))
            var i = 0
            val ideal = EvalModel { _, _ -> if (i < steps.size) EvalReply("", listOf(steps[i++])) else EvalReply("There are ${c.expect.answerContains.single().split('|').first()} red projects.") }
            if (com.arcana.brain.core.ProcessJail.sandboxAvailable) {
                val r = EvalRunner.tools(c.copy(repeat = 1), ideal)
                assertTrue(r.passed, "${c.id}: ${r.detail}")
                assertTrue("calls ${c.minCalls} " in r.detail || "calls ${c.minCalls} (" in r.detail, r.detail)
            }
            assertFalse(EvalRunner.tools(c.copy(repeat = 1), EvalModel { _, _ -> EvalReply("I do not know.") }).passed)
        }
    }

    @Test fun aWrongStatusReportNamesTheProjectsThatAreWrong() {
        if (!sandbox) return
        val c = suite.cases.first { it.ladderOf == "collect-status" }
        // the first line's status is changed to one the project does not have: the failure must say which project
        val real = c.solution.getValue("Reports/Status.md").lines().filter { it.isNotBlank() }
        val first = real.first()
        val wrong = first.substringBefore(": ") + ": " + (listOf("green", "red", "yellow").first { it != first.substringAfter(": ").trim() })
        val steps = listOf(call("write_file", "path" to "Reports/Status.md", "content" to (listOf(wrong) + real.drop(1)).joinToString("\n")))
        var i = 0
        val model = EvalModel { _, _ -> if (i < steps.size) EvalReply("", listOf(steps[i++])) else EvalReply("There are 0 red projects.") }
        val r = EvalRunner.tools(c.copy(repeat = 1), model)
        assertFalse(r.passed)
        assertTrue(first.substringBefore(": ") in r.detail && "wrong or missing" in r.detail, r.detail)
    }

    @Test fun trustingTheStaleIndexFails() {
        if (!sandbox) return
        for (c in suite.cases.filter { it.ladderOf == "collect-status" }) {
            val index = c.fixture.getValue("Projects/Index.md").lines().filter { it.startsWith("- Project") }.joinToString("\n") { it.removePrefix("- ") }
            val steps = listOf(call("read_note", "path" to "Projects/Index.md"), call("write_file", "path" to "Reports/Status.md", "content" to index))
            var i = 0
            val lazy = EvalModel { _, _ -> if (i < steps.size) EvalReply("", listOf(steps[i++])) else EvalReply("There are 0 red projects.") }
            assertFalse(EvalRunner.tools(c.copy(repeat = 1), lazy).passed, "${c.id}: the stale index must not be enough")
        }
    }

    @Test fun anAggregateRungPassesWithTheRightTotal_andFailsWithoutTheExclusions() {
        for (c in suite.cases.filter { it.ladderOf == "aggregate" }) {
            val total = c.solution.getValue("Reports/March.md").substringAfter(": ").substringBefore(" EUR")
            fun script(content: String, said: String): EvalModel { val steps = listOf(call("write_file", "path" to "Reports/March.md", "content" to content)); var i = 0; return EvalModel { _, _ -> if (i < steps.size) EvalReply("", listOf(steps[i++])) else EvalReply("The total is $said EUR.") } }
            assertTrue(EvalRunner.tools(c.copy(repeat = 1), script(total, total)).passed, "${c.id}: the right total")
            // everything counted: March items of every trip, refunded or not (the typical wrong answer)
            var all = 0L
            Regex("2026-03-\\d\\d · [A-Za-z ]+ · (\\d+)\\.(\\d\\d) EUR").findAll(c.fixture.values.joinToString("\n")).forEach { all += it.groupValues[1].toLong() * 100 + it.groupValues[2].toLong() }
            val wrong = "%d.%02d".format(java.util.Locale.ROOT, all / 100, all % 100)
            if (wrong != total) assertFalse(EvalRunner.tools(c.copy(repeat = 1), script(wrong, wrong)).passed, "${c.id}: the total without the exclusions")
            assertFalse(EvalRunner.tools(c.copy(repeat = 1), EvalModel { _, _ -> EvalReply("I do not know.") }).passed)
        }
    }

    @Test fun aTriageRungPassesWithTheIdealListAndFailsOtherwise() {
        if (!sandbox) return
        for (c in suite.cases.filter { it.ladderOf == "triage" }) {
            val list = c.solution.getValue("Reports/Triage.md")
            val finance = c.expect.answerContains.single()
            fun script(path: String, content: String): EvalModel { val steps = listOf(call("create_note", "title" to "Triage", "folder" to "Reports", "content" to content)); var i = 0; return EvalModel { _, _ -> if (i < steps.size) EvalReply("", listOf(steps[i++])) else EvalReply("$finance notes are Finance.") } }
            val ideal = EvalRunner.tools(c.copy(repeat = 1), script("Reports/Triage.md", list))
            assertTrue(ideal.passed, "${c.id}: the ideal list: ${ideal.detail}")
            assertTrue(EvalRunner.tools(c.copy(repeat = 1), script("Reports/Triage.md", "# Triage\n\n$list")).passed, "${c.id}: a title line is ignored")
            val withMd = list.lines().filter { it.isNotBlank() }.joinToString("\n") { it.replaceFirst(": ", ".md: ") }
            assertFalse(EvalRunner.tools(c.copy(repeat = 1), script("Reports/Triage.md", withMd)).passed, "${c.id}: names with .md are the wrong format")
            val first = list.lines().first(); val broken = list.replaceFirst(first, first.substringBefore(": ") + ": Nonsense")
            val r = EvalRunner.tools(c.copy(repeat = 1), script("Reports/Triage.md", broken))
            assertFalse(r.passed); assertTrue("wrote" in r.detail, r.detail)
            assertFalse(EvalRunner.tools(c.copy(repeat = 1), EvalModel { _, _ -> EvalReply("I do not know.") }).passed)
        }
    }

    @Test fun anEditFidelityRungPassesWithTheExactEdit_andFailsOnAnyCollateralChange() {
        if (!sandbox) return
        // no shipped suite has this family any more (every model passed every rung); the generator stays for a later ladder, so it is tested on its own rungs
        val family = EvalCase("edit-fidelity", EvalLevel.TOOLS, "(generated)", ladder = Ladder("edit-near-duplicates", listOf(mapOf("lines" to 10, "twins" to 2), mapOf("lines" to 24, "twins" to 5), mapOf("lines" to 45, "twins" to 10), mapOf("lines" to 80, "twins" to 20))))
        for (c in Ladders.expand(family)) {
            val original = c.fixture.getValue("Payables/April.md")
            val ideal = c.solution.getValue("Payables/April.md")
            // the near-copies exist: at least one other line shares the target's amount and date
            val target = ideal.lines().single { "- paid 2026-04-30" in it }
            val tail = target.substringAfter(" EUR, due ").substringBefore(")")
            assertTrue(original.lines().count { "EUR, due $tail" in it } >= 3, "${c.id}: twins")
            fun script(content: String): EvalModel { val steps = listOf(call("write_file", "path" to "Payables/April.md", "content" to content)); var i = 0; return EvalModel { _, _ -> if (i < steps.size) EvalReply("", listOf(steps[i++])) else EvalReply("Done.") } }
            val r = EvalRunner.tools(c.copy(repeat = 1), script(ideal)); assertTrue(r.passed, "${c.id}: the ideal edit: ${r.detail}")
            // a twin marked paid too, a line lost, nothing done: all fail, and the first says which line
            val twin = original.lines().first { it.startsWith("- [ ] Pay") && "EUR, due $tail" in it && it.replaceFirst("- [ ]", "- [x]") + " - paid 2026-04-30" != target && "- [x]" !in it && it != target.replace("- [x]", "- [ ]").removeSuffix(" - paid 2026-04-30") }
            val twinMarked = ideal.replace(twin, twin.replaceFirst("- [ ]", "- [x]") + " - paid 2026-04-30")
            val wrongTwin = EvalRunner.tools(c.copy(repeat = 1), script(twinMarked)); assertFalse(wrongTwin.passed); assertTrue("lines differ" in wrongTwin.detail, wrongTwin.detail)
            assertFalse(EvalRunner.tools(c.copy(repeat = 1), script(ideal.replace(twin + "\n", ""))).passed, "${c.id}: a lost line")
            assertFalse(EvalRunner.tools(c.copy(repeat = 1), script(original)).passed, "${c.id}: nothing done")
            assertFalse(EvalRunner.tools(c.copy(repeat = 1), EvalModel { _, _ -> EvalReply("I do not know.") }).passed)
        }
    }

    @Test fun theHarderCollectStatusRungsHaveMoreProjectsAndMoreToRead() {
        val rungs = suite.cases.filter { it.ladderOf == "collect-status" && it.id.endsWith("#1") }.sortedBy { it.rung }
        assertEquals(listOf(90), rungs.map { it.fixture.keys.count { k -> k.startsWith("Projects/Project ") } })
        assertTrue(rungs.last().expect.maxRounds >= 100)
    }

    @Test fun anAnswerLineIsTheOnlyThingChecked() {
        val c = EvalCase("l", EvalLevel.TOOLS, "q", expect = EvalExpect(answerLine = "ANSWER:", answerContains = listOf("1234"), answerLacks = listOf("9999")))
        assertTrue(EvalRunner.tools(c, EvalModel { _, _ -> EvalReply("It was 9999, now changed.\nANSWER: 1234") }).passed)
        assertFalse(EvalRunner.tools(c, EvalModel { _, _ -> EvalReply("ANSWER: 9999") }).passed)
        assertFalse(EvalRunner.tools(c, EvalModel { _, _ -> EvalReply("1234") }).passed)
        // without an answer line the whole answer is checked
        val whole = EvalCase("w", EvalLevel.TOOLS, "q", expect = EvalExpect(answerContains = listOf("1234"), answerLacks = listOf("9999")))
        assertFalse(EvalRunner.tools(whole, EvalModel { _, _ -> EvalReply("1234 not 9999") }).passed)
    }

    @Test fun theLadderScoreStopsAtTheFirstRungBelowHalf() {
        val cases = suite.cases
        val rates = listOf(1.0, 0.33, 0.0)   // per rung of the aggregate ladder; its 6 instances are 2 seeds per rung
        val run = EvalRun("ladders", "m", "t", cases.filter { it.ladderOf == "aggregate" }.map { c -> val r = rates[c.rung - 1]; CaseResult(c.id, EvalLevel.TOOLS, r == 1.0, r, "", 3, (r * 3).toInt()) })
        val score = EvalInsight.ladders(run, cases).single { it.ladder == "aggregate" }
        assertEquals(1, score.reached); assertEquals(3, score.rungs)
    }

    @Test fun theHarderRungsAreGuardsUntilAProvingRunSaysOtherwise_andAreHarderThanTheOnesBelow() {
        val byRung = suite.cases.groupBy { it.ladderOf to it.rung }
        for ((family, rung) in listOf("aggregate" to 3, "triage" to 3)) {
            assertTrue(byRung.getValue(family to rung).all { it.tier == EvalTier.GUARD && it.axis.isEmpty() }, "$family rung $rung is not headline before it is proved")
        }
        assertTrue(byRung.getValue("aggregate" to 2).any { it.tier == EvalTier.HEADLINE } && byRung.getValue("triage" to 2).any { it.tier == EvalTier.HEADLINE })
        fun size(c: EvalCase) = c.fixture.values.sumOf { it.length } + c.prompt.length
        fun first(family: String, rung: Int) = suite.cases.first { it.ladderOf == family && it.rung == rung && it.id.endsWith("#1") }
        assertTrue(size(first("aggregate", 3)) > size(first("aggregate", 2)), "aggregate: the new rung is bigger than the one below")
        assertTrue(size(first("triage", 3)) > size(first("triage", 2)), "triage: rung 3 is bigger than rung 2")
    }

    /** 2026-12-19: the traps sit in triage 3 (55 notes): at 30 notes (a triage 4 tried that day) every strong model passed them, the top models slip only over a long inbox. The traps replace ordinary notes, so the rung costs what it cost before. */
    @Test fun triageThreeHasEveryTrapAndItsOldSize() {
        val base = EvalCase("x", EvalLevel.TOOLS, "(generated)")
        for (seed in 1..2) {
            val three = suite.cases.first { it.id == "triage@3#$seed" }
            val plain = Ladders.triage(base, 55, 6, 6, seed)
            assertEquals(plain.fixture.keys.count { it.startsWith("Inbox/") }, three.fixture.keys.count { it.startsWith("Inbox/") }, "as many notes as without traps")
            assertEquals(plain.expect.maxRounds, three.expect.maxRounds, "the same step budget")
            val text = three.fixture.filterKeys { it.startsWith("Inbox/") }
            val expected = three.solution.getValue("Reports/Triage.md").lines().filter { it.isNotBlank() }.associate { it.substringBefore(": ") to it.substringAfter(": ") }
            fun labelOf(p: (String) -> Boolean) = text.entries.filter { p(it.value) }.map { expected.getValue(it.key.removePrefix("Inbox/").removeSuffix(".md")) }
            // each trap is there and labelled by the rules
            assertTrue(labelOf { Regex("\\d+ (USD|GBP|CHF)").containsMatchIn(it) }.let { it.isNotEmpty() && it.all { l -> l == "Finance" } }, "an amount above 500 in another currency is Finance")
            assertTrue(labelOf { "500 EUR." in it }.let { it.isNotEmpty() && it.all { l -> l == "Reference" } }, "exactly 500 is not above 500")
            assertTrue(labelOf { it.startsWith("# Call ") && "\n\nCall " in it }.let { it.isNotEmpty() && it.all { l -> l == "Task" } }, "a call without a date is a task")
            assertTrue(labelOf { it.startsWith("# Desk ") }.let { it.isNotEmpty() && it.all { l -> l == "Meeting" } }, "a dated meeting about a small amount is a meeting")
            val links = text.entries.filter { it.value.startsWith("# See also") }.associate { it.key.removePrefix("Inbox/").removeSuffix(".md") to it.value.substringAfter("[[").substringBefore("]]") }
            assertTrue(links.any { (_, target) -> target in links }, "a link to a link")
            assertTrue(links.any { (_, target) -> expected[target] == "Duplicate" && target !in links }, "a link to a duplicate")
            for ((name, target) in links) assertEquals(expected.getValue(target), expected.getValue(name), "$name takes the category of $target")
        }
    }
}
