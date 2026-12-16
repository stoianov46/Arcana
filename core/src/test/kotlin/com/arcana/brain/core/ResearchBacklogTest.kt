package com.arcana.brain.core

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The research backlog note of an older vault, as the move of proposal 0022 reads it, and the tie of reports to items by id that replaces it. */
class ResearchBacklogTest {
    private fun vault(): Pair<Path, Vault> = Files.createTempDirectory("backlog").let { it to Vault(it) }

    private fun note(root: Path, path: String, text: String) {
        val file = root.resolve(path)
        Files.createDirectories(file.parent)
        Files.writeString(file, text)
    }

    private fun report(status: String, item: String?) =
        "---\ntype: report\ntopic: dev-research\nkind: research\ndate: 2026-11-04\nstatus: $status\n" + (item?.let { "work_item: $it\n" } ?: "") + "---\n\n# R\n"

    @Test
    fun aDoneLineWithAUnicodeArrowIsStillRead() {
        val (root, vault) = vault()
        // a note editor turns "->" into "→"; the line must not drop out of the list
        note(root, ResearchBacklog.PATH, "# Research Backlog\n\n- [x] done one (2026-11-03) → [[Report A 2026-11-03]]\n- [ ] open one (2026-11-04)\n")
        assertEquals(listOf(true, false), ResearchBacklog.items(vault).map { it.done })
        assertEquals("[[Report A 2026-11-03]]", ResearchBacklog.items(vault).first().link)
    }

    @Test
    fun aLineTickedOutsideArcanaWithAFreeNoteIsStillRead() {
        val (root, vault) = vault()
        note(root, ResearchBacklog.PATH, "# Research Backlog\n\n" +
            "- [x] add splash screen (2026-11-05) → done 2026-11-24: start screen (Settings → Appearance → Start screen) ^q-0511-0005\n" +
            "- [x] qwen embeddings (2026-11-08) -> done: measured, see [[Embedding Benchmark]] ^q-0811-1815\n" +
            "- [ ] still open (2026-11-09) → waiting on the vendor\n")
        val items = ResearchBacklog.items(vault)
        assertEquals(listOf("add splash screen", "qwen embeddings", "still open"), items.map { it.question })
        assertEquals(listOf(true, true, false), items.map { it.done })
        assertEquals(listOf(null, "[[Embedding Benchmark]]", null), items.map { it.link })
        assertEquals(listOf("q-0511-0005", "q-0811-1815", null), items.map { it.id })
    }

    @Test
    fun aLineTickedOutsideArcanaClosesItsWorkItem() {
        val (root, vault) = vault()
        note(root, ResearchBacklog.PATH, "- [ ] add splash screen (2026-11-05) ^q-0511-0005\n")
        val store = WorkStore(vault)
        WorkMigration.sync(vault, store, now = 1_000)
        assertEquals(WorkState.Open, store.items(WorkKind.Research).single().state())
        note(root, ResearchBacklog.PATH, "- [x] add splash screen (2026-11-05) → done 2026-11-24: start screen ^q-0511-0005\n")
        WorkMigration.sync(vault, store, now = 2_000)
        assertEquals(WorkState.Answered, store.items(WorkKind.Research).single().state())
        assertEquals(0, WorkMigration.sync(vault, store, now = 3_000), "a second read writes nothing")
    }

    @Test
    fun aReportIsTiedToItsItemByIdAndARenameKeepsTheTie() {
        val (root, vault) = vault()
        val store = WorkStore(vault)
        val item = WorkService(store).capture(WorkKind.Research, "compare KMP and Flutter")!!
        note(root, "Research/Dev/Reports/R 2026-11-04.md", report("done", item.id))
        note(root, "Research/Dev/Reports/Unrelated.md", report("done", null))
        assertEquals(1, WorkLinks.reconcile(vault, store))
        assertEquals(WorkState.Answered, store.items().single().state(WorkCheck.doneNotes(vault)))
        assertEquals(0, WorkLinks.reconcile(vault, store), "a second read writes nothing")
        // renamed in Obsidian: found again by its id, under its new title
        Files.move(root.resolve("Research/Dev/Reports/R 2026-11-04.md"), root.resolve("Research/Dev/Reports/KMP vs Flutter.md"))
        assertEquals(1, WorkLinks.reconcile(vault, store))
        assertEquals(WorkState.Answered, store.items().single().state(WorkCheck.doneNotes(vault)))
        assertTrue(store.items().single().artifacts.any { it.note == "KMP vs Flutter" })
    }

    @Test
    fun anOlderReportsBacklogIdStillTiesIt() {
        val (root, vault) = vault()
        note(root, ResearchBacklog.PATH, "- [ ] add splash screen (2026-11-05) ^q-0511-0005\n")
        val store = WorkStore(vault)
        WorkMigration.sync(vault, store)
        note(root, "Research/R.md", "---\ntype: report\nstatus: done\nbacklog_id: q-0511-0005\n---\n\n# R\n")
        assertEquals(1, WorkLinks.reconcile(vault, store))
        assertEquals(WorkState.Answered, store.items().single().state(WorkCheck.doneNotes(vault)))
    }

    @Test
    fun stampingWritesTheIdOnceAndOnlyIntoANoteWithProperties() {
        val (root, vault) = vault()
        note(root, "A.md", "---\ntype: answer\n---\n\nText\n")
        note(root, "B.md", "No properties\n")
        assertTrue(WorkLinks.stamp(vault, "A.md", "w-1"))
        assertTrue("work_item: w-1" in Files.readString(root.resolve("A.md")))
        assertTrue(!WorkLinks.stamp(vault, "A.md", "w-2"), "an id is never replaced")
        assertTrue(!WorkLinks.stamp(vault, "B.md", "w-1"))
        assertTrue(!WorkLinks.stamp(vault, "missing.md", "w-1"), "a missing note is not an error")
    }
}
