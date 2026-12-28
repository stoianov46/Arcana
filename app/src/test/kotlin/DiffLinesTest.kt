package com.arcana.brain.app

import com.arcana.brain.app.screens.DiffRow
import com.arcana.brain.app.screens.diffCounts
import com.arcana.brain.app.screens.diffLines
import com.arcana.brain.app.screens.diffRows
import com.arcana.brain.app.screens.foldRows
import com.arcana.brain.core.Diff
import com.jakewharton.mosaic.ui.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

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

    /** A change sits behind the result's left line: its band starts after it and stops short of the right edge. */
    @Test fun changedRowsCarryRunsAndABackground() {
        val lines = diffLines(listOf("- a", "+ b"), 40, 0, expand = false, plain = false)
        lines.forEach {
            val runs = it.runs!!
            assertEquals("  │ ", runs.first().text)
            assertEquals(Color.Unspecified, runs.first().background)
            runs.drop(1).forEach { run -> assertNotEquals(Color.Unspecified, run.background) }
            assertEquals(Color.Unspecified, it.fill)
            assertEquals(38, it.text.length)
            assertEquals(it.text, runs.joinToString("") { run -> run.text })
        }
    }

    /** A large first change must not hide the later ones. */
    @Test fun aFoldedChangeShowsEveryPlace() {
        val old = (1..80).joinToString("\n") { "line $it" }
        val new = old.lines().toMutableList().apply { for (i in 0 until 30) this[i] = "first $i"; this[50] = "second"; this[70] = "third" }.joinToString("\n")
        val folded = foldRows(diffRows(Diff.unified(old, new)))
        val added = folded.filter { it.kind == '+' }.map { it.text }
        assertTrue("first 0" in added && "second" in added && "third" in added, added.toString())
        assertTrue(folded.size < 30, folded.size.toString())
        assertTrue(folded.any { it.text.startsWith("⋯ ") && it.text.endsWith("more removed") })
    }
}
