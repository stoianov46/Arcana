package com.arcana.brain.app

import com.arcana.brain.app.screens.rerunLines
import com.arcana.brain.app.screens.runKey
import com.arcana.brain.core.eval.CaseResult
import com.arcana.brain.core.eval.EvalLevel
import com.arcana.brain.core.eval.EvalRun
import com.arcana.brain.core.eval.RerunItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The plan the Results page shows before a rerun: what would be asked again, or why not, and how to go on. */
class RerunPlanTest {
    private fun r(id: String, ok: Boolean, ms: Long = 60_000) = CaseResult(id, EvalLevel.TOOLS, ok, if (ok) 1.0 else 0.0, "d", millis = ms)
    private val run = EvalRun("coding-hard", "qwen4:35b", "2026-12-09T10-00-00", listOf(r("a", true), r("b", false), r("c", false)), setup = "reasoning high · sampling model defaults · context model default · prompt x")

    @Test fun thePlanListsTheFailedCasesTheTotalAndHowToGoOn() {
        val item = RerunItem(run, run.results.filter { !it.passed }, run.results.filter { it.passed }, null)
        val text = rerunLines(listOf(item), 80).joinToString("\n") { l -> l.joinToString("") { it.text } }
        assertTrue("✓ qwen4:35b · high › coding-hard" in text && "2 of 3 cases · 2 failed" in text, text)
        assertTrue("b, c" in text && "1 run · 2 cases asked again" in text && "2:00" in text, text)
        assertTrue("Enter  start" in text && "Esc  back, nothing runs" in text, text)
    }

    @Test fun aRunThatCannotBeAskedAgainSaysWhyAndNothingCanStartWhenNoneCan() {
        val no = RerunItem(run, run.results.filter { !it.passed }, emptyList(), "the cases of coding-hard changed since: run the suite again in full")
        val text = rerunLines(listOf(no), 80).joinToString("\n") { l -> l.joinToString("") { it.text } }
        assertTrue("✕ qwen4:35b" in text && "cannot be asked again: the cases of coding-hard changed since" in text, text)
        assertTrue("0 runs" in text && "nothing can be asked again here" in text && "Enter  start" !in text, text)
    }

    @Test fun aRunIsNamedByWhenModelAndSuite() = assertEquals("2026-12-09T10-00-00 qwen4:35b coding-hard", runKey(run))
}
