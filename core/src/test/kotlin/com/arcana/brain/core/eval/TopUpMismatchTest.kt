package com.arcana.brain.core.eval

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TopUpMismatchTest {
    private val setup = "reasoning default · sampling model defaults · context 8192 tokens · prompt aaaaaa"
    private fun run(harness: String) = EvalRun("s", "m", "2026-12-13T14-06-10", emptyList(), setup = setup, suiteHash = "h1", harness = harness)
    private val now = "tools 07cf01 · prompts fd32c1 · limits 880a5b · build 11f2a5d"

    @Test fun aRunMadeUnderTheSameConditionsMayBeToppedUp_aNewBuildAloneDoesNotMatter() {
        assertNull(EvalTopUp.mismatch(run("tools 07cf01 · prompts fd32c1 · limits 880a5b · build 789b31c"), "m", setup, "h1", now))
    }

    @Test fun changedToolsAreNamedAsTheReason() {
        val why = EvalTopUp.mismatch(run("tools fceaa8 · prompts fd32c1 · limits 880a5b · build 789b31c"), "m", setup, "h1", now)
        assertTrue(why != null && "tools" in why && "prompts" !in why, why.toString())
        assertEquals(false, EvalTopUp.sameConditions(run("tools fceaa8 · prompts fd32c1 · limits 880a5b · build 789b31c"), "m", setup, "h1", now))
    }

    @Test fun otherCasesOrAnotherSetupAreNamed() {
        assertTrue("cases" in EvalTopUp.mismatch(run(now), "m", setup, "h2", now).orEmpty())
        assertTrue("setup" in EvalTopUp.mismatch(run(now), "m", setup.replace("default", "high"), "h1", now).orEmpty())
    }
}
