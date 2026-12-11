import com.arcana.brain.app.screens.driftLines
import com.arcana.brain.core.eval.CaseResult
import com.arcana.brain.core.eval.EvalDrift
import com.arcana.brain.core.eval.EvalLevel
import com.arcana.brain.core.eval.EvalRun
import com.arcana.brain.core.eval.HarnessPrint
import kotlin.test.Test
import kotlin.test.assertTrue

class DriftPageTest {
    private val setup = "reasoning high · sampling model defaults · context 8192 tokens · prompt aaaaaa"
    private fun res(id: String, passes: Int) = CaseResult(id, EvalLevel.TOOLS, passes == 3, passes / 3.0, "$passes/3", 3, passes, millis = 60_000, tokens = 1)
    private fun run(at: String, tools: String, vararg c: Pair<String, Int>) = EvalRun("tools-core", "m:1b", at, c.map { res(it.first, it.second) }, setup = setup, suiteHash = "h", harness = HarnessPrint(tools, "p", "l", "b").encode())
    private val ids = (1..8).map { "case-$it" }
    private fun text(r: EvalDrift.Report, focus: Int = -1, all: Boolean = false) = driftLines(r, 100, focus, all).joinToString("\n") { rs -> rs.joinToString("") { it.text } }

    @Test fun theDriftPageNamesTheChangeItsVerdictAndTheCasesThatMoved() {
        val before = run("2026-12-01T10-00-00", "t1", *ids.map { it to if (it == "case-1" || it == "case-2") 0 else 3 }.toTypedArray())
        val after = run("2026-12-02T10-00-00", "t2", *ids.map { it to 3 }.toTypedArray())
        val now = mapOf("tools" to "t3", "prompts" to "p", "limits" to "l", "system prompt" to "aaaaaa", "build" to "b")
        val t = text(EvalDrift.analyse(listOf(before, after), now), all = true)
        assertTrue("Drift: did the results change because Arcana changed?" in t, t)
        assertTrue("8/8 stale" in t && "0 current" in t && "1 outdated" in t, t)
        assertTrue("fixed" in t && "case-1 0/3→3/3" in t && "better" in t, t)
        assertTrue("2 clear gains" in t, t)
        assertTrue("not measured yet: needs two runs of one test under one harness" in t, t)
        assertTrue("f  ask again the failed and flaky cases" in t && "v  verify every case not seen under today's harness" in t, t)
    }

    @Test fun anEmptyReportSaysWhatToDo_andAnOldRunIsNotRecorded() {
        val empty = text(EvalDrift.analyse(emptyList(), emptyMap()))
        assertTrue("nothing to compare yet" in empty, empty)
        val old = run("2026-12-01T10-00-00", "t1", *ids.map { it to 3 }.toTypedArray()).copy(harness = "")
        val t = text(EvalDrift.analyse(listOf(old), mapOf("system prompt" to "aaaaaa", "tools" to "t1")), all = true)
        assertTrue("8/8 unrecorded" in t && "1 not recorded" in t && "No test has run under two different harnesses yet" in t, t)
    }

    @Test fun theOverviewCountsTestsCostAndChanges_andTheCursorOpensTheTestsDetails() {
        val before = run("2026-12-01T10-00-00", "t1", *ids.map { it to if (it == "case-1") 1 else 3 }.toTypedArray())
        val after = run("2026-12-02T10-00-00", "t2", *ids.map { it to 3 }.toTypedArray())
        val now = mapOf("tools" to "t3", "prompts" to "p", "limits" to "l", "system prompt" to "aaaaaa", "build" to "b")
        val report = EvalDrift.analyse(listOf(before, after), now)
        val sm = report.summary
        assertTrue(sm.tests == 1 && sm.outdated == 1 && sm.current == 0 && sm.staleCases == 8 && sm.changes == 1, "${sm.tests} ${sm.outdated} ${sm.staleCases} ${sm.changes}")
        val plain = text(report, all = true)
        assertTrue("Overview" in plain && "Hold today" in plain && "What to do" in plain && "Tests (1" in plain, plain)
        assertTrue("▶" !in plain && "changed since the last run" !in plain, "no cursor, no details: $plain")
        assertTrue("pick a test first" in plain, plain)
        val on = text(report, 0)
        assertTrue("▶" in on && "changed since the last run: tools" in on && "versions" in on && "set up a run of the whole suite tools-core" in on, on)
        assertTrue("for m:1b" in on, on)
    }

    @Test fun aCurrentTestSaysThereIsNothingToRun() {
        val a = run("2026-12-02T10-00-00", "t1", *ids.map { it to 3 }.toTypedArray())
        val now = mapOf("tools" to "t1", "prompts" to "p", "limits" to "l", "system prompt" to "aaaaaa", "build" to "b")
        val t = text(EvalDrift.analyse(listOf(a), now))
        assertTrue("Nothing needs to be run" in t && "✓ current" in t, t)
    }

    @Test fun quietTestsAreFolded_untilAShowsThemAll() {
        val before = run("2026-12-01T10-00-00", "t1", *ids.map { it to 3 }.toTypedArray())
        val now = mapOf("tools" to "t3", "prompts" to "p", "limits" to "l", "system prompt" to "aaaaaa", "build" to "b")
        val report = EvalDrift.analyse(listOf(before), now)
        val folded = text(report)
        assertTrue("Tests that need a look (0 of 1" in folded && "Nothing failed or is flaky in any test" in folded, folded)
        assertTrue("case-1" !in folded, folded)
        val all = text(report, all = true)
        assertTrue("Tests (1, all shown" in all && "8/8 stale" in all, all)
        // a test with a failed case is listed without asking
        val failing = run("2026-12-01T10-00-00", "t1", *ids.map { it to if (it == "case-1") 0 else 3 }.toTypedArray())
        val t = text(EvalDrift.analyse(listOf(failing), now))
        assertTrue("Tests that need a look (1 of 1" in t && "8/8 stale" in t && "1 ≈ 1m 00s" in t, t)
    }
}
