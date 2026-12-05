package com.arcana.brain.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ThinkLevelsTest {
    // what Ollama lists for three real shapes: only on/off (gemma4), levels with off (qwen3.8), a template-only model (qwen4: off, low, on)
    private val onOff = listOf("false", "true")
    private val qwen38 = listOf("false", "low", "medium", "xhigh")
    private val qwen4 = listOf("false", "low", "true")

    @Test fun aLevelTheModelDoesNotListIsNotAccepted() {
        assertFalse(ThinkLevels.accepts("high", onOff), "gemma4 has on/off only: `high` would be dropped")
        assertTrue(ThinkLevels.accepts("on", onOff) && ThinkLevels.accepts("off", onOff) && ThinkLevels.accepts("default", onOff))
        assertFalse(ThinkLevels.accepts("high", qwen38), "qwen3.8 lists low, medium, xhigh")
        assertTrue(ThinkLevels.accepts("xhigh", qwen38) && ThinkLevels.accepts("medium", qwen38))
        assertFalse(ThinkLevels.accepts("medium", qwen4), "qwen4's template refuses medium (HTTP 500)")
        assertFalse(ThinkLevels.accepts("off", emptyList()), "a model with no thinking switch takes only default")
    }

    @Test fun whatIsSentIsNamedAndARefusalIsNull() {
        assertEquals("think=low", ThinkLevels.sent("low", qwen4))
        assertEquals("think=false", ThinkLevels.sent("off", qwen4))
        assertEquals("think=true", ThinkLevels.sent("on", qwen4))
        assertEquals("nothing (the model decides)", ThinkLevels.sent("default", qwen4))
        assertNull(ThinkLevels.sent("medium", qwen4))
    }

    @Test fun theOfferedLevelsAreTheUnionOfWhatTheTickedModelsList() {
        assertEquals(listOf("default", "off", "on"), ThinkLevels.union(listOf(null)), "nothing known: the plain choices")
        assertEquals(listOf("default", "off", "on"), ThinkLevels.union(listOf(onOff)))
        assertEquals(listOf("default", "off", "low", "medium", "xhigh"), ThinkLevels.union(listOf(qwen38)))
        assertEquals(listOf("default", "off", "on", "low", "medium", "xhigh"), ThinkLevels.union(listOf(qwen38, qwen4, null)))
    }
}
