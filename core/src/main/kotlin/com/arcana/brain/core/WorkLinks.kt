package com.arcana.brain.core

import java.nio.file.Files

/**
 * The tie between a work item and the notes that answer it, by **id**, never by text or path (proposal 0022): a note made for an item carries
 * `work_item: <id>` in its properties, so it is found again after it is renamed or moved in Obsidian, and however the model worded it.
 * An older report carries `backlog_id:` (the research backlog's marker), which is read the same way.
 *
 * The log stays the only truth: this only *appends* links ([WorkEvent.ArtifactLinked]) for notes the log does not know yet under their current title,
 * so an item whose report was renamed is answered again by its new title.
 */
object WorkLinks {
    const val PROPERTY = "work_item"

    /** How much of a note is read to find its properties: they sit at the top. */
    private const val HEAD_CHARS = 6000

    /** A note that names a work item: its title, the id it names, its `type` and `status`. */
    data class Tagged(val path: String, val title: String, val item: String, val type: String, val status: String)

    /** Every note of [vault] whose properties name a work item (`work_item`, or `backlog_id` of an older report). */
    fun tagged(vault: Vault): List<Tagged> = vault.notes().mapNotNull { note ->
        runCatching {
            val head = Files.newBufferedReader(vault.root.resolve(note.path)).use { r -> CharArray(HEAD_CHARS).let { b -> val n = r.read(b); if (n <= 0) "" else String(b, 0, n) } }
            if (!head.startsWith("---\n")) return@runCatching null
            val block = Vault.splitFrontmatter(head).first
            if (block.isEmpty()) return@runCatching null
            val props = Vault.parseProperties(Vault.propertyText(block))
            fun value(key: String): String = props[key]?.firstOrNull()?.substringAfter(':', "")?.trim()?.trim('"', '\'')?.trim().orEmpty()
            val id = value(PROPERTY).ifEmpty { value("backlog_id") }
            if (id.isEmpty()) null else Tagged(note.path, note.path.substringAfterLast('/').removeSuffix(".md"), id, value("type"), value("status"))
        }.getOrNull()
    }

    /** The part a note plays for an item of [kind]: the report of a research item, the answer of a question, a draft of anything else. */
    fun roleFor(kind: WorkKind): WorkRole = when (kind) { WorkKind.Research -> WorkRole.Report; WorkKind.Question -> WorkRole.Answer; else -> WorkRole.Draft }

    /**
     * Links every tagged note to its item under the note's current title (a renamed note is linked again under its new name). Returns how many links it wrote;
     * 0 when the log already knew them all. Best effort for the caller: notes that cannot be read are skipped.
     */
    fun reconcile(vault: Vault, store: WorkStore): Int {
        val items = store.items()
        if (items.isEmpty()) return 0
        val service = WorkService(store)
        var written = 0
        for (note in tagged(vault)) {
            val item = items.firstOrNull { it.isKnownAs(note.item) } ?: continue
            val role = if (note.type == "report") WorkRole.Report else roleFor(item.kind)
            if (WorkArtifact(note.title, role) in item.artifacts) continue
            service.linkNote(item.id, note.title, role)
            written++
        }
        return written
    }

    /**
     * Writes `work_item: <id>` into the note at [path] (vault-relative) when it has properties and names no item yet: what ties a note a chat made for an item to
     * that item for good. Returns true when it wrote it. Best effort: never throws.
     */
    fun stamp(vault: Vault, path: String, id: String): Boolean = runCatching {
        if (id.isBlank()) return@runCatching false
        val (block, _) = Vault.splitFrontmatter(vault.read(path))
        if (block.isEmpty()) return@runCatching false
        val props = Vault.parseProperties(Vault.propertyText(block))
        if (!props[PROPERTY].isNullOrEmpty()) return@runCatching false
        vault.setProperties(path, "$PROPERTY: $id").isNotEmpty()
    }.getOrDefault(false)
}
