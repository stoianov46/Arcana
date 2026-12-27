package com.arcana.brain.app

import com.arcana.brain.app.screens.middleCut
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A command's last line keeps its end: that is where the file name is. */
class MiddleCutTest {
    @Test fun aLongPathKeepsItsEndAndHomeIsShortened() {
        val cut = middleCut("written 132051 bytes to /Users/me/Desktop/vault-graph/vault-graph.html", 40, "/Users/me")
        assertEquals(40, cut.length)
        assertTrue(cut.startsWith("written") && cut.endsWith("/vault-graph.html"), cut)
        assertEquals("saved ~/a.txt", middleCut("saved /Users/me/a.txt", 40, "/Users/me"))
    }
}
