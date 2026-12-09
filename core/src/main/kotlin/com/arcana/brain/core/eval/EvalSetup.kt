package com.arcana.brain.core.eval

import com.arcana.brain.core.AppConfig
import com.arcana.brain.core.Sampling

/** How the model was set up for a run (reasoning, sampling, context): they change what a model does, so a run keeps them and the screens show them. */
object EvalSetup {
    /** The reasoning choices of a run: blank = the same as in Chat; the others are what Chat's /effort takes. */
    val THINKING = listOf("", "default", "off", "on", "low", "medium", "high")

    /** The reasoning level in a run's setup text (`default`, `off`, `low`…); blank for a search-only run. */
    fun reasoning(setup: String): String = if (setup.startsWith("reasoning ")) setup.removePrefix("reasoning ").substringBefore(" ·").trim() else ""

    /**
     * The sampling in a run's setup text as short tags (`T1.0 P0.95 K20`), or null when the model's own defaults were used (or the setup says nothing).
     * Sampling changes the score as much as reasoning does, so a run with chosen values is its own variant in every comparison.
     */
    fun samplingTag(setup: String): String? {
        val text = setup.split(" · ").firstOrNull { it.startsWith("sampling ") }?.removePrefix("sampling ")?.trim() ?: return null
        if (text.isEmpty() || text == "model defaults") return null
        val words = text.split(' ').filter { it.isNotEmpty() }
        val tags = words.chunked(2).filter { it.size == 2 }.map { (k, v) -> (Sampling.params.firstOrNull { p -> p.key == k }?.short ?: k) + v }
        return tags.joinToString(" ").ifEmpty { null }
    }

    /** The pieces of a setup text: `reasoning high · sampling temperature 1.0 top_k 20 · context 8192 tokens · prompt 1a2b3c` as name to value. */
    fun parts(setup: String): Map<String, String> = setup.split(" · ").mapNotNull { p -> p.trim().takeIf { it.isNotEmpty() }?.let { it.substringBefore(' ') to it.substringAfter(' ', "") } }.toMap()

    /** The fingerprint of the system prompt a run used, or blank when the setup does not say. */
    fun promptOf(setup: String): String = parts(setup)["prompt"].orEmpty().trim()

    /**
     * [cfg] set up the way a saved run was ([setup], as [describe] wrote it): its reasoning, its sampling (the model's own, or exactly the values it sent) and its context. Anything the
     * setup does not say is left as [cfg] has it. This is what makes a rerun the same test again, not a test under today's Chat settings.
     */
    fun restore(cfg: AppConfig, setup: String): AppConfig {
        val p = parts(setup)
        var c = cfg
        p["reasoning"]?.trim()?.takeIf { it.isNotEmpty() }?.let { c = c.copy(thinking = it) }
        p["sampling"]?.trim()?.let { text ->
            if (text == "model defaults" || text.isEmpty()) c = c.copy(samplingMode = Sampling.MODEL)
            else {
                c = c.copy(samplingMode = Sampling.CUSTOM, topP = null, topK = null, minP = null, presencePenalty = null, repeatPenalty = null)
                text.split(' ').filter { it.isNotEmpty() }.chunked(2).filter { it.size == 2 }.forEach { (k, v) -> v.toDoubleOrNull()?.let { x -> if (Sampling.params.any { it.key == k }) c = Sampling.set(c, k, x) } }
            }
        }
        p["context"]?.trim()?.let { text -> c = c.copy(contextTokens = text.removeSuffix(" tokens").trim().toIntOrNull() ?: 0) }
        return c
    }

    /** What a run sent for the reasoning, short: the long notes of a run restored or relabelled later are folded into one word. */
    fun thinkShown(think: String): String = when {
        "Relabelled on" in think -> "nothing (the model decides), relabelled: it was named `${think.substringAfter("labelled `").substringBefore("`")}`, which the model does not take"
        think.contains(Regex(" \\(restored[^)]*\\)$")) -> think.replace(Regex(" \\(restored[^)]*\\)$"), "") + " · restored"
        else -> think
    }

    fun describe(cfg: AppConfig): String = listOf(
        "reasoning ${cfg.thinking.ifBlank { "default" }}",
        "sampling " + if (cfg.samplingMode == Sampling.MODEL) "model defaults" else Sampling.options(cfg).entries.joinToString(" ") { "${it.key} ${it.value}" },
        "context " + if (cfg.contextTokens > 0) "${cfg.contextTokens} tokens" else "model default",
        "prompt " + promptPrint(cfg.systemPrompt),
    ).joinToString(" · ")

    /** A short fingerprint of the chat's system prompt, which an eval run starts its prompt with: two runs with different ones were not asked the same way. */
    fun promptPrint(prompt: String): String = java.security.MessageDigest.getInstance("SHA-256").digest(prompt.toByteArray()).take(3).joinToString("") { "%02x".format(it) }
}

/**
 * The sampling a single eval run can be made with, besides the Chat's own: the model's defaults, the values the Qwen cards recommend for each mode, or greedy.
 * Sampling changes the score, so it is chosen per run and kept in the run's setup.
 */
object EvalSampling {
    const val CHAT = "chat"
    val CHOICES = listOf(CHAT, "model", "think", "plain", "greedy")

    fun label(choice: String): String = when (choice) {
        "model" -> "the model's own"
        "think" -> "recommended, thinking (T1.0 · P0.95 · K20)"
        "plain" -> "recommended, no thinking (T0.7 · P0.8 · K20 · presence 1.5)"
        "greedy" -> "greedy (T0, no randomness)"
        else -> "as in the Chat"
    }

    fun note(choice: String): String = when (choice) {
        "model" -> "nothing is sent: the values the model's own Modelfile carries (ollama show), or Ollama's general ones when it has none"
        "think" -> "temperature 1.0, top_p 0.95, top_k 20, min_p 0, presence 0: what the Qwen cards recommend with thinking on"
        "plain" -> "temperature 0.7, top_p 0.8, top_k 20, min_p 0, presence 1.5: what the Qwen cards recommend with thinking off"
        "greedy" -> "temperature 0: the same answer every time, so runs repeat exactly; a model can loop"
        else -> "whatever the Chat uses now (Settings → Ollama → Sampling)"
    }

    /** [cfg] with the sampling of [choice]; the Chat's own is left alone. */
    fun apply(cfg: AppConfig, choice: String): AppConfig = when (choice) {
        "model" -> cfg.copy(samplingMode = Sampling.MODEL)
        "think" -> cfg.copy(samplingMode = Sampling.CUSTOM, temperature = 1.0, topP = 0.95, topK = 20, minP = 0.0, presencePenalty = 0.0, repeatPenalty = null)
        "plain" -> cfg.copy(samplingMode = Sampling.CUSTOM, temperature = 0.7, topP = 0.8, topK = 20, minP = 0.0, presencePenalty = 1.5, repeatPenalty = null)
        "greedy" -> cfg.copy(samplingMode = Sampling.CUSTOM, temperature = 0.0, topP = null, topK = null, minP = null, presencePenalty = null, repeatPenalty = null)
        else -> cfg
    }
}
