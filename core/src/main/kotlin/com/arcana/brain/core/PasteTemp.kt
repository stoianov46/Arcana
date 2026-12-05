package com.arcana.brain.core

import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant

/**
 * Where pictures pasted from the clipboard are kept until they are sent or saved: one folder, `<system temp>/arcana-paste`, with a folder per running Arcana (`<process id>-<random>`).
 * Each file is removed when Arcana quits normally. What a crash or a kill left is removed by [sweep]: a folder whose Arcana is no longer running goes at once, so a second Arcana that
 * is still running never loses a picture that waits in an unsent message (age alone could not tell). Settings → Storage shows the size and clears it.
 */
object PasteTemp {
    /** Safety net against a process id that was given to something else: a folder this old goes even if its id is alive. */
    val MAX_AGE: Duration = Duration.ofDays(7)

    /** The pre-0.7 layout (`arcana-paste-<random>` straight in the temp folder): removed once it is this old. */
    private val LEGACY_AGE: Duration = Duration.ofDays(1)

    private fun tmp(): Path = Path.of(System.getProperty("java.io.tmpdir"))

    fun root(tmp: Path = tmp()): Path = tmp.resolve("arcana-paste")

    /** This run's own folder, made now. */
    fun newDir(tmp: Path = tmp()): Path {
        Files.createDirectories(root(tmp))
        return Files.createTempDirectory(root(tmp), "${ProcessHandle.current().pid()}-")
    }

    /**
     * Removes the folders of Arcanas that are gone (and anything older than [MAX_AGE], and legacy folders older than a day); returns how many folders went.
     * [alive] says whether a process id is running (a seam for tests).
     */
    fun sweep(tmp: Path = tmp(), now: Instant = Instant.now(), alive: (Long) -> Boolean = { pid -> ProcessHandle.of(pid).map { it.isAlive }.orElse(false) }): Int {
        var gone = 0
        fun remove(d: Path) { if (runCatching { Files.walk(d).use { s -> s.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } } }.isSuccess) gone++ }
        fun modified(d: Path): Instant = runCatching { Files.getLastModifiedTime(d).toInstant() }.getOrDefault(now)
        val root = root(tmp)
        if (Files.isDirectory(root)) runCatching {
            Files.newDirectoryStream(root).use { dirs ->
                for (d in dirs) {
                    if (!Files.isDirectory(d, java.nio.file.LinkOption.NOFOLLOW_LINKS)) continue
                    val pid = d.fileName.toString().substringBefore('-').toLongOrNull()
                    val old = modified(d).isBefore(now.minus(MAX_AGE))
                    if (pid == null || old || !alive(pid)) remove(d)
                }
            }
        }
        runCatching {
            Files.newDirectoryStream(tmp, "arcana-paste-*").use { dirs ->
                for (d in dirs) if (Files.isDirectory(d, java.nio.file.LinkOption.NOFOLLOW_LINKS) && modified(d).isBefore(now.minus(LEGACY_AGE))) remove(d)
            }
        }
        return gone
    }
}
