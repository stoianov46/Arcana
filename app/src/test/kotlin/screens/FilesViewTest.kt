package com.arcana.brain.app.screens

import com.arcana.brain.app.SystemOpen
import com.arcana.brain.core.ChangeJournal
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
        assertTrue("* Main.kt" in view.text())
        assertTrue("+     new()" in view.text(), view.text())
        assertTrue("old()" !in view.text())
        view.handle(Key.Text('d'))
        assertTrue("-     old()" in view.text(), view.text())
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
        assertEquals(FilesKey.Used, view.handle(Key.Escape))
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
}
