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

    /** What git says about a file, with the letter the tree shows. */
    enum class GitMark(val letter: Char) { Modified('M'), Added('A'), Untracked('?'), Deleted('D') }

    /** A file git lists as changed; [base] is its path in the last commit, null when the commit does not have it. */
    data class GitFile(val mark: GitMark, val base: String?)

    /** The repository of the Working folder: its [top], the folder's [prefix] in it, the [branch] and the changed files under the folder. */
    class GitState(val top: Path, val prefix: String, val branch: String, val files: Map<Path, GitFile>)

    private const val MAX_BYTES = 1_000_000L
    private const val MAX_PER_FOLDER = 500
    private const val MAX_CHANGED = 2_000
    private val HIDDEN = setOf(".git", ".DS_Store")

    /**
     * The rows under [root]: folders first, then files, by name; the content of a folder only when it is in [open]. `.git` and what `.gitignore` ignores are left out,
     * unless it was changed ([keep]). [gone] are deleted files, listed where they were. With [only], just those files and their folders are listed.
     * With [compact], folders that hold only one folder are one row (`com/arcana/brain`) whose path is the last of them. A link to a folder is listed but never entered, so the tree cannot leave the folder or loop.
     */
    fun tree(root: Path, open: Set<Path>, ignore: GitIgnore, keep: Set<Path> = emptySet(), gone: Set<Path> = emptySet(), compact: Boolean = false, only: Set<Path>? = null): List<Entry> {
        val out = ArrayList<Entry>()
        /** What a folder shows: each path and whether it is a folder. */
        fun children(dir: Path): List<Pair<Path, Boolean>> {
            val all = runCatching { Files.newDirectoryStream(dir).use { it.toList() } }.getOrDefault(emptyList())
            // a deleted file, or the folder that went with it
            val missing = gone.filter { it != dir && it.startsWith(dir) }
                .map { val child = dir.resolve(dir.relativize(it).getName(0)); child to (child != it) }
                .distinctBy { it.first }.filter { !Files.exists(it.first, LinkOption.NOFOLLOW_LINKS) }
            return (all.map { it to Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) } + missing)
                .filter { (p, isDir) -> p.fileName.toString() !in HIDDEN && (!ignore.ignores(p, isDir) || p in keep || (isDir && keep.any { it.startsWith(p) })) }
                .filter { (p, isDir) -> only == null || if (isDir) only.any { it.startsWith(p) } else p in only }
                .sortedWith(compareBy<Pair<Path, Boolean>> { !it.second }.thenBy { it.first.fileName.toString().lowercase() })
                .take(MAX_PER_FOLDER)
        }
        fun walk(dir: Path, depth: Int) {
            for ((child, isDir) in children(dir)) {
                var path = child
                var name = child.fileName.toString()
                while (compact && isDir) {
                    val only = children(path).singleOrNull()?.takeIf { it.second } ?: break
                    path = only.first
                    name += "/" + path.fileName
                }
                out += Entry(path, name, isDir, depth)
                if (isDir && path in open) walk(path, depth + 1)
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

    /** What git knows about the files under [root], or null when it is not in a repository. It only reads. */
    fun git(root: Path): GitState? {
        val where = Git.output(root, listOf("rev-parse", "--show-toplevel", "--show-prefix"))?.lines() ?: return null
        val top = where.getOrNull(0)?.takeIf { it.isNotBlank() }?.let { Path.of(it) } ?: return null
        val prefix = where.getOrNull(1).orEmpty()
        val status = Git.output(root, listOf("status", "--porcelain=v1", "-z", "--untracked-files=all", "--", ".")) ?: return null
        val files = LinkedHashMap<Path, GitFile>()
        fun put(rel: String, file: GitFile) {
            if (rel.startsWith(prefix)) files[root.resolve(rel.removePrefix(prefix)).normalize()] = file
        }
        val parts = status.split('\u0000')
        var i = 0
        while (i < parts.size && files.size < MAX_CHANGED) {
            val e = parts[i++]
            if (e.length <= 3) continue
            val x = e[0]
            val y = e[1]
            val rel = e.substring(3)
            // a rename or a copy names the old file next
            val from = if (x == 'R' || x == 'C') parts.getOrNull(i++) else null
            val exists = Files.exists(root.resolve(rel.removePrefix(prefix)), LinkOption.NOFOLLOW_LINKS)
            when {
                !exists -> put(rel, GitFile(GitMark.Deleted, from ?: rel))
                x == '?' -> put(rel, GitFile(GitMark.Untracked, null))
                x == 'A' || x == 'C' -> put(rel, GitFile(GitMark.Added, null))
                x == 'R' -> { put(rel, GitFile(GitMark.Added, from)); from?.let { put(it, GitFile(GitMark.Deleted, it)) } }
                y == 'A' -> put(rel, GitFile(GitMark.Added, null))
                else -> put(rel, GitFile(GitMark.Modified, rel))
            }
        }
        val branch = Git.output(root, listOf("symbolic-ref", "--short", "-q", "HEAD"))?.trim().orEmpty()
        return GitState(top, prefix, branch, files)
    }

    /** The text of [rel] (a path in the repository) in the last commit; null when it has none, or it is not text that can be shown. */
    fun committed(state: GitState, rel: String): String? = Git.show(state.top, "HEAD", rel)
        ?.takeIf { bytes -> bytes.size <= MAX_BYTES && bytes.none { it == 0.toByte() } }
        ?.let { String(it, Charsets.UTF_8) }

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

    /** The diff from [before] to the text of the file now; a new file is all added lines, a deleted one all removed. */
    fun diff(before: String, lines: List<String>): List<String> = Diff.unified(before.removeSuffix("\n").replace("\r", ""), lines.joinToString("\n"), context = 2)
        // an empty text is one empty line to the diff: a file that did not exist, or no longer does, has no such line
        .filterNot { (before.isEmpty() && it == "- ") || (lines.isEmpty() && it == "+ ") }
}
