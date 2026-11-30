package com.arcana.brain.core

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The work log checked against the vault ([WorkCheck]), the doctor's tools on it (list_work, update_work, vault_health kind work), and boxes ticked by hand in the generated notes. */
class WorkCheckTest {
    private val today = LocalDate.of(2026, 11, 30)

    private fun vault(backlog: String? = null): Pair<Path, Vault> {
        val root = Files.createTempDirectory("arcana-workcheck")
        backlog?.let { Files.createDirectories(root.resolve("Research")); Files.writeString(root.resolve(ResearchBacklog.PATH), it) }
        return root to Vault(root)
    }

    private fun backlog(root: Path) = Files.readString(root.resolve(ResearchBacklog.PATH))

    @Test
    fun aLineGoneFromTheNoteIsCertainAndALongWaitIsLeftToTheUser() {
        val (root, vault) = vault("- [ ] keep me (2026-11-25) ^q-2511-1000\n- [ ] old question (2026-11-01) ^q-0111-1000\n- [ ] drop me (2026-11-25) ^q-2511-1100\n")
        val store = WorkStore(vault)
        WorkMigration.sync(vault, store)
        Files.writeString(root.resolve(ResearchBacklog.PATH), "- [ ] keep me (2026-11-25) ^q-2511-1000\n- [ ] old question (2026-11-01) ^q-0111-1000\n")
        val issues = WorkCheck.issues(vault, store, today)
        assertEquals(listOf("q-2511-1100", "q-0111-1000"), issues.map { it.item.id })
        assertTrue(issues[0].certain && "gone from" in issues[0].problem)
        assertFalse(issues[1].certain)
        assertTrue("open for 29 days" in issues[1].problem)
    }

    @Test
    fun closingAResearchItemTicksItsLineAndReopeningUnticksIt() {
        val (root, vault) = vault("- [ ] compare engines (2026-11-25) ^q-2511-1000\n- [ ] not wanted (2026-11-25) ^q-2511-1100\n")
        val store = WorkStore(vault)
        WorkMigration.sync(vault, store)
        val done = WorkCheck.close(vault, store, "q-2511-1000", WorkClosing.Answered, "[[Engines 2026-11-26]]", today)
        assertEquals(WorkClosing.Answered, done.closing)
        assertTrue("- [x] compare engines (2026-11-25) -> [[Engines 2026-11-26]] ^q-2511-1000" in backlog(root), backlog(root))
        val dropped = WorkCheck.close(vault, store, "q-2511-1100", WorkClosing.Abandoned, null, today)
        assertEquals(WorkState.Abandoned, dropped.state())
        assertTrue("- [x] not wanted (2026-11-25) -> given up 2026-11-30 ^q-2511-1100" in backlog(root), backlog(root))
        // the next sync (a visit to the Brain) agrees instead of undoing it
        WorkMigration.sync(vault, store)
        assertEquals(WorkState.Abandoned, store.items().first { it.id == "q-2511-1100" }.state())
        assertEquals(emptyList(), WorkMigration.discrepancies(vault, store))
        val again = WorkCheck.reopen(vault, store, "q-2511-1000")
        assertEquals(null, again.closing)
        assertTrue("- [ ] compare engines (2026-11-25) ^q-2511-1000" in backlog(root), backlog(root))
        WorkMigration.sync(vault, store)
        assertEquals(null, store.items().first { it.id == "q-2511-1000" }.closing)
    }

    @Test
    fun aBoxTickedByHandInTheTodosNoteIsReadBackButAnOlderNoteUndoesNothing() {
        val (root, vault) = vault()
        val store = WorkStore(vault)
        val service = WorkService(store)
        val todo = service.capture(WorkKind.Todo, "ship it")!!
        WorkNotes.sync(vault, store)
        val file = root.resolve(WorkNotes.paths.getValue(WorkKind.Todo))
        // another agent ticks the box in Obsidian, after the item's last event
        Files.writeString(file, Files.readString(file).replace("- [ ] ship it", "- [x] ship it"))
        Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() + 60_000))
        WorkNotes.sync(vault, store)
        assertEquals(WorkClosing.Answered, service.item(todo.id)!!.closing)
        assertTrue("- [x] ship it" in Files.readString(file))
        // reopened in the Brain later; the note on disk is older than that event and must not close it again
        service.reopen(todo.id)
        Files.writeString(file, Files.readString(file))
        Files.setLastModifiedTime(file, FileTime.fromMillis(0))
        WorkNotes.readBack(vault, store)
        assertEquals(null, service.item(todo.id)!!.closing)
    }

    @Test
    fun theDoctorsToolsListCloseAndCheckTheWork() {
        val (root, vault) = vault("- [x] ticked outside (2026-11-05) → done 2026-11-24: shipped ^q-0511-0005\n- [ ] still open (2026-11-28) ^q-2811-1000\n")
        val store = WorkStore(vault)
        WorkMigration.sync(vault, store)
        val todo = WorkService(store).capture(WorkKind.Todo, "write docs")!!
        val box = ToolBox(vault, emptyList(), root.resolve("b"))
        assertEquals(ToolRisk.Read, box.find(LIST_WORK)!!.risk)
        assertEquals(ToolRisk.Write, box.find(UPDATE_WORK)!!.risk)
        assertTrue(box.find(UPDATE_WORK)!!.alwaysAsk)
        val open = box.execute(call(LIST_WORK, "state" to "open"))
        assertTrue("q-2811-1000 · research · open" in open && todo.id in open && "q-0511-0005" !in open, open)
        assertTrue(box.execute(call(LIST_WORK, "kind" to "thought")).startsWith("Error: Unknown kind"))
        val closed = box.execute(call(UPDATE_WORK, "id" to todo.id, "action" to "close"))
        assertTrue("todo · answered" in closed, closed)
        assertTrue("- [x] write docs" in Files.readString(root.resolve(WorkNotes.paths.getValue(WorkKind.Todo))))
        assertTrue(box.execute(call(UPDATE_WORK, "id" to "nope", "action" to "close")).startsWith("Error: No work item"))
        assertTrue(box.execute(call(UPDATE_WORK, "id" to todo.id, "action" to "close", "reason" to "maybe")).startsWith("Error: Unknown reason"))
        val health = box.execute(call(VAULT_HEALTH, "kind" to "work"))
        assertTrue("(kind: work)" in health && "missingtype" !in health, health)
    }
}
