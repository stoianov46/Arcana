package com.arcana.brain.app

import com.arcana.brain.app.screens.treeLabel
import kotlin.test.Test
import kotlin.test.assertEquals

/** A run of a sequence is told apart by its suite, so the suite leads the row and the model is what gets cut. */
class RunTreeLabelTest {
    @Test fun theSuiteComesFirstAndTheModelFollows() {
        assertEquals("conversation  qwen4:35b-a3b-iq3_xxs · default (model decides)", treeLabel("qwen4:35b-a3b-iq3_xxs · default (model decides) › conversation", 12))
        assertEquals("basic         m · off", treeLabel("m · off › basic", 12), "short suites are padded so the models line up")
    }
    @Test fun aLabelWithoutASuiteIsShownAsItIs() {
        assertEquals("qwen3:8b · off", treeLabel("qwen3:8b · off", 12))
    }
    @Test fun searchOnlyAlsoLeadsWithItsSuite() {
        assertEquals("retrieval     search only", treeLabel("search only › retrieval", 12))
    }
}

class StatusBarRowTest {
    private fun seg(text: String, priority: Int) = com.idea.ink.ui.statusSegment("", text, com.idea.ink.ui.Palette.Muted, priority)

    @kotlin.test.Test
    fun theStatusBarIsOneLineAndDropsTheLeastImportantFirst() {
        val all = listOf(seg("model-name", 9), seg("cpu 19%", 1), seg("tokens 12k", 2), seg("ram meter", 5), seg("warning ctx", 8), seg("gpu 52%", 1))
        val wide = com.arcana.brain.app.navigation.oneRow(all, 200, 3)
        kotlin.test.assertEquals(6, wide.size, "everything stays while it fits")
        val narrow = com.arcana.brain.app.navigation.oneRow(all, 36, 3)
        kotlin.test.assertTrue(narrow.sumOf { it.width } + 3 * (narrow.size - 1) <= 36)
        kotlin.test.assertEquals(listOf("model-name", "warning ctx"), narrow.map { it.parts.joinToString("") { p -> p.text } }.filter { "model" in it || "warning" in it })
        kotlin.test.assertTrue(narrow.none { "cpu" in it.parts[0].text || "gpu" in it.parts[0].text })
        kotlin.test.assertEquals(1, com.arcana.brain.app.navigation.oneRow(all, 3, 3).size, "never empty")
    }

    @kotlin.test.Test
    fun wordsBecomeIconsBeforeAnyFactIsDropped() {
        val cpu = seg("cpu 19%", 1); val gpu = seg("gpu 52%", 1); val traits = seg("vision · thinking · tools  MoE 128", 4)
        val all = listOf(seg("model-name", 9), traits, cpu, gpu)
        val shorts = mapOf(cpu to seg("⚙19%", 1), gpu to seg("▣52%", 1), traits to seg("◉ ✦ ƒ ⬡128", 4))
        fun text(r: List<com.idea.ink.ui.StatusSegment>) = r.map { it.parts.joinToString("") { p -> p.text } }
        kotlin.test.assertEquals(4, com.arcana.brain.app.navigation.oneRow(all, 200, 3, shorts).size)
        val narrow = com.arcana.brain.app.navigation.oneRow(all, 40, 3, shorts)
        kotlin.test.assertEquals(4, narrow.size, "nothing is dropped while icons fit: " + text(narrow))
        kotlin.test.assertTrue(narrow.sumOf { it.width } + 9 <= 40)
        kotlin.test.assertTrue(text(narrow).any { it.startsWith("⚙") })
    }
}
