package com.arcana.brain.app

import com.arcana.brain.app.screens.wrapText
import kotlin.test.Test
import kotlin.test.assertEquals

/** A row handed to the terminal never holds a line break. */
class WrapTextTest {
    @Test fun lineBreaksStartNewRowsAndBlankLinesStay() {
        assertEquals(listOf("only header", "", "and groups"), wrapText("only header\n\nand groups", 40))
        assertEquals(listOf("a b", "c", "d"), wrapText("a b c\r\nd", 3))
    }
}
