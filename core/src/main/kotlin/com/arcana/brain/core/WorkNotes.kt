package com.arcana.brain.core

import java.nio.file.Files

/**
 * The generated todo and question notes of an older vault (proposal 0002), read once by the move of proposal 0022 ([DataMove]): a box ticked there by hand is
 * applied to the log before the notes go to the trash. Arcana no longer writes them: the work log is the only truth, shown on the Brain screen.
 */
object WorkNotes {
    /** Where an older vault has the note of each kind. */
    val paths: Map<WorkKind, String> = mapOf(
        WorkKind.Todo to "Tasks/Todos.md",
        WorkKind.Question to "Questions/Questions.md",
    )

    /** One checklist line of a generated note: its kind, text, date, box (`x`, `-`, ` `…) and marker (null for a line written by hand). */
    data class Line(val path: String, val kind: WorkKind, val text: String, val date: String?, val box: String, val id: String?)

    private val LINE = Regex("""^- \[(.)] (.*?)(?: \((\d{4}-\d{2}-\d{2})\))?(?: \^(w-[A-Za-z0-9-]+))?\s*$""")

    /** Every checklist line of the generated notes, so the move can check that each one is in the log before the notes go. */
    fun lines(vault: Vault): List<Line> = paths.flatMap { (kind, path) ->
        val file = vault.root.resolve(path)
        if (!Files.isRegularFile(file)) emptyList()
        else Files.readAllLines(file).mapNotNull { l -> LINE.find(l)?.let { m -> Line(path, kind, m.groupValues[2].trim(), m.groups[3]?.value, m.groupValues[1], m.groups[4]?.value) } }.filter { it.text.isNotEmpty() }
    }

    private val BOX = Regex("""^- \[(.)] .* \^(w-[A-Za-z0-9-]+)\s*$""")

    /**
     * The boxes ticked by hand in the generated notes, applied to the log: `[x]` closes an item as answered, `[-]` as given up, `[ ]` or `[~]` reopens a closed one.
     * A box counts only when the note was changed after the item's last event, so a note not yet written again after a change in the Brain never undoes that change.
     * Returns how many items it changed.
     */
    fun readBack(vault: Vault, store: WorkStore): Int {
        val events = store.log().events()
        val lastAt = events.groupBy { it.item }.mapValues { (_, es) -> es.maxOf { it.at } }
        val items = WorkItems.fold(events)
        val service = WorkService(store)
        val done by lazy { Reports.scan(vault).filter { it.status.equals("done", ignoreCase = true) }.map { it.title }.toSet() }
        var changed = 0
        for (path in paths.values) {
            val file = vault.root.resolve(path)
            if (!Files.isRegularFile(file)) continue
            val modified = Files.getLastModifiedTime(file).toMillis()
            for (line in Files.readAllLines(file)) {
                val m = BOX.find(line) ?: continue
                val item = items.firstOrNull { it.isKnownAs(m.groupValues[2]) } ?: continue
                // the events of an item may be filed under an alias it is known by
                val last = (listOf(item.id) + item.aliases).mapNotNull { lastAt[it] }.maxOrNull() ?: item.capturedAt
                if (modified <= last) continue
                // only a box that differs from the one the note was written with is a hand edit
                val state = item.state(done)
                val did = when (m.groupValues[1]) {
                    "x", "X" -> if (state != WorkState.Answered) service.close(item.id, WorkClosing.Answered) else null
                    "-" -> if (state != WorkState.Abandoned) service.close(item.id, WorkClosing.Abandoned) else null
                    " ", "~" -> if (item.closing != null) service.reopen(item.id) else null
                    else -> null
                }
                if (did != null) changed++
            }
        }
        return changed
    }
}
