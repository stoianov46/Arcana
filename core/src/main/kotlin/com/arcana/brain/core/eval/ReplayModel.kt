package com.arcana.brain.core.eval

import com.arcana.brain.core.ChatMessage
import com.arcana.brain.core.ToolCall
import com.arcana.brain.core.ToolFunction
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A model reply as kept by [ReplayModel] (its text and calls carry placeholders for the attempt's temporary folders, see [RequestNormaliser]). */
@Serializable
data class StoredReply(val content: String, val calls: List<ToolCall> = emptyList(), val note: String = "", val thinking: String = "", val tokens: Long = 0, val genTokens: Long = 0, val genMillis: Long = 0, val contextFull: Boolean = false, val millis: Long = 0)

/**
 * The model's replies kept on disk and given back for the same request (proposal 0021): `<vault>/.arcana/evals/replay/<variant>/<kk>/<key>.json`, where the key is the attempt slot, the
 * messages and the tools offered. A kept reply is a real sample of what this model, with these weights and this setup, answers to exactly this request, so giving it back for the same
 * slot is as good as asking again. A different slot is a different sample, so attempts stay independent. The first request that differs (a changed prompt, a tool result that came out
 * differently) goes to [inner], and so does everything after it in that attempt.
 *
 * Only for attempts (slot > 0): the judge and other helpers are never replayed (the judge asks twice on a bad answer, and a replay would give the same bad answer).
 *
 * What the key holds is what the model is sent, not what Arcana remembers: the role, the text, the tool's name, the calls and the thoughts that go back with them; times a message was
 * made are left out. The temporary folders of the attempt are replaced by placeholders ([RequestNormaliser]) in what the tools returned and in what the model wrote.
 */
class ReplayModel(
    private val inner: EvalModel, private val folder: Path, private val read: Boolean = true, private val normaliser: RequestNormaliser = RequestNormaliser(),
    /** Requests asked of [inner] and requests answered from disk, counted over every view of this model ([forAttempt]). */
    val asked: AtomicInteger = AtomicInteger(), val replayed: AtomicInteger = AtomicInteger(),
) : EvalModel {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    /** The hit rate as `412 of 497 requests (83%)`; `0 of 0 requests` when nothing was asked. */
    fun hitRate(): String {
        val a = asked.get(); val r = replayed.get(); val n = a + r
        return "$r of $n requests" + if (n > 0) " (${Math.round(r * 100.0 / n)}%)" else ""
    }

    override fun forAttempt(normaliser: RequestNormaliser): EvalModel = ReplayModel(inner, folder, read, normaliser, asked, replayed)

    override fun chat(messages: List<ChatMessage>, tools: JsonArray): EvalReply = inner.chat(messages, tools)

    override fun chat(messages: List<ChatMessage>, tools: JsonArray, slot: Int): EvalReply {
        if (slot <= 0) return inner.chat(messages, tools, slot)
        val key = key(messages, tools, slot, normaliser)
        val file = folder.resolve(key.take(2)).resolve("$key.json")
        if (read && Files.isRegularFile(file)) {
            runCatching { json.decodeFromString(StoredReply.serializer(), Files.readString(file)) }.getOrNull()?.let { replayed.incrementAndGet(); return restored(it) }
        }
        val started = System.nanoTime()
        val reply = inner.chat(messages, tools, slot)
        asked.incrementAndGet()
        val timed = if (reply.millis > 0) reply else reply.copy(millis = (System.nanoTime() - started) / 1_000_000)
        runCatching {
            Files.createDirectories(file.parent)
            val part = file.resolveSibling(file.fileName.toString() + ".part")
            Files.writeString(part, json.encodeToString(StoredReply.serializer(), kept(timed)))
            try { Files.move(part, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE) }
            catch (e: java.nio.file.AtomicMoveNotSupportedException) { Files.move(part, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING) }
        }
        return timed
    }

    private fun kept(r: EvalReply) = StoredReply(normaliser.keep(r.content), r.calls.map { c -> c.mapStrings(normaliser::keep) }, r.note, normaliser.keep(r.thinking), r.tokens, r.genTokens, r.genMillis, r.contextFull, r.millis)
    private fun restored(s: StoredReply) = EvalReply(normaliser.restore(s.content), s.calls.map { c -> c.mapStrings(normaliser::restore) }, s.note, normaliser.restore(s.thinking), s.tokens, s.genTokens, s.genMillis, s.contextFull, millis = s.millis, replayed = true)

    companion object {
        private fun ToolCall.mapStrings(f: (String) -> String) = ToolCall(ToolFunction(name, JsonObject(arguments.mapValues { (_, v) -> mapJson(v, f) })))
        private fun mapJson(e: JsonElement, f: (String) -> String): JsonElement = when {
            e is JsonPrimitive && e.isString -> JsonPrimitive(f(e.content))
            e is JsonObject -> JsonObject(e.mapValues { (_, v) -> mapJson(v, f) })
            e is JsonArray -> JsonArray(e.map { mapJson(it, f) })
            else -> e
        }

        /** The request's identity: the slot, every message as the model is sent it (normalised), and the tools offered. */
        fun key(messages: List<ChatMessage>, tools: JsonArray, slot: Int, normaliser: RequestNormaliser = RequestNormaliser()): String {
            val text = StringBuilder("slot ").append(slot).append('\n')
            for (m in messages) {
                // the model's own words and calls carry the attempt's folders too (it copies a path from a result): they are replaced, never the times
                val body = normaliser.text(m.role, m.content)
                text.append(m.role).append('|').append(m.toolName.orEmpty()).append('|').append(body).append('|')
                m.toolCalls.forEach { c -> text.append(c.name).append(normaliser.keep(c.arguments.toString())).append(';') }
                if (m.role == "assistant" && m.toolCalls.isNotEmpty()) text.append('|').append(normaliser.keep(m.thinking))
                text.append('\n')
            }
            return CaseKeys.sha(text.append(tools.toString()).toString())
        }

        /** `<vault>/.arcana/evals/replay/<variant>`; a vault whose scoring is out of date is swept first, so the sweep at the end of a run does not take what the run kept. */
        /** Deletes every kept reply (the variant folders are hashes, so they cannot be picked by model name); returns the files removed and the bytes freed. Attempts and runs are not touched. */
        fun clear(vaultRoot: Path): Pair<Int, Long> {
            val root = EvalCatalog.userFolder(vaultRoot).resolve("replay")
            if (!Files.isDirectory(root)) return 0 to 0L
            var files = 0; var bytes = 0L
            Files.list(root).use { it.toList() }.forEach { dir ->
                Files.walk(dir).use { s -> s.sorted(Comparator.reverseOrder()).toList() }.forEach { p -> if (Files.isRegularFile(p)) { files++; bytes += runCatching { Files.size(p) }.getOrDefault(0) }; runCatching { Files.deleteIfExists(p) } }
            }
            return files to bytes
        }

        fun folder(vaultRoot: Path, variant: String): Path { EvalCatalog.sweepOld(vaultRoot); return EvalCatalog.userFolder(vaultRoot).resolve("replay").resolve(variant) }
    }
}
