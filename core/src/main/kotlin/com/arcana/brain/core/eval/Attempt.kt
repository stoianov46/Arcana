package com.arcana.brain.core.eval

import com.arcana.brain.core.ChatMessage
import kotlinx.serialization.Serializable

/** What the completion gate counted in a skill case (copied from [com.arcana.brain.core.SkillRun] when the attempt ended). */
@Serializable
data class SkillTally(val done: Int, val total: Int, val skipped: Int, val nudges: Int, val summary: String? = null)

/**
 * One attempt of a case, everything that happened and nothing that was judged (proposal 0021): the conversation, the tool calls, the answer, the flags the loop raised, and the files as
 * they were when the model stopped. Grading ([EvalGrader]) reads only this, so an attempt can be graded again after a check changes, with no model asked.
 */
@Serializable
data class AttemptRecord(
    /** `<variant>/<ask>/<harness>/<slot>`: see [AttemptStore]. Blank until it is stored. */
    val id: String = "",
    val suite: String = "",
    val caseId: String,
    val ask: String,
    val slot: Int,
    val at: String,
    val harness: String = "",
    /** The whole conversation, the system message first and the final answer (if any) last. */
    val messages: List<ChatMessage>,
    val calls: List<RecordedCall>,
    val answer: String,
    /** What the tools gave back in full, for the judge. */
    val sources: String = "",
    val rounds: Int,
    val overBudget: Boolean = false,
    val emptyRetries: Int = 0,
    val contextFull: Boolean = false,
    /** Why the loop guard spoke, in words (blank when it did not). */
    val loopNote: String = "",
    /** The model's last note (how much it thought, why it stopped). */
    val lastNote: String = "",
    val skill: SkillTally? = null,
    /** The files of the case folder when the model stopped, before any check ran: path → text. A file that is binary or too big is `"\u0000sha256:<hex>"`. */
    val workspace: Map<String, String> = emptyMap(),
    /** True when the snapshot left files out ([Workspace.LIMIT]): a `check` cannot be graded again offline. */
    val workspaceCut: Boolean = false,
    val tokens: Long = 0,
    val genTokens: Long = 0,
    val modelMillis: Long = 0,
    val requests: Int = 0,
    val replayed: Int = 0,
)

/** The files of a case folder as text, and back (proposal 0021): what an [AttemptRecord] keeps so its `files` and `check` expectations can be graded again later. */
object Workspace {
    /** At most this much text per attempt; more is left out and the record says so. */
    const val LIMIT = 4_000_000
    const val FILE_LIMIT = 512_000
    private val SKIP = setOf(".git", "__pycache__", "node_modules", ".venv", ".home")
    const val BINARY = "\u0000sha256:"

    fun snapshot(dir: java.nio.file.Path): Pair<Map<String, String>, Boolean> {
        val out = sortedMapOf<String, String>(); var size = 0L; var cut = false
        java.nio.file.Files.walk(dir).use { s ->
            s.filter { java.nio.file.Files.isRegularFile(it) }.sorted().forEach { p ->
                val rel = dir.relativize(p).toString().replace('\\', '/')
                if (rel.split('/').any { it in SKIP }) return@forEach
                val bytes = java.nio.file.Files.readAllBytes(p)
                val text = runCatching { java.nio.charset.StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString() }.getOrNull()
                val value = if (text == null || bytes.size > FILE_LIMIT) BINARY + CaseKeys.sha(String(bytes, Charsets.ISO_8859_1)) else text
                if (size + value.length > LIMIT) { cut = true; return@forEach }
                size += value.length; out[rel] = value
            }
        }
        return out to cut
    }

    /** Writes [files] into [dir] (a new, empty temporary folder). Files kept only as a hash are written empty: a check that reads them cannot be trusted, which [AttemptRecord.workspaceCut] or [hasBinary] says. */
    fun restore(files: Map<String, String>, dir: java.nio.file.Path) {
        files.forEach { (rel, text) ->
            val target = dir.resolve(rel).normalize()
            require(target.startsWith(dir)) { "workspace path $rel leaves the folder" }
            java.nio.file.Files.createDirectories(target.parent)
            java.nio.file.Files.writeString(target, if (text.startsWith(BINARY)) "" else text)
        }
    }

    fun hasBinary(files: Map<String, String>) = files.values.any { it.startsWith(BINARY) }
}

/** Where the attempts of a run go as they finish (proposal 0021, phase 2 stores them); returns the id it stored the record under, blank when it kept nothing. */
fun interface EvalRecorder { fun record(a: AttemptRecord): String }

/** What one attempt spent (an [AttemptRecord] keeps its own numbers; the case's [Spend] adds them up). */
class AttemptSpend { var tokens = 0L; var genTokens = 0L; var modelMillis = 0L; var requests = 0; var replayed = 0
    fun add(r: EvalReply) { tokens += r.tokens; genTokens += r.genTokens; modelMillis += r.millis; requests++; if (r.replayed) replayed++ } }
