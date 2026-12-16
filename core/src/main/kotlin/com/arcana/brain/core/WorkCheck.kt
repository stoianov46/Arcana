package com.arcana.brain.core

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * One work item to look at: Arcana cannot tell by itself whether it is really finished ([certain] is kept for a check whose fix is safe; none gives one since the log is the only truth) (an item in
 * progress with no finished answer, an item waiting a long time: it may have been done outside Arcana). [fix] is written as an instruction for a model.
 */
data class WorkIssue(val item: WorkItem, val state: WorkState, val problem: String, val fix: String, val certain: Boolean)

/**
 * The work log checked against the vault, and the hand changes a model makes to it with the user's consent (the `list_work` and `update_work` tools, used
 * by the obsidian-doctor skill). The log is the only truth for every kind (proposal 0022); the vault only holds the notes that answer items, tied to them by
 * id ([WorkLinks]).
 */
object WorkCheck {
    /** An open item older than this is listed for review: it may have been done, or dropped, outside Arcana. */
    const val WAITING_DAYS = 14L

    /** The titles of the finished reports: what makes an item with a linked report answered. */
    fun doneNotes(vault: Vault): Set<String> = Reports.scan(vault).filter { it.status.equals("done", ignoreCase = true) }.map { it.title }.toSet()

    /** What to look at, oldest first (a certain one before the unclear ones). Reads only: it changes nothing. */
    fun issues(vault: Vault, store: WorkStore, today: LocalDate = LocalDate.now()): List<WorkIssue> {
        val done = doneNotes(vault)
        val out = ArrayList<WorkIssue>()
        for (item in store.items()) {
            if (item.kind == WorkKind.Thought) continue
            val state = item.state(done)
            when (state) {
                WorkState.InProgress -> out += WorkIssue(item, state,
                    "in progress (${item.runs.size} run${if (item.runs.size == 1) "" else "s"}${if (item.artifacts.isEmpty()) "" else ", notes: " + item.artifacts.joinToString { "[[${it.note}]]" }}) with no finished answer",
                    "read the linked notes: a report that answers it but is not marked done → set_properties status: done; finished outside Arcana → ask the user, then update_work close; given up → close reason abandoned",
                    certain = false)
                WorkState.Open -> {
                    val days = ChronoUnit.DAYS.between(BrainStats.dayOf(item.capturedAt), today)
                    if (days >= WAITING_DAYS) out += WorkIssue(item, state, "open for $days days",
                        "search the vault (and the project) for signs it was done; done → ask the user, then update_work close; no longer wanted → close reason abandoned; still wanted → leave it",
                        certain = false)
                }
                else -> Unit
            }
        }
        return out.sortedWith(compareBy({ !it.certain }, { it.item.capturedAt }))
    }

    /** One line per item for a model: id, kind, state, date, text and linked notes. */
    fun describe(item: WorkItem, state: WorkState): String =
        "${item.id} · ${item.kind.id} · ${state.name.lowercase()} · ${item.date} · \"${item.text}\"" + (if (item.artifacts.isEmpty()) "" else " · notes: " + item.artifacts.joinToString { "[[${it.note}]] (${it.role.id})" })

    /** The items of [kind] (all when null) in [state] (all when null), in the order of capture. */
    fun list(vault: Vault, store: WorkStore, kind: WorkKind?, state: WorkState?): List<Pair<WorkItem, WorkState>> {
        val done = doneNotes(vault)
        return store.items(kind).filter { it.kind != WorkKind.Thought }.map { it to it.state(done) }.filter { state == null || it.second == state }
    }

    /**
     * Closes item [id] as [reason], linking [note] (a note title) as its report or answer when given. Returns the item afterwards; throws with a message for the model
     * when there is no such item.
     */
    fun close(vault: Vault, store: WorkStore, id: String, reason: WorkClosing, note: String?, today: LocalDate = LocalDate.now()): WorkItem {
        val service = WorkService(store)
        val item = service.item(id) ?: throw IllegalArgumentException("No work item \"$id\". list_work shows the ids.")
        val title = note?.trim()?.removePrefix("[[")?.removeSuffix("]]")?.substringBefore('|')?.trim()?.takeIf { it.isNotEmpty() }
        val role = if (item.kind == WorkKind.Research) WorkRole.Report else if (item.kind == WorkKind.Question) WorkRole.Answer else WorkRole.Source
        title?.let { service.linkNote(item.id, it, role) }
        service.close(item.id, reason)
        return service.item(item.id)!!
    }

    /** Reopens item [id]. An item answered only by a finished report stays answered (say so to the user). */
    fun reopen(vault: Vault, store: WorkStore, id: String): WorkItem {
        val service = WorkService(store)
        val item = service.item(id) ?: throw IllegalArgumentException("No work item \"$id\". list_work shows the ids.")
        service.reopen(item.id)
        return service.item(item.id)!!
    }
}
