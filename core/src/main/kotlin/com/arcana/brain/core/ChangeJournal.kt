package com.arcana.brain.core

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * Every file change the model's tools made in this chat, so it can be taken back (proposal 0016, phase 5; `/undo`). The single-file backups of [ToolBox] stay as they are; this remembers which file each
 * one belongs to. Nothing the user did meanwhile is overwritten: a change is reverted only when the file still has exactly the text the tool left (a hash), otherwise it is skipped and said so.
 */
class ChangeJournal {
    enum class Kind { Created, Replaced, Appended, Deleted, Command }

    /** How a file changed by a command is put back: from the checkpoint commit, by deleting it (the command made it), or not at all (it was an untracked file before). */
    enum class Restore { FromCommit, DeleteNew, None }

    /** A file a command changed: its path relative to the repository, the hash it had when the command ended (null = gone), and how it is restored. */
    class Touched(val rel: String, val hashAfter: String?, val how: Restore)

    /** One change: the [path] it was made to, what [kind] it was, the [backup] of the text before it (Replaced) or the trash path (Deleted), the size before an append, and the hash of the file after it. */
    class Change(val path: Path, val kind: Kind, val tool: String, val backup: Path?, val sizeBefore: Long, val hashAfter: String?, val command: String = "", val commit: String? = null, val touched: List<Touched> = emptyList())

    private val items = ArrayList<Change>()

    /** Called after a change is noted or undone: the chat redraws its bar and pane. */
    @Volatile var onChange: (() -> Unit)? = null

    fun add(change: Change) { synchronized(this) { items += change }; onChange?.invoke() }
    fun clear() { synchronized(this) { items.clear() }; onChange?.invoke() }
    @Synchronized fun changes(): List<Change> = items.toList()
    val size: Int @Synchronized get() = items.size

    /** Records that [tool] made [kind] to [path]; the hash of what it left is taken now. */
    fun record(path: Path, kind: Kind, tool: String, backup: Path? = null, sizeBefore: Long = 0) {
        val after = if (kind == Kind.Deleted) null else runCatching { hash(Files.readString(path)) }.getOrNull()
        add(Change(path.toAbsolutePath().normalize(), kind, tool, backup, sizeBefore, after))
    }

    /** Reverts the last [count] changes, newest first (all of them with [Int.MAX_VALUE]); one line per change says what happened. */
    fun undo(count: Int = 1): List<String> {
        val out = ArrayList<String>()
        repeat(count) {
            val c = synchronized(this) { items.removeLastOrNull() } ?: return@repeat
            out += revert(c)
        }
        if (out.isEmpty()) out += "Nothing to undo: the tools have not changed a file in this chat."
        onChange?.invoke()
        return out
    }

    private fun revert(c: Change): String {
        val shown = c.path.fileName.toString()
        if (c.kind == Kind.Command) return revertCommand(c)
        return try {
            when (c.kind) {
                Kind.Command -> ""
                Kind.Deleted -> when {
                    Files.exists(c.path) -> "$shown: not restored, something is there now"
                    c.backup == null || !Files.exists(c.backup) -> "$shown: not restored, the trash copy is gone"
                    else -> { c.path.parent?.let { Files.createDirectories(it) }; Files.move(c.backup, c.path); "$shown: restored from the trash" }
                }
                else -> {
                    val now = if (Files.isRegularFile(c.path)) hash(Files.readString(c.path)) else null
                    when {
                        now == null -> "$shown: not reverted, the file is gone"
                        c.hashAfter != null && now != c.hashAfter -> "$shown: not reverted, it changed after the tool left it (your edit or a command), so nothing was overwritten"
                        c.kind == Kind.Created -> { Files.delete(c.path); "$shown: the new file was removed" }
                        c.kind == Kind.Appended -> { java.nio.channels.FileChannel.open(c.path, java.nio.file.StandardOpenOption.WRITE).use { it.truncate(c.sizeBefore) }; "$shown: the appended text was removed" }
                        c.backup == null || !Files.exists(c.backup) -> "$shown: not reverted, the backup is gone"
                        else -> { FileStamps.writeAtomic(c.path, Files.readString(c.backup)); "$shown: back to the version before the change" }
                    }
                }
            }
        } catch (e: Exception) {
            "$shown: not reverted (${e.message})"
        }
    }

    private fun revertCommand(c: Change): String {
        val done = ArrayList<String>(); val skipped = ArrayList<String>()
        for (t in c.touched) {
            val file = c.path.resolve(t.rel)
            val now = Git.hashOf(c.path, t.rel)
            when {
                now != t.hashAfter -> skipped += "${t.rel} (changed since)"
                t.how == Restore.FromCommit -> {
                    val bytes = c.commit?.let { Git.show(c.path, it, t.rel) }
                    if (bytes == null) skipped += "${t.rel} (not in the checkpoint)" else { file.parent?.let { Files.createDirectories(it) }; Files.write(file, bytes); done += t.rel }
                }
                t.how == Restore.DeleteNew -> { runCatching { Files.deleteIfExists(file) }; done += t.rel }
                else -> skipped += "${t.rel} (it was untracked before the command, so there is nothing to restore)"
            }
        }
        val cmd = c.command.replace(Regex("\\s+"), " ").take(50)
        return "`$cmd`: " + (if (done.isEmpty()) "nothing restored" else "restored ${done.take(5).joinToString(", ")}" + if (done.size > 5) " and ${done.size - 5} more" else "") + (if (skipped.isEmpty()) "" else "; left alone: ${skipped.take(3).joinToString(", ")}")
    }

    private fun hash(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }.take(24)
}
