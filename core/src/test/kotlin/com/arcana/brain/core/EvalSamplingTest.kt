package com.arcana.brain.core

import com.arcana.brain.core.eval.EvalSampling
import com.arcana.brain.core.eval.EvalSetup
import com.arcana.brain.core.eval.EvalStats
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Sampling is chosen per eval run and is part of what makes a run its own row in a comparison. */
class EvalSamplingTest {
    private fun setupOf(choice: String, thinking: String = "off") = EvalSetup.describe(EvalSampling.apply(AppConfig(thinking = thinking, contextTokens = 131072), choice))

    /** 21 December 2026: evals never take the Chat's sampling; `chat`, kept only in old plans and journals, is read as the model's own. */
    @Test fun theChatsSamplingIsNeverUsed_anOldChatChoiceIsTheModelsOwn() {
        val chat = AppConfig(samplingMode = Sampling.CUSTOM, temperature = 0.3, topK = 10)
        assertEquals(Sampling.MODEL, EvalSampling.apply(chat, EvalSampling.CHAT).samplingMode)
        assertEquals(EvalSampling.DEFAULT, EvalSampling.known(EvalSampling.CHAT))
        assertEquals(false, EvalSampling.CHAT in EvalSampling.CHOICES)
    }

    @Test fun theRecommendedSetsAreWhatTheCardsSay() {
        val think = Sampling.options(EvalSampling.apply(AppConfig(), "think")).mapValues { it.value.toString() }
        assertEquals(mapOf("temperature" to "1.0", "top_p" to "0.95", "top_k" to "20", "min_p" to "0.0", "presence_penalty" to "0.0"), think)
        val plain = Sampling.options(EvalSampling.apply(AppConfig(), "plain")).mapValues { it.value.toString() }
        assertEquals(mapOf("temperature" to "0.7", "top_p" to "0.8", "top_k" to "20", "min_p" to "0.0", "presence_penalty" to "1.5"), plain)
        assertEquals(mapOf("temperature" to "0.0"), Sampling.options(EvalSampling.apply(AppConfig(), "greedy")).mapValues { it.value.toString() })
        assertEquals(emptyMap(), Sampling.options(EvalSampling.apply(AppConfig(samplingMode = Sampling.CUSTOM), "model")), "the model's own: nothing is sent")
    }

    @Test fun theSamplingOfASetupBecomesShortTags() {
        assertNull(EvalSetup.samplingTag(setupOf("model")), "the model's defaults are the plain name")
        assertEquals("T1.0 P0.95 K20 min0.0 pres0.0", EvalSetup.samplingTag(setupOf("think")))
        assertEquals("T0.0", EvalSetup.samplingTag(setupOf("greedy")))
        assertNull(EvalSetup.samplingTag("reasoning off"), "a setup that says nothing about sampling")
    }

    @Test fun chosenSamplingMakesAVariantOfItsOwn() {
        assertEquals("off", EvalStats.variantLevel(setupOf("model")))
        assertEquals("", EvalStats.variantLevel(setupOf("model", "default")), "unchanged: the model's default reasoning and sampling is the plain name")
        assertEquals("off · T0.7 P0.8 K20 min0.0 pres1.5", EvalStats.variantLevel(setupOf("plain")))
        assertEquals("default · T0.0", EvalStats.variantLevel(setupOf("greedy", "default")))
    }
}
