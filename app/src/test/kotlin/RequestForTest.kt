package com.arcana.brain.app

import kotlin.test.Test
import kotlin.test.assertEquals

class RequestForTest {
    @Test
    fun aMessageWithoutWordsAsksForWhatIsAttached() {
        assertEquals("Describe the attached image.", requestFor(1, 0, emptyList()))
        assertEquals("Explain the attached files.", requestFor(0, 2, emptyList()))
        assertEquals("Run the attached skill.", requestFor(0, 0, listOf("Skills/x/x.skill.md")))
        assertEquals("Summarize the attached note.", requestFor(0, 0, listOf("Dev/Note.md")))
    }
}
