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
    enum class Kind { Created, Replaced, Appended, Deleted }

    /** One change: the [path] it was made to, what [kind] it was, the [backup] of the text before it (Replaced) or the trash path (Deleted), the size before an append, and the hash of the file after it. */
    class Change(val path: Path, val kind: Kind, val tool: String, val backup: Path?, val sizeBefore: Long, val hashAfter: String?)

    private val items = ArrayList<Change>()

    @Synchronized fun add(change: Change) { items += change }
    @Synchronized fun clear() = items.clear()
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
        return out
    }

    private fun revert(c: Change): String {
        val shown = c.path.fileName.toString()
        return try {
            when (c.kind) {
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

    private fun hash(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }.take(24)
}
