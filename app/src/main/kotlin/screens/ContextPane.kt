package com.arcana.brain.app.screens

import androidx.compose.runtime.Composable
import com.arcana.brain.app.AppContext
import com.arcana.brain.app.ChatSession
import com.arcana.brain.core.ContextInspector
import com.arcana.brain.core.ContextSnapshot
import com.arcana.brain.core.UsageStats
import com.idea.ink.ui.*
import com.jakewharton.mosaic.layout.height
import com.jakewharton.mosaic.modifier.Modifier
import com.jakewharton.mosaic.ui.Row

/**
 * One row of the context pane as runs: the part's title (a sub-part indented under `└ `), its estimated tokens, a bar of its share of the request when the pane is wide
 * enough (the bars add up to the whole request; the header gives its share of the window; [ContextInspector.shareBar]), and `✓` when Ollama could reuse it from the request before. Quiet like the trace:
 * top-level titles plain, numbers grey, the bar's filled cells blue (a sub-part's grey), its empty cells faint, the ✓ green.
 */
internal fun contextRuns(snap: ContextSnapshot, index: Int, width: Int, plain: Boolean): List<Run> {
    val p = snap.parts[index]
    val tokens = "~${UsageStats.compact(p.tokens.toLong())}".padStart(7)
    val mark = if (p.reused) (if (plain) " c" else " ✓") else "  "
    // the bar only when the title keeps at least 12 columns; a narrow column shows title, tokens and the mark
    val withBar = width - tokens.length - mark.length - 10 >= 12
    // the bar takes about a third of the row, 8 to 16 cells, so the shares are told apart
    val cells = ((width - tokens.length - mark.length) / 3).coerceIn(BAR_MIN, BAR_MAX)
    val (filled, track) = if (withBar) ContextInspector.shareBar(snap, p.tokens, cells, plain) else "" to ""
    val bar = if (withBar) " " + "x".repeat(cells) else ""
    val titleWidth = (width - tokens.length - bar.length - mark.length - 1).coerceAtLeast(4)
    val indent = if (p.depth > 0) (if (plain) "- " else "└ ") else ""
    val title = (indent + p.title).let { if (it.length > titleWidth) it.take(titleWidth - 1) + "…" else it.padEnd(titleWidth) }
    return listOf(
        Run(title + " ", if (p.depth > 0) Palette.Muted else Palette.Text),
        Run(tokens, Palette.Muted),
        // the bar is the part's share of the whole window, as the header line: filled cells in colour (a sub-part's quieter), the rest faint
        Run(if (withBar) " " else "", Palette.Dim),
        Run(filled, if (p.depth > 0) Palette.Muted else Palette.Blue),
        Run(track, Palette.Dim),
        Run(mark, Palette.Green),
    )
}

private const val BAR_MIN = 8
private const val BAR_MAX = 16

/** `~22.3k of 128k (17%) · ~21.9k reused`: the size of the last request, its share of the window and what Ollama could take from its cache, cut to [width]. */
internal fun contextSummary(snap: ContextSnapshot, width: Int, answer: Int = 0, lost: com.arcana.brain.core.ReplyStats? = null, before: com.arcana.brain.core.ReplyStats? = null): String {
    val compact = UsageStats::compact
    // [answer]: the tokens of the final reply, added once the turn is over so the header says what the `ctx` gauge says (the prompt plus the answer)
    val total = snap.total + answer
    val window = if (snap.window > 0) " of ${UsageStats.contextSize(snap.window.toLong())} (${"%.0f".format((total.toDouble() / snap.window).coerceIn(0.0, 1.0) * 100)}%)" else ""
    val cache = if (com.arcana.brain.core.ModelStatus.cacheLost(lost, before)) " · cache lost${com.arcana.brain.core.ModelStatus.reason(lost!!)}, read anew in ${lost.promptMillis / 1000} s" else if (snap.cachedTokens > 0) " · ~${compact(snap.cachedTokens.toLong())} reused" else " · read anew"
    val full = "~${compact(total.toLong())}${if (answer > 0) " incl. reply" else ""}$window$cache"
    return if (full.length > width) full.take((width - 1).coerceAtLeast(1)) + "…" else full
}

/**
 * The Context pane: what the chat model was sent with its latest request, part by part (the `/context` inspector, small and always in view). It follows every round of a
 * turn, since each round is a new request; the parts that do not fit are counted on the last row. [height] is the whole pane, frame included.
 */
@Composable
internal fun ContextPane(app: AppContext, chat: ChatSession, height: Int) {
    val snap = chat.lastContext?.calibrated(chat.tokenRatio)
    val rows = (height - 2).coerceAtLeast(1)
    val width = panelWidth()
    Panel(if (snap == null) "Context" else "Context · ${snap.model}", Modifier.height(height), accent = Palette.Muted) {
        if (snap == null) {
            val hint = wrapWords("What the model is sent with each request shows here, part by part: system prompt, memory, tool definitions, the conversation, this turn's tool rounds, with tokens and what Ollama reused. /context opens a part as it was sent.", width)
            for (i in 0 until rows) Label(hint.getOrNull(i) ?: " ", color = Palette.Dim)
            return@Panel
        }
        // the turn is over (the last message is a reply with no tool call): the context is the request plus that answer, as the gauge counts it
        val last = chat.messages.lastOrNull()
        val answer = if (last != null && last.role == "assistant" && last.toolCalls.isEmpty()) last.stats?.completionTokens ?: 0 else 0
        Label(contextSummary(snap, width, answer, chat.lastRoundStats(), chat.previousRoundStats()), color = Palette.Muted)
        val room = rows - 1
        val parts = snap.parts.size
        // all parts when they fit, else the first ones and a last row that counts the rest
        val shown = if (parts <= room) parts else (room - 1).coerceAtLeast(0)
        for (i in 0 until room) {
            when {
                i < shown -> Row { contextRuns(snap, i, width, app.config.plainGlyphs).forEach { Label(it.text, color = it.color) } }
                i == shown && shown < parts -> Label("… ${parts - shown} more · /context", color = Palette.Dim)
                else -> Label(" ")
            }
        }
    }
}
