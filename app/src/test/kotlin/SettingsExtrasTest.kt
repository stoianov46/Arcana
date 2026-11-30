package com.arcana.brain.app

import kotlin.test.Test
import kotlin.test.assertEquals

/** The small helpers of the MCP and eval Settings pages. */
class SettingsExtrasTest {
    @Test fun aShareBarIsFilledInProportion_andASmallShareStillShows() {
        assertEquals("████████████", com.arcana.brain.app.screens.shareBar(5, 5))
        assertEquals("██████░░░░░░", com.arcana.brain.app.screens.shareBar(1, 2))
        assertEquals("█░░░░░░░░░░░", com.arcana.brain.app.screens.shareBar(1, 1000), "a tiny share is still one cell")
        assertEquals("░░░░░░░░░░░░", com.arcana.brain.app.screens.shareBar(0, 10)); assertEquals("░░░░░░░░░░░░", com.arcana.brain.app.screens.shareBar(3, 0))
    }

    @Test fun aSuiteSaysWhatItNeedsAndHowItWentLast() {
        val cases = listOf(com.arcana.brain.core.eval.EvalCase("a", "tools", "q"), com.arcana.brain.core.eval.EvalCase("b", "retrieval", "q", mode = "meaning"))
        val never = com.arcana.brain.core.eval.EvalCatalog.SuiteInfo("s", true, null, cases, null, null)
        assertEquals("chat model, embedding model", com.arcana.brain.app.screens.suiteNeeds(never)); assertEquals("○", com.arcana.brain.app.screens.suiteMark(never))
        fun last(vararg passed: Boolean) = com.arcana.brain.core.eval.EvalRun("s", "m", "t", passed.mapIndexed { i, p -> com.arcana.brain.core.eval.CaseResult("c$i", "tools", p, if (p) 1.0 else 0.0, "") })
        assertEquals("●", com.arcana.brain.app.screens.suiteMark(com.arcana.brain.core.eval.EvalCatalog.SuiteInfo("s", true, null, cases, last(true, true), null)))
        assertEquals("◐", com.arcana.brain.app.screens.suiteMark(com.arcana.brain.core.eval.EvalCatalog.SuiteInfo("s", true, null, cases, last(true, false), null)))
        assertEquals("⚠", com.arcana.brain.app.screens.suiteMark(com.arcana.brain.core.eval.EvalCatalog.SuiteInfo("s", true, "broken", emptyList(), null, null)))
        assertEquals("nothing: runs offline", com.arcana.brain.app.screens.suiteNeeds(com.arcana.brain.core.eval.EvalCatalog.SuiteInfo("s", true, null, listOf(com.arcana.brain.core.eval.EvalCase("a", "retrieval", "q")), null, null)))
    }
}
