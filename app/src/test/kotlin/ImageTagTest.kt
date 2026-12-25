import com.arcana.brain.app.design.Attachments
import com.idea.ink.input.Key
import com.idea.ink.ui.TextFieldState
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

class ImageTagTest {
    private val png = java.util.Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==")

    @Test
    fun aPastedPictureLeavesAPlaceholderThatTakesItOutWhenDeleted() {
        val field = TextFieldState(multiline = true)
        val dir = Files.createTempDirectory("arcana-tags")
        val attachments = Attachments(clipboardPicture = { png }, pasteDir = { dir }).also { it.tagField = field }
        field.set("look")
        attachments.pasteImage { _, _ -> }
        attachments.pasteImage { _, _ -> }
        assertEquals("look [Image 1] [Image 2] ", field.text)
        attachments.edit(Key.Backspace) // the space
        attachments.edit(Key.Backspace) // the whole placeholder
        assertEquals("look [Image 1] ", field.text)
        assertEquals(1, attachments.pictures.size)
    }
}
