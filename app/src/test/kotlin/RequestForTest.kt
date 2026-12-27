package com.arcana.brain.app

import kotlin.test.Test
import kotlin.test.assertEquals

class RequestForTest {
    @Test
    fun aMessageWithoutWordsOnlySaysWhatIsAttached() {
        assertEquals("Attached image.", requestFor(1, 0, emptyList()))
        assertEquals("Attached files.", requestFor(0, 2, emptyList()))
        assertEquals("Run the attached skill.", requestFor(0, 0, listOf("Skills/x/x.skill.md")))
        assertEquals("Attached note.", requestFor(0, 0, listOf("Dev/Note.md")))
    }
}
