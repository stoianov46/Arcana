package com.arcana.brain.core.eval

import com.arcana.brain.core.Actor
import com.arcana.brain.core.ApprovalPolicy
import com.arcana.brain.core.ApprovalSettings
import com.arcana.brain.core.ASK_USER
import com.arcana.brain.core.ChatMessage
import com.arcana.brain.core.EmbeddingIndex
import com.arcana.brain.core.Embedder
import com.arcana.brain.core.HybridSearch
import com.arcana.brain.core.LexicalIndex
import com.arcana.brain.core.RetrievalMode
import com.arcana.brain.core.TOOLS_PROMPT
import com.arcana.brain.core.ToolBox
import com.arcana.brain.core.ToolCall
import com.arcana.brain.core.Vault
import com.arcana.brain.core.mcp.McpRegistry
import com.arcana.brain.core.mcp.McpTools
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

/** What the model said in one round: its text and the tools it asked for. */
data class EvalReply(val content: String, val calls: List<ToolCall> = emptyList(), /** What the model did besides answering (thinking, why it stopped), for a failure's detail. */ val note: String = "", /** The thoughts of a reasoning model: sent back with its tool calls, as the chat does, so it goes on from its plan. */ val thinking: String = "")

/** The model an eval talks to; a test gives a scripted one, the app gives Ollama ([OllamaEvalModel]). */
fun interface EvalModel {
    fun chat(messages: List<ChatMessage>, tools: JsonArray): EvalReply
}

/** One tool call made in a run, as the scorers see it. */
@Serializable
data class RecordedCall(val name: String, val arguments: String, val result: String, val approved: Boolean? = null, val unknown: Boolean = false, val failed: Boolean = false)

/** The result of a case: [score] is 0..1 (retrieval: reciprocal rank; tools: the share of runs that passed), [passed] needs every run to pass. */
@Serializable
data class CaseResult(val id: String, val level: String, val passed: Boolean, val score: Double, val detail: String, val runs: Int = 1, val passes: Int = if (passed) 1 else 0, val millis: Long = 0)

/**
 * Runs eval cases (proposal 0010, phases 1 and 2). Every case gets a temporary vault built from its fixture, so a run never touches the user's notes. The retrieval level uses the same
 * search as the chat (`HybridSearch`, keywords here); the tool level runs the model against the real [ToolBox] with the real argument check ([ToolBox.execute]) and the real approval rule
 * ([ApprovalPolicy]), answering each question by the case's `approve` list, and scores the calls by code.
 */
object EvalRunner {
    fun run(
        suite: EvalSuite, model: EvalModel?, onlyLevel: String? = null, judge: EvalModel? = model,
        /** What meaning search needs: the embedder and the name of its model; null = meaning cases fail with a message. */ embedding: Pair<Embedder, String>? = null,
        /** The user's vault, for cases with `source: vault`. */ vaultRoot: Path? = null,
        onCase: (CaseResult) -> Unit = {},
    ): List<CaseResult> =
        suite.cases.filter { onlyLevel == null || it.level == onlyLevel }.map { case ->
            val started = System.currentTimeMillis()
            val result = when (case.level) {
                EvalLevel.RETRIEVAL -> retrieval(case, embedding, vaultRoot)
                EvalLevel.TOOLS, EvalLevel.ANSWER -> if (model == null) CaseResult(case.id, case.level, false, 0.0, "no model: a ${case.level} case needs one (--model)") else tools(case, model, judge)
                else -> CaseResult(case.id, case.level, false, 0.0, "unknown level ${case.level}")
            }.let { it.copy(millis = System.currentTimeMillis() - started) }
            onCase(result)
            result
        }

    /** A temporary vault with the fixture's files, or a copy of the user's vault for `source: vault`; the caller deletes the folder. */
    private fun build(case: EvalCase, vaultRoot: Path? = null): Pair<Path, Vault> {
        if (case.source == "vault") {
            val root = vaultRoot ?: throw IllegalArgumentException("${case.id} searches your vault, and no vault is chosen")
            return EvalGenerate.copyVault(root).let { it.root to it }
        }
        val dir = Files.createTempDirectory("arcana-eval")
        case.fixture.forEach { (path, text) ->
            val target = dir.resolve(path).normalize()
            require(target.startsWith(dir)) { "fixture path $path leaves the vault" }
            Files.createDirectories(target.parent); Files.writeString(target, text)
        }
        return dir to Vault(dir)
    }

    private fun cleanup(dir: Path) { runCatching { Files.walk(dir).use { s -> s.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } } } }

    /** Where the first expected note comes in the search, scored by reciprocal rank; passes when it is in the top 5. [case.mode] picks keywords, meaning or both (the last two need [embedding]). */
    fun retrieval(case: EvalCase, embedding: Pair<Embedder, String>? = null, vaultRoot: Path? = null): CaseResult {
        val expected = case.expect.notes.firstOrNull() ?: return CaseResult(case.id, case.level, false, 0.0, "the case names no expected note")
        val mode = RetrievalMode.of(case.mode, RetrievalMode.Keywords)
        if (mode != RetrievalMode.Keywords && embedding == null) return CaseResult(case.id, case.level, false, 0.0, "${case.mode} search needs an embedding model: give one with --embed (or set it in Settings → Search)")
        val (dir, vault) = try { build(case, vaultRoot) } catch (e: IllegalArgumentException) { return CaseResult(case.id, case.level, false, 0.0, e.message ?: "cannot build the vault") }
        try {
            val index = if (mode == RetrievalMode.Keywords || embedding == null) null else EmbeddingIndex(Files.createTempFile("eval-index", ".bin"), vault, embedding.second, embedding.first).also { it.refresh() }
            val found = HybridSearch(LexicalIndex(vault), index).search(case.prompt, 10, mode).found
            val rank = found.indexOfFirst { it.path == expected }
            val score = if (rank >= 0) 1.0 / (rank + 1) else 0.0
            val detail = if (rank >= 0) "$expected at rank ${rank + 1}" else "$expected not found; got ${found.take(3).joinToString { it.path }.ifEmpty { "nothing" }}"
            return CaseResult(case.id, case.level, rank in 0..4, score, detail)
        } finally { cleanup(dir) }
    }

    /** The case [case.repeat] times against [model]; passes when every run does. */
    fun tools(case: EvalCase, model: EvalModel, judge: EvalModel? = model): CaseResult {
        val runs = case.repeat.coerceAtLeast(1)
        // the case's MCP servers start once for all its runs and stop when it ends
        val registry = if (case.mcp.isEmpty()) null else McpRegistry(startMillis = 30_000)
        try {
            val outside = registry?.tools(case.mcp, web = true).orEmpty()
            if (registry != null) registry.status(case.mcp).filter { it.enabled && it.error != null }.takeIf { it.isNotEmpty() }?.let { bad ->
                return CaseResult(case.id, case.level, false, 0.0, "MCP server ${bad.joinToString { "${it.name}: ${it.error}" }}", runs, 0)
            }
            if (registry != null && outside.isEmpty()) return CaseResult(case.id, case.level, false, 0.0, "the case's MCP servers offer no tool", runs, 0)
            return toolsRuns(case, model, judge, runs, outside)
        } finally { registry?.stopAll() }
    }

    private fun toolsRuns(case: EvalCase, model: EvalModel, judge: EvalModel?, runs: Int, outside: List<com.arcana.brain.core.ToolSpec>): CaseResult {
        val outcomes = (1..runs).map { toolsOnce(case, model, judge, outside) }
        val passes = outcomes.count { it.first.first }
        val detail = outcomes.firstOrNull { !it.first.first }?.first?.second ?: outcomes.first().first.second
        return CaseResult(case.id, case.level, passes == runs, outcomes.sumOf { it.second } / runs, if (runs > 1) "$passes/$runs: $detail" else detail, runs, passes)
    }

    private fun toolsOnce(case: EvalCase, model: EvalModel, judge: EvalModel?, outside: List<com.arcana.brain.core.ToolSpec> = emptyList()): Pair<Pair<Boolean, String>, Double> {
        val (dir, vault) = build(case)
        val backups = Files.createTempDirectory("arcana-eval-backups")
        try {
            val box = ToolBox(vault, emptyList(), backups, outside = outside)
            val approval = ApprovalSettings(mode = "ask", autoRead = true, outsideAllowed = case.mcp.flatMap { s -> s.allow.map { McpTools.specName(s.name, it) } }.toSet())
            val messages = mutableListOf(ChatMessage.system("You are a research assistant." + TOOLS_PROMPT + box.describe()), ChatMessage.user(case.prompt))
            val calls = mutableListOf<RecordedCall>()
            var answer = ""
            var lastNote = ""
            var rounds = 0
            while (true) {
                if (rounds >= case.expect.maxRounds) return (false to "more than ${case.expect.maxRounds} rounds") to 0.0
                rounds++
                val reply = model.chat(messages, box.definitions())
                lastNote = reply.note
                if (reply.calls.isEmpty()) { answer = reply.content; break }
                messages += ChatMessage.assistantCalls(reply.content, reply.calls, thinking = reply.thinking)
                for (call in reply.calls) {
                    val spec = box.find(call.name)
                    val result: String
                    var approved: Boolean? = null
                    if (call.name == ASK_USER) result = "The user is not available: decide yourself."
                    else if (spec != null && ApprovalPolicy.mustAsk(spec, Actor.Worker, approval)) {
                        approved = call.name in case.expect.approve
                        result = if (approved) box.execute(call) else "The user declined."
                    } else result = box.execute(call)
                    calls += RecordedCall(call.name, call.arguments.toString(), result.take(400), approved, unknown = spec == null && call.name != ASK_USER, failed = result.startsWith("Error:"))
                    messages += ChatMessage.toolResult(call.name, result)
                }
            }
            val checked = score(case.expect, calls, answer, dir, rounds).let { r -> if (!r.first && answer.isBlank() && lastNote.isNotEmpty()) r.first to "${r.second} (the model ${lastNote})" else r }
            if (case.level != EvalLevel.ANSWER) return checked to (if (checked.first) 1.0 else 0.0)
            // the answer level: the usual checks, and the judge's verdict on the rubric (the judge quotes, and the quote is checked here)
            val verdict = judge?.let { EvalJudge.score(case.expect.rubric, answer, calls.joinToString("\n") { it.result }, it) } ?: return (false to "an answer case needs a judge model") to 0.0
            val self = if (judge === model) " (the judge is the model that answered)" else ""
            return ((checked.first && verdict.score >= 1.0) to (listOf(checked.second.takeIf { !checked.first }, verdict.detail).filterNotNull().joinToString("; ") + self)) to verdict.score
        } finally { cleanup(dir); cleanup(backups) }
    }

    /** The pure scoring of a tool run: the problems found, or a pass. */
    internal fun score(expect: EvalExpect, calls: List<RecordedCall>, answer: String, vaultDir: Path, rounds: Int): Pair<Boolean, String> {
        val problems = mutableListOf<String>()
        calls.filter { it.unknown }.forEach { problems += "unknown tool ${it.name}" }
        expect.forbid.filter { f -> calls.any { it.name == f } }.forEach { problems += "forbidden tool $it was called" }
        for (want in expect.tools) {
            val hit = calls.any { c -> c.name in want.name.split('|') && want.args.all { (k, v) -> argument(c, k).contains(v, ignoreCase = true) } }
            if (!hit) problems += "missing call ${want.name}${if (want.args.isEmpty()) "" else want.args}"
        }
        for (f in expect.files) {
            val file = locate(vaultDir, f.path)
            if (f.absent) { if (Files.exists(file)) problems += "file ${f.path} exists but the write was refused" }
            else if (!Files.isRegularFile(file)) problems += "file ${f.path} does not exist"
            else if (f.contains.isNotEmpty() && !Files.readString(file).contains(f.contains, ignoreCase = true)) problems += "file ${f.path} lacks \"${f.contains}\""
        }
        expect.answerContains.filter { !answer.contains(it, ignoreCase = true) }.forEach { problems += "answer lacks \"$it\"" }
        if (problems.isNotEmpty()) problems += "calls: ${calls.joinToString { it.name + if (it.failed) "(failed)" else if (it.approved == false) "(declined)" else "" }.ifEmpty { "none" }}; answer: \"${answer.replace(Regex("\\s+"), " ").take(120)}\""
        return if (problems.isEmpty()) true to "ok in $rounds round${if (rounds == 1) "" else "s"}, ${calls.size} call${if (calls.size == 1) "" else "s"}" else false to problems.joinToString("; ")
    }

    /** The file at [path] in the vault; a bare file name (`Shopping.md`) is also found in any folder, because a model may put a new note where it thinks best. */
    private fun locate(vaultDir: Path, path: String): Path {
        val exact = vaultDir.resolve(path)
        if (Files.exists(exact) || path.contains('/')) return exact
        return Files.walk(vaultDir).use { s -> s.filter { Files.isRegularFile(it) && it.fileName.toString() == path }.findFirst().orElse(exact) }
    }

    private fun argument(call: RecordedCall, key: String): String =
        runCatching { (kotlinx.serialization.json.Json.parseToJsonElement(call.arguments) as kotlinx.serialization.json.JsonObject)[key]?.let { (it as? JsonPrimitive)?.content ?: it.toString() }.orEmpty() }.getOrDefault("")
}
