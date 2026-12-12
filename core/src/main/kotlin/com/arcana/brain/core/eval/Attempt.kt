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

/**
 * The kept attempts of a vault: `<vault>/.arcana/evals/attempts/<variant>/<ask>/<harness>/<slot>.json`. One file per attempt, written once and then only read. A rerun of the same case,
 * variant, harness and slot writes the same path. That is right: with the replay store it is the same sample, and without it the newer sample replaces the older one.
 */
class AttemptStore(private val folder: java.nio.file.Path, private val variant: String, private val harness: String, private val suite: String) : EvalRecorder {
    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = false }

    override fun record(a: AttemptRecord): String {
        val id = "$variant/${a.ask}/$harness/${a.slot}"
        val file = folder.resolve("$id.json")
        java.nio.file.Files.createDirectories(file.parent)
        val part = file.resolveSibling(file.fileName.toString() + ".part")
        java.nio.file.Files.writeString(part, json.encodeToString(AttemptRecord.serializer(), a.copy(id = id, suite = suite, harness = harness)))
        try { java.nio.file.Files.move(part, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE) }
        catch (e: java.nio.file.AtomicMoveNotSupportedException) { java.nio.file.Files.move(part, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING) }
        return id
    }

    companion object {
        /** The folder of kept attempts. A vault whose scoring is out of date is swept first ([EvalCatalog.sweepOld]), so a sweep that comes later in the run never removes the attempts this run just kept. */
        fun folder(vaultRoot: java.nio.file.Path): java.nio.file.Path { EvalCatalog.sweepOld(vaultRoot); return EvalCatalog.userFolder(vaultRoot).resolve("attempts") }

        fun load(vaultRoot: java.nio.file.Path, id: String): AttemptRecord? = runCatching {
            kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromString(AttemptRecord.serializer(), java.nio.file.Files.readString(folder(vaultRoot).resolve("$id.json")))
        }.getOrNull()

        /** The harness print without its build part: a new commit alone does not make attempts different. */
        fun harnessKey(harness: String): String = HarnessPrint.parse(harness)?.let { "${it.tools}${it.prompts}${it.limits}" } ?: "none"

        /**
         * Deletes the kept attempts that no saved run and no unsaved run (journal) refers to, and the folders left empty. Returns how many files went and the bytes freed. An attempt a screen
         * can show is never deleted: only those of runs the user deleted or threw away.
         */
        fun prune(vaultRoot: java.nio.file.Path): Pair<Int, Long> {
            val root = folder(vaultRoot)
            if (!java.nio.file.Files.isDirectory(root)) return 0 to 0L
            val referenced = HashSet<String>()
            EvalCatalog.store(vaultRoot)?.all()?.forEach { r -> r.results.forEach { referenced += it.attempts } }
            EvalCatalog.journal(vaultRoot)?.all()?.forEach { e -> e.results.forEach { referenced += it.attempts } }
            var files = 0; var bytes = 0L
            java.nio.file.Files.walk(root).use { s -> s.filter { java.nio.file.Files.isRegularFile(it) && it.toString().endsWith(".json") }.toList() }.forEach { f ->
                val id = root.relativize(f).toString().replace('\\', '/').removeSuffix(".json")
                if (id !in referenced) { bytes += java.nio.file.Files.size(f); java.nio.file.Files.deleteIfExists(f); files++ }
            }
            java.nio.file.Files.walk(root).use { s -> s.sorted(Comparator.reverseOrder()).filter { it != root && java.nio.file.Files.isDirectory(it) }.toList() }
                .forEach { d -> java.nio.file.Files.list(d).use { l -> if (!l.findAny().isPresent) java.nio.file.Files.deleteIfExists(d) } }
            return files to bytes
        }
    }
}

/** The variant of a run (proposal 0021): the model, its weights, the setup (reasoning, sampling, context, prompt) and the reasoning value really sent. Null when the weights are unknown: nothing is kept or replayed then. */
object EvalVariant {
    fun key(model: String, digest: String, setup: String, think: String): String? =
        if (digest.isBlank()) null else CaseKeys.sha(listOf(model, digest, setup.replace(Regex(" · parallel \\d+"), ""), think).joinToString("\n"))
}
