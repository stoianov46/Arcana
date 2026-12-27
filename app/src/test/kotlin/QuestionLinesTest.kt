package com.arcana.brain.app

import com.arcana.brain.app.screens.questionLines
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A long question to the user must not push its options off the screen. */
class QuestionLinesTest {
    private val long = (1..40).joinToString("\n") { "line $it" }

    @Test fun aLongQuestionIsCutToItsRowsAndTheOptionsStay() {
        val q = ChatSession.Question(long, listOf("Yes", "No"), false)
        val rows = questionLines(q, 80, 10)
        assertEquals(12, rows.size)
        assertTrue(rows.none { '\n' in it })
        assertTrue("of 40" in rows[9])
        assertTrue(rows[10].endsWith("Yes") && rows[11].endsWith("No"))
    }

    @Test fun scrollingShowsTheEnd() {
        val q = ChatSession.Question(long, listOf("Yes"), false)
        q.scroll = 100
        assertEquals("line 40", questionLines(q, 80, 10)[8])
    }

    @Test fun aShortQuestionIsShownWhole() {
        val q = ChatSession.Question("One?\n\nTwo", listOf("Yes"), false)
        assertEquals(listOf("One?", "", "Two"), questionLines(q, 80, 10).dropLast(1))
    }
}
