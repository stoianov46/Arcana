package com.arcana.brain.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.arcana.brain.core.ChatChunk
import com.arcana.brain.core.ChatMessage
import com.arcana.brain.core.LoopGuard
import com.arcana.brain.core.PromptCatalog
import com.arcana.brain.core.ReplyStats
import com.arcana.brain.core.TextToolCalls
import com.arcana.brain.core.ToolCall
import com.arcana.brain.core.TraceFormat
import com.arcana.brain.core.TraceKind
import com.arcana.brain.core.TraceRecorder
import com.arcana.brain.core.TraceStatus
import kotlinx.serialization.json.JsonArray
import com.arcana.brain.core.OllamaClient
import com.arcana.brain.core.OllamaException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class GenState { Idle, Running, Done, Failed, Cancelled }

/** Streams one model reply into observable state. */
class Generation(
    private val scope: CoroutineScope,
    private val client: OllamaClient,
    private val onBusy: (Boolean) -> Unit = {},
    private val onUsage: (ChatChunk) -> Unit = {},
    /** Reports a change in the reply tokens streaming right now: positive as pieces arrive (about one token each), negative to take them back when the exact count arrives or the request ends. */
    private val onLive: (Int) -> Unit = {},
    /** Called with the finished reply and its stats, right after it ends (not for a cancelled or failed one). */
    private val onComplete: (String, ReplyStats?) -> Unit = { _, _ -> },
    /**
     * Called when the model asks for tools: with the text it wrote first, the calls and the stats of that round. It runs
     * them and returns the messages to add to the conversation (the model's request, then one result per call); the
     * model is then asked again.
     */
    private val onToolRound: (suspend (String, List<ToolCall>, ReplyStats?) -> List<ChatMessage>)? = null,
    /** Called when the step limit is reached while the model was still using tools; returns how many more steps the user allows (0 = none). */
    private val onStepLimit: (suspend (Int) -> Int)? = null,
    /** "auto", "ask" or "off": what to do with a tool call the model wrote as text (see [TextToolCalls]). */
    private val textCalls: () -> String = { "auto" },
    /** Asked in "ask" mode before such a call runs; false leaves the reply as plain text. */
    private val confirmTextCalls: (suspend (List<ToolCall>) -> Boolean)? = null,
    /**
     * Asked when the model is about to finish with a plain reply (no tool call): returns a message that sends it back to work (a skill still has
     * a required step open), or null to let it finish. The message is hidden, like the "continue now" nudge; the owner limits how often.
     */
    private val gate: (() -> String?)? = null,
    /**
     * Asked after every round of tool use, before the model is asked again: returns the request to send from now on (the chat was compacted
     * because the window is nearly full, so the request is built anew), or null to go on with the one in hand.
     */
    private val refresh: (suspend () -> List<ChatMessage>?)? = null,
    /** Told with every request just before it goes to the model (the first of a turn and each round after tool use), so the Context pane describes the request really sent and not only the turn's first. */
    private val onRequest: (List<ChatMessage>, JsonArray?) -> Unit = { _, _ -> },
    /** How often the same stretch of text may repeat inside one round before the round is stopped (see [LoopGuard]); 0 = never checked. */
    private val loopRepeats: () -> Int = { 0 },
    /** Asked before each round: true when the tools must be taken away now (the model keeps repeating calls), so it has to answer. */
    private val toolsHalted: () -> Boolean = { false },
    /** Told when a round was stopped for repeating itself (`text`), once each time. */
    private val onLoop: (String) -> Unit = {},
    /** Told each time the model wrote a tool call Ollama could not read (it is asked again, out of sight): counted per model on the Usage screen. */
    private val onBadCall: () -> Unit = {},
    /** Where each request to the model is recorded as a round of the turn's trace (see [TraceRecorder]); null = not traced. */
    private val trace: TraceRecorder? = null,
    /** The model that answers now, for the trace. */
    private val traceModel: () -> String = { "" },
    /** Told when the reply stops running, with how it ended (done, failed, cancelled): the owner closes the turn's trace. */
    private val onEnd: (GenState) -> Unit = {},
    /** How often a round that ended with nothing is asked again (Settings → Tools), before it is an error. */
    private val maxEmptyRetries: () -> Int = { 1 },
    /** How often a tool call Ollama could not read is asked again before it is an error. */
    private val maxBadCallRetries: () -> Int = { 2 },
    /** How often a model that described a tool without calling it is told to call it. */
    private val maxNudges: () -> Int = { 2 },
    /** The most tokens a round may think before it has written anything or called a tool; 0 = no limit. */
    private val thinkingLimit: () -> Int = { 0 },
    /** Told the text of every message Arcana itself puts into the conversation (a nudge, a retry): the chat shows it as a system block, so nothing is sent unseen. */
    private val onNote: (String) -> Unit = {},
    /** What [com.arcana.brain.core.RequestCache] says about a finished request (the messages and tools sent, and its stats); blank = not looked at. */
    private val cacheReport: (List<ChatMessage>, JsonArray?, ReplyStats) -> String = { _, _, _ -> "" },
    /** Who this loop's requests are from, for [com.arcana.brain.core.OllamaLog]. */
    private val purpose: String = "another request",
) {
    /** A message Arcana writes to the model in the user's name (a nudge): reported to the chat so it is visible, and returned to be added to this turn's request. */
    private fun note(@Suppress("UNUSED_PARAMETER") id: String, text: String): ChatMessage { onNote(text); return ChatMessage.user(text) }

    var state by mutableStateOf(GenState.Idle)
        private set
    var text by mutableStateOf("")
        private set
    var thinking by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
    /** When a failure or a cancel happened (epoch millis), so the line can say at what time; 0 before. */
    var endedAt = 0L
        private set

    /** The thoughts of the round being streamed, following the stream (updated every 100 ms at most): what the Chat's thinking pane shows live. Cleared when a new reply starts. */
    var liveThinking by mutableStateOf("")
        private set
    private var liveThinkingAt = 0L

    /** How many characters the model has thought in the round being streamed, counting those the pane no longer shows (see [MAX_THINKING_CHARS]): the pane's counter. */
    var liveThinkingChars by mutableIntStateOf(0)
        private set

    /** What the model thought during the round that just ended; [takeThinking] hands it to whoever records the round, once. */
    private var roundThinking = ""

    /** The thoughts of the round that just ended (kept apart from the answer), cleared by reading them. */
    fun takeThinking(): String = roundThinking.also { roundThinking = "" }

    /** The round's text is in the chat now: the live copy goes, or it is drawn twice while the tools run and the running line lands under the copy. */
    fun takeText() { text = "" }

    /** Tokens and timing of the finished reply (null until it ends, or when nothing was reported). */
    var stats by mutableStateOf<ReplyStats?>(null)
        private set

    /** When the current request started, and how many pieces of it (about one token each) have streamed in so far. */
    var startedAt = 0L
        private set
    var streamed by mutableIntStateOf(0)
        private set
    /** The same for the current round of a tool loop: a new round starts with no pieces while the model reads the whole conversation again (minutes on a big context). */
    var roundStartedAt = 0L
        private set
    var roundPieces by mutableIntStateOf(0)
        private set
    /** When the first piece of the current round came in (0 = none yet): the live speed counts from it, so the time spent reading the prompt does not lower it. */
    var roundFirstAt = 0L
        private set
    /** True from the second request of a turn on (after a tool round): the model is no longer reading the conversation for the first time, whatever has arrived. */
    var laterRound by mutableStateOf(false)
        private set
    private var job: Job? = null
    /** The tools offered each round; a tool round may replace them (the user just turned tools on). */
    private var activeTools: JsonArray? = null

    fun useTools(tools: JsonArray?) { activeTools = tools }

    /**
     * [prepare] runs off the UI thread first, so it can read files or search the vault. With [tools] the model may ask for
     * them: each round of tool use goes through [onToolRound], up to [maxSteps] rounds, after which it must answer.
     */
    fun start(json: Boolean = false, tools: JsonArray? = null, maxSteps: Int = 0, prepare: suspend () -> List<ChatMessage>) {
        job?.cancel()
        text = ""
        liveThinking = ""; liveThinkingChars = 0
        error = null
        stats = null
        streamed = 0
        roundPieces = 0
        laterRound = false
        roundStartedAt = System.currentTimeMillis()
        startedAt = System.currentTimeMillis()
        thinking = false
        transition(GenState.Running)
        activeTools = tools
        job = scope.launch {
            try {
                var messages = withContext(Dispatchers.IO) { prepare() }
                var step = 0
                var limit = maxSteps
                var nudges = 0
                var emptyRetries = 0
                var loopRetries = 0
                var badCallRetries = 0
                var thinkStops = 0
                var requests = 0
                while (true) {
                    val buffer = StringBuilder()
                    val thoughts = StringBuilder()
                    // what the pane shows: always the newest thoughts (the saved copy above keeps the start), with a note of how much fell off the front
                    val liveTail = StringBuilder()
                    var droppedThoughts = 0
                    val calls = ArrayList<ToolCall>()
                    if (onToolRound != null && onStepLimit != null && activeTools != null && step > 0 && step >= limit) {
                        limit += onStepLimit.invoke(step)
                    }
                    val offered = if (onToolRound != null && step < limit && !toolsHalted()) activeTools else null
                    onRequest(messages, offered)
                    // every request to the model is a round of the turn's trace; its tool calls hang under it
                    requests++
                    val span = trace?.open(TraceKind.ROUND, "round $requests", model = traceModel()) ?: 0
                    var tokensIn = 0
                    var tokensOut = 0
                    var pieces = 0
                    var liveAdded = 0
                    roundPieces = 0
                    roundFirstAt = 0L
                    laterRound = step > 0
                    roundStartedAt = System.currentTimeMillis()
                    var looped = false
                    var sinceCheck = 0
                    // the last stretch of each kind of text, apart from the capped copy of the thoughts: a loop must be seen however long the round already is
                    val thinkTail = StringBuilder()
                    val textTail = StringBuilder()
                    // Ollama says the round ended at a limit (`done_reason: length`), not because the model was done
                    var cut = false
                    var thoughtChars = 0
                    var thinkStopped = false
                    try {
                        client.chat(messages, json, offered, repeatPenalty = if (loopRetries > 0) LOOP_RETRY_PENALTY else null, purpose = purpose).collect { chunk ->
                            if (chunk.done && (chunk.promptTokens > 0 || chunk.completionTokens > 0)) {
                                onUsage(chunk)
                                tokensIn += chunk.promptTokens; tokensOut += chunk.completionTokens
                                // the exact figures are in now: take back the estimate that stood in for them
                                if (liveAdded != 0) { onLive(-liveAdded); liveAdded = 0 }
                            }
                            if (chunk.content.isNotEmpty() || chunk.thinking.isNotEmpty()) {
                                streamed++
                                pieces++
                                if (pieces == 1) roundFirstAt = System.currentTimeMillis()
                                roundPieces = pieces
                                if (pieces - liveAdded >= LIVE_BATCH) { onLive(pieces - liveAdded); liveAdded = pieces }
                            }
                            calls += chunk.toolCalls
                            if (chunk.cutOff) cut = true
                            if (chunk.done) {
                                // Ollama's own counts when it sent them; otherwise what we measured ourselves, for this round only
                                stats = chunk.toStats() ?: ReplyStats(0, pieces, System.currentTimeMillis() - roundStartedAt, at = System.currentTimeMillis())
                                stats?.takeIf { it.promptTokens > 0 }?.let { s ->
                                    val cache = cacheReport(messages, offered, s)
                                    stats = s.copy(cache = cache)
                                    if (cache.isNotEmpty()) trace?.read(span, "prompt ${TraceFormat.tokens(s.promptTokens)}${if (s.cachedTokens >= 0) " (${TraceFormat.tokens(s.cachedTokens)} from cache)" else ""} read in ${TraceFormat.duration(s.promptMillis)} · $cache")
                                }
                            }
                            if (chunk.content.isNotEmpty()) {
                                buffer.append(chunk.content)
                                text = buffer.toString()
                                thinking = false
                            }
                            if (chunk.thinking.isNotEmpty()) {
                                if (thoughts.length < MAX_THINKING_CHARS) thoughts.append(chunk.thinking)
                                liveTail.append(chunk.thinking)
                                if (liveTail.length > MAX_THINKING_CHARS) { val cut = liveTail.length - MAX_THINKING_CHARS; liveTail.delete(0, cut); droppedThoughts += cut }
                                if (chunk.content.isEmpty()) thinking = true
                                thoughtChars += chunk.thinking.length
                                val limitTokens = thinkingLimit()
                                if (limitTokens > 0 && buffer.isEmpty() && calls.isEmpty() && thoughtChars / 4 > limitTokens) { thinkStopped = true; throw LoopStop() }
                                val now = System.currentTimeMillis()
                                if (now - liveThinkingAt >= 100) { liveThinking = liveThoughts(liveTail, droppedThoughts); liveThinkingChars = liveTail.length + droppedThoughts; liveThinkingAt = now }
                            }
                            // the same stretch of text again and again (in the thoughts or in the answer): stop the round instead of waiting for the token limit
                            sinceCheck += chunk.content.length + chunk.thinking.length
                            thinkTail.append(chunk.thinking).trimTo(LoopGuard.WINDOW)
                            textTail.append(chunk.content).trimTo(LoopGuard.WINDOW)
                            if (sinceCheck >= LoopGuard.CHECK_EVERY && !chunk.done) {
                                sinceCheck = 0
                                val repeats = loopRepeats()
                                if (repeats > 1 && (LoopGuard.repeating(thinkTail.toString(), repeats) || LoopGuard.repeating(textTail.toString(), repeats))) { looped = true; throw LoopStop() }
                            }
                        }
                    } catch (e: LoopStop) {
                        // handled below: the stream is closed, what it wrote so far is still in the buffers
                    } catch (e: OllamaException) {
                        // the model wrote a tool call Ollama could not parse (broken JSON escapes in a long file body): not the user's fault, ask again, out of sight
                        if (offered == null || !e.message.orEmpty().contains("error parsing tool call")) { trace?.close(span, TraceStatus.ERROR, e.message.orEmpty().take(200)); throw e }
                        onBadCall()
                        trace?.close(span, TraceStatus.ERROR, "wrote a tool call Ollama could not read", tokensIn, tokensOut)
                        trace?.point(TraceKind.GUARD, "malformed call: asked again", TraceStatus.BLOCKED, parent = span)
                        if (badCallRetries >= maxBadCallRetries()) throw e
                        badCallRetries++
                        messages = messages + note("bad-call", PromptCatalog.text("bad-call"))
                        text = ""
                        liveThinking = ""; liveThinkingChars = 0
                        stats = null
                        continue
                    } catch (e: CancellationException) {
                        trace?.close(span, TraceStatus.CANCELLED, tokensIn = tokensIn, tokensOut = tokensOut)
                        throw e
                    } catch (e: Exception) {
                        trace?.close(span, TraceStatus.ERROR, (e.message ?: e.toString()).take(200), tokensIn, tokensOut)
                        throw e
                    } finally {
                        // a cancelled or failed request never gets exact figures: do not leave its estimate in the counters
                        if (liveAdded != 0) onLive(-liveAdded)
                    }
                    trace?.close(span, if (looped || thinkStopped) TraceStatus.BLOCKED else TraceStatus.OK, tokensIn = tokensIn, tokensOut = tokensOut)
                    if (thinkStopped) {
                        // it thought past the limit and has written nothing: stop the round, keep what it thought, tell it to decide (the limit is Settings → Ollama → Thinking limit)
                        trace?.point(TraceKind.GUARD, "thinking limit: stopped after ~${thoughtChars / 4} tokens, told to decide", TraceStatus.BLOCKED, parent = span)
                        if (thinkStops >= MAX_THINK_STOPS) {
                            error = "The model kept thinking past the limit (Settings → Ollama → Thinking limit) and wrote no answer. Lower its effort (Ctrl+G), raise the limit or ask more narrowly."
                            transition(GenState.Failed)
                            break
                        }
                        thinkStops++
                        roundThinking = ""
                        messages = messages + note("think-limit", PromptCatalog.text("think-limit"))
                        text = ""
                        liveThinking = ""; liveThinkingChars = 0
                        stats = null
                        continue
                    }
                    if (looped) {
                        onLoop("text")
                        trace?.point(TraceKind.GUARD, "loop guard: the text repeated itself", TraceStatus.BLOCKED, if (loopRetries < MAX_LOOP_RETRIES) "asked again with a stronger repeat penalty" else "stopped", parent = span)
                        // it chanted its answer: keep the first round of it. It only thought in circles (or chanted again after the nudge): ask once more, out of
                        // sight, with a stronger repeat penalty; a second time the reply is an error that says so rather than a wall of repeated text
                        val answered = LoopGuard.withoutLoop(buffer.toString())
                        if (loopRetries < MAX_LOOP_RETRIES) {
                            loopRetries++
                            roundThinking = ""
                            messages = messages + (if (answered.isBlank()) emptyList() else listOf(ChatMessage.assistant(answered))) + note("loop-text", LoopGuard.TEXT_NUDGE)
                            text = ""
                            liveThinking = ""; liveThinkingChars = 0
                            stats = null
                            continue
                        }
                        if (answered.isBlank()) {
                            error = "The model kept repeating itself and was stopped. Ask again, more narrowly, or try another model (Ctrl+O)."
                            transition(GenState.Failed)
                        } else {
                            text = answered
                            transition(GenState.Done)
                            onComplete(answered, stats)
                        }
                        break
                    }
                    roundThinking = thoughts.toString().trim()
                    if (roundThinking.isNotEmpty()) liveThinking = liveThoughts(liveTail, droppedThoughts).trim().also { liveThinkingChars = liveTail.length + droppedThoughts } // the last chunks, which the throttle may have skipped
                    // a call the model wrote as text instead of making it: run it as the real thing
                    var roundText = buffer.toString().trim()
                    if (calls.isEmpty() && onToolRound != null && offered != null && textCalls() != "off") {
                        val names = offered.mapNotNull { ((it as? kotlinx.serialization.json.JsonObject)?.get("function") as? kotlinx.serialization.json.JsonObject)?.get("name")?.let { n -> (n as? kotlinx.serialization.json.JsonPrimitive)?.content } }.toSet()
                        val (found, rest) = TextToolCalls.extract(buffer.toString(), names)
                        if (found.isNotEmpty() && (textCalls() != "ask" || confirmTextCalls?.invoke(found) == true)) {
                            calls += found; roundText = rest.trim()
                            trace?.point(TraceKind.GUARD, "call written as text: run as a call", detail = found.joinToString { it.name }, parent = span)
                        }
                    }
                    if (calls.isNotEmpty() && onToolRound != null && offered != null) {
                        trace?.describe(span, "${calls.size} call${if (calls.size == 1) "" else "s"}")
                        step++
                        nudges = 0 // the limit is for announcements in a row: a long runbook narrates before many of its steps
                        val round = stats
                        messages = messages + onToolRound.invoke(roundText, calls.toList(), round)
                        refresh?.let { r -> withContext(Dispatchers.IO) { r() } }?.let { messages = it }
                        // the next round starts with a clean slate: what the model said before its tools is now in the chat
                        text = ""
                        stats = null
                        continue
                    }
                    // the model said what it is about to do instead of doing it: the loop would end and wait for the user, so push it on
                    if (calls.isEmpty() && onToolRound != null && offered != null && nudges < maxNudges() && announcesAction(buffer.toString())) {
                        nudges++
                        trace?.point(TraceKind.GUARD, "announced a step without doing it: pushed on", parent = span)
                        messages = messages + onToolRound.invoke(buffer.toString().trim(), emptyList(), stats) + note("continue", PromptCatalog.text("continue"))
                        text = ""
                        stats = null
                        continue
                    }
                    // a skill run with a required step still open: the reply is not accepted as the end, the model is told which step is missing
                    if (calls.isEmpty() && onToolRound != null && offered != null && gate != null) {
                        val push = gate.invoke()
                        if (push != null) {
                            trace?.point(TraceKind.GUARD, "skill step still open: sent back", parent = span)
                            val said = buffer.toString().trim()
                            messages = messages + (if (said.isEmpty()) emptyList() else onToolRound.invoke(said, emptyList(), stats)) + ChatMessage.user(push)
                            text = ""
                            stats = null
                            continue
                        }
                    }
                    // it spent the whole limit thinking and wrote nothing: asking again would only do the same
                    if (cut && buffer.isBlank() && calls.isEmpty()) {
                        trace?.describe(span, "used the whole limit thinking, no answer")
                        error = CUT_EMPTY
                        transition(GenState.Failed)
                        break
                    }
                    // some models end a round, or a finished skill, with nothing at all: ask once more, out of sight, before calling it a failure
                    if (buffer.isBlank() && calls.isEmpty() && emptyRetries < maxEmptyRetries()) {
                        emptyRetries++
                        trace?.point(TraceKind.GUARD, "empty reply: asked again", parent = span)
                        messages = messages + note("empty-reply", PromptCatalog.text("empty-reply"))
                        text = ""
                        stats = null
                        continue
                    }
                    if (buffer.isBlank()) {
                        error = "The model returned an empty response."
                        transition(GenState.Failed)
                    } else {
                        // a reply cut off by a limit is kept, but says so: otherwise it reads as a whole answer
                        val reply = if (cut) buffer.toString().trimEnd() + CUT_NOTE else buffer.toString()
                        trace?.describe(span, "answer · ${reply.length} chars" + if (cut) " · cut off at the limit" else "")
                        if (cut) text = reply
                        transition(GenState.Done)
                        onComplete(reply, stats)
                    }
                    break
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: e.toString()
                transition(GenState.Failed)
            }
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
        if (state == GenState.Running) transition(GenState.Cancelled)
    }

    /** Every state change goes through here, so [onBusy] fires exactly when a reply starts or stops. */
    private fun transition(to: GenState) {
        if (state != GenState.Running && to == GenState.Running) onBusy(true)
        val ended = state == GenState.Running && to != GenState.Running
        if (ended) onBusy(false)
        state = to
        if (to == GenState.Failed || to == GenState.Cancelled) endedAt = System.currentTimeMillis()
        if (ended) onEnd(to)
    }

    /** The reply has been taken (stored elsewhere): back to idle without cancelling anything. */
    fun consume() {
        text = ""
        stats = null
        transition(GenState.Idle)
    }

    fun reset() {
        cancel()
        transition(GenState.Idle)
        text = ""
        error = null
    }
}

@Composable
fun rememberGeneration(app: AppContext, feature: String): Generation {
    val scope = rememberCoroutineScope()
    val generation = remember {
        Generation(
            scope, app.client,
            onBusy = { busy -> app.busy = (app.busy + if (busy) 1 else -1).coerceAtLeast(0) },
            onUsage = { chunk -> app.recordUsage(feature, chunk) },
            onLive = { delta -> app.addLiveTokens(delta) },
        )
    }
    // Leaving the screen cancels the reply, so the logo must not keep animating for it.
    DisposableEffect(generation) { onDispose { generation.cancel() } }
    return generation
}

/** How many announcements in a row (without a tool call in between) are pushed on before the reply is accepted as it is. */

/** How often a round that repeated itself is asked again (with [LOOP_RETRY_PENALTY]) before the reply ends. */
private const val MAX_LOOP_RETRIES = 1

/** Ollama's `repeat_penalty` for the retry after a loop (the usual default is about 1.1). */
private const val LOOP_RETRY_PENALTY = 1.2

/** Drops the oldest characters once the builder is twice [keep] long, so it stays at about that size. */
private fun StringBuilder.trimTo(keep: Int) { if (length > keep * 2) delete(0, length - keep) }

/** Thrown inside the stream to close it when [LoopGuard] sees the text go in circles. */
private class LoopStop : RuntimeException()

/** The most thinking text kept for one reply; a reasoning model can write far more than anyone reads. */
private const val MAX_THINKING_CHARS = 20_000

/** The thoughts the pane shows: the newest [tail], and a first line saying how many earlier characters are not shown when some were dropped. */
internal fun liveThoughts(tail: CharSequence, dropped: Int): String =
    if (dropped > 0) "… $dropped earlier characters not shown\n\n$tail" else tail.toString()

/** Added under a reply that Ollama ended at a limit (`done_reason: length`). */
internal const val CUT_NOTE = "\n\n_⚠ This reply was cut off: the model reached its length or context limit. Ask it to continue, or raise Settings → Context → Context window._"
internal const val CUT_EMPTY = "The model used up its length or context limit while thinking and wrote no answer. Raise Settings → Context → Context window, lower the thinking effort (Ctrl+G), or ask a narrower question."

/** How often a round stopped for thinking too long is told to decide before the turn fails. */
private const val MAX_THINK_STOPS = 2



/** Fewer pieces than this, or less time since the first one than [LIVE_SPEED_MIN_MILLIS], and the live speed is not shown yet (a figure from two pieces jumps about). */
internal const val LIVE_SPEED_MIN_PIECES = 8
internal const val LIVE_SPEED_MIN_MILLIS = 1_000L

/**
 * Tokens per second of the round being streamed: [pieces] (about one token each) since the first one came in at [firstAt]; null until there are enough to say.
 * Ollama gives the exact speed only when the round ends (it is under the reply then); this is the speedometer while it runs.
 */
internal fun liveSpeed(pieces: Int, firstAt: Long, now: Long): Double? {
    val millis = now - firstAt
    if (firstAt <= 0L || pieces < LIVE_SPEED_MIN_PIECES || millis < LIVE_SPEED_MIN_MILLIS) return null
    // the first piece starts the clock, so it is not counted in the rate
    return (pieces - 1) * 1000.0 / millis
}

/** The live token counters move in steps of this many streamed pieces (one recomposition per piece would be wasteful). */
private const val LIVE_BATCH = 4

/** True when [reply] ends by announcing a next step ("Next, I will read …") rather than giving an answer or asking the user something. */
internal fun announcesAction(reply: String): Boolean {
    val last = reply.trim().takeLast(500)
    // a real question ends a sentence with "?"; the "?" of a web address (watch?v=…) is not one
    if (last.isEmpty() || Regex("""\?(\s|$)""").containsMatchIn(last)) return false
    // "I will read…", "Let me search…": a plan to act. "Let me know…", "I will be happy to…" are only manners and must not count.
    return ANNOUNCEMENT.containsMatchIn(last)
}

private val ANNOUNCEMENT = Regex(
    """(?i)\b(i will|i'll|will help me|i am going to|i'm going to|let me|next,? i|now,? i|first,? i)\s+(now\s+|first\s+|then\s+|also\s+|start\s+by\s+|begin\s+by\s+)?""" +
        """(read|search|look|check|use|call|fetch|list|open|run|find|locate|analy[sz]e|examine|start|begin|try|grep|get|inspect|scan|review|execute|investigate|explore|retrieve|query)\b""",
)
