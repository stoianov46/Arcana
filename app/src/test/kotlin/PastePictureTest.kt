package com.arcana.brain.app

import com.arcana.brain.app.design.Attachments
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
}


