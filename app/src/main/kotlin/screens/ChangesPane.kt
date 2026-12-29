package com.arcana.brain.app.screens

import androidx.compose.runtime.Composable
import com.arcana.brain.app.AppContext
import com.arcana.brain.app.ChatSession
import com.arcana.brain.core.ChangeJournal
import com.arcana.brain.core.Jobs
import com.idea.ink.ui.*
import com.jakewharton.mosaic.layout.height
import com.jakewharton.mosaic.modifier.Modifier

/** One row of a change: its mark, what it is and the tool that made it (newest first in the pane). */
internal fun changeLine(c: ChangeJournal.Change, project: String): String {
    val mark = when (c.kind) { ChangeJournal.Kind.Created -> "+"; ChangeJournal.Kind.Deleted -> "−"; ChangeJournal.Kind.Command -> "$"; else -> "~" }
    val where = if (c.kind == ChangeJournal.Kind.Command) c.command.replace(Regex("\\s+"), " ").take(60) + (if (c.touched.isNotEmpty()) "  (${c.touched.size} file${if (c.touched.size == 1) "" else "s"})" else "")
        else c.path.toString().let { p -> if (project.isNotBlank() && p.startsWith(project.trimEnd('/') + "/")) p.removePrefix(project.trimEnd('/') + "/") else p.replace(System.getProperty("user.home"), "~") }
    return "$mark $where  · ${c.tool}"
}

/** One row of a job: its id, state and the command with its last output line. */
internal fun jobLine(j: Jobs.Job): String =
    "#${j.id} " + (if (j.running) "▶ ${j.seconds()}s" else "■ exit ${j.exitCode}") + "  " + (if (j.tag.isEmpty()) "" else "[${j.tag}] ") + "${j.command.replace(Regex("\\s+"), " ").take(40)}" + (if (j.lastLine.isNotBlank()) "  › ${j.lastLine}" else "")

/**
 * The Changes pane: what the model changed in this chat (the journal `/undo` reverts from) and the background jobs it started. Redraws when either changes ([ChatSession.changesTick]).
 */
@Composable
internal fun ChangesPane(app: AppContext, chat: ChatSession, height: Int) {
    @Suppress("UNUSED_VARIABLE") val tick = chat.changesTick
    val rows = (height - 2).coerceAtLeast(1)
    val changes = chat.changeJournal.changes().asReversed()
    val jobs = chat.jobs.all().asReversed()
    val width = panelWidth()
    Panel("Changes · ${changes.size}" + if (jobs.isNotEmpty()) " · jobs ${chat.jobs.runningCount}/${jobs.size}" else "", Modifier.height(height), accent = Palette.Muted) {
        if (changes.isEmpty() && jobs.isEmpty()) {
            val hint = wrapWords("The files the model changes show here, newest first (/undo takes the last one back), and so do the background commands it starts.", width)
            for (i in 0 until rows) Label(hint.getOrNull(i) ?: " ", color = Palette.Dim)
            return@Panel
        }
        val lines = ArrayList<Pair<String, com.jakewharton.mosaic.ui.Color>>()
        jobs.forEach { lines += jobLine(it).take(width) to (if (it.running) Palette.Cta else Palette.Dim) }
        changes.forEach { lines += changeLine(it, app.config.projectFolder).take(width) to Palette.Text }
        val shown = if (lines.size <= rows) lines.size else rows - 1
        for (i in 0 until rows) when {
            i < shown -> Label(lines[i].first, color = lines[i].second)
            i == shown && shown < lines.size -> Label("… ${lines.size - shown} more · /undo", color = Palette.Dim)
            else -> Label(" ")
        }
    }
}
