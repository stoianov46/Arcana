package com.arcana.brain.core

import java.nio.file.Files

/**
 * One line of the research backlog.
 *
 * @property line the line's index in the note (0-based), valid until the note changes
 * @property question the question, without the prefix a capture typed and without the date
 * @property date `YYYY-MM-DD` the question was captured
 * @property done the box is ticked
 * @property link the `[[report]]` it was answered by, as written, or null
 * @property id the line's stable marker (`^k3x9qz` at its end, an Obsidian block id): a report started from the line carries it as `backlog_id`, so the two stay linked when the question text is edited; null for a line written by hand
 */
data class BacklogItem(val line: Int, val question: String, val date: String, val done: Boolean, val link: String?, val id: String? = null)

/**
 * The research backlog note of an older vault (`Research/Research Backlog.md`, a checklist `- [ ] question (YYYY-MM-DD) ^q-…`), read once by the move of
 * proposal 0022 ([DataMove], through [WorkMigration]) to bring its lines into the work log. Arcana no longer writes or reads it otherwise: research items
 * live in the log like every other kind. Only lines of the form `- [ ] question (YYYY-MM-DD)` and `- [x] question (YYYY-MM-DD) -> [[report]]` are read
 * (`→` counts as the arrow; after it any text is allowed, and its first `[[link]]`, if any, is the report).
 */
object ResearchBacklog {
    const val PATH = "Research/Research Backlog.md"
    // group 4 is whatever follows the arrow: a `[[report]]`, or a free note such as `done 2026-11-24: shipped as /context` (a line ticked outside Arcana)
    private val LINE = Regex("""^- \[([ xX])] (.*?) \((\d{4}-\d{2}-\d{2})\)(?: (?:->|→) (.+?))?(?: \^([A-Za-z0-9-]+))?\s*$""")
    private val LINK = Regex("""\[\[[^\]]+]]""")

    /** The report a line links to: the first `[[link]]` after its arrow, or null when there is none (no arrow, or a free note only). */
    private fun linkIn(tail: String?): String? = tail?.let { LINK.find(it)?.value }

    /** A question as it is compared: lower case, spaces collapsed, a trailing `?` or `.` dropped. */
    fun normalize(question: String): String = question.trim().lowercase().replace(Regex("\\s+"), " ").trimEnd('?', '.', ' ')

    /** All lines of the note, done and open, in the note's order; empty when it does not exist. */
    fun items(vault: Vault): List<BacklogItem> {
        val file = vault.root.resolve(PATH)
        if (!Files.isRegularFile(file)) return emptyList()
        return Files.readAllLines(file).mapIndexedNotNull { i, l ->
            LINE.find(l)?.let { m -> BacklogItem(i, m.groupValues[2], m.groupValues[3], m.groupValues[1] != " ", linkIn(m.groups[4]?.value), m.groups[5]?.value) }
        }
    }
}
