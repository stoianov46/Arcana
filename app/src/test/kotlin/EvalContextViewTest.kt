package com.arcana.brain.app

import com.arcana.brain.app.screens.ContextOutcome
import com.arcana.brain.app.screens.ContextSort
import com.arcana.brain.app.screens.ContextState
import com.arcana.brain.app.screens.arrangeContext
import com.arcana.brain.core.eval.CaseResult
import com.arcana.brain.core.eval.EvalContext
import com.arcana.brain.core.eval.EvalRun
import com.idea.ink.input.Key
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The Context page: the numbers it takes from a saved result, and its order and filters. */
class EvalContextViewTest {
    private fun r(id: String, passed: Boolean, tokens: Long, gen: Long, requests: Int, runs: Int = 1, peak: Long = 0) =
        CaseResult(id, "tools", passed, if (passed) 1.0 else 0.0, "", runs, if (passed) runs else 0, millis = 1, tokens = tokens, genTokens = gen, genMillis = 1, requests = requests, peakPrompt = peak)

    private val runs = listOf(
        EvalRun("basic", "a", "2026-12-01T10-00-00", listOf(r("small", true, 2_200, 200, 2), r("big", false, 90_000, 0, 3))),
        EvalRun("basic", "a", "2026-12-02T10-00-00", listOf(r("small", true, 4_400, 400, 4, runs = 2, peak = 1_500), r("search", true, 0, 0, 0))),
        EvalRun("basic", "b", "2026-12-02T10-00-00", listOf(r("old", true, 5_000, 0, 0))),
    )
    private val rows = EvalContext.rows(runs)

    @Test fun theNewestResultOfACaseCounts_averagePerRequestAndTotalPerAttempt() {
        val small = rows.single { it.case == "small" }
        assertEquals(1_000L, small.avgPrompt); assertEquals(1_500L, small.peakPrompt); assertEquals(2.0, small.requests); assertEquals(2_200L, small.total)
        assertNull(rows.single { it.case == "old" }.avgPrompt, "no request count, no average")
        assertEquals(setOf("small", "big", "old"), rows.map { it.case }.toSet(), "a case with no tokens is left out")
    }

    @Test fun keysOrderAndFilter_andUnknownNumbersStayLast() {
        val state = ContextState()
        fun names() = arrangeContext(rows, state).map { it.case }
        assertEquals(listOf("big", "small", "old"), names())
        state.handle(Key.Text('O'), rows); assertEquals(listOf("small", "big", "old"), names())
        state.handle(Key.Text('O'), rows); state.handle(Key.Text('o'), rows)
        assertEquals(ContextSort.Peak, state.sort); assertEquals(listOf("small", "big", "old"), names())
        state.handle(Key.Text('m'), rows); assertEquals("a", state.model); assertEquals(listOf("small", "big"), names())
        state.handle(Key.Text('p'), rows); assertEquals(ContextOutcome.Failed, state.outcome); assertEquals(listOf("big"), names())
        state.handle(Key.Escape, rows); assertEquals(3, names().size)
    }
}
