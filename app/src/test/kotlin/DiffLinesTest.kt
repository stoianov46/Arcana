package com.arcana.brain.app

import com.arcana.brain.app.screens.DiffRow
import com.arcana.brain.app.screens.diffCounts
import com.arcana.brain.app.screens.diffRows
import com.arcana.brain.core.Diff
import kotlin.test.Test
import kotlin.test.assertEquals

/** The diff drawn under a file change. */
class DiffLinesTest {
    @Test fun removedLinesAreNumberedAsBeforeAndTheOthersAsAfter() {
        val diff = Diff.unified("a\nb\nc", "a\nB\nB2\nc", context = 1)
        assertEquals(listOf(DiffRow(1, ' ', "a"), DiffRow(2, '-', "b"), DiffRow(2, '+', "B"), DiffRow(3, '+', "B2"), DiffRow(4, ' ', "c")), diffRows(diff))
        assertEquals("+2 −1", diffCounts(diff))
    }

    @Test fun aNewFileHasNoNumbersAndACutDiffNoCounts() {
        assertEquals(listOf(DiffRow(null, '+', "x")), diffRows(listOf("+ x")))
        assertEquals("", diffCounts(listOf("+ x", "… 3 more lines of the diff")))
    }
}
