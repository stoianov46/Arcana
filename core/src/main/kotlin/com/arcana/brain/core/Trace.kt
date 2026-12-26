package com.arcana.brain.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/**
 * One step of a turn: a model round, a tool call, a wait for the user, a helper model (planner, Oracul, judge…), a compaction or a guard that stepped in. [parent] is the
 * span it belongs to (0 = the turn itself): a round's tool calls are its children. [millis] is the whole time, [waitMillis] the part spent waiting for the user's answer
 * (an approval dialog), so the model's and the tools' own time is `millis - waitMillis`. One line of a [TurnTrace].
 */
@Serializable
data class TraceSpan(
    val id: Int,
    val parent: Int = 0,
    val kind: String,
    val name: String,
    val start: Long,
    val millis: Long = 0,
    val status: String = TraceStatus.OK,
    val detail: String = "",
    val model: String = "",
    val tokensIn: Int = 0,
    val tokensOut: Int = 0,
    val waitMillis: Long = 0,
    /** A round: how long the prompt took to read and whether the cache was used ([RequestCache]). */
    val read: String = "",
)

/** The kinds of [TraceSpan]. */
object TraceKind {
    /** One request to the chat model (a round of the tool loop, or the final answer). */
    const val ROUND = "round"
    /** One tool call, toolbox or chat tool. */
    const val TOOL = "tool"
    /** Waiting for the user's answer to a dialog (an approval, a question). */
    const val WAIT = "wait"
    /** Another model at work for the turn: planner, analyst, Oracul, judge, controller, an advisor. */
    const val HELPER = "helper"
    /** The chat being summarized because the window is nearly full. */
    const val COMPACT = "compact"
    /** Something Arcana did to keep the turn on track: a loop warning, a repeat answered from memory, a fixed or refused argument, a retry. */
    const val GUARD = "guard"
}

/** The outcomes of a [TraceSpan] and of a [TurnTrace]. */
object TraceStatus {
    const val RUNNING = "running"
    const val OK = "ok"
    const val ERROR = "error"
    /** Arcana stopped it: a refused command or address, a refused argument, the loop guard. */
    const val BLOCKED = "blocked"
    /** The user said no. */
    const val DENIED = "denied"
    /** Answered from the turn's memory of an identical earlier call: nothing ran. */
    const val REPEAT = "repeat"
    const val CANCELLED = "cancelled"
}

/**
 * Everything one message of the user led to, as a tree of [spans] with timings and tokens: what Arcana shows in the Trace pane, `/traces` and Usage → Traces, and what
 * a bug report can carry (see [TraceFormat.markdown]). Kept with the chat ([TraceStore]); see docs/functionality.md ("Turn trace").
 */
@Serializable
data class TurnTrace(
    val chat: String,
    val turn: Int,
    val start: Long,
    val millis: Long = 0,
    val status: String = TraceStatus.RUNNING,
    val prompt: String = "",
    val model: String = "",
    val spans: List<TraceSpan> = emptyList(),
) {
    val tokensIn: Int get() = spans.sumOf { it.tokensIn }
    val tokensOut: Int get() = spans.sumOf { it.tokensOut }

    /** Time spent waiting for the user's answers: counted apart, so it does not look like a slow model. */
    val waitMillis: Long get() = spans.filter { it.kind == TraceKind.WAIT }.sumOf { it.millis }
    val rounds: Int get() = spans.count { it.kind == TraceKind.ROUND }
    val toolCalls: Int get() = spans.count { it.kind == TraceKind.TOOL }
    val problems: Int get() = spans.count { it.status == TraceStatus.ERROR || it.status == TraceStatus.BLOCKED || it.status == TraceStatus.DENIED }

    fun children(of: Int): List<TraceSpan> = spans.filter { it.parent == of }
}

/**
 * Records the turn under way. Thread-safe (the tool loop, the helpers and the screen read and write it from different threads); [onChange] is told after every change, so a
 * screen can redraw. A span is opened with [open] and closed with [close]; a moment with no length (a guard) is a [point]. [finish] ends the turn and returns it.
 */
class TraceRecorder(private val clock: () -> Long = System::currentTimeMillis) {
    var onChange: () -> Unit = {}

    private val lock = Any()
    private var turn: TurnTrace? = null
    private val spans = LinkedHashMap<Int, TraceSpan>()
    private var nextId = 1

    /** The round whose tool calls are being run: the parent of the tools and guards that follow it. */
    private var round = 0

    /** True between [begin] and [finish]. */
    val active: Boolean get() = synchronized(lock) { turn != null }

    /** Starts a turn of [chat] (its [number]: the how-manyth message of the user) for [prompt], answered by [model]. An unfinished earlier turn is dropped. */
    fun begin(chat: String, number: Int, prompt: String, model: String) {
        synchronized(lock) {
            turn = TurnTrace(chat, number, clock(), prompt = prompt.replace(Regex("\\s+"), " ").trim().take(PROMPT_CHARS), model = model)
            spans.clear(); nextId = 1; round = 0
        }
        onChange()
    }

    /** Opens a span; returns its id (0 when no turn is under way: the caller may pass it on, every call with 0 does nothing). [parent] null = the current round for tools and guards, the turn for the rest. */
    fun open(kind: String, name: String, detail: String = "", model: String = "", parent: Int? = null): Int {
        val id = synchronized(lock) {
            if (turn == null) return 0
            val id = nextId++
            val under = parent ?: if (kind == TraceKind.TOOL || kind == TraceKind.GUARD || kind == TraceKind.WAIT) round else 0
            spans[id] = TraceSpan(id, under, kind, name.take(NAME_CHARS), clock(), status = TraceStatus.RUNNING, detail = detail.take(DETAIL_CHARS), model = model)
            if (kind == TraceKind.ROUND) round = id
            id
        }
        onChange()
        return id
    }

    /** Closes span [id] with [status]; [detail], [tokensIn] and [tokensOut] replace what it had when given. */
    fun close(id: Int, status: String = TraceStatus.OK, detail: String? = null, tokensIn: Int? = null, tokensOut: Int? = null) {
        if (id == 0) return
        synchronized(lock) {
            val s = spans[id] ?: return
            spans[id] = s.copy(millis = clock() - s.start, status = status, detail = (detail ?: s.detail).take(DETAIL_CHARS), tokensIn = tokensIn ?: s.tokensIn, tokensOut = tokensOut ?: s.tokensOut)
        }
        onChange()
    }

    /** Changes what span [id] says (a helper's name and stage, a round's outcome); null leaves a field as it is. */
    fun describe(id: Int, detail: String? = null, model: String? = null, name: String? = null) {
        if (id == 0) return
        synchronized(lock) { val s = spans[id] ?: return; spans[id] = s.copy(detail = (detail ?: s.detail).take(DETAIL_CHARS), model = model ?: s.model, name = (name ?: s.name).take(NAME_CHARS)) }
        onChange()
    }

    /** What reading the prompt of round [id] cost. */
    fun read(id: Int, text: String) {
        if (id == 0) return
        synchronized(lock) { val s = spans[id] ?: return; spans[id] = s.copy(read = text) }
        onChange()
    }

    /** Adds tokens to span [id] (a helper's request ended; a round's exact counts came in). */
    fun addTokens(id: Int, tokensIn: Int, tokensOut: Int) {
        if (id == 0) return
        synchronized(lock) { val s = spans[id] ?: return; spans[id] = s.copy(tokensIn = s.tokensIn + tokensIn, tokensOut = s.tokensOut + tokensOut) }
        onChange()
    }

    /** A moment with no length: a guard that stepped in, under [parent] (null = the current round). */
    fun point(kind: String, name: String, status: String = TraceStatus.OK, detail: String = "", parent: Int? = null) {
        val id = open(kind, name, detail, parent = parent)
        if (id == 0) return
        synchronized(lock) { val s = spans[id] ?: return; spans[id] = s.copy(status = status) }
        onChange()
    }

    /** Runs [wait] (a dialog) as a [TraceKind.WAIT] span under [also] (the call that asks; 0 = the current round) and adds its length to [also]'s [TraceSpan.waitMillis]. */
    suspend fun <T> waiting(name: String, also: Int = 0, wait: suspend () -> T): T {
        val id = open(TraceKind.WAIT, name, parent = also.takeIf { it != 0 })
        val started = clock()
        try {
            return wait()
        } finally {
            close(id)
            if (also != 0) synchronized(lock) { val s = spans[also]; if (s != null) spans[also] = s.copy(waitMillis = s.waitMillis + (clock() - started)) }
        }
    }

    /** The innermost open span of [kind] (0 = none): where a helper's tokens go. */
    fun openOf(kind: String): Int = synchronized(lock) { spans.values.lastOrNull { it.kind == kind && it.status == TraceStatus.RUNNING }?.id ?: 0 }

    /** The current round (0 = none yet). */
    fun currentRound(): Int = synchronized(lock) { round }

    /** The turn as it is now; spans still running show their length so far. Null when no turn is under way. */
    fun snapshot(): TurnTrace? = synchronized(lock) {
        val t = turn ?: return null
        val now = clock()
        t.copy(millis = now - t.start, spans = spans.values.map { if (it.status == TraceStatus.RUNNING) it.copy(millis = now - it.start) else it })
    }

    /** Ends the turn with [status]; spans still open are closed with the same status when it is OK or ERROR, else as [TraceStatus.CANCELLED]. Returns the finished turn, or null when none was under way. */
    fun finish(status: String): TurnTrace? {
        val done = synchronized(lock) {
            val t = turn ?: return null
            val now = clock()
            val left = if (status == TraceStatus.OK || status == TraceStatus.ERROR) status else TraceStatus.CANCELLED
            val all = spans.values.map { if (it.status == TraceStatus.RUNNING) it.copy(millis = now - it.start, status = left) else it }
            turn = null
            spans.clear(); round = 0
            t.copy(millis = now - t.start, status = status, spans = all)
        }
        onChange()
        return done
    }

    companion object {
        const val PROMPT_CHARS = 200
        const val NAME_CHARS = 80
        const val DETAIL_CHARS = 300
    }
}

/**
 * The traces of a chat, one JSON line per turn, in `chats/traces/<chat id>.jsonl` next to the chat itself: deleting the chat deletes them ([ChatStore.delete]). At most
 * [KEEP] turns per chat are kept (older ones are dropped when the file is written again).
 */
class TraceStore(val dir: Path = ChatStore.defaultDir().resolve(FOLDER)) {
    private val json = Json { ignoreUnknownKeys = true }

    fun file(chat: String): Path = dir.resolve("$chat.jsonl")

    /** Adds [trace] to its chat's file; a turn already there with the same number is replaced (a reply that came back later, a turn finished again). */
    fun save(trace: TurnTrace) {
        Files.createDirectories(dir)
        val earlier = load(trace.chat)
        if (earlier.none { it.turn == trace.turn } && earlier.size < KEEP) {
            Files.writeString(file(trace.chat), json.encodeToString(TurnTrace.serializer(), trace) + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND)
            return
        }
        val all = (earlier.filter { it.turn != trace.turn } + trace).sortedBy { it.start }.takeLast(KEEP)
        Files.writeString(file(trace.chat), all.joinToString("") { json.encodeToString(TurnTrace.serializer(), it) + "\n" })
    }

    /** The turns of [chat], oldest first; a line that cannot be read is skipped. */
    fun load(chat: String): List<TurnTrace> {
        val f = file(chat)
        if (!Files.isRegularFile(f)) return emptyList()
        return runCatching { Files.readAllLines(f) }.getOrDefault(emptyList()).mapNotNull { line ->
            if (line.isBlank()) null else runCatching { json.decodeFromString(TurnTrace.serializer(), line) }.getOrNull()
        }
    }

    /** The turns of every chat, newest first, at most [limit]: Usage → Traces. */
    fun recent(limit: Int = 200): List<TurnTrace> {
        if (!Files.isDirectory(dir)) return emptyList()
        val chats = Files.list(dir).use { s -> s.filter { it.fileName.toString().endsWith(".jsonl") }.toList() }
        return chats.flatMap { load(it.fileName.toString().removeSuffix(".jsonl")) }.sortedByDescending { it.start }.take(limit)
    }

    fun delete(chat: String) {
        Files.deleteIfExists(file(chat))
    }

    companion object {
        const val FOLDER = "traces"
        const val KEEP = 100
    }
}

/** One row of a drawn trace: how deep it sits, its text, and its status (for the colour). */
/** One row of the tree: its [text] without a mark (the screen and Markdown put [TraceFormat.glyph] or a model's icon in front), and the [model] that ran it (the turn's own when the span names none). */
data class TraceRow(val depth: Int, val text: String, val status: String, val kind: String, val model: String = "", /** The step's detail, which is also the end of [text] (the screen puts it on its own lines when the row is too wide). */ val detail: String = "")

/** A [TurnTrace] as text: the rows of the tree for the screen, and Markdown for a bug report. Pure, so it is tested. */
object TraceFormat {
    /** `2.1s`, `850ms`, `1m 05s`. */
    fun duration(millis: Long): String = when {
        millis < 1_000 -> "${millis}ms"
        millis < 60_000 -> "%.1fs".format(java.util.Locale.ROOT, millis / 1000.0)
        else -> "${millis / 60_000}m %02ds".format(java.util.Locale.ROOT, (millis / 1000) % 60)
    }

    /** `3.4k`, `120`. */
    fun tokens(n: Int): String = if (n >= 1000) "%.1fk".format(java.util.Locale.ROOT, n / 1000.0) else n.toString()

    /** The first line: the turn's number, length (with the user's share apart), tokens, steps and outcome. */
    fun header(t: TurnTrace): String = buildString {
        append("Turn ${t.turn} · ${duration(t.millis)}")
        if (t.waitMillis > 0) append(" (${duration(t.waitMillis)} waiting for you)")
        if (t.tokensIn + t.tokensOut > 0) append(" · ${tokens(t.tokensIn)} in / ${tokens(t.tokensOut)} out")
        append(" · ${t.rounds} round${if (t.rounds == 1) "" else "s"}, ${t.toolCalls} tool call${if (t.toolCalls == 1) "" else "s"}")
        if (t.problems > 0) append(" · ${t.problems} problem${if (t.problems == 1) "" else "s"}")
        append(" · ${t.status}")
    }

    /** One span as a line: kind and name, model (left out when it is [turnModel], the turn's own), length, tokens, outcome and detail. */
    fun line(s: TraceSpan, turnModel: String = ""): String = buildString {
        append(s.name)
        if (s.model.isNotBlank() && s.model != turnModel) append("  ${s.model}")
        if (s.kind != TraceKind.GUARD) append("  ${duration(s.millis - s.waitMillis)}")
        if (s.waitMillis > 0) append(" (+${duration(s.waitMillis)} waiting for you)")
        if (s.tokensIn + s.tokensOut > 0) append("  ${tokens(s.tokensIn)}→${tokens(s.tokensOut)}")
        if (s.status != TraceStatus.OK) append("  ${s.status}")
        if (s.read.isNotBlank()) append("  ${s.read}")
        if (s.detail.isNotBlank()) append("  ${s.detail}")
    }

    /**
     * The mark of a kind of step, so a row says at a glance what it is: ◆ a model round, ⚙ a tool call (as in the chat), ⧗ a wait for you, ✧ a helper model, ◌ a compaction,
     * ⚠ a guard. With [plain] glyphs, an ASCII letter-like stand-in.
     */
    fun glyph(kind: String, plain: Boolean = false): String = when (kind) {
        TraceKind.ROUND -> if (plain) "*" else "◆"
        TraceKind.TOOL -> if (plain) "#" else "⚙"
        TraceKind.WAIT -> if (plain) "~" else "⧗"
        TraceKind.HELPER -> if (plain) "+" else "✧"
        TraceKind.COMPACT -> if (plain) "o" else "◌"
        TraceKind.GUARD -> if (plain) "!" else "⚠"
        else -> if (plain) "-" else "•"
    }

    /** The tree, depth first, in the order things happened. */
    fun rows(t: TurnTrace): List<TraceRow> {
        val out = ArrayList<TraceRow>()
        fun walk(parent: Int, depth: Int) {
            for (s in t.children(parent).sortedBy { it.start }) {
                out += TraceRow(depth, line(s, t.model), s.status, s.kind, s.model.ifBlank { t.model }, s.detail.trim())
                walk(s.id, depth + 1)
            }
        }
        walk(0, 0)
        return out
    }

    /** The turn as Markdown: a heading with the prompt and the numbers, then the tree as a list. For `/traces` → export and a bug report. */
    fun markdown(t: TurnTrace, chatTitle: String = ""): String = buildString {
        append("# Arcana trace: turn ${t.turn}")
        if (chatTitle.isNotBlank()) append(" of “$chatTitle”")
        append("\n\n")
        append("- **Asked:** ${t.prompt}\n")
        append("- **Model:** ${t.model}\n")
        append("- **Started:** ${java.time.Instant.ofEpochMilli(t.start).atZone(java.time.ZoneId.systemDefault()).toLocalDateTime().withNano(0)}\n")
        append("- **Summary:** ${header(t)}\n\n")
        for (r in rows(t)) append("  ".repeat(r.depth)).append("- ").append(glyph(r.kind)).append(' ').append(r.text.replace("\n", " ")).append('\n')
    }
}
