package com.arcana.brain.app

import com.arcana.brain.core.ChatChunk
import com.arcana.brain.core.TraceKind
import com.arcana.brain.core.TraceStatus
import com.arcana.brain.core.TraceStore
import com.arcana.brain.core.TurnTrace
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

// The turn trace of the chat (see core/Trace.kt): when a turn starts and ends, where it is kept, and the helper models' tokens. Extension functions over the session's state,
// like ChatToolRunner.kt; the rounds are recorded by Generation, the tool calls and the waits by runTools and awaitApproval.

/** Starts the trace of a new turn for [body]; a turn still open (its checks after the reply were running) is closed and kept first. */
internal fun ChatSession.beginTrace(body: String) {
    trace.finish(TraceStatus.OK)?.let { keepTrace(it) }
    traceSeq++
    trace.begin(id, (traces.maxOfOrNull { it.turn } ?: 0) + 1, body, workerModel)
}

/**
 * The reply stopped. A failed or cancelled one closes the turn at once; a finished one only after the work that follows the reply (the automatic opinion, the judge, the
 * flow's check, a goal check), so their models are part of the turn: [closeTraceAfterChecks] does it once those are done.
 */
internal fun ChatSession.endTrace(state: GenState) {
    when (state) {
        GenState.Failed -> trace.finish(TraceStatus.ERROR)?.let { keepTrace(it) }
        GenState.Cancelled -> trace.finish(TraceStatus.CANCELLED)?.let { keepTrace(it) }
        else -> {}
    }
}

/** Called at the end of a finished reply: closes the turn once the checks after it are done, unless a new turn has begun meanwhile (that one closed it). */
internal fun ChatSession.closeTraceAfterChecks() {
    val seq = traceSeq
    val checks = autoConsult
    app.scope.launch {
        yield()
        checks?.join()
        if (seq == traceSeq) trace.finish(TraceStatus.OK)?.let { keepTrace(it) }
    }
}

/** Keeps a finished turn: in the chat's list (when it is still the open chat) and, while chats are kept, in its file next to the chat. */
internal fun ChatSession.keepTrace(t: TurnTrace) {
    if (t.chat == id) {
        traces.removeAll { it.turn == t.turn }
        traces += t
        while (traces.size > TraceStore.KEEP) traces.removeAt(0)
    }
    if (app.config.keepChats) runCatching { traceStore.save(t) }
    // what the model was sent last, kept with the chat so /context works after the app is opened again
    if (t.chat == id && app.config.keepChats) lastContext?.let { snap -> runCatching { contextStore.save(id, snap) } }
}

/** The traces of the chat now open, read from its file (a new chat has none). */
internal fun ChatSession.loadTraces() {
    traces.clear()
    if (app.config.keepChats) traces += runCatching { traceStore.load(id) }.getOrDefault(emptyList())
    lastContext = if (app.config.keepChats) runCatching { contextStore.load(id) }.getOrNull() else null
}

/** A helper model's request ended ([AppContext.recordUsage]): its tokens go to the helper or compaction span that is open, which takes the feature's name (Planner, Judge…). */
internal fun ChatSession.traceUsage(feature: String, chunk: ChatChunk, model: String) {
    if (feature == "Chat") return // the rounds count their own tokens
    val kind = if (feature == "Compact") TraceKind.COMPACT else TraceKind.HELPER
    val span = trace.openOf(kind)
    if (span == 0) return
    trace.addTokens(span, chunk.promptTokens, chunk.completionTokens)
    if (kind == TraceKind.HELPER) trace.describe(span, name = feature, model = model)
}
