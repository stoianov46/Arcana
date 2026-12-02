package com.arcana.brain.core.eval

import kotlin.test.Test
import kotlin.test.assertEquals

class EvalStatsGroupsTest {
    private fun run(suite: String, at: String, millis: Long = 60_000, sequence: String = "") =
        EvalRun(suite, "m", at, listOf(CaseResult("c", EvalLevel.TOOLS, true, 1.0, "", millis = millis)), sequence = sequence)

    @Test fun runsWithTheSameSequenceAreOneGroupInTheOrderTheyRan() {
        val g = EvalStats.groups(listOf(run("b", "2026-12-02T10-05-00", sequence = "s1"), run("a", "2026-12-02T10-01-00", sequence = "s1"), run("solo", "2026-12-02T11-00-00")))
        assertEquals(listOf(listOf("solo"), listOf("a", "b")), g.map { gr -> gr.runs.map { it.suite } })
        assertEquals("s1", g[1].id)
    }

    @Test fun runsSavedWithoutASequenceJoinTheRunBeforeWhenTheyFollowedIt() {
        // a ended 10:01; b took 1 min and ended 10:02:05 (started 5 s after a); c started 2 minutes after b ended: a sequence started by hand
        val g = EvalStats.groups(listOf(run("a", "2026-12-02T10-01-00"), run("b", "2026-12-02T10-02-05"), run("c", "2026-12-02T10-05-05")))
        assertEquals(listOf(listOf("c"), listOf("a", "b")), g.map { gr -> gr.runs.map { it.suite } })
    }
}
