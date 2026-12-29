package com.arcana.brain.core

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Git without a shell (arguments as a list, so nothing in them is ever interpreted), and the checkpoint around a command (proposal 0016, phase 5). The file tools are noted in the [ChangeJournal] one by one, but
 * `run_command` can change any file (a formatter, `sed -i`, a build that rewrites a lockfile). In a git repository a snapshot is taken before the command (`git stash create`: a commit of the working tree that
 * touches nothing, or HEAD when the tree is clean) and the files that differ afterwards are noted, so `/undo` can put them back. Nothing is ever overwritten that changed since the command left it.
 */
object Git {
    /** Runs `git [args]` in [dir]; the exit code and the output (null when git cannot be started or does not finish). */
    fun run(dir: Path, args: List<String>, seconds: Long = 20): Pair<Int, String>? = try {
        val p = ProcessBuilder(listOf("git", "--no-pager") + args).directory(dir.toFile()).redirectErrorStream(true).redirectInput(ProcessBuilder.Redirect.from(java.io.File("/dev/null"))).start()
        val buf = java.io.ByteArrayOutputStream()
        val reader = Thread { runCatching { p.inputStream.copyTo(buf) } }.apply { isDaemon = true; start() }
        if (!p.waitFor(seconds, TimeUnit.SECONDS)) { p.destroyForcibly(); null } else { reader.join(1_000); p.exitValue() to buf.toString(Charsets.UTF_8) }
    } catch (e: Exception) { null }

    /** The top folder of the repository [dir] is in, or null. */
    fun top(dir: Path): Path? = run(dir, listOf("rev-parse", "--show-toplevel"), 5)?.takeIf { it.first == 0 }?.second?.trim()?.takeIf { it.isNotEmpty() }?.let { Path.of(it) }

    fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }.take(24)

    /** The hash of the file at [rel] in [repo], or null when it does not exist. */
    fun hashOf(repo: Path, rel: String): String? = repo.resolve(rel).takeIf { Files.isRegularFile(it) }?.let { runCatching { sha(Files.readAllBytes(it)) }.getOrNull() }

    /** The paths (relative to [repo]) that differ from HEAD, new files included, up to [limit] (null when there are more or git failed). */
    fun changedPaths(repo: Path, limit: Int = 3_000): Set<String>? {
        val r = run(repo, listOf("status", "--porcelain=v1", "-z", "--untracked-files=all"), 15)?.takeIf { it.first == 0 } ?: return null
        val out = LinkedHashSet<String>()
        val parts = r.second.split('\u0000')
        var i = 0
        while (i < parts.size) {
            val e = parts[i]
            if (e.length > 3) { out += e.substring(3); if (e[0] == 'R' || e[0] == 'C') i++ }
            i++
        }
        return out.takeIf { it.size <= limit }
    }

    /** What `git [args]` prints in [dir], without its warnings; null when it fails or does not finish. For output that is parsed. */
    fun output(dir: Path, args: List<String>, seconds: Long = 5): String? = try {
        val p = ProcessBuilder(listOf("git", "--no-pager", "--no-optional-locks") + args).directory(dir.toFile())
            .redirectError(ProcessBuilder.Redirect.DISCARD).redirectInput(ProcessBuilder.Redirect.from(java.io.File("/dev/null"))).start()
        val buf = java.io.ByteArrayOutputStream()
        val reader = Thread { runCatching { p.inputStream.copyTo(buf) } }.apply { isDaemon = true; start() }
        if (!p.waitFor(seconds, TimeUnit.SECONDS)) { p.destroyForcibly(); null } else { reader.join(1_000); if (p.exitValue() == 0) buf.toString(Charsets.UTF_8) else null }
    } catch (e: Exception) { null }

    /** The content of [rel] as of [commit], or null. */
    fun show(repo: Path, commit: String, rel: String): ByteArray? = try {
        val p = ProcessBuilder("git", "--no-pager", "show", "$commit:$rel").directory(repo.toFile()).redirectErrorStream(false).start()
        val bytes = p.inputStream.readBytes()
        if (p.waitFor(15, TimeUnit.SECONDS) && p.exitValue() == 0) bytes else null
    } catch (e: Exception) { null }
}

class GitCheckpoint internal constructor(val repo: Path, val commit: String, private val before: Map<String, String?>) {
    /** Notes in [journal] what [command] changed since this checkpoint was taken; returns the changed paths (empty when nothing changed or git failed). */
    fun record(command: String, journal: ChangeJournal): List<String> {
        val after = Git.changedPaths(repo) ?: return emptyList()
        val touched = ArrayList<ChangeJournal.Touched>()
        for (rel in (after + before.keys).toSortedSet()) {
            val was = if (rel in before) before[rel] else Git.show(repo, commit, rel)?.let { Git.sha(it) }
            val now = Git.hashOf(repo, rel)
            if (was == now) continue
            val inCommit = Git.show(repo, commit, rel) != null
            val how = when {
                inCommit -> ChangeJournal.Restore.FromCommit
                rel !in before -> ChangeJournal.Restore.DeleteNew
                else -> ChangeJournal.Restore.None
            }
            touched += ChangeJournal.Touched(rel, now, how)
            if (touched.size >= 200) break
        }
        if (touched.isEmpty()) return emptyList()
        journal.add(ChangeJournal.Change(repo, ChangeJournal.Kind.Command, "run_command", null, 0, null, command = command, commit = commit, touched = touched))
        return touched.map { it.rel }
    }

    companion object {
        /** A checkpoint of the repository that [dir] is in, or null (not a repository, git missing, a huge tree, nothing to anchor to). */
        fun take(dir: Path): GitCheckpoint? {
            val repo = Git.top(dir) ?: return null
            val changed = Git.changedPaths(repo) ?: return null
            val stash = Git.run(repo, listOf("stash", "create"), 20)?.takeIf { it.first == 0 }?.second?.trim().orEmpty()
            val commit = stash.ifEmpty { Git.run(repo, listOf("rev-parse", "HEAD"), 5)?.takeIf { it.first == 0 }?.second?.trim().orEmpty() }
            if (commit.isEmpty()) return null
            return GitCheckpoint(repo, commit, changed.associateWith { Git.hashOf(repo, it) })
        }
    }
}
