package com.arcana.brain.core

import com.arcana.brain.core.eval.EvalModelChoice
import com.arcana.brain.core.eval.EvalProfile
import com.arcana.brain.core.eval.EvalSetup
import com.arcana.brain.core.eval.EvalStats
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 21 December 2026: an eval run is set up by the run (reasoning, sampling, context per model) and the eval's own system prompt, never by the Chat's settings. */
class EvalProfileTest {
    private val ownPrompt = "You are Arcana, as the owner wrote it."
    private val savedSetup = "reasoning default · sampling model defaults · context 131072 tokens · prompt ${EvalSetup.promptPrint(ownPrompt)}"

    @Test fun theChatsContextSamplingReasoningAndPromptDoNotReachARun() {
        val chat = AppConfig(systemPrompt = "the chat's prompt, changed", evalSystemPrompt = ownPrompt, contextTokens = 65536, samplingMode = Sampling.CUSTOM, temperature = 0.2, thinking = "high")
        val cfg = EvalProfile.config(chat, "gemma4:31b", null, EvalProfile.choice(chat, "gemma4:31b"))
        assertEquals(savedSetup, EvalSetup.describe(cfg), "the defaults write exactly the setup of every run saved before: those runs still match")
        assertEquals(ownPrompt, cfg.systemPrompt)
    }

    @Test fun eachModelKeepsItsOwnChoice_andAnUnknownChoiceIsTheDefault() {
        val c = AppConfig(evalSystemPrompt = ownPrompt, evalModelChoices = mapOf("a" to EvalModelChoice("greedy", 65536), "b" to EvalModelChoice("nonsense", 0)))
        assertEquals(EvalModelChoice("greedy", 65536), EvalProfile.choice(c, "a"))
        assertEquals(EvalModelChoice(), EvalProfile.choice(c, "b"))
        assertEquals(EvalModelChoice(), EvalProfile.choice(c, "never chosen"))
        assertTrue("context 65536 tokens" in EvalSetup.describe(EvalProfile.config(c, "a", "off", EvalProfile.choice(c, "a"))))
    }

    @Test fun anotherContextIsItsOwnRow_theDefaultKeepsThePlainName() {
        assertNull(EvalSetup.contextTag(savedSetup))
        assertEquals("", EvalStats.variantLevel(savedSetup), "a saved run at the defaults keeps its name")
        val at64 = savedSetup.replace("131072", "65536")
        assertEquals("64k", EvalSetup.contextTag(at64))
        assertEquals("default · 64k", EvalStats.variantLevel(at64))
        assertEquals("off · 64k", EvalStats.variantLevel(at64.replace("reasoning default", "reasoning off")))
    }

    @Test fun anOldSettingsFileGetsTheEvalPromptFromItsChatPrompt_andKeepsIt() {
        val dir = Files.createTempDirectory("evalprofile")
        val file = dir.resolve("config.json")
        Files.writeString(file, """{"systemPrompt": "$ownPrompt"}""")
        val store = ConfigStore(file)
        val loaded = store.load()
        assertEquals(ownPrompt, loaded.evalSystemPrompt)
        assertTrue("evalSystemPrompt" in Files.readString(file), "written at once, so a later change of the chat's prompt cannot reach it")
        store.save(loaded.copy(systemPrompt = "changed later"))
        assertEquals(ownPrompt, ConfigStore(file).load().evalSystemPrompt)
    }
}
