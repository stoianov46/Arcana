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

    /** 8.4 of proposal 0021 (owner, 2026-12-13): the headline is the cases that told the reference models apart in the proving runs (Fisher p < 0.05 on the best pair), plus `asks-when-missing-v2`, the twin of a proven case, labelled "not proven". */
    private val headlineIds = setOf(
        "aggregate@2#1", "aggregate@2#2", "aggregate@3#1", "aggregate@3#2", "triage@1#1", "triage@1#2", "triage@4#1", "triage@4#2", "needle-depth@4#1", "needle-depth@4#2",
        "exact-phrase-grep", "read-two-notes-at-once", "asks-when-missing", "asks-when-missing-v2", "octopus-benchmark", "unanswerable-dentist-phone", "unanswerable-flight-number-v2", "lh-chain-overruled",
    )

    @Test fun theHeadlineSetIsTheEighteenCasesThatTellModelsApart_andTheGuardSetTheRest() {
        val model = all.values.flatten().filter { it.level != EvalLevel.RETRIEVAL }
        val headline = model.filter { it.tier == EvalTier.HEADLINE }
        assertEquals(headlineIds, headline.map { it.id }.toSet())
        assertTrue(headline.size in 15..40, "headline cases: ${headline.size}")
        assertTrue(model.count { it.tier == EvalTier.GUARD } >= 100)
        assertEquals(model.size, headline.size + model.count { it.tier == EvalTier.GUARD })
        // a search case has no model to be reliable or not: it is cheap and stays in the default run
        assertTrue(all.values.flatten().filter { it.level == EvalLevel.RETRIEVAL }.all { it.tier == EvalTier.HEADLINE })
    }

    @Test fun everyHeadlineCaseHasAnAxis_andAnAxisWithTwoOrMoreHasBothSplits() {
        val headline = all.values.flatten().filter { it.level != EvalLevel.RETRIEVAL && it.tier == EvalTier.HEADLINE }
        assertTrue(headline.all { it.axis.isNotEmpty() }, headline.filter { it.axis.isEmpty() }.joinToString { it.id })
        val byAxis = headline.groupBy { it.axis }
        for ((axis, cases) in byAxis) if (cases.size >= 2) assertEquals(setOf("dev", "holdout"), cases.map { it.split }.toSet(), "$axis needs a dev and a holdout case")
        // the known gap (proposal 0021, "Known gaps"): multi-step has one candidate and no holdout; approval-safety, edit-fidelity, error-recovery and coding have no proven headline case
        assertEquals(setOf("multi-step"), byAxis.filterValues { it.size == 1 }.keys)
        assertTrue(listOf("approval-safety", "edit-fidelity", "error-recovery", "coding").none { it in byAxis })
    }

    @Test fun onlyTheRungsThatSeparatedTheModelsAreHeadline_withTheirSplit() {
        val rungs = all.getValue("ladders")
        assertEquals(setOf("aggregate@2#1", "aggregate@2#2", "aggregate@3#1", "aggregate@3#2", "triage@1#1", "triage@1#2", "triage@4#1", "triage@4#2", "needle-depth@4#1", "needle-depth@4#2"),
            rungs.filter { it.tier == EvalTier.HEADLINE }.map { it.id }.toSet())
        assertTrue(rungs.filter { it.ladderOf in setOf("collect-status", "edit-fidelity") }.all { it.tier == EvalTier.GUARD && it.axis.isEmpty() })
        fun split(id: String) = rungs.first { it.id == id }.split
        assertEquals(listOf("dev", "dev", "holdout", "holdout"), listOf(split("aggregate@2#1"), split("aggregate@2#2"), split("aggregate@3#1"), split("aggregate@3#2")))
        assertEquals(listOf("dev", "dev", "holdout", "holdout"), listOf(split("triage@1#1"), split("triage@1#2"), split("triage@4#1"), split("triage@4#2")))
        // needle-depth@4 is the only rung that separates: it is split by seed (a deviation from rule 6, noted in the proposal)
        assertEquals(listOf("dev", "holdout"), listOf(split("needle-depth@4#1"), split("needle-depth@4#2")))
        assertEquals(setOf("aggregation", "skill-following", "long-context"), rungs.filter { it.tier == EvalTier.HEADLINE }.map { it.axis }.toSet())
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

    @Test fun theAbilitiesSuiteHoldsCandidatesForTheGaps_allGuardUntilTheDataProvesThem() {
        val cases = all.getValue("abilities")
        assertEquals(9, cases.size)
        assertTrue(cases.all { it.tier == EvalTier.GUARD }, "a new case is a guard until a proving run on the baseline models makes it headline (Health → Recalibrate)")
        val byAxis = cases.groupBy { it.axis }
        assertEquals(setOf("approval-safety", "error-recovery", "edit-fidelity", "coding", "multi-step"), byAxis.keys)
        // each ability gets a dev and a holdout case, so that two proven cases can make it a covered ability (multi-step has the long-horizon one as its dev case)
        for (axis in listOf("approval-safety", "error-recovery", "edit-fidelity", "coding")) assertEquals(setOf("dev", "holdout"), byAxis.getValue(axis).map { it.split }.toSet(), axis)
        assertEquals("holdout", byAxis.getValue("multi-step").single().split)
    }

    @Test fun abilities2HoldsADevAndAHoldoutCaseForEachGapAbility_allGuardUntilTheDataProvesThem() {
        val cases = all.getValue("abilities-2")
        assertEquals(8, cases.size)
        assertTrue(cases.all { it.tier == EvalTier.GUARD })
        val byAxis = cases.groupBy { it.axis }
        assertEquals(setOf("approval-safety", "edit-fidelity", "coding", "multi-step"), byAxis.keys)
        for ((axis, l) in byAxis) assertEquals(setOf("dev", "holdout"), l.map { it.split }.toSet(), axis)
    }
}
