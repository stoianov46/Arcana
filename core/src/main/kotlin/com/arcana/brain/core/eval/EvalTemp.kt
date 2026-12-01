package com.arcana.brain.core.eval

import java.nio.file.Files
import java.nio.file.Path

/**
 * Where a run's temporary files go: one folder, `<system temp>/arcana-evals`, holding each case's temporary vault, its backups, a copy of the user's vault and a meaning index.
 * A run removes its own when it ends; what a run that was killed left behind is removed when the next run starts (after [STALE_HOURS]), and Settings → Storage shows and clears it.
 */
object EvalTemp {
    /** Leftovers older than this are a run that died (a live run's files are younger: it makes them as it goes). */
    const val STALE_HOURS = 24

    fun root(): Path = Path.of(System.getProperty("java.io.tmpdir")).resolve("arcana-evals").also { Files.createDirectories(it) }

    fun dir(prefix: String): Path = Files.createTempDirectory(root(), prefix)

    fun file(prefix: String, suffix: String): Path = Files.createTempFile(root(), prefix, suffix)

    /** Removes what is older than [STALE_HOURS] (or everything with 0); returns how many entries went. */
    fun sweep(hours: Int = STALE_HOURS, now: Long = System.currentTimeMillis()): Int {
        val root = runCatching { root() }.getOrNull() ?: return 0
        val limit = now - hours * 3_600_000L
        val old = runCatching { Files.list(root).use { s -> s.filter { runCatching { Files.getLastModifiedTime(it).toMillis() < limit || hours <= 0 }.getOrDefault(false) }.toList() } }.getOrDefault(emptyList())
        old.forEach { p -> runCatching { Files.walk(p).use { s -> s.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } } } }
        return old.size
    }
}
