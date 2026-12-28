package com.arcana.brain.core

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class GitToolsTest {
    private val hasGit = runCatching { ProcessBuilder("git", "--version").redirectErrorStream(true).start().waitFor() == 0 }.getOrDefault(false)
    private fun call(name: String, vararg args: Pair<String, Any>) = ToolCall(ToolFunction(name, buildJsonObject {
        args.forEach { (k, v) -> if (v is List<*>) put(k, JsonArray(v.map { JsonPrimitive(it.toString()) })) else put(k, JsonPrimitive(v.toString())) }
    }))

    private fun repo(): Path {
        val d = Files.createTempDirectory("arcana-git")
        fun git(vararg a: String) = Git.run(d, listOf("-c", "user.name=t", "-c", "user.email=t@t", "-c", "commit.gpgsign=false") + a)!!
        git("init", "-q"); Files.writeString(d.resolve("a.txt"), "one\n"); git("add", "-A"); git("commit", "-q", "-m", "first")
        return d
    }

    @Test
    fun gitCommitAlwaysAsksCommitsOnlyWhatIsListedAndLeavesSecretsOut() {
        if (!hasGit) return
        val d = repo()
        Git.run(d, listOf("config", "user.name", "t")); Git.run(d, listOf("config", "user.email", "t@t")); Git.run(d, listOf("config", "commit.gpgsign", "false"))
        Files.writeString(d.resolve("a.txt"), "two\n"); Files.writeString(d.resolve("b.txt"), "b\n"); Files.writeString(d.resolve(".env"), "T=1\n")
        val box = ToolBox(Vault(d), emptyList(), d.resolve(".b"), project = d)
        val spec = box.find("git_commit")!!
        assertTrue(ApprovalPolicy.mustAsk(spec, Actor.Worker, ApprovalSettings(mode = "auto", autoRead = true, autoShell = true)), "asks in every mode")
        assertTrue(box.execute(call("git_commit", "message" to "x", "files" to listOf(".env"))).startsWith("Error:"), "a secret file is refused")
        val one = box.execute(call("git_commit", "message" to "Change a", "files" to listOf("a.txt")))
        assertTrue(one.startsWith("Committed") && "Change a" in one && "Not pushed" in one, one)
        assertTrue(Git.run(d, listOf("status", "--short"))!!.second.contains("b.txt"), "b.txt stays uncommitted")
        val all = box.execute(call("git_commit", "message" to "Rest"))
        assertTrue(all.startsWith("Committed") && ".env" in all, all)
        assertTrue(Git.run(d, listOf("ls-files"))!!.second.lines().none { it == ".env" }, "the secret was never added")
        assertTrue(box.execute(call("git_commit", "message" to "Nothing")).startsWith("git commit failed"))
    }

    @Test
    fun aCommandThatChangesFilesIsCheckpointedAndUndoPutsThemBack() {
        if (!hasGit) return
        val d = repo()
        Files.writeString(d.resolve("keep.txt"), "mine\n")
        val journal = ChangeJournal()
        val cp = assertNotNull(GitCheckpoint.take(d))
        Files.writeString(d.resolve("a.txt"), "changed by a formatter\n")
        Files.writeString(d.resolve("made.txt"), "new\n")
        val changed = cp.record("sed -i s/one/two/ a.txt", journal)
        assertEquals(setOf("a.txt", "made.txt"), changed.toSet(), "keep.txt was untracked before and unchanged")
        val report = journal.undo(1).joinToString("\n")
        assertTrue("restored" in report, report)
        assertEquals("one\n", Files.readString(d.resolve("a.txt")))
        assertTrue(!Files.exists(d.resolve("made.txt")))
        assertEquals("mine\n", Files.readString(d.resolve("keep.txt")))
    }

    @Test
    fun aFileEditedAfterTheCommandIsNeverOverwrittenByUndo() {
        if (!hasGit) return
        val d = repo()
        val journal = ChangeJournal()
        val cp = assertNotNull(GitCheckpoint.take(d))
        Files.writeString(d.resolve("a.txt"), "by the command\n")
        cp.record("fmt", journal)
        Files.writeString(d.resolve("a.txt"), "typed by the user\n")
        val report = journal.undo(1).joinToString("\n")
        assertTrue("changed since" in report, report)
        assertEquals("typed by the user\n", Files.readString(d.resolve("a.txt")))
    }

    @Test fun theCoAuthorLineEndsTheMessageOnce() {
        val two = trailerLines(DEFAULT_GIT_TRAILER, "qwen4:35b")
        assertEquals("Co-authored-by: Arcana <arcana@local>\nModel: qwen4:35b", two)
        assertEquals("fix: a\n\n$two", withTrailer("fix: a", two))
        assertEquals("fix: a\n\n$two", withTrailer("fix: a\n\n$two", two), "not added twice")
        assertEquals("fix: a\n\n$two", withTrailer("fix: a\n\nCo-authored-by: Arcana <arcana@local>", two), "only the missing line")
        val line = "Co-authored-by: Arcana <arcana@local>"
        assertEquals("fix: a\n\n$line", withTrailer("fix: a", line))
        assertEquals("a\n\nbody", withTrailer("a\n\nbody", ""))
        assertEquals("a\n\nSigned-off-by: K <k@x>\n$line", withTrailer("a\n\nSigned-off-by: K <k@x>", line))
        assertEquals("a\n\n$line", withTrailer("a\n\n$line", line.lowercase()).replace(line.lowercase(), line))
    }
}
