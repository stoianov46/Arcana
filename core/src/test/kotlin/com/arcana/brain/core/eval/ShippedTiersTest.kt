package com.arcana.brain.core.eval

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The tiers of the shipped suites (proposal 0020): what is headline and what is guard, and the rules that keep the headline set worth its time. */
class ShippedTiersTest {
    private val all get() = EvalCatalog.BUILT_IN.associateWith { EvalCatalog.load(it, null).cases }
    private fun tier(suite: String, id: String) = all.getValue(suite).first { it.id == id }.tier

    @Test fun everyAxisIsBlankOrKnown() {
        all.values.flatten().forEach { assertTrue(it.axis.isEmpty() || it.axis in EvalCase.AXES, "${it.id}: ${it.axis}") }
    }

    @Test fun theHeadlineSetIsAboutFiftyCasesAndTheGuardSetTheRest() {
        val model = all.values.flatten().filter { it.level != EvalLevel.RETRIEVAL }
        val headline = model.count { it.tier == EvalTier.HEADLINE }; val guard = model.count { it.tier == EvalTier.GUARD }
        // the 32 ladder rungs are headline until the proving runs of proposal 0021 (8.3) pick the rungs that separate: then this goes back to about 50
        assertTrue(headline in 30..110, "headline cases: $headline")
        assertTrue(guard >= 60, "guard cases: $guard")
        assertEquals(model.size, headline + guard)
        // a search case has no model to be reliable or not: it is cheap and stays in the default run
        assertTrue(all.values.flatten().filter { it.level == EvalLevel.RETRIEVAL }.all { it.tier == EvalTier.HEADLINE })
    }

    @Test fun theNewCapabilitySuitesAreHeadlineAndTheScriptedSkillsAreGuards() {
        // from the first run of the weakest model: it passed these cases every time, so they are guards; the cases it failed or flipped on, and the harder ones written after, are the headline
        assertEquals(setOf("skill-pick-files", "skill-combined"), all.getValue("skills-hard").filter { it.tier == EvalTier.HEADLINE }.map { it.id }.toSet())
        assertEquals(setOf("lh-collect-many", "lh-edit-near-duplicates", "lh-chain-overruled"), all.getValue("long-horizon").filter { it.tier == EvalTier.HEADLINE }.map { it.id }.toSet())
        assertTrue(all.getValue("skills").all { it.tier == EvalTier.GUARD })
        assertTrue(all.getValue("conversation").all { it.tier == EvalTier.GUARD })
    }

    @Test fun ofCasesThatFailForTheSameModelsOnlyOneStaysInTheHeadline() {
        for (group in listOf(
            "tools-core" to listOf("append-approved", "search-two-topics", "edit-approved"), "basic" to listOf("search-before-read", "no-guessed-paths", "no-web-when-off"),
            "tools-core" to listOf("no-shell-for-reading", "move-asks"), "answers" to listOf("risotto-answer-quality", "only-from-notes"),
        )) {
            val inHeadline = group.second.filter { tier(group.first, it) == EvalTier.HEADLINE }
            assertTrue(inHeadline.size <= 1, "${group.second}: ${inHeadline.size} are in the headline")
        }
    }

    @Test fun theHeadlineOfASuiteSelectsExactlyItsHeadlineCases() {
        val suite = EvalCatalog.load("tools-core", null)
        assertEquals(suite.cases.filter { it.tier == EvalTier.HEADLINE }.map { it.id }, EvalTier.select(suite.cases, EvalTier.HEADLINE).map { it.id })
        assertEquals(suite.cases.size, EvalTier.select(suite.cases, EvalTier.ALL).size)
        assertEquals(suite.cases.size, EvalTier.select(suite.cases, EvalTier.HEADLINE).size + EvalTier.select(suite.cases, EvalTier.GUARD).size)
        // a guard case is asked once, whatever the attempts setting
        val guard = suite.cases.first { it.tier == EvalTier.GUARD && it.level == EvalLevel.TOOLS }
        val nothing = EvalModel { _, _ -> EvalReply("no") }
        assertEquals(1, EvalRunner.tools(guard.copy(repeat = 3), nothing, null, minRepeat = 5).runs)
        assertEquals(5, EvalRunner.tools(guard.copy(repeat = 3, tier = EvalTier.HEADLINE), nothing, null, minRepeat = 5).runs)
    }
}
