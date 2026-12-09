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
    private fun text(r: EvalDrift.Report) = driftLines(r, 100).joinToString("\n") { rs -> rs.joinToString("") { it.text } }

    @Test fun theDriftPageNamesTheChangeItsVerdictAndTheCasesThatMoved() {
        val before = run("2026-12-01T10-00-00", "t1", *ids.map { it to if (it == "case-1" || it == "case-2") 0 else 3 }.toTypedArray())
        val after = run("2026-12-02T10-00-00", "t2", *ids.map { it to 3 }.toTypedArray())
        val now = mapOf("tools" to "t3", "prompts" to "p", "limits" to "l", "system prompt" to "aaaaaa", "build" to "b")
        val t = text(EvalDrift.analyse(listOf(before, after), now))
        assertTrue("Drift: did the results change because Arcana changed?" in t, t)
        assertTrue("outdated · 8 of 8 cases" in t && "since: tools" in t, t)
        assertTrue("fixed" in t && "case-1 0/3→3/3" in t && "better" in t, t)
        assertTrue("2 clear gains" in t, t)
        assertTrue("Noise: not measured yet" in t, t)
        assertTrue("f  ask again the failed and flaky cases" in t && "v  verify every case not seen under today's harness" in t, t)
    }

    @Test fun anEmptyReportSaysWhatToDo_andAnOldRunIsNotRecorded() {
        val empty = text(EvalDrift.analyse(emptyList(), emptyMap()))
        assertTrue("nothing to compare yet" in empty, empty)
        val old = run("2026-12-01T10-00-00", "t1", *ids.map { it to 3 }.toTypedArray()).copy(harness = "")
        val t = text(EvalDrift.analyse(listOf(old), mapOf("system prompt" to "aaaaaa", "tools" to "t1")))
        assertTrue("not recorded · 8 of 8 cases" in t && "No test has run under two different harnesses yet" in t, t)
    }
}
