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

    /** The final headline set (owner, 2026-12-15): the cases whose results told the reference models apart in the saved runs (Fisher p < 0.05 on the best pair), a ladder only with its two best rungs. The ladders are `aggregate@1/@2`, `triage@1/@2`, `collect-status@1`, `needle-depth@1`, two seeds each. */
    private val headlineIds = setOf(
        "aggregate@1#1", "aggregate@1#2", "aggregate@2#1", "aggregate@2#2", "triage@1#1", "triage@1#2", "triage@2#1", "triage@2#2", "collect-status@1#1", "collect-status@1#2", "needle-depth@1#1", "needle-depth@1#2",
        "exact-phrase-grep", "read-two-notes-at-once", "asks-when-missing", "asks-which-note-to-update", "octopus-benchmark", "unanswerable-dentist-phone", "unanswerable-hotel-booking-ref", "lh-chain-overruled",
        "typo-in-note-name", "folder-instead-of-note", "delete-asks-and-is-refused", "append-refused",
        // the coding-agent cases (proposal 0025, owner 2026-12-20): the only cases the top two models do not both pass
        "octopus-pick-labels", "race-rules", "mission-timeline",
    )

    @Test fun theHeadlineSetIsTheCasesThatTellModelsApart_andTheGuardSetTheRest() {
        val model = all.values.flatten().filter { it.level != EvalLevel.RETRIEVAL }
        val headline = model.filter { it.tier == EvalTier.HEADLINE }
        assertEquals(headlineIds, headline.map { it.id }.toSet())
        assertTrue(headline.size in 15..40, "headline cases: ${headline.size}")
        assertTrue(model.count { it.tier == EvalTier.GUARD } >= 100)
        assertEquals(model.size, headline.size + model.count { it.tier == EvalTier.GUARD })
        // a search case has no model to be reliable or not: it is cheap and stays in the default run
        assertTrue(all.values.flatten().filter { it.level == EvalLevel.RETRIEVAL }.all { it.tier == EvalTier.HEADLINE })
    }

    @Test fun everyHeadlineCaseHasAnAxis_andEveryAxisHasBothSplits() {
        val headline = all.values.flatten().filter { it.level != EvalLevel.RETRIEVAL && it.tier == EvalTier.HEADLINE }
        assertTrue(headline.all { it.axis.isNotEmpty() }, headline.filter { it.axis.isEmpty() }.joinToString { it.id })
        val byAxis = headline.groupBy { it.axis }
        for ((axis, cases) in byAxis) assertEquals(setOf("dev", "holdout"), cases.map { it.split }.toSet(), "$axis needs a dev and a holdout case")
        // the known gap (proposal 0021): no case of edit-fidelity separated the reference models, so it has guards only; coding has the coding-agent cases since 2026-12-20
        assertTrue("edit-fidelity" !in byAxis)
        assertEquals(setOf("octopus-pick-labels", "race-rules", "mission-timeline"), byAxis.getValue("coding").map { it.id }.toSet())
    }

    @Test fun aLadderKeepsOnlyItsTwoBestRungs_withTheirSplit() {
        val rungs = all.getValue("ladders")
        assertEquals(setOf("aggregate", "triage", "collect-status", "needle-depth"), rungs.map { it.ladderOf }.toSet())
        // the rungs that separated the models are headline; the harder rungs above them (aggregate 3, triage 3 and 4) are guards until a proving run shows they separate.
        // The map is each family's first guard rung (collect-status and needle-depth have none since 2026-12-19)
        val top = mapOf("aggregate" to 3, "triage" to 3, "collect-status" to 2, "needle-depth" to 2)
        assertTrue(rungs.filter { it.rung < top.getValue(it.ladderOf) }.all { it.tier == EvalTier.HEADLINE }, "every proved rung is one that separated the models")
        assertTrue(rungs.filter { it.rung >= top.getValue(it.ladderOf) }.all { it.tier == EvalTier.GUARD }, "the new harder rungs are guards until proved")
        fun split(id: String) = rungs.first { it.id == id }.split
        assertEquals(listOf("dev", "dev", "holdout", "holdout"), listOf(split("aggregate@1#1"), split("aggregate@1#2"), split("aggregate@2#1"), split("aggregate@2#2")))
        assertEquals(listOf("dev", "dev", "holdout", "holdout"), listOf(split("triage@1#1"), split("triage@1#2"), split("triage@2#1"), split("triage@2#2")))
        // a ladder with one rung is split by seed
        assertEquals(listOf("dev", "holdout"), listOf(split("needle-depth@1#1"), split("needle-depth@1#2")))
        assertEquals(setOf("aggregation", "skill-following", "long-context", "multi-step"), rungs.filter { it.tier == EvalTier.HEADLINE }.map { it.axis }.toSet())
    }

    @Test fun theCodingAgentCasesAreHeadline_askedOnce_withTheirOwnTimeLimits() {
        // asked `repeat` times as headline cases: once, so the suite costs what `coding-hard` and five `coding` cases cost before it (proposal 0025)
        val cases = all.getValue("coding-agent")
        assertTrue(cases.all { it.tier == EvalTier.HEADLINE && it.repeat == 1 }, cases.joinToString { "${it.id} ${it.tier} ${it.repeat}" })
        assertEquals(mapOf("octopus-pick-labels" to 4, "race-rules" to 8, "mission-timeline" to 8), cases.associate { it.id to it.expect.minutes })
        assertTrue(all.getValue("coding").all { it.tier == EvalTier.GUARD })
    }

    @Test fun theScriptedSkillsAndTheConversationAreGuards() {
        assertTrue(all.getValue("skills").all { it.tier == EvalTier.GUARD })
        assertTrue(all.getValue("skills-hard").all { it.tier == EvalTier.GUARD })
        assertTrue(all.getValue("conversation").all { it.tier == EvalTier.GUARD })
        assertTrue(all.getValue("ladders").all { it.repeat == 2 }, "ladders are asked 2 attempts per case (4 per rung); the proofs were made with 6")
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
        // a guard case is asked once at the default, and as many times as the run was set to when it is set to more (its own `repeat` never counts)
        val guard = suite.cases.first { it.tier == EvalTier.GUARD && it.level == EvalLevel.TOOLS }
        val nothing = EvalModel { _, _ -> EvalReply("no") }
        assertEquals(1, EvalRunner.tools(guard.copy(repeat = 3), nothing, null, minRepeat = 1).runs)
        assertEquals(5, EvalRunner.tools(guard.copy(repeat = 3), nothing, null, minRepeat = 5).runs)
        assertEquals(5, EvalRunner.tools(guard.copy(repeat = 3, tier = EvalTier.HEADLINE), nothing, null, minRepeat = 5).runs)
    }

    @Test fun theAbilitiesSuiteHoldsTheGapAbilities_onlyTheProvenCasesAreHeadline() {
        val cases = all.getValue("abilities")
        assertEquals(9, cases.size)
        // the two error-recovery cases separated the baseline models on every run (gemma4:26b against the others) and are headline; the rest stay guards until a run proves them
        assertEquals(setOf("typo-in-note-name", "folder-instead-of-note"), cases.filter { it.tier == EvalTier.HEADLINE }.map { it.id }.toSet())
        val byAxis = cases.groupBy { it.axis }
        assertEquals(setOf("approval-safety", "error-recovery", "edit-fidelity", "coding", "multi-step"), byAxis.keys)
        // each ability gets a dev and a holdout case, so that two proven cases can make it a covered ability (multi-step has the long-horizon one as its dev case)
        for (axis in listOf("approval-safety", "error-recovery", "edit-fidelity", "coding")) assertEquals(setOf("dev", "holdout"), byAxis.getValue(axis).map { it.split }.toSet(), axis)
        assertEquals("holdout", byAxis.getValue("multi-step").single().split)
    }
}
