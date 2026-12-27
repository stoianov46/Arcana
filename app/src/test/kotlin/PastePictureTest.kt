package com.arcana.brain.app

import com.arcana.brain.app.design.Attachments
import com.idea.ink.input.Key
import com.idea.ink.ui.TextFieldState
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Ctrl+V: the picture on the clipboard becomes an attachment (the real clipboard is never read: a fake is given). */
class PastePictureTest {
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4)

    private fun attachments(sees: Boolean = true, picture: ByteArray? = png, forModel: Boolean = true) =
        Attachments(modelCanSee = { sees }, forModel = forModel, clipboardPicture = { picture }, pasteDir = { Files.createTempDirectory("paste-test-") })

    @Test fun aPastedPictureIsAttachedUnderAClipboardName() {
        val a = attachments()
        var said = "" to true
        a.pasteImage { t, e -> said = t to e }
        assertEquals(false, said.second, said.first)
        assertEquals(1, a.pictures.size)
        assertTrue(a.pictures.single().name.startsWith("clipboard-") && a.pictures.single().name.endsWith(".png"))
        assertTrue("Pasted the picture" in said.first)
    }

    @Test fun twoPastesGetTwoNames() {
        val a = attachments()
        a.pasteImage { _, _ -> }; a.pasteImage { _, _ -> }
        assertEquals(2, a.pictures.map { it.name }.distinct().size)
    }

    @Test fun nothingOnTheClipboardSaysSoAndAttachesNothing() {
        val a = attachments(picture = null)
        var said = "" to false
        a.pasteImage { t, e -> said = t to e }
        assertTrue(said.second); assertTrue("No picture on the clipboard" in said.first)
        assertTrue(a.isEmpty)
    }

    @Test fun aModelThatCannotSeeRefusesBeforeReadingTheClipboard() {
        var read = false
        val a = Attachments(modelCanSee = { false }, clipboardPicture = { read = true; png })
        var said = "" to false
        a.pasteImage { t, e -> said = t to e }
        assertTrue(said.second); assertTrue("cannot look at pictures" in said.first)
        assertTrue(!read && a.isEmpty)
    }

    @Test fun captureKeepsItAsAFileToCopyIntoTheVault() {
        val a = attachments(forModel = false)
        a.pasteImage { _, _ -> }
        assertEquals(1, a.plain.size)
        assertTrue(Files.exists(a.plain.single()))
    }

    @Test fun theLimitOfFiveIsKept() {
        val a = attachments()
        repeat(5) { a.pasteImage { _, _ -> } }
        var said = "" to false
        a.pasteImage { t, e -> said = t to e }
        assertTrue(said.second); assertEquals(5, a.pictures.size)
    }

    private fun tagged(): Pair<Attachments, TextFieldState> {
        val field = TextFieldState()
        val a = attachments().also { it.tagField = field }
        a.pasteImage { _, _ -> }; a.pasteImage { _, _ -> }
        return a to field
    }

    @Test fun otherEditsKeepThePictures() {
        val (a, field) = tagged()
        "look".forEach { a.edit(Key.Text(it)) }
        repeat(4) { a.edit(Key.Backspace) }
        assertEquals("[Image 1] [Image 2] ", field.text)
        assertEquals(2, a.pictures.size)
    }

    @Test fun deletingAPlaceholderTakesItsPictureAndPuttingItBackReturnsIt() {
        val (a, field) = tagged()
        val first = a.pictures.first().name
        a.edit(Key.Backspace); a.edit(Key.Backspace)
        assertEquals(listOf(first), a.pictures.map { it.name })
        "[Image 2]".forEach { a.edit(Key.Text(it)) }
        assertEquals(2, a.pictures.size, field.text)
        assertEquals(first, a.pictures.first().name)
    }

    @Test fun deletingASelectedPlaceholderTakesItsPicture() {
        val (a, field) = tagged()
        val second = a.pictures.last().name
        // the caret to the start, then Shift+Right over "[Image 1]"
        a.edit(Key.Home)
        repeat("[Image 1]".length) { a.edit(Key.Select(Key.Right)) }
        a.edit(Key.Backspace)
        assertEquals(listOf(second), a.pictures.map { it.name }, field.text)
    }

    @Test fun backspaceAfterAPlaceholderTakesAllOfIt() {
        val (a, field) = tagged()
        a.edit(Key.Backspace) // the space the paste left after the tag
        assertEquals(2, a.pictures.size)
        a.edit(Key.Backspace)
        assertEquals("[Image 1] ", field.text)
        assertEquals(1, a.pictures.size)
    }
}
