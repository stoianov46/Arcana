package com.arcana.brain.app.design

import com.idea.ink.text.sanitizeForTerminal

import com.idea.ink.ui.*
import com.idea.ink.input.*
import com.idea.ink.theme.*

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateListOf
import com.idea.ink.input.Key
import com.arcana.brain.core.FileAttachment
import com.arcana.brain.core.ImageAttachment
import com.arcana.brain.core.ImageFiles
import com.arcana.brain.core.Skills
import com.arcana.brain.core.TextFiles
import java.nio.file.Files
import java.nio.file.Path

/** What was attached to a message when it was sent. */
data class SentAttachments(
    val pictures: List<ImageAttachment>,
    val picturePaths: List<Path>,
    val files: List<FileAttachment>,
    val notes: List<String>,
    /** Files that were only picked, not read (see [Attachments.forModel]). */
    val plain: List<Path>,
) {
    val isEmpty get() = pictures.isEmpty() && files.isEmpty() && notes.isEmpty() && plain.isEmpty()

    operator fun plus(other: SentAttachments) = SentAttachments(pictures + other.pictures, picturePaths + other.picturePaths, files + other.files, notes + other.notes, plain + other.plain)

    companion object {
        val NONE = SentAttachments(emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
    }
}

/**
 * The attachments of one message field: pictures, text files and PDFs (read now, sent with the message), and notes.
 * Every field that can carry attachments owns one, shows it with [TextInput]'s `attachments` parameter, opens the picker with
 * [open] and draws it with `AttachBrowser`, so attaching works the same everywhere.
 *
 * With [forModel] false (capture) nothing is read: any file can be picked and [plain] holds the paths, to be copied into the vault.
 */
class Attachments(
    private val modelCanSee: () -> Boolean = { true },
    private val startDir: () -> Path? = { null },
    private val onFolder: (Path) -> Unit = {},
    val forModel: Boolean = true,
    /** The picture on the clipboard as PNG bytes, or null; tests give their own so the real clipboard is never read. */
    private val clipboardPicture: () -> ByteArray? = { Clipboard.readImage() },
    /** The text on the clipboard, or null; tests give their own, like [clipboardPicture]. */
    private val clipboardText: () -> String? = { Clipboard.readText() },
    /** Where a pasted picture is written, so it has a file name and (for capture) a file to copy; tests give a folder of their own. */
    private val pasteDir: () -> Path = { com.arcana.brain.core.PasteTemp.sweep(); com.arcana.brain.core.PasteTemp.newDir().also { d -> d.toFile().deleteOnExit() } },
) {
    val pictures = mutableStateListOf<ImageAttachment>()
    val picturePaths = mutableStateListOf<Path>()
    val files = mutableStateListOf<FileAttachment>()
    val notes = mutableStateListOf<String>()
    val plain = mutableStateListOf<Path>()

    /**
     * The message field that shows where each picture is: attaching one writes `[Image 1]` at the caret, and deleting that placeholder takes the picture out
     * again (see [edit]); nothing else does, and a placeholder that comes back (undo, cut and paste) brings its picture back. Null for a field that shows no placeholders.
     */
    var tagField: TextFieldState? = null
    private val tags = mutableMapOf<Path, String>()
    private var nextTag = 1
    /** Pictures whose placeholder was deleted, kept until the message goes: the placeholder may come back. */
    private val parked = mutableMapOf<Path, ImageAttachment>()

    /** A new chat counts its pictures from 1 again. */
    fun restartTags() { tags.clear(); parked.clear(); nextTag = 1 }

    private fun tag(paths: List<Path>) {
        val field = tagField ?: return
        paths.forEach { path ->
            val tag = "[Image ${nextTag++}]"
            tags[path] = tag
            val at = field.caretAt.takeIf { it >= 0 } ?: field.text.length
            insertPasted(field, (if (at > 0 && !field.text[at - 1].isWhitespace()) " " else "") + tag + " ")
        }
    }

    /** A key typed in [tagField]: Backspace right after a placeholder (Delete right before it) takes all of it, and a placeholder that the edit removed takes its picture with it. */
    fun edit(key: Key): Boolean {
        val field = tagField ?: return false
        val before = field.text
        val at = field.caretAt.takeIf { it >= 0 } ?: before.length
        val whole = tags.values.firstOrNull {
            field.selection == null && (key == Key.Backspace && before.substring(0, at).endsWith(it) || key == Key.Delete && before.startsWith(it, at))
        }
        val used = if (whole == null) field.onKey(key) else { repeat(whole.length) { field.onKey(key) }; true }
        follow(before)
        return used
    }

    /** Matches the pictures to what an edit of [tagField] did to their placeholders ([before] is its text before the edit). */
    private fun follow(before: String) {
        val text = tagField?.text ?: return
        for (i in picturePaths.indices.reversed()) {
            val tag = tags[picturePaths[i]] ?: continue
            if (tag in before && tag !in text) { parked[picturePaths[i]] = pictures.removeAt(i); picturePaths.removeAt(i) }
        }
        val back = parked.keys.filter { path -> tags[path]?.let { it in text && it !in before } == true }
        for (path in back) {
            if (pictures.size >= ImageFiles.MAX_COUNT) break
            // back in the order of the placeholders' numbers
            val at = picturePaths.indexOfFirst { number(it) > number(path) }.takeIf { it >= 0 } ?: picturePaths.size
            pictures.add(at, parked.remove(path)!!); picturePaths.add(at, path)
        }
    }

    private fun number(path: Path): Int = tags[path]?.filter(Char::isDigit)?.toIntOrNull() ?: Int.MAX_VALUE

    /** One folder for every picture pasted into this field, so two pastes in a second still get two names. */
    private val pastedFolder by lazy { pasteDir() }

    /** The open file browser, or null. While it is open it owns the keys: send them to [handle]. */
    var browser by mutableStateOf<FilePickerState?>(null)
        private set

    val browsing: Boolean get() = browser != null

    /** True while the browser's filter has the keyboard, so single-key shortcuts must stay off. */
    val filtering: Boolean get() = browser?.filtering == true

    val isEmpty: Boolean get() = pictures.isEmpty() && files.isEmpty() && notes.isEmpty() && plain.isEmpty()

    /** Rows the attachment line takes: none, or one. */
    val rows: Int get() = if (isEmpty) 0 else 1

    /** How many more pictures and files fit. */
    private val room: Int
        get() = if (forModel) (ImageFiles.MAX_COUNT - pictures.size) + (TextFiles.MAX_COUNT - files.size) else PLAIN_MAX - plain.size

    fun handle(key: Key): Boolean = browser?.handle(key) ?: false

    fun clear() {
        pictures.clear(); picturePaths.clear(); files.clear(); notes.clear(); plain.clear(); parked.clear()
    }

    /** Takes back the last attachment shown; false when there is none. */
    fun removeLast(): Boolean {
        when {
            plain.isNotEmpty() -> plain.removeAt(plain.lastIndex)
            files.isNotEmpty() -> files.removeAt(files.lastIndex)
            pictures.isNotEmpty() -> { pictures.removeAt(pictures.lastIndex); picturePaths.removeAt(picturePaths.lastIndex) }
            notes.isNotEmpty() -> notes.removeAt(notes.lastIndex)
            else -> return false
        }
        return true
    }

    /** What is attached now, leaving it attached. */
    fun peek(): SentAttachments = SentAttachments(pictures.toList(), picturePaths.toList(), files.toList(), notes.toList(), plain.toList())

    /** Hands over everything attached and starts empty again. */
    fun drain(): SentAttachments = peek().also { clear() }

    /** Puts a handed-over set back, as when a reply is tried again with the same attachments. */
    fun restore(sent: SentAttachments) {
        clear()
        pictures += sent.pictures; picturePaths += sent.picturePaths; files += sent.files; notes += sent.notes; plain += sent.plain
    }

    /** Why [paths] cannot be attached, or null when they can. */
    private fun problem(paths: List<Path>): String? {
        if (!forModel) {
            if (plain.size + paths.size > PLAIN_MAX) return "At most $PLAIN_MAX files at once."
            paths.forEach {
                if (!Files.isRegularFile(it)) return "${it.fileName} is not a file."
                if (Files.size(it) > PLAIN_MAX_BYTES) return "${it.fileName} is larger than ${PLAIN_MAX_BYTES / (1024 * 1024)} MB."
            }
            return null
        }
        val (pics, texts) = paths.partition(ImageFiles::isImage)
        if (pics.isNotEmpty() && !modelCanSee()) return "This model cannot look at pictures. Attach text files or PDFs, or choose a vision model in Settings → Ollama → Model."
        return (if (pics.isEmpty()) null else ImageFiles.validate(pics, already = pictures.size))
            ?: (if (texts.isEmpty()) null else TextFiles.validate(texts, already = files.size))
    }

    /** Attaches the file at [path], as choosing it in the browser does. */
    fun add(path: Path): Pair<String, Boolean> = attach(listOf(path))

    /** Attaches [paths] (reading them now). Returns what to tell the user: the text, and whether it is an error. */
    private fun attach(paths: List<Path>): Pair<String, Boolean> {
        problem(paths)?.let { return it to true }
        if (!forModel) {
            plain += paths
            return "Attached ${paths.size} file${if (paths.size == 1) "" else "s"}. They are copied into the vault when you save." to false
        }
        val (pics, texts) = paths.partition(ImageFiles::isImage)
        return runCatching { pics.map(ImageFiles::load) to texts.map(TextFiles::load) }
            .map { (loadedPics, loadedFiles) ->
                pictures += loadedPics
                picturePaths += pics
                files += loadedFiles
                tag(pics)
                val n = loadedPics.size + loadedFiles.size
                "Attached $n file${if (n == 1) "" else "s"}. They go out with your next message." to false
            }
            .getOrElse { (it.message ?: "Could not read the file.") to true }
    }

    /**
     * Pictures named by path in [text] (pasted, or dropped into the terminal) become real attachments, so the model gets the picture itself and not a path it cannot open;
     * returns the text without those paths. Nothing changes when the model cannot see, there is no room, or a file is refused: the text then stays as it was.
     */
    fun takePastedPictures(text: String): String {
        if (!forModel || !modelCanSee()) return text
        val (paths, rest) = ImageFiles.pastedPaths(text)
        if (paths.isEmpty() || problem(paths) != null) return text
        val ok = runCatching { paths.map(ImageFiles::load) }.getOrNull() ?: return text
        pictures += ok; picturePaths += paths
        return rest
    }

    /**
     * Ctrl+V: attaches the picture on the clipboard (a copied screenshot, or an image copied from a page or an app). A terminal can only paste text, so Cmd+V
     * never brings a picture in; this asks the system for it. The picture is written as `clipboard-<time>.png` and attached like a chosen file, so the same
     * limits and the "this model cannot look at pictures" refusal apply. [notify] is told the outcome (text, isError).
     */
    fun paste(field: TextFieldState, notify: (String, Boolean) -> Unit) {
        val picture = clipboardPicture()
        if (picture != null) return pasteImage({ picture }, notify)
        val text = clipboardText()?.takeIf { it.isNotEmpty() } ?: return notify("Nothing to paste: the clipboard holds no text or picture.", true)
        val before = field.text
        val whole = insertPasted(field, text)
        if (field === tagField) follow(before)
        if (!whole) notify("Only part of the text fits in this field. Save it to a file and attach it with Ctrl+O.", true)
    }

    fun pasteImage(picture: () -> ByteArray? = clipboardPicture, notify: (String, Boolean) -> Unit) {
        if (room <= 0) return notify(if (forModel) "A message can carry at most ${ImageFiles.MAX_COUNT} pictures and ${TextFiles.MAX_COUNT} files." else "At most $PLAIN_MAX files at once.", true)
        if (forModel && !modelCanSee()) return notify("This model cannot look at pictures. Choose a vision model in Settings → Ollama → Model, then paste again.", true)
        val png = picture() ?: return notify("No picture on the clipboard. Copy one first (on a Mac, Cmd+Ctrl+Shift+4 copies a screenshot of an area); Cmd+V pastes text only.", true)
        val dir = pastedFolder
        val stamp = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss"))
        val file = generateSequence(0) { it + 1 }.map { n -> dir.resolve("clipboard-$stamp${if (n == 0) "" else "-$n"}.png") }.first { !Files.exists(it) }
        runCatching { Files.write(file, png); file.toFile().deleteOnExit() }.onFailure { return notify("Could not keep the pasted picture: ${it.message}", true) }
        val (text, error) = attach(listOf(file))
        notify(if (error) text else "Pasted the picture from the clipboard (${ImageFiles.size(png.size.toLong())}). ${if (forModel) "It goes out with your next message." else "It is copied into the vault when you save."}", error)
    }

    /** Opens the browser. [notify] is told the outcome (text, isError) when files were chosen or opening was refused. */
    fun open(notify: (String, Boolean) -> Unit) {
        if (room <= 0) {
            notify(if (forModel) "A message can carry at most ${ImageFiles.MAX_COUNT} pictures and ${TextFiles.MAX_COUNT} files." else "At most $PLAIN_MAX files at once.", true)
            return
        }
        val accepts: (Path) -> Boolean = when {
            !forModel -> { _ -> true }
            modelCanSee() -> TextFiles::isAttachable
            else -> TextFiles::isReadable
        }
        browser = FilePickerState(
            start = startDir(),
            accepts = accepts,
            limit = room,
            onDone = { paths ->
                browser = null
                val (text, error) = attach(paths)
                notify(text, error)
            },
            onCancel = { browser = null },
            onFolder = onFolder,
        )
    }

    companion object {
        const val PLAIN_MAX = 5
        const val PLAIN_MAX_BYTES = 50L * 1024 * 1024
    }
}

/** The attachments as one line (cut to the width), with how to take one back. Nothing is drawn while there are none. */
@Composable
fun AttachmentLine(attachments: Attachments) {
    if (attachments.isEmpty) return
    val items = attachments.notes.map { Skills.chipLabel(it) ?: "▤ ${it.substringAfterLast('/').removeSuffix(".md")}" } +
        attachments.pictures.map { "▣ ${sanitizeForTerminal(it.name)} (${ImageFiles.size(it.bytes)})" } +
        attachments.files.map { "❐ ${sanitizeForTerminal(it.name)}" } +
        attachments.plain.map { "❐ ${sanitizeForTerminal(it.fileName.toString())}" }
    Label("Attached  " + items.joinToString("   ") + "      Backspace on an empty field removes the last", color = Palette.Accent)
}

/** The hints for the keys while the file browser is open. */
fun attachBrowserHints(attachments: Attachments): List<String> =
    if (attachments.filtering) listOf("↑↓  move", "Enter  open", "Esc  clear filter")
    else listOf("Space  tick", "Enter  open / attach", "Tab  attach ticked", "←  up", "Esc  cancel")

/** The attachment line of [attachments] as the slot Ink's `TextInput(above = …)` draws right above the field; null without attachments. */
fun attachmentLine(attachments: Attachments?): (@androidx.compose.runtime.Composable () -> Unit)? = attachments?.let { a -> { AttachmentLine(a) } }



/**
 * Puts [text] into [field] at the caret. The app reads the clipboard itself (Ctrl+V) because a terminal hands Cmd+V over key by key, and the terminal library keeps only
 * the last 64 of them: a longer paste arrives cut. Line ends become line breaks, tabs spaces, other control characters are dropped. False when the field filled up.
 */
internal fun insertPasted(field: TextFieldState, text: String): Boolean {
    for (c in text.replace("\r\n", "\n").replace('\r', '\n').replace("\t", "    ")) {
        if (c != '\n' && c.isISOControl()) continue
        val before = field.text.length
        field.onKey(if (c == '\n') Key.PastedNewline else Key.Text(c))
        if (field.text.length == before) return false
    }
    return true
}
