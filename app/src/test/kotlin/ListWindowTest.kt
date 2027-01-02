package com.arcana.brain.app.screens

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ListWindowTest {
    @Test
    fun aListThatFitsIsShownWhole() {
        for (sel in 0..14) assertEquals(0 to 15, listWindow(15, sel, 15))
        assertEquals(0 to 0, listWindow(0, 0, 20))
    }

    @Test
    fun aLongerListKeepsTheChosenRowInViewAndRoomForItsMoreLines() {
        for (space in 3..14) for (sel in 0..14) {
            val (first, rows) = listWindow(15, sel, space)
            assertTrue(sel in first until first + rows, "row $sel of 15 in $space rows")
            assertTrue(first >= 0 && first + rows <= 15 && rows + 2 <= space)
        }
    }
}
