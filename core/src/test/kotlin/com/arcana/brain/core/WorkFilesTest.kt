package com.arcana.brain.core

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the Files view of Chat reads (proposal 0030). */
class WorkFilesTest {
    private fun folder(): Path = Files.createTempDirectory("work").toAbsolutePath().normalize()

    private fun Path.file(rel: String, text: String): Path = resolve(rel).also { it.parent.toFile().mkdirs(); Files.writeString(it, text) }

    @Test
    fun theTreePutsFoldersFirstAndLeavesOutIgnoredFiles() {
        val root = folder()
        root.file("b.txt", "b"); root.file("src/A.kt", "a"); root.file("build/out.txt", "x"); root.file(".git/HEAD", "h")
        val ignore = GitIgnore.parse(root, "build/\n")
        assertEquals(listOf("src", "b.txt"), WorkFiles.tree(root, emptySet(), ignore).map { it.name })
        assertEquals(listOf("src" to 0, "A.kt" to 1, "b.txt" to 0), WorkFiles.tree(root, setOf(root.resolve("src")), ignore).map { it.name to it.depth })
        // an ignored file the chat changed is still shown, or its change could not be read
        assertTrue(WorkFiles.tree(root, emptySet(), ignore, keep = setOf(root.resolve("build/out.txt"))).any { it.name == "build" })
    }

    @Test
    fun binaryAndMissingFilesSayWhy() {
        val root = folder()
        Files.write(root.resolve("x.bin"), byteArrayOf(1, 0, 2))
        assertTrue(WorkFiles.read(root.resolve("x.bin")).note!!.startsWith("Not a text file"))
        assertEquals("The file is gone.", WorkFiles.read(root.resolve("no")).note)
        assertEquals(listOf("one", "two"), WorkFiles.read(root.file("t.txt", "one\r\ntwo\n")).lines)
    }

    @Test
    fun theTextBeforeTheFirstChangeGivesTheWholeChatsDiff() {
        val root = folder()
        val file = root.file("a.txt", "one\nnew\n")
        val backup = root.file("trash/a.old", "one\nold\n")
        val journal = ChangeJournal()
        journal.record(file, ChangeJournal.Kind.Replaced, "edit_file", backup = backup)
        journal.record(file, ChangeJournal.Kind.Replaced, "edit_file", backup = root.file("trash/a.mid", "one\nmiddle\n"))
        val mine = WorkFiles.changed(root, journal.changes()).getValue(file)
        val before = WorkFiles.before(file, mine)!!
        assertEquals("one\nold\n", before)
        assertEquals(listOf("- old", "+ new"), WorkFiles.diff(before, WorkFiles.read(file).lines).filter { it.startsWith("- ") || it.startsWith("+ ") })
    }

    @Test
    fun aNewFileIsAllAddedAndAnAppendKeepsTheStart() {
        val root = folder()
        val made = root.file("n.txt", "x\ny\n")
        val journal = ChangeJournal()
        journal.record(made, ChangeJournal.Kind.Created, "write_file")
        val before = WorkFiles.before(made, journal.changes())!!
        assertEquals(listOf("+ x", "+ y"), WorkFiles.diff(before, WorkFiles.read(made).lines).filterNot { it.startsWith("@@") })
        val log = root.file("log.txt", "a\nb\n")
        journal.clear()
        journal.record(log, ChangeJournal.Kind.Appended, "write_file", sizeBefore = 2)
        assertEquals("a\n", WorkFiles.before(log, journal.changes()))
    }

    @Test
    fun aLostBackupAndFilesOutsideTheFolderAreSaidSo() {
        val root = folder()
        val file = root.file("a.txt", "new")
        val journal = ChangeJournal()
        journal.record(file, ChangeJournal.Kind.Replaced, "edit_file", backup = root.resolve("gone"))
        journal.record(folder().file("other.txt", "x"), ChangeJournal.Kind.Created, "write_file")
        assertEquals(setOf(file), WorkFiles.changed(root, journal.changes()).keys)
        assertNull(WorkFiles.before(file, journal.changes().take(1)))
    }
}
