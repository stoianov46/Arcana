package com.arcana.brain.core

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Every instruction Arcana writes for a model is in the catalog, can be changed in the settings, and nothing else changes when it is not. */
class PromptCatalogTest {
    @AfterEach fun reset() { PromptCatalog.overrides = emptyMap() }

    @Test fun everyPromptHasATitleAWhereAndATextAndTheIdsAreUnique() {
        assertEquals(PromptCatalog.entries.size, PromptCatalog.entries.map { it.id }.toSet().size)
        for (e in PromptCatalog.entries) {
            assertTrue(e.title.isNotBlank() && e.used.isNotBlank() && e.default.isNotBlank() && e.group.isNotBlank(), e.id)
            assertEquals(e.default, PromptCatalog.text(e.id), "built-in text when nothing is changed: ${e.id}")
        }
        assertTrue(PromptCatalog.entries.size >= 60, "the whole list: ${PromptCatalog.entries.size}")
    }

    @Test fun aChangedTextIsUsedAndABlankOneFallsBackToTheBuiltIn() {
        PromptCatalog.overrides = mapOf("empty-reply" to "Say something.", "bad-call" to "  ")
        assertEquals("Say something.", PromptCatalog.text("empty-reply"))
        assertEquals(PromptCatalog.entry("bad-call").default, PromptCatalog.text("bad-call"))
        assertTrue(PromptCatalog.changed("empty-reply") && !PromptCatalog.changed("bad-call"))
    }

    @Test fun constantsThatCodeReadsFollowTheOverride() {
        PromptCatalog.overrides = mapOf("revise" to "Revise it, please.", "loop-calls" to "Stop repeating.")
        assertEquals("Revise it, please.", Oracul.REVISE_PROMPT)
        assertEquals("Stop repeating.", LoopGuard.CALLS_NUDGE)
        assertEquals("Revise it, please.", Oracul.REVISE_PROMPT_DEFAULT.let { Oracul.REVISE_PROMPT })
    }

    @Test fun placeholdersAreFilledAndTheSystemPromptUsesTheCatalog() {
        assertEquals("Translate into German.", PromptCatalog.fill("Translate into {language}.", "language" to "German"))
        val config = AppConfig()
        val plain = Prompts.systemPrompt(config, true, " tools", false, "", "", "", "", false)
        PromptCatalog.overrides = mapOf("tools-on" to " MY TOOLS RULES.")
        val changed = Prompts.systemPrompt(config, true, " tools", false, "", "", "", "", false)
        assertTrue("MY TOOLS RULES." in changed && "MY TOOLS RULES." !in plain)
        val note = Prompts.noteTask(config, NoteTask.Translate, "T", "text", "German").last().content
        assertTrue("German" in note && "{language}" !in note, note)
    }

    @Test fun theNudgesAreRecognisedInAChatByTheirCurrentText() {
        val e = PromptCatalog.nudgeOf(PromptCatalog.text("empty-reply"))
        assertNotNull(e); assertEquals("empty-reply", e.id)
        assertNull(PromptCatalog.nudgeOf("an ordinary message of the user"))
        PromptCatalog.overrides = mapOf("continue" to "Go on and call the tool now, no more words about it.")
        assertEquals("continue", PromptCatalog.nudgeOf("Go on and call the tool now, no more words about it.")?.id)
        assertTrue(Oracul.isSystemPrompt(ChatMessage.user(LoopGuard.HALT_NUDGE)))
    }
}
