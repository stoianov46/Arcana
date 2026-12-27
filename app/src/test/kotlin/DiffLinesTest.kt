package com.arcana.brain.app

import com.arcana.brain.app.screens.DiffRow
import com.arcana.brain.app.screens.diffCounts
import com.arcana.brain.app.screens.diffLines
import com.arcana.brain.app.screens.diffRows
import com.arcana.brain.core.Diff
import com.jakewharton.mosaic.ui.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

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

    /** Ink paints a row's background only when the row has runs, so a changed row needs both. */
    @Test fun changedRowsCarryRunsAndABackground() {
        val lines = diffLines(listOf("- a", "+ b"), 40, 0, expand = false, plain = false)
        lines.forEach {
            assertNotEquals(Color.Unspecified, it.fill)
            assertEquals(it.text, it.runs!!.joinToString("") { run -> run.text })
        }
    }
}
