package com.arcana.brain.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class ContextStyleTest {
    @Test
    fun presetsAreRecognisedAndNeverTouchTheWindow() {
        val base = AppConfig(contextTokens = 65_536)
        assertEquals("safe", ContextStyle.of(base), "the defaults are Safe")
        for ((name, _) in ContextStyle.NAMES.dropLast(1)) {
            val c = ContextStyle.apply(base, name)
            assertEquals(name, ContextStyle.of(c))
            assertEquals(65_536, c.contextTokens)
            assertEquals(true, c.keepThinking)
            assertEquals(false, c.stubOldReads || c.stubOldWrites)
        }
    }

    @Test
    fun steppingThroughThePresetsBringsOwnValuesBack() {
        val mine = AppConfig(autoCompactPercent = 90, keepThinking = true)
        assertEquals("custom", ContextStyle.of(mine))
        var c = mine
        repeat(3) { c = ContextStyle.step(c, 1); assertNotEquals("custom", ContextStyle.of(c)) }
        val back = ContextStyle.step(c, 1)
        assertEquals(mine, back.copy(contextOwn = null))
        assertEquals("safe", ContextStyle.of(ContextStyle.apply(back, "safe")), "a saved copy does not hide a preset")
    }
}
