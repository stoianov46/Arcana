package com.arcana.brain.core

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * The stale-file guard of `edit_file` (proposal 0016, phase 1): a hash of each file as the model last saw it (after reading it, or after its own write or edit). An edit of a file whose content is
 * different now (the user's editor saved it, a command rewrote it) is refused, so the model reads again instead of editing from a picture that is out of date and silently undoing the other change.
 */
class FileStamps {
    private val seen = ConcurrentHashMap<Path, String>()

    /** Notes that the model saw [text] as the content of [file]. */
    fun saw(file: Path, text: String) { seen[file.toAbsolutePath().normalize()] = hash(text) }

    fun forget(file: Path) { seen.remove(file.toAbsolutePath().normalize()) }

    fun clear() = seen.clear()

    /** Why [file] (now with [text]) may not be edited, or null: it changed since it was seen, or (with [mustHaveRead]) was never seen. */
    fun refusal(file: Path, text: String, shown: String, mustHaveRead: Boolean): String? {
        val before = seen[file.toAbsolutePath().normalize()]
        return when {
            before == null && mustHaveRead -> "$shown was not read in this session. Read it first (read_file), then edit it."
            before != null && before != hash(text) -> "$shown changed since you last read it (by you, another program or the user). Read it again (read_file), then edit it."
            else -> null
        }
    }

    private fun hash(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }.take(24)

    companion object {
        /** Writes [text] to [file] atomically (a temporary file in the same folder, then a move) and keeps the permissions of the file that was there. */
        fun writeAtomic(file: Path, text: String) {
            val parent = file.toAbsolutePath().parent
            Files.createDirectories(parent)
            val tmp = Files.createTempFile(parent, ".arcana-", ".tmp")
            try {
                Files.writeString(tmp, text)
                if (Files.exists(file)) runCatching { Files.setPosixFilePermissions(tmp, Files.getPosixFilePermissions(file)) }
                Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            } catch (e: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            } finally {
                Files.deleteIfExists(tmp)
            }
        }
    }
}
