package com.arcana.brain.core

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** What the Files view of Chat reads (proposal 0030): the tree of the Working folder, the text of a file, and what this chat changed in it. It only reads. */
object WorkFiles {
    /** One row of the tree; [depth] is 0 for what lies directly in the folder. */
    data class Entry(val path: Path, val name: String, val dir: Boolean, val depth: Int)

    /** A file as shown: its [lines], or why there are none ([note]). */
    data class Content(val lines: List<String>, val note: String? = null)

    private const val MAX_BYTES = 1_000_000L
    private const val MAX_PER_FOLDER = 500
    private val HIDDEN = setOf(".git", ".DS_Store")

    /**
     * The rows under [root]: folders first, then files, by name; the content of a folder only when it is in [open]. `.git` and what `.gitignore` ignores are left out,
     * unless this chat changed it ([keep]). A link to a folder is listed but never entered, so the tree cannot leave the folder or loop.
     */
    fun tree(root: Path, open: Set<Path>, ignore: GitIgnore, keep: Set<Path> = emptySet()): List<Entry> {
        val out = ArrayList<Entry>()
        fun walk(dir: Path, depth: Int) {
            val all = runCatching { Files.newDirectoryStream(dir).use { it.toList() } }.getOrDefault(emptyList())
            all.map { it to Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) }
                .filter { (p, isDir) -> p.fileName.toString() !in HIDDEN && (!ignore.ignores(p, isDir) || p in keep || (isDir && keep.any { it.startsWith(p) })) }
                .sortedWith(compareBy<Pair<Path, Boolean>> { !it.second }.thenBy { it.first.fileName.toString().lowercase() })
                .take(MAX_PER_FOLDER)
                .forEach { (p, isDir) ->
                    out += Entry(p, p.fileName.toString(), isDir, depth)
                    if (isDir && p in open) walk(p, depth + 1)
                }
        }
        walk(root, 0)
        return out
    }

    /** The text of [file], unless it is too large, not text, or gone. */
    fun read(file: Path): Content = try {
        when {
            !Files.isRegularFile(file) -> Content(emptyList(), if (Files.exists(file)) "Not a plain file." else "The file is gone.")
            Files.size(file) > MAX_BYTES -> Content(emptyList(), "Too large to show here (over 1 MB). Press o to open it.")
            else -> {
                val bytes = Files.readAllBytes(file)
                if (bytes.any { it == 0.toByte() }) Content(emptyList(), "Not a text file. Press o to open it.")
                else Content(String(bytes, Charsets.UTF_8).removeSuffix("\n").lines().map { it.removeSuffix("\r") })
            }
        }
    } catch (e: Exception) {
        Content(emptyList(), "Could not read it: ${e.message}")
    }

    /** The files under [root] that the changes of this chat touched, each with its changes, oldest first. */
    fun changed(root: Path, changes: List<ChangeJournal.Change>): Map<Path, List<ChangeJournal.Change>> {
        val base = root.toAbsolutePath().normalize()
        val out = LinkedHashMap<Path, MutableList<ChangeJournal.Change>>()
        for (c in changes) {
            val files = if (c.kind == ChangeJournal.Kind.Command) c.touched.map { c.path.resolve(it.rel).normalize() } else listOf(c.path)
            files.filter { it.startsWith(base) }.forEach { out.getOrPut(it) { ArrayList() } += c }
        }
        return out
    }

    /**
     * The text of [file] before the first of [changes] (its changes in this chat): empty when the chat made the file, null when the earlier text was not kept
     * (a command changed a file git did not know, or a backup is gone).
     */
    fun before(file: Path, changes: List<ChangeJournal.Change>): String? {
        val first = changes.firstOrNull() ?: return null
        return runCatching {
            when (first.kind) {
                ChangeJournal.Kind.Created -> ""
                ChangeJournal.Kind.Replaced, ChangeJournal.Kind.Deleted -> first.backup?.takeIf { Files.isRegularFile(it) }?.let { Files.readString(it) }
                ChangeJournal.Kind.Appended -> String(Files.readAllBytes(file).copyOf(first.sizeBefore.toInt()), Charsets.UTF_8)
                ChangeJournal.Kind.Command -> first.touched.firstOrNull { first.path.resolve(it.rel).normalize() == file }?.let { t ->
                    when (t.how) {
                        ChangeJournal.Restore.DeleteNew -> ""
                        ChangeJournal.Restore.FromCommit -> first.commit?.let { Git.show(first.path, it, t.rel) }?.let { String(it, Charsets.UTF_8) }
                        ChangeJournal.Restore.None -> null
                    }
                }
            }
        }.getOrNull()
    }

    /** The diff from [before] to the text of the file now; a new file is all added lines. */
    fun diff(before: String, lines: List<String>): List<String> = Diff.unified(before.removeSuffix("\n").replace("\r", ""), lines.joinToString("\n"), context = 2)
        // an empty "before" is one empty line to the diff: the file that did not exist has no line to remove
        .filterNot { before.isEmpty() && it == "- " }
}
