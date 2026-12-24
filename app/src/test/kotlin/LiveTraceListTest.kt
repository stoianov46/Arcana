package com.arcana.brain.app

import com.arcana.brain.app.screens.TracesState
import com.arcana.brain.app.screens.withLive
import com.arcana.brain.core.TraceStatus
import com.arcana.brain.core.TurnTrace
import com.idea.ink.input.Key
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** `/traces` lists the running turn on top, and a turn that starts while the list is open does not move what was chosen. */
class LiveTraceListTest {
    private fun turn(n: Int, status: String = TraceStatus.OK) = TurnTrace("a", n, start = n.toLong(), status = status)

    @Test
    fun theRunningTurnIsOnTopAndListedOnce() {
        val finished = listOf(turn(2), turn(1))
        assertEquals(listOf(3, 2, 1), withLive(finished, turn(3, TraceStatus.RUNNING)).map { it.turn })
        assertEquals(listOf(2, 1), withLive(finished, turn(2, TraceStatus.RUNNING)).map { it.turn })
        assertEquals(finished, withLive(finished, null))
    }

    @Test
    fun theChosenTurnStaysWhenANewOneStarts() {
        val state = TracesState()
        var list = listOf(turn(2), turn(1))
        assertTrue(state.handle(Key.Down, list) { _, _ -> })
        list = withLive(list, turn(3, TraceStatus.RUNNING))
        assertEquals(1, state.picked(list)?.turn)
        state.handle(Key.Enter, list) { _, _ -> }
        assertTrue(state.reading)
        assertEquals(1, state.picked(withLive(list, turn(4, TraceStatus.RUNNING)))?.turn)
    }

    @Test
    fun keysTheListHasNoUseForAreLeftToTheShell() {
        val state = TracesState()
        assertFalse(state.handle(Key.Text('?'), listOf(turn(1))) { _, _ -> })
        assertFalse(state.handle(Key.Text('2'), listOf(turn(1))) { _, _ -> })
    }
}
