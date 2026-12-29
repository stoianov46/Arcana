package com.arcana.brain.app.screens

import com.arcana.brain.app.SystemOpen
import com.arcana.brain.core.ChangeJournal
import com.arcana.brain.core.Git
import com.idea.ink.input.Key
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FilesViewTest {
    private fun folder(): Path = Files.createTempDirectory("view").toAbsolutePath().normalize()

    private fun Path.file(rel: String, text: String): Path = resolve(rel).also { it.parent.toFile().mkdirs(); Files.writeString(it, text) }

    private fun FilesState.text(width: Int = 80) = lines(10, width, plain = true).joinToString("\n") { it.text }

    @Test
    fun itOpensOnTheChangedFileAndShowsTheChange() {
        val root = folder()
        val file = root.file("src/Main.kt", "fun main() {\n    new()\n}\n")
        root.file("README.md", "readme")
        val journal = ChangeJournal()
        journal.record(file, ChangeJournal.Kind.Replaced, "edit_file", backup = root.file("old", "fun main() {\n    old()\n}\n"))
        val view = FilesState()
        view.show(root, journal.changes())
        assertEquals(file, view.selected)
        assertTrue("Main.kt" in view.text() && " *" in view.text(), view.text())
        // the code is shown as it is, without marks
        assertTrue("    new()" in view.text() && "+ " !in view.text() && "old()" !in view.text(), view.text())
        assertTrue("d [Code] Changes" in view.text(), view.text())
        // the keys are in the view itself
        assertTrue("f all  c compact" in view.text() && "Enter open  a attach  o editor" in view.text(), view.text())
        view.handle(Key.Text('d'))
        assertTrue("-     old()" in view.text() && "+     new()" in view.text(), view.text())
        assertTrue(view.lines(10, 80, plain = true).all { it.text.length <= 80 })
    }

    @Test
    fun keysMoveThroughTheTreeAndTheFileAndLeaveTheRestAlone() {
        val root = folder()
        root.file("src/a.txt", "a")
        root.file("b.txt", "b")
        val view = FilesState()
        view.show(root, emptyList())
        assertEquals("src", view.selected?.fileName.toString())
        view.handle(Key.Enter)
        view.handle(Key.Down)
        assertEquals("a.txt", view.selected?.fileName.toString())
        view.handle(Key.Enter)
        assertTrue(view.inFile)
        // inside a file the arrows only scroll it: at its left edge they stay there
        listOf(Key.Right, Key.Left, Key.Left, Key.Enter).forEach { assertEquals(FilesKey.Used, view.handle(it)) }
        assertTrue(view.inFile)
        assertEquals("a.txt", view.selected?.fileName.toString())
        assertEquals(FilesKey.Used, view.handle(Key.Escape))
        assertTrue(!view.inFile)
        assertEquals(FilesKey.Attach, view.handle(Key.Text('a')))
        assertEquals(FilesKey.Close, view.handle(Key.Escape))
        assertEquals(FilesKey.Close, view.handle(Key.Tab))
        // a screen number is the shell's
        assertNull(view.handle(Key.Text('3')))
    }

    @Test
    fun aFileThatCouldRunOpensAsText() {
        val root = folder()
        val script = root.file("go.command", "echo hi")
        val source = root.file("A.kt", "x")
        assertEquals(listOf("open", "-t", script.toString()), SystemOpen.editCommand(script, "mac os x"))
        assertEquals(listOf("open", source.toString()), SystemOpen.editCommand(source, "mac os x"))
        source.toFile().setExecutable(true)
        assertEquals(listOf("open", "-t", source.toString()), SystemOpen.editCommand(source, "mac os x"))
    }

    @Test
    fun inARepositoryTheTreeShowsGitsStateAndChangesAreSinceTheCommit() {
        val root = folder()
        fun git(vararg args: String) = assertEquals(0, Git.run(root, listOf("-c", "user.name=t", "-c", "user.email=t@t", "-c", "commit.gpgsign=false") + args)?.first)
        git("init", "-q")
        val kept = root.file("kept.txt", "one\n")
        val gone = root.file("old/gone.txt", "bye\n")
        git("add", "-A"); git("commit", "-q", "-m", "c")
        Files.writeString(kept, "two\n")
        Files.delete(gone); Files.delete(gone.parent)
        root.file("new.txt", "hi\n")
        val view = FilesState()
        view.show(root, emptyList())
        assertEquals(mapOf(kept to 'M', gone to 'D', root.resolve("new.txt") to '?'), view.git!!.files.mapValues { it.value.mark.letter })
        assertEquals("old", view.selected?.fileName.toString())
        view.handle(Key.Enter)
        view.handle(Key.Down)
        assertTrue("Deleted." in view.text(), view.text())
        assertEquals(FilesKey.Used, view.handle(Key.Text('a')))
        view.handle(Key.Text('d'))
        assertTrue("- bye" in view.text(), view.text())
        view.handle(Key.Down)
        assertEquals(kept, view.selected)
        assertTrue("- one" in view.text() && "+ two" in view.text(), view.text())
        // in a narrow view the keys stay and the words about the comparison go
        assertTrue("since the last commit" !in view.text() && "since the last commit" in view.text(width = 130), view.text(width = 130))
    }

    @Test
    fun foldersThatHoldOnlyOneFolderShareARow() {
        val root = folder()
        root.file("src/main/kotlin/A.kt", "a")
        root.file("z.txt", "z")
        val view = FilesState()
        view.show(root, emptyList())
        assertEquals(listOf("src/main/kotlin", "z.txt"), view.entries.map { it.name })
        view.handle(Key.Enter)
        view.handle(Key.Down)
        assertEquals("A.kt", view.selected?.fileName.toString())
        view.handle(Key.Left)
        assertEquals(root.resolve("src/main/kotlin"), view.selected)
        view.handle(Key.Text('c'))
        assertEquals(listOf("src", "main", "kotlin", "A.kt", "z.txt"), view.entries.map { it.name })
        view.handle(Key.Left)
        view.handle(Key.Left)
        assertEquals(root.resolve("src/main"), view.selected)
        view.handle(Key.Text('c'))
        assertEquals(root.resolve("src/main/kotlin"), view.selected)
    }

    @Test
    fun aFileLongerThanTheViewHasAScrollbar() {
        val root = folder()
        root.file("long.txt", (1..100).joinToString("\n") { "line $it" })
        val view = FilesState()
        view.show(root, emptyList())
        fun rows() = view.lines(10, 60, plain = true).map { it.text }
        assertTrue(rows().drop(2).all { it.length == 60 && (it.last() == '#' || it.last() == '|') }, rows().joinToString("\n"))
        assertEquals('#', rows()[2].last())
        view.handle(Key.Enter)
        repeat(20) { view.handle(Key.PageDown) }
        assertEquals('#', rows().last().last())
        root.file("long.txt", "short")
        view.reload(emptyList())
        assertTrue(rows().none { it.endsWith("#") }, rows().joinToString("\n"))
    }

    @Test
    fun theFilterListsOnlyWhatChangedOrIsNew() {
        val root = folder()
        fun git(vararg args: String) = assertEquals(0, Git.run(root, listOf("-c", "user.name=t", "-c", "user.email=t@t", "-c", "commit.gpgsign=false") + args)?.first)
        git("init", "-q")
        val kept = root.file("src/a/kept.txt", "one\n")
        root.file("same.txt", "same\n")
        git("add", "-A"); git("commit", "-q", "-m", "c")
        Files.writeString(kept, "two\n")
        root.file("lib/new.txt", "hi\n")
        val view = FilesState()
        view.show(root, emptyList())
        fun names() = view.entries.map { it.name }
        view.handle(Key.Text('f'))
        assertEquals(listOf("lib", "new.txt", "src/a", "kept.txt"), names())
        assertEquals("new.txt", view.selected?.fileName.toString())
        assertTrue("only changed" in view.title())
        view.handle(Key.Text('f'))
        assertEquals(listOf("lib", "new.txt"), names())
        // a folder can still be closed
        view.handle(Key.Left)
        view.handle(Key.Left)
        assertEquals(listOf("lib"), names())
        view.handle(Key.Text('f'))
        assertEquals(listOf("lib", "src/a", "same.txt"), names().filter { it != "new.txt" })
    }
}
