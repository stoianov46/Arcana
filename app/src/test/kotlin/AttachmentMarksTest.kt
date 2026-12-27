package com.arcana.brain.app

import com.arcana.brain.app.screens.MarkKind
import com.arcana.brain.app.screens.attachmentNumbers
import com.arcana.brain.app.screens.markPlaceholders
import kotlin.test.Test
import kotlin.test.assertEquals

class AttachmentMarksTest {
    @Test
    fun aPlaceholderIsDrawnAsTheMarkOfItsKind() {
        assertEquals("see [▣\u00A0Image\u00A04] and [❐\u00A0File\u00A01]", markPlaceholders("see [Image 4] and [File 1]", plain = false))
        assertEquals("see [Image\u00A04]", markPlaceholders("see [Image 4]", plain = true))
    }

    @Test
    fun theFilesUnderAMessageGetTheNumbersOfTheTextOnlyWhenEachHasOne() {
        assertEquals(listOf(2, 5), attachmentNumbers("[Image 5] then [Image 2]", MarkKind.Picture, 2))
        assertEquals(emptyList(), attachmentNumbers("[Image 5]", MarkKind.Picture, 2))
    }
}
