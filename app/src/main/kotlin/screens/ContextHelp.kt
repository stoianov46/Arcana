package com.arcana.brain.app.screens

import androidx.compose.runtime.Composable
import com.arcana.brain.app.*
import com.arcana.brain.app.design.*
import com.idea.ink.theme.*
import com.idea.ink.ui.*
import com.jakewharton.mosaic.layout.fillMaxWidth
import com.jakewharton.mosaic.modifier.Modifier
import com.jakewharton.mosaic.ui.Column
import com.jakewharton.mosaic.ui.Row
import com.jakewharton.mosaic.ui.TextStyle

/** The help of one row of Settings → Context: what it does, what you gain, what it costs, and what to choose. Each part is a few short lines. */
internal data class ContextHelp(val what: String, val pros: String, val cons: String, val advice: String) {
    /** The same as one text, for the places that draw plain help. */
    fun text(): String = "$what\n✓ $pros\n✕ $cons\n★ $advice"
}

/** By row label (see the Context sections in Settings.kt). */
internal val contextHelp: Map<String, ContextHelp> = mapOf(
    "Context style" to ContextHelp(
        "Sets summarizing, model loading and what is sent in one step. Safe: summary at 80 %, keeps 30 %, Ollama's loading time. Balanced: the model stays 30 min. Long chats: keeps 20 %, stays 1 hour.",
        "One choice instead of many rows. No preset shortens or drops text, and your own values are saved: step to Custom to get them back.",
        "Replaces your values in these rows while it is on. It never changes the window size.",
        "Balanced for daily work, Long chats for agent tasks that run for hours.",
    ),
    "Context window" to ContextHelp(
        "How much of the chat the model can hold at once, in tokens (about 4 characters each).",
        "Bigger: more files and history fit, and summaries come later.",
        "Bigger takes more memory and each summary takes longer. Changing it reloads the model, so the next reply reads the whole chat again.",
        "The largest size that fits in memory without the model moving to the CPU. Under 32k is too small for tools.",
    ),
    "Keep model loaded" to ContextHelp(
        "How long Ollama keeps the model in memory after your last message.",
        "Longer: you come back and the answer starts at once, the chat is not read again.",
        "Longer: the memory stays taken. After unloading, the next message loads the model and reads the whole chat, minutes in a long one.",
        "30 min or 1 hour if you take breaks in long chats. Shorter if other programs need the memory.",
    ),
    "Auto-compact" to ContextHelp(
        "When the window is this full, the model writes a summary of the older part and goes on from it. You still see the whole chat.",
        "A long chat never overflows. The files used and the todo list are listed under each summary.",
        "A summary loses detail and takes minutes in a long chat. Lower: it comes sooner. Higher: less room is left for the answer. Off: a full window silently loses its oldest text.",
        "80 %. Use 90 % only with a large window.",
    ),
    "Keep after compacting" to ContextHelp(
        "After a summary, the latest turns that fit in this share of the window stay word for word. 0 = the last 2 turns.",
        "More: the model still sees the exact code and results it was working with.",
        "More: the window fills again sooner and more text is read again after the summary.",
        "20-30 %.",
    ),
    "Show advanced context settings" to ContextHelp(
        "Shows the rows that leave text out of what the model is sent.",
        "Off: a short list, and nothing is cut by mistake.",
        "Hidden rows cannot be changed. A row you changed stays visible.",
        "Off.",
    ),
    "Keep earlier thoughts" to ContextHelp(
        "Thoughts are the model's reasoning before a reply. On: the earlier ones are sent again with your next message. It does not change how much the model thinks now.",
        "The chat stays the same as before, so Ollama does not read it again. Saves seconds in chatting and minutes after a long agent task.",
        "Old thoughts take room in the window: little in agent work, more if the model thinks long. Effect on answer quality is not measured.",
        "On (default). Off only if long thoughts make summaries come too often.",
    ),
    "Chat history" to ContextHelp(
        "0 = the whole chat is sent and summarized when the window fills. A number sends only that many latest messages.",
        "A number: short requests in a small window.",
        "Older messages are dropped with no summary, so the model forgets them, and Ollama reads the chat again at every message.",
        "Everything (0).",
    ),
    "Old tool output" to ContextHelp(
        "Results of tools from earlier questions: file contents, command output. Shorten cuts each to 1,200 characters.",
        "Shorten: less of the window is used.",
        "The model may answer from half a file or read it again, and the chat is read again at each new question.",
        "Whole.",
    ),
    "Shorten old file writes" to ContextHelp(
        "Files the model wrote earlier (all but the newest 2) are sent as a one-line note. The file itself is on disk.",
        "Frees room in coding tasks: often a fifth of the chat or less.",
        "The model no longer sees its earlier code. Each replacement changes the middle of the chat, so much of it is read again: usually slower overall.",
        "Off. Try it only with a small window (64k-128k) that fills very often.",
    ),
    "Shorten old file reads" to ContextHelp(
        "A big file read or search is sent as a one-line note when the file changed since, the call was repeated, or it is older than the newest 4.",
        "Frees room, and drops copies that are out of date.",
        "The model may have to read again, and the chat is read again after each replacement: usually slower overall.",
        "Off. Try it only with a small window.",
    ),
)

/** The help of the chosen row as a card: each part has its own mark and colour, so the gain and the cost are seen at a glance. */
@Composable
internal fun ContextHelpCard(label: String, help: ContextHelp, live: String, plain: Boolean) {
    Panel(label, accent = Palette.Cta) {
        Column(Modifier.fillMaxWidth()) {
            Label(help.what, color = Palette.Text, wrap = true)
            HelpPart(if (plain) "+ Pros  " else "✓ Pros  ", help.pros, Palette.Green)
            HelpPart(if (plain) "- Cons  " else "✕ Cons  ", help.cons, Palette.Orange)
            HelpPart(if (plain) "* Best  " else "★ Best  ", help.advice, Palette.Cta)
            if (live.isNotBlank()) Label(live.trim('\n'), color = Palette.Muted, wrap = true)
        }
    }
}

@Composable
private fun HelpPart(head: String, text: String, color: com.jakewharton.mosaic.ui.Color) {
    Row {
        Label(head, color = color, textStyle = TextStyle.Bold)
        Label(text, color = Palette.Text, wrap = true)
    }
}
