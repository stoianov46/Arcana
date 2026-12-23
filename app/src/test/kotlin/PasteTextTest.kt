package com.arcana.brain.app

import com.arcana.brain.app.design.insertPasted
import com.idea.ink.ui.TextFieldState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PasteTextTest {
    @Test
    fun aLongTextGoesInWholeWithItsLines() {
        val field = TextFieldState(multiline = true)
        val long = "first line with a@b.com and @reviewer\r\n\tsecond " + "word ".repeat(100)
        assertTrue(insertPasted(field, long))
        assertEquals("first line with a@b.com and @reviewer\n    second " + "word ".repeat(100), field.text)
    }
}
