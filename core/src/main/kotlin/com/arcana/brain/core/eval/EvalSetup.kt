package com.arcana.brain.core.eval

import com.arcana.brain.core.AppConfig
import com.arcana.brain.core.Sampling

/** How the model was set up for a run (reasoning, sampling, context): they change what a model does, so a run keeps them and the screens show them. */
object EvalSetup {
    /** The reasoning choices of a run: blank = the same as in Chat; the others are what Chat's /effort takes. */
    val THINKING = listOf("", "default", "off", "on", "low", "medium", "high")

    /** The reasoning level a run kept in its setup text (`default`, `off`, `low`…), or blank when the run did not keep it. */
    fun reasoning(setup: String): String = if (setup.startsWith("reasoning ")) setup.removePrefix("reasoning ").substringBefore(" ·").trim() else ""

    fun describe(cfg: AppConfig): String = listOf(
        "reasoning ${cfg.thinking.ifBlank { "default" }}",
        "sampling " + if (cfg.samplingMode == Sampling.MODEL) "model defaults" else Sampling.options(cfg).entries.joinToString(" ") { "${it.key} ${it.value}" },
        "context " + if (cfg.contextTokens > 0) "${cfg.contextTokens} tokens" else "model default",
        "prompt " + promptPrint(cfg.systemPrompt),
    ).joinToString(" · ")

    /** A short fingerprint of the chat's system prompt, which an eval run starts its prompt with: two runs with different ones were not asked the same way. */
    fun promptPrint(prompt: String): String = java.security.MessageDigest.getInstance("SHA-256").digest(prompt.toByteArray()).take(3).joinToString("") { "%02x".format(it) }
}
