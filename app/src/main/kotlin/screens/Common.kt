package com.arcana.brain.app.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.arcana.brain.app.AppContext
import com.arcana.brain.app.GenState
import com.arcana.brain.app.Generation
import com.arcana.brain.app.design.*
import com.idea.ink.ui.*
import com.idea.ink.theme.*
import com.arcana.brain.app.navigation.Hints
import com.arcana.brain.app.navigation.Screen
import com.arcana.brain.core.Vault

/** Rows a screen has below its header (title, subtitle, gap) and above the footer actions. */
@Composable
fun bodyRows(extra: Int = 0): Int = (LocalContentHeight.current - 3 - extra).coerceAtLeast(3)

/**
 * Rows left for scrolling output once everything else on the screen is counted, so the output fills the whole height.
 *
 * @param fixed rows taken by what is always there (header, panel frame, fields, gaps)
 * @param notice the one-line notice, which takes a row only while there is one
 * @param actions the action bar under the panel, which takes as many rows as its buttons need at this width
 */
@Composable
fun outputRows(fixed: Int, notice: Notice? = null, actions: List<ActionItem>? = null): Int =
    (LocalContentHeight.current - fixed - (if (notice != null) 1 else 0) - (actions?.let { actionBarRows(it) } ?: 0)).coerceAtLeast(3)

/** Inner width of a [Panel]: its frame and padding take two columns on each side. */
@Composable
fun panelWidth(): Int = (LocalContentWidth.current - 4).coerceAtLeast(10)

/** Width for output lines inside a panel: the select-mode gutter (1), a gap and the scrollbar (2) are taken off. */
@Composable
fun outputWidth(): Int = (panelWidth() - 3).coerceAtLeast(10)

@Composable
fun WithVault(app: AppContext, title: String, content: @Composable (Vault) -> Unit) {
    val result = remember(app.config.vaultPath) { app.openVault() }
    val vault = result.getOrNull()
    if (vault != null) {
        content(vault)
        return
    }
    Hints("${Screen.Settings.shortcut}  settings", "?  keys")
    Stack {
        ScreenHeader(title)
        VGap()
        Panel("Vault needed", accent = Palette.Warn) {
            Warning(result.exceptionOrNull()?.message ?: "The vault could not be opened.")
            VGap()
            Cta("Press ${Screen.Settings.shortcut} to open Settings and pick your vault folder.")
        }
    }
}

/** The entries of a reply for select mode: its Markdown blocks, as written. */
@Composable
fun rememberEntries(text: String): List<String> = remember(text) { parseMarkdown(text).map { it.raw } }

/** The streamed reply of a [Generation] as light Markdown, with a spinner while the model works. */
@Composable
fun GenerationView(app: AppContext, gen: Generation, output: OutputState, rows: Int, text: String = gen.text) {
    val width = outputWidth()
    val config = app.config
    val rendered = remember(text, width, config.renderMarkdown, config.plainGlyphs, Palette.themeId) {
        renderMarkdown(parseMarkdown(text), width, rich = config.renderMarkdown, plainGlyphs = config.plainGlyphs)
    }
    // A finished reply ends with its closing line: Done, time, tokens, speed.
    val stats = gen.stats
    val lines = if (gen.state == GenState.Done && stats != null && rendered.isNotEmpty()) rendered + listOf(replyFooter(stats, config.plainGlyphs)) else rendered
    output.copyPlain = config.copyAs == "plain"
    val statusRows = if (gen.state == GenState.Done || gen.state == GenState.Idle) 0 else 1
    if (lines.isNotEmpty()) ScrollView(lines, (rows - statusRows).coerceAtLeast(1), output)
    ReplyStatus(app, gen)
}

/** The reason for a wait as the reply line says it: short enough for one row. That the model is loaded is in the bottom bar, so only the size of what it reads is left. */
internal fun shortWhy(why: String): String = why.split("; ").map { part ->
    part.removePrefix("loaded, ").replace(Regex("^reading about (.+) tokens of conversation$"), "~$1 tokens")
}.filter { it != "reading the prompt" }.joinToString("; ")

/** The line under a reply: a spinner while generating, or why it stopped. */
@Composable
fun ReplyStatus(app: AppContext, gen: Generation, compactingSince: Long? = null, compactingAuto: Boolean = false, compactingPart: String = "", consulting: String? = null, consultingSince: Long = 0L, consultingStage: String? = null) {
    // why nothing has come yet: asked of Ollama and the machine every few seconds while we wait for a model (loading, reading the prompt, memory tight)
    val target = consulting ?: app.chat.workerModel
    val busy = app.chat.runningTool
    val waiting = consulting != null || (busy == null && gen.state == GenState.Running && gen.text.isEmpty() && !(gen.thinking && app.config.showThinking))
    var why by remember { mutableStateOf("") }
    LaunchedEffect(waiting, target, gen.startedAt, consultingSince) {
        why = ""
        app.modelWhy = ""
        if (!waiting) return@LaunchedEffect
        try {
            kotlinx.coroutines.delay(4_000)
            while (true) {
                val loaded = runCatching { app.client.loadedModels() }.getOrNull()
                val swap = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.arcana.brain.core.SystemMemory.swapPercent() }
                if (loaded != null) app.loaded = loaded
                why = com.arcana.brain.core.ModelStatus.describe(target, loaded, if (consulting == null) app.chat.promptEstimate else 0, swap, if (consulting == null) app.chat.lastRoundStats() else null, app.chat.previousRoundStats(), laterRound = consulting == null && (gen.laterRound || gen.streamed > 0))
                app.modelWhy = why
                kotlinx.coroutines.delay(4_000)
            }
        } finally {
            app.modelWhy = ""
        }
    }
    if (compactingSince != null) {
        // the chat is being summarized: say what is going on and what to do, so nobody wonders whether to type
        Spinner {
            val seconds = (System.currentTimeMillis() - compactingSince) / 1000
            "Compacting the chat: ${app.config.model} is summarizing the older messages${if (compactingPart.isEmpty()) "" else " (part $compactingPart)"}… ${seconds}s · " + if (compactingAuto) "your message is sent right after" else "wait, then send your message"
        }
        return
    }
    when (gen.state) {
        GenState.Running -> Spinner {
            // while the Oracul (or the judge) works inside the turn the line is about that model, not the worker that waits for it
            // a later round of a tool loop starts silent: the model reads the new part of the prompt, and Ollama sends a tool call only when it is fully written, so which of the two is going on is not known
            val silent = consulting == null && gen.streamed > 0 && gen.roundPieces == 0
            val seconds = (System.currentTimeMillis() - if (consulting != null) consultingSince else if (silent) gen.roundStartedAt else gen.startedAt) / 1000
            if (app.chat.question != null) return@Spinner "Waiting for your answer · Esc to skip"
            if (busy != null && consulting == null) return@Spinner "${if (app.config.plainGlyphs) "[tool]" else if (busy.name.startsWith(com.arcana.brain.core.mcp.McpTools.PREFIX)) "⧉" else "⚙"} Running ${busy.name}… ${(System.currentTimeMillis() - busy.since) / 1000}s · Esc to cancel"
            val what = when {
                silent -> "${app.chat.workerModel} is working…"
                consulting != null -> {
                    val judging = consulting == com.arcana.brain.core.Oracul.judge(app.config) && consulting != com.arcana.brain.core.Oracul.model(app.config)
                    if (judging) "⚖ $consulting is judging the answers…" else "${com.arcana.brain.core.Oracul.GLYPH} $consulting is ${consultingStage ?: "answering"}…"
                }
                gen.thinking && app.config.showThinking -> "${app.config.model} is thinking…"
                gen.text.isEmpty() -> "Waiting for ${app.chat.workerModel}…"
                else -> "Generating…"
            }
            val speed = com.arcana.brain.app.liveSpeed(gen.roundPieces, gen.roundFirstAt, System.currentTimeMillis())?.let { " · %.0f tok/s".format(it) }.orEmpty()
            val tokens = if (gen.streamed > 0 && consulting == null && !silent) " · ${if (app.config.plainGlyphs) "" else "↓ "}${gen.streamed} tokens$speed" else ""
            "$what ${seconds}s$tokens${shortWhy(why).let { if (it.isEmpty()) "" else " · $it" }} · Esc to cancel"
        }
        GenState.Failed -> Label((if (app.config.plainGlyphs) "Error: " else "✕ ") + gen.error + atClock(gen.endedAt), color = Palette.Red, wrap = true)
        GenState.Cancelled -> Label("Cancelled" + atClock(gen.endedAt) + ".", color = Palette.Warn)
        // the worker is done but another model is still working on its answer (reviewer, controller, judge, goal check): say so, it can take a minute on a local machine
        else -> if (consulting != null) Spinner {
            val judging = consulting == com.arcana.brain.core.Oracul.judge(app.config) && consulting != com.arcana.brain.core.Oracul.model(app.config)
            val seconds = (System.currentTimeMillis() - consultingSince) / 1000
            "${if (judging && consultingStage == null) "⚖" else com.arcana.brain.core.Oracul.GLYPH} $consulting is ${consultingStage ?: if (judging) "judging" else "answering"}… ${seconds}s${if (why.isEmpty()) "" else " · $why"} · Esc to cancel"
        }
    }
}

/** "5m ago", "3d ago": when a note was last touched. */
fun relativeTime(millis: Long, now: Long = System.currentTimeMillis()): String {
    val seconds = ((now - millis) / 1000).coerceAtLeast(0)
    return when {
        seconds < 60 -> "just now"
        seconds < 3600 -> "${seconds / 60}m ago"
        seconds < 86_400 -> "${seconds / 3600}h ago"
        seconds < 86_400 * 60 -> "${seconds / 86_400}d ago"
        else -> "${seconds / (86_400 * 30)}mo ago"
    }
}

fun saveFailure(e: Throwable) = Notice(e.message ?: e.toString(), isError = true)

/** ` · at 14:32:07` (local clock) for something that happened at [millis]; empty when unknown. */
internal fun atClock(millis: Long): String =
    if (millis <= 0) "" else " · at " + java.time.LocalTime.ofInstant(java.time.Instant.ofEpochMilli(millis), java.time.ZoneId.systemDefault()).withNano(0).toString().let { if (it.length == 5) "$it:00" else it }
