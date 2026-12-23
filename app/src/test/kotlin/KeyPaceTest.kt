package com.arcana.brain.app

import com.arcana.brain.app.screens.KeyPace
import kotlin.test.Test
import kotlin.test.assertEquals

class KeyPaceTest {
    @Test
    fun keysOnEachOthersHeelsArePasted() {
        val times = ArrayDeque(listOf(0L, 200_000_000, 202_000_000, 204_000_000, 500_000_000))
        val pace = KeyPace { times.removeFirst() }
        assertEquals(listOf(false, false, true, true, false), List(5) { pace.next() })
    }
}
