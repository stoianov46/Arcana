package com.arcana.brain.core

import kotlinx.serialization.Serializable

/**
 * The presets of Settings → Context → *Context style*. A preset sets when the chat is summarized, how much stays, and how long the model stays loaded, and turns every
 * way of leaving text out of a request off. None of them sets the window size or turns on anything that evals have not judged.
 */
object ContextStyle {
    const val CUSTOM = "custom"
    val NAMES = listOf("safe" to "Safe", "balanced" to "Balanced", "long" to "Long chats", CUSTOM to "Custom")

    private fun AppConfig.with(compactAt: Int, keep: Int, alive: String) = copy(
        autoCompactPercent = compactAt, compactKeepPercent = keep, keepAlive = alive,
        keepThinking = false, chatHistory = 0, oldToolOutput = "whole", stubOldReads = false, stubOldWrites = false,
    )

    fun apply(config: AppConfig, style: String): AppConfig = when (style) {
        "safe" -> config.with(80, 30, "")
        "balanced" -> config.with(80, 30, "30m")
        "long" -> config.with(80, 20, "1h")
        else -> config
    }

    /** The preset [config] is exactly, else [CUSTOM]. */
    fun of(config: AppConfig): String = NAMES.map { it.first }.firstOrNull { it != CUSTOM && apply(config, it) == config } ?: CUSTOM

    private fun AppConfig.values() = ContextValues(autoCompactPercent, compactKeepPercent, keepAlive, keepThinking, chatHistory, oldToolOutput, stubOldReads, stubOldWrites)

    private fun AppConfig.with(v: ContextValues) = copy(
        autoCompactPercent = v.compactAt, compactKeepPercent = v.keep, keepAlive = v.keepAlive, keepThinking = v.keepThinking,
        chatHistory = v.chatHistory, oldToolOutput = v.oldToolOutput, stubOldReads = v.stubOldReads, stubOldWrites = v.stubOldWrites,
    )

    /**
     * The next preset from [config] in direction [dir]. Values of your own are saved in [AppConfig.contextOwn] when a preset replaces them: stepping to *Custom* brings them
     * back, also after a restart.
     */
    fun step(config: AppConfig, dir: Int): AppConfig {
        val now = of(config)
        val from = if (now == CUSTOM) config.copy(contextOwn = config.values()) else config
        val order = NAMES.map { it.first }.filter { it != CUSTOM || from.contextOwn != null }
        val next = order[(order.indexOf(now) + dir).mod(order.size)]
        return if (next == CUSTOM) from.with(from.contextOwn!!) else apply(from, next)
    }
}

/** What *Context style* replaces, as the user had it (see [ContextStyle.step]). */
@Serializable
data class ContextValues(
    val compactAt: Int, val keep: Int, val keepAlive: String, val keepThinking: Boolean,
    val chatHistory: Int, val oldToolOutput: String, val stubOldReads: Boolean, val stubOldWrites: Boolean,
)
