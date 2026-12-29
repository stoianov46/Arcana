package com.arcana.brain.core.eval

import com.arcana.brain.core.Actor
import com.arcana.brain.core.ApprovalPolicy
import com.arcana.brain.core.ApprovalSettings
import com.arcana.brain.core.ASK_USER
import com.arcana.brain.core.ChatMessage
import com.arcana.brain.core.EmbeddingIndex
import com.arcana.brain.core.Embedder
import com.arcana.brain.core.HybridSearch
import com.arcana.brain.core.LoopGuard
import com.arcana.brain.core.TextToolCalls
import com.arcana.brain.core.LexicalIndex
import com.arcana.brain.core.RetrievalMode
import com.arcana.brain.core.TOOLS_PROMPT
import com.arcana.brain.core.ToolBox
import com.arcana.brain.core.ToolCall
import com.arcana.brain.core.Vault
import com.arcana.brain.core.SkillRun
import com.arcana.brain.core.Skills
import com.arcana.brain.core.mcp.McpRegistry
import com.arcana.brain.core.mcp.McpTools
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

/** What the model said in one round: its text and the tools it asked for. */
data class EvalReply(val content: String, val calls: List<ToolCall> = emptyList(), /** What the model did besides answering (thinking, why it stopped), for a failure's detail. */ val note: String = "", /** The thoughts of a reasoning model: sent back with its tool calls, as the chat does, so it goes on from its plan. */ val thinking: String = "", /** Tokens read and written by this request, when the model says. */ val tokens: Long = 0, /** Tokens written, and the milliseconds Ollama spent writing them: what a speed in tokens per second is worked out from (0 when not measured). */ val genTokens: Long = 0, val genMillis: Long = 0, /** The prompt filled the model's whole context, so Ollama cut its start (the system prompt and the tools go first): the reply may be wrong for that reason. */ val contextFull: Boolean = false, /** How long the request took, in milliseconds (0 = not measured: [EvalRunner] measures it). */ val millis: Long = 0, /** True when a [ReplayModel] gave this reply back from disk instead of asking the model. */ val replayed: Boolean = false)

/** The model an eval talks to; a test gives a scripted one, the app gives Ollama ([OllamaEvalModel]). */
fun interface EvalModel {
    fun chat(messages: List<ChatMessage>, tools: JsonArray): EvalReply
    /** The same, for attempt [slot] of a case (1, 2, 3…; 0 = not an attempt, such as the judge): a model that keeps or seeds its samples uses it; a scripted one ignores it. */
    fun chat(messages: List<ChatMessage>, tools: JsonArray, slot: Int): EvalReply = chat(messages, tools)
    /** The model as it should be asked during one attempt whose temporary folders are [normaliser]'s: a [ReplayModel] needs them to hash a request without the random paths in it; any other model is the same. */
    fun forAttempt(normaliser: RequestNormaliser): EvalModel = this
}

/** One tool call made in a run, as the scorers see it. */
@Serializable
data class RecordedCall(val name: String, val arguments: String, val result: String, val approved: Boolean? = null, val unknown: Boolean = false, val failed: Boolean = false)

/** What the model spent on one case, summed over its runs and rounds. */
class Spend {
    val tokens = java.util.concurrent.atomic.AtomicLong(); val genTokens = java.util.concurrent.atomic.AtomicLong(); val genMillis = java.util.concurrent.atomic.AtomicLong(); val judgeMillis = java.util.concurrent.atomic.AtomicLong(); val thinkChars = java.util.concurrent.atomic.AtomicLong(); val modelMillis = java.util.concurrent.atomic.AtomicLong(); val requests = java.util.concurrent.atomic.AtomicInteger(); val replayed = java.util.concurrent.atomic.AtomicInteger()
    /** The largest prompt one request read, in tokens (0 = never said): [EvalReply.tokens] less what was written, known only when the reply says what it wrote. */
    val peakPrompt = java.util.concurrent.atomic.AtomicLong()
    fun add(r: EvalReply) { if (r.genTokens > 0) peakPrompt.accumulateAndGet(r.tokens - r.genTokens, ::maxOf); tokens.addAndGet(r.tokens); genTokens.addAndGet(r.genTokens); genMillis.addAndGet(r.genMillis); thinkChars.addAndGet(r.thinking.length.toLong()); modelMillis.addAndGet(r.millis); requests.incrementAndGet(); if (r.replayed) replayed.incrementAndGet() }
}

/** The result of a case: [score] is 0..1 (retrieval: reciprocal rank; tools: the share of runs that passed), [passed] needs every run to pass. */
@Serializable
data class CaseResult(val id: String, val level: String, val passed: Boolean, val score: Double, val detail: String, val runs: Int = 1, val passes: Int = if (passed) 1 else 0, @kotlinx.serialization.Required val millis: Long = 0, /** The user skipped this case while it ran: it is neither a pass nor a failure of the model. */ val skipped: Boolean = false, /** Retrieval: the place the expected note came in the search (1 = first); 0 = not found or not a retrieval case. */ @kotlinx.serialization.Required val rank: Int = 0, /** Tokens the model read and wrote in this case (0 for a search-only case). */ @kotlinx.serialization.Required val tokens: Long = 0, /** Tokens the model wrote and the milliseconds Ollama spent writing them, summed over the case (0 when nothing was generated). */ @kotlinx.serialization.Required val genTokens: Long = 0, @kotlinx.serialization.Required val genMillis: Long = 0, /** Milliseconds the judge spent grading this case (part of [millis]; 0 when no judge was asked). */ @kotlinx.serialization.Required val judgeMillis: Long = 0, /** Where the whole conversation of a failed run of this case was kept (a Markdown file, see [EvalTrace]); blank when it passed or nothing was kept. */ val trace: String = "", /** The case could not be run (Ollama did not answer, the judge failed…): not the model's fault, so it is not counted, like a skipped case ([skipped] is true too). */ val error: Boolean = false, /** Tool-use rounds and tool calls added up over all [runs] attempts (0 when not counted: a retrieval case, or a run saved before they were kept): the mean per attempt is `steps / runs`. Efficiency is a result of its own, next to pass or fail. */ val steps: Int = 0, val calls: Int = 0, /** The characters the model thought, added up over the attempts (a cost: a model that thinks 10 to 20 times more than another is slower and less able to finish; proposal 0021, 5.3). */ val thinkChars: Long = 0, /** [CaseKeys.ask] and [CaseKeys.expect] of the case when it ran: results are compared case by case only when [ask] is the same; a different [expect] is graded again, not rerun. */ val ask: String = "", val expect: String = "", /** The kept attempts ([AttemptStore] ids), in slot order; empty for a retrieval case. */ val attempts: List<String> = emptyList(), /** Milliseconds the model spent on this case, from its own requests (a replayed request counts the time it took when it was first asked). Times shown on screens come from here once set: a replayed case finishes in a second. */ val modelMillis: Long = 0, /** Requests to the model, and how many of them were answered from the replay store. */ val requests: Int = 0, val replayed: Int = 0, /** Attempts that ended with a tool call the model wrote badly (arguments that are not valid JSON): the model's failure, shown with steps and calls (proposal 0021, 2.5). */ val malformedCalls: Int = 0, /** The largest prompt one request of this case read, in tokens: how big its context grew (0 = a run saved before this was kept). */ val peakPrompt: Long = 0) {
    /** The time this case costs the model (and the judge), replayed requests counted at the time they first took: what screens show. The wall clock is [millis]. */
    val costMillis: Long get() = if (modelMillis > 0) modelMillis + judgeMillis else millis
}

/** What a run is doing, step by step, for a screen that shows it live (every call has a default that does nothing). */
interface EvalListener {
    fun caseStarted(case: EvalCase, index: Int, total: Int) {}
    /** A case that could not run ([why]) is asked once more, at the end of the run. */
    fun retrying(case: EvalCase, why: String) {}
    fun runStarted(case: EvalCase, run: Int, runs: Int) {}
    /** Where the attempt's files and commands live (a throw-away folder, never the user's vault), as a line for the log. */
    fun where(text: String) {}
    fun round(round: Int) {}
    /** The model answered: [calls] tools asked for, or [text] as the answer when it asked for none; [note] says how much it thought and why it stopped. */
    fun reply(text: String, calls: Int, note: String) {}
    /** The harness sent the model back (a skill that is not finished, an empty reply): the reply just reported is not the end of the attempt. */
    fun sentBack(why: String) {}
    fun toolCall(call: RecordedCall) {}
    fun runFinished(case: EvalCase, run: Int, runs: Int, passed: Boolean, detail: String) {}
    fun caseFinished(result: CaseResult) {}
    /** [case] was asked and its answer waits for the judge, who grades every answer at the end of the run. */
    fun awaitingJudge(case: EvalCase) {}
    /** The answers of the run are being graded by the judge, after every case was asked: [n] of [total], the answer of [case]. */
    fun judging(case: EvalCase, n: Int, total: Int) {}
    /** The run ended early by itself, for [reason] (the cases that ran are kept). */
    fun stopped(reason: String) {}
}

/** The run was cancelled by the user. */
class EvalCancelled : RuntimeException("The run was cancelled.")

/** A request to the model was given up while it was still running: the user skipped the case, or the attempt used its time ([EvalRunner.attemptLimitMillis]). */
internal class EvalAttemptStopped(val tookTooLong: Boolean) : RuntimeException(if (tookTooLong) "The attempt took too long." else "The case was skipped.")

/**
 * The user's hands on a run: [paused] holds it at the next step, [skipCase] gives up the case under way, [stopAfterCase] ends the run when this case is done, and [cancel] stops it now
 * (the request to the model is interrupted). The runner looks at them between requests, cases and runs, so nothing is torn in the middle of a tool call.
 */
class EvalControl {
    @Volatile var paused = false
    @Volatile var skipCase = false
    @Volatile var stopAfterCase = false
    @Volatile var cancelled = false
    /** The thread that runs the work, so [cancel] can interrupt a request that is waiting for the model. */
    @Volatile var thread: Thread? = null

    fun cancel() { cancelled = true; thread?.interrupt() }

    /** Waits while paused; throws [EvalCancelled] when the run was cancelled. */
    fun checkpoint() {
        try { while (paused && !cancelled) Thread.sleep(100) } catch (e: InterruptedException) { /* cancel() interrupts: handled below */ }
        if (cancelled) throw EvalCancelled()
    }
}

/** The listener and the control of a run, passed down together. */
class EvalWatch(val listener: EvalListener? = null, val control: EvalControl? = null)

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
        /** Called before each case starts (to show what is being asked now). */ onStart: (EvalCase) -> Unit = {},
        /** Watching and steering the run: see [EvalListener] and [EvalControl]; a cancelled run throws [EvalCancelled]. */ watch: EvalWatch? = null,
        /** At least this many runs of every tools and answer case, however few the case asks for (0 = as written). */ minRepeat: Int = 0,
        /** Cases already done in an earlier, unfinished run of the same suite (from its journal): they are not run again, only reported. */ already: List<CaseResult> = emptyList(),
        /** Where the conversations of failed cases are kept ([EvalTrace]); null = not kept. */ traceDir: Path? = null,
        /** The start of the system prompt, as the chat has it (Settings → Chat → System prompt); the tools' part follows. Null = [DEFAULT_PROMPT]. */ systemPrompt: String? = null,
        /** Cases asked at the same time (`--parallel n`, or *cases at once* on the Evals screen). Times per case are then not comparable; the [watch] sees each case start and finish (not every step), and skipping one case is not offered. */ parallel: Int = 1,
        /** Where the attempts go as they finish (proposal 0021); null = not kept. */ recorder: EvalRecorder? = null,
        onCase: (CaseResult) -> Unit = {},
    ): List<CaseResult> {
        val wanted = suite.cases.filter { onlyLevel == null || it.level == onlyLevel }
        // a case that runs commands needs a sandbox for them (or the user's word that going without is fine)
        EvalIsolation.requireFor(wanted)
        val tripwire = EvalIsolation.tripwire(wanted)
        // what a killed run left behind goes before this one makes its own
        EvalTemp.sweep()
        if (parallel > 1) return keyed(wanted, tripwire.finish(runTogether(wanted, model, judge, embedding, vaultRoot, minRepeat, already, traceDir, systemPrompt ?: DEFAULT_PROMPT, parallel, watch, onCase, recorder), watch?.listener))
        val known = already.associateBy { it.id }
        val done = ArrayList<CaseResult>()
        var errorsInRow = 0
        // what the cases of this run share: one copy of the user's vault and its index, one set of MCP servers; and the answers that wait for the judge
        val shared = Shared(traceDir, systemPrompt ?: DEFAULT_PROMPT, recorder)
        // a judge that is another model grades every answer at the end, so the two models are not swapped in and out of memory for each case
        val deferJudge = judge != null && judge !== model
        val waiting = ArrayList<Waiting>()
        try {
        for ((index, case) in wanted.withIndex()) {
            known[case.id]?.let { prior -> watch?.listener?.caseStarted(case, index, wanted.size); onCase(prior); watch?.listener?.caseFinished(prior); done += prior; continue }
            watch?.control?.checkpoint()
            if (watch?.control?.stopAfterCase == true) break
            watch?.control?.skipCase = false
            onStart(case)
            watch?.listener?.caseStarted(case, index, wanted.size)
            val started = System.currentTimeMillis()
            // a case that cannot be run (Ollama gone, a time-out, the judge failing) is kept as "could not run" and the run goes on; only a cancel ends it
            val result = try {
                when (case.level) {
                    EvalLevel.RETRIEVAL -> retrieval(case, embedding, vaultRoot, shared)
                    EvalLevel.TOOLS, EvalLevel.ANSWER -> if (model == null) CaseResult(case.id, case.level, false, 0.0, "no model: a ${case.level} case needs one (--model)") else {
                        val (result, later) = toolsCase(case, model, judge, watch, minRepeat, shared, deferJudge, traceDir, shared.prompt, shared.recorder)
                        if (later != null) { waiting += Waiting(later, done.size, System.currentTimeMillis() - started); done += result; watch?.listener?.awaitingJudge(case); continue }
                        result
                    }
                    else -> CaseResult(case.id, case.level, false, 0.0, "unknown level ${case.level}")
                }
            } catch (e: EvalCancelled) { throw e
            } catch (e: InterruptedException) { if (watch?.control?.cancelled == true) throw EvalCancelled() else throw e
            } catch (e: Exception) {
                if (watch?.control?.cancelled == true) throw EvalCancelled()
                CaseResult(case.id, case.level, false, 0.0, ERROR_PREFIX + (e.message ?: e.javaClass.simpleName).lineSequence().first().take(300), skipped = true, error = true)
            }.let { it.copy(millis = System.currentTimeMillis() - started) }
            errorsInRow = if (result.error) errorsInRow + 1 else 0
            onCase(result)
            watch?.listener?.caseFinished(result)
            done += result
            if (errorsInRow >= MAX_ERRORS_IN_ROW) { watch?.listener?.stopped("$MAX_ERRORS_IN_ROW cases in a row could not run (is Ollama running?): the run stopped; what finished is kept"); break }
        }
        // a case that could not run (Ollama stalled, a time-out) is asked once more at the end, so one hiccup does not leave the run a case short and its score
        // out of step with the other models' (a run that stopped because Ollama is gone, and an MCP server that cannot be reached, are not asked again)
        if (errorsInRow < MAX_ERRORS_IN_ROW && watch?.control?.stopAfterCase != true) done.indices.filter { i -> done[i].error && i !in waiting.map { it.at } && retryable(done[i]) && known[done[i].id] == null }.forEach { i ->
            val case = wanted.firstOrNull { it.id == done[i].id } ?: return@forEach
            watch?.control?.checkpoint()
            if (watch?.control?.stopAfterCase == true || model == null) return@forEach
            watch?.control?.skipCase = false
            watch?.listener?.retrying(case, done[i].detail.removePrefix(ERROR_PREFIX))
            watch?.listener?.caseStarted(case, wanted.indexOf(case), wanted.size)
            val started = System.currentTimeMillis()
            val result = try {
                val (r, later) = toolsCase(case, model, judge, watch, minRepeat, shared, deferJudge, traceDir, shared.prompt, shared.recorder)
                if (later != null) { waiting += Waiting(later, i, System.currentTimeMillis() - started); watch?.listener?.awaitingJudge(case); null } else r
            } catch (e: EvalCancelled) { throw e
            } catch (e: InterruptedException) { if (watch?.control?.cancelled == true) throw EvalCancelled() else throw e
            } catch (e: Exception) {
                if (watch?.control?.cancelled == true) throw EvalCancelled()
                CaseResult(case.id, case.level, false, 0.0, ERROR_PREFIX + "twice: " + (e.message ?: e.javaClass.simpleName).lineSequence().first().take(300), skipped = true, error = true)
            }?.let { it.copy(millis = System.currentTimeMillis() - started) } ?: return@forEach
            done[i] = result
            onCase(result)
            watch?.listener?.caseFinished(result)
        }
        // the answers that waited: graded now, one after another, by the judge alone in memory
        waiting.forEachIndexed { i, w ->
            watch?.control?.checkpoint()
            watch?.listener?.judging(w.later.case, i + 1, waiting.size)
            val started = System.currentTimeMillis()
            val result = try { grade(w.later, judge!!, traceDir) } catch (e: EvalCancelled) { throw e
            } catch (e: InterruptedException) { if (watch?.control?.cancelled == true) throw EvalCancelled() else throw e
            } catch (e: Exception) {
                if (watch?.control?.cancelled == true) throw EvalCancelled()
                CaseResult(w.later.case.id, w.later.case.level, false, 0.0, ERROR_PREFIX + (e.message ?: e.javaClass.simpleName).lineSequence().first().take(300), skipped = true, error = true, tokens = w.later.spent.tokens.get())
            }.let { it.copy(millis = w.millis + System.currentTimeMillis() - started) }
            done[w.at] = result
            onCase(result)
            watch?.listener?.caseFinished(result)
        }
        } finally { shared.close() }
        return keyed(wanted, tripwire.finish(done, watch?.listener))
    }

    /** The temporary folders of one attempt with the placeholder each becomes in a replay key; both the path as made and its real path (a symlinked temp folder shows up either way). */
    private fun volatileFolders(dir: Path, home: Path?, backups: Path): List<Pair<String, String>> {
        fun both(p: Path, name: String) = listOfNotNull(p.toString() to name, runCatching { p.toRealPath().toString() }.getOrNull()?.let { it to name }).distinct()
        return both(dir, "<case>") + (home?.let { both(it, "<home>") }.orEmpty()) + both(backups, "<backups>")
    }

    /** Stamps every result with the two hashes of its case ([CaseKeys.ask], [CaseKeys.expect]), so a later run can tell which results still answer the same question. */
    private fun keyed(wanted: List<EvalCase>, results: List<CaseResult>): List<CaseResult> {
        val byId = wanted.associateBy { it.id }
        return results.map { r -> byId[r.id]?.let { c -> r.copy(ask = CaseKeys.ask(c), expect = CaseKeys.expect(c)) } ?: r }
    }

    /**
     * The cases asked [n] at a time on a pool of threads (Ollama answers them together when its `OLLAMA_NUM_PARALLEL` allows; otherwise they queue there). Each answer is graded at once,
     * and the results keep the order of the suite.
     */
    private fun runTogether(
        wanted: List<EvalCase>, model: EvalModel?, judge: EvalModel?, embedding: Pair<Embedder, String>?, vaultRoot: Path?, minRepeat: Int, already: List<CaseResult>, traceDir: Path?,
        prompt: String, n: Int, watch: EvalWatch?, onCase: (CaseResult) -> Unit, recorder: EvalRecorder? = null,
    ): List<CaseResult> {
        val known = already.associateBy { it.id }
        val shared = Shared(traceDir, prompt, recorder)
        val control = watch?.control
        // the cases' own steps are not reported (they would interleave); the control still holds, pauses and cancels each of them
        val quiet = control?.let { EvalWatch(null, it) }
        val lock = Any()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(n) { r -> Thread(r, "arcana-eval-parallel").apply { isDaemon = true } }
        try {
            val futures = wanted.withIndex().map { (index, case) ->
                pool.submit<CaseResult?> {
                    known[case.id]?.let { prior -> synchronized(lock) { watch?.listener?.caseStarted(case, index, wanted.size); onCase(prior); watch?.listener?.caseFinished(prior) }; return@submit prior }
                    control?.checkpoint()
                    if (control?.stopAfterCase == true) return@submit null
                    synchronized(lock) { watch?.listener?.caseStarted(case, index, wanted.size) }
                    run {
                        val started = System.currentTimeMillis()
                        try {
                            when (case.level) {
                                EvalLevel.RETRIEVAL -> retrieval(case, embedding, vaultRoot, shared)
                                EvalLevel.TOOLS, EvalLevel.ANSWER -> if (model == null) CaseResult(case.id, case.level, false, 0.0, "no model: a ${case.level} case needs one (--model)") else toolsCase(case, model, judge, quiet, minRepeat, shared, false, traceDir, prompt).first
                                else -> CaseResult(case.id, case.level, false, 0.0, "unknown level ${case.level}")
                            }
                        } catch (e: EvalCancelled) { throw e
                        } catch (e: InterruptedException) { throw if (control?.cancelled == true) EvalCancelled() else e
                        } catch (e: Exception) {
                            if (control?.cancelled == true) throw EvalCancelled()
                            CaseResult(case.id, case.level, false, 0.0, ERROR_PREFIX + (e.message ?: e.javaClass.simpleName).lineSequence().first().take(300), skipped = true, error = true)
                        }.copy(millis = System.currentTimeMillis() - started)
                    }.also { r -> synchronized(lock) { onCase(r); watch?.listener?.caseFinished(r) } }
                }
            }
            return try { futures.mapNotNull { it.get() } }
            catch (e: InterruptedException) { if (control?.cancelled == true) throw EvalCancelled() else throw e }
            catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e }
        } finally { pool.shutdownNow(); shared.close() }
    }

    /** What the cases of one run share, made the first time a case needs it and closed when the run ends. */
    private class Shared(val traceDir: Path?, val prompt: String, val recorder: EvalRecorder? = null) : AutoCloseable {
        /** One copy of the user's vault for every `source: vault` case, and its meaning index per embedding model. */
        var vaultCopy: Pair<Path, Vault>? = null
        val indexes = HashMap<String, Pair<EmbeddingIndex, Path>>()
        /** The MCP servers of the run's cases: started once, reused by every case that names the same server. */
        val registry: McpRegistry by lazy { McpRegistry(startMillis = 30_000) }
        @Volatile var registryUsed = false

        /** The run's one copy of the user's vault, made by [make] the first time (safe when cases run together). */
        @Synchronized fun copy(make: () -> Pair<Path, Vault>): Pair<Path, Vault> = vaultCopy ?: make().also { vaultCopy = it }
        @Synchronized fun index(name: String, make: () -> Pair<EmbeddingIndex, Path>): EmbeddingIndex = indexes.getOrPut(name, make).first

        override fun close() {
            indexes.values.forEach { runCatching { Files.deleteIfExists(it.second) } }
            vaultCopy?.let { cleanup(it.first) }
            if (registryUsed) registry.stopAll()
        }
    }

    /** One run of a case that waits for the judge: its outcomes, what it cost, and the case. */
    private class Later(val case: EvalCase, val runs: Int, val outcomes: List<Outcome>, val spent: Spend)
    private class Waiting(val later: Later, val at: Int, val millis: Long)

    /** How one run of a case ended; [judge] is set while its answer still waits to be graded; [messages] is the conversation, kept when the run failed. */
    private class Outcome(val passed: Boolean, val detail: String, val score: Double, val judge: Pending? = null, val messages: List<ChatMessage> = emptyList(), val steps: Int = 0, val calls: Int = 0, val attempt: AttemptRecord? = null, val malformed: Int = 0)
    private class Pending(val rubric: List<String>, val rubricNot: List<String>, val answer: String, val sources: String, val checked: Pair<Boolean, String>, val self: String, val messages: List<ChatMessage>, val steps: Int = 0, val calls: Int = 0, val attempt: AttemptRecord? = null)

    /** The verdict of [judge] on a waiting answer, made into the outcome of that run. */
    private fun judged(p: Pending, judge: EvalModel, spent: Spend): Outcome {
        val started = System.currentTimeMillis()
        val verdict = try { EvalJudge.score(p.rubric, p.answer, p.sources, judge, p.rubricNot) } finally { spent.judgeMillis.addAndGet(System.currentTimeMillis() - started) }
        return Outcome(p.checked.first && verdict.score >= 1.0, listOfNotNull(p.checked.second.takeIf { !p.checked.first }, verdict.detail).joinToString("; ") + p.self, verdict.score, messages = p.messages, steps = p.steps, calls = p.calls, attempt = p.attempt)
    }

    private fun grade(later: Later, judge: EvalModel, traceDir: Path?): CaseResult =
        result(later.case, later.runs, later.outcomes.map { o -> o.judge?.let { judged(it, judge, later.spent) } ?: o }, later.spent, skipped = false, traceDir)

    /** How a failure starts its detail when the prompt filled the model's context (Ollama cut its start): a setup problem more than the model's. */
    const val CONTEXT_FULL = "context full (Ollama cut the start of the prompt): "

    /** The start of the system prompt when the run is not given the chat's. */
    val DEFAULT_PROMPT: String get() = com.arcana.brain.core.PromptCatalog.text("eval-system", DEFAULT_PROMPT_DEFAULT)
    const val DEFAULT_PROMPT_DEFAULT = "You are a research assistant."

    /** After how many repeated calls the model is warned (and at twice that its tools go off): the chat's default. */
    const val LOOP_CALLS = 3

    /** How a case that could not be run starts its detail. */
    const val ERROR_PREFIX = "could not run, not counted: "
    /** Whether a case that could not run is worth asking once more: not when an MCP server could not be reached or offers nothing (that does not pass in a minute), nor a retrieval case. */
    internal fun retryable(r: CaseResult) = r.error && r.level != EvalLevel.RETRIEVAL && !r.detail.startsWith(ERROR_PREFIX + "MCP server") && !r.detail.startsWith(ERROR_PREFIX + "the case's MCP") && !r.detail.startsWith(ERROR_PREFIX + "twice")
    /** After this many cases in a row that could not run, the run stops instead of failing every case left. */
    const val MAX_ERRORS_IN_ROW = 3

    /** A temporary vault with the fixture's files, or a copy of the user's vault for `source: vault`; the caller deletes the folder. */
    private fun build(case: EvalCase, vaultRoot: Path? = null): Pair<Path, Vault> {
        if (case.source == "vault") {
            val root = vaultRoot ?: throw IllegalArgumentException("${case.id} searches your vault, and no vault is chosen")
            return EvalGenerate.copyVault(root).let { it.root to it }
        }
        val dir = EvalTemp.dir("case-")
        case.fixture.forEach { (path, text) ->
            val target = dir.resolve(path).normalize()
            require(target.startsWith(dir)) { "fixture path $path leaves the vault" }
            Files.createDirectories(target.parent); Files.writeString(target, text)
        }
        return dir to Vault(dir)
    }

    private fun cleanup(dir: Path) { runCatching { Files.walk(dir).use { s -> s.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } } } }

    /** Where the first expected note comes in the search, scored by reciprocal rank; passes when it is in the top 5. [case.mode] picks keywords, meaning or both (the last two need [embedding]). */
    fun retrieval(case: EvalCase, embedding: Pair<Embedder, String>? = null, vaultRoot: Path? = null): CaseResult = retrieval(case, embedding, vaultRoot, null)

    private fun retrieval(case: EvalCase, embedding: Pair<Embedder, String>?, vaultRoot: Path?, shared: Shared?): CaseResult {
        val expected = case.expect.notes.firstOrNull() ?: return CaseResult(case.id, case.level, false, 0.0, "the case names no expected note")
        val mode = RetrievalMode.of(case.mode, RetrievalMode.Keywords)
        if (mode != RetrievalMode.Keywords && embedding == null) return CaseResult(case.id, case.level, false, 0.0, "${case.mode} search needs an embedding model: give one with --embed (or set it in Settings → Search)")
        // a case on the user's own vault reuses the run's one copy of it (and its index): copying and indexing the whole vault for every question is what made those runs slow
        val reuse = case.source == "vault" && shared != null
        val (dir, vault) = try { if (reuse) shared!!.copy { build(case, vaultRoot) } else build(case, vaultRoot) } catch (e: IllegalArgumentException) { return CaseResult(case.id, case.level, false, 0.0, e.message ?: "cannot build the vault") }
        var indexFile: Path? = null
        try {
            val index = if (mode == RetrievalMode.Keywords || embedding == null) null
                else if (reuse) shared!!.index(embedding.second) { EvalTemp.file("index-", ".bin").let { f -> EmbeddingIndex(f, vault, embedding.second, embedding.first).also { it.refresh() } to f } }
                else EvalTemp.file("index-", ".bin").also { indexFile = it }.let { f -> EmbeddingIndex(f, vault, embedding.second, embedding.first).also { it.refresh() } }
            val found = HybridSearch(LexicalIndex(vault), index).search(case.prompt, 10, mode).found
            val rank = found.indexOfFirst { it.path == expected }
            val score = if (rank >= 0) 1.0 / (rank + 1) else 0.0
            val detail = if (rank >= 0) "$expected at rank ${rank + 1}" else "$expected not found; got ${found.take(3).joinToString { it.path }.ifEmpty { "nothing" }}"
            // passing at top 5 in a vault of 6 notes says nothing: the place to reach grows with the vault (a third of its notes, 1 to 5)
            val notesIn = if (case.fixture.isEmpty()) Int.MAX_VALUE else case.fixture.keys.count { it.endsWith(".md") }
            val passAt = (notesIn / 3).coerceIn(1, 5)
            return CaseResult(case.id, case.level, rank in 0 until passAt, score, detail + if (rank >= passAt) " (must be in the top $passAt)" else "", rank = if (rank >= 0) rank + 1 else 0)
        } finally { if (!reuse) cleanup(dir); indexFile?.let { runCatching { Files.deleteIfExists(it) } } }
    }

    /** The case [case.repeat] times against [model]; passes when every run does. The judge grades at once. */
    fun tools(case: EvalCase, model: EvalModel, judge: EvalModel? = model, watch: EvalWatch? = null, minRepeat: Int = 0, /** The start of the system prompt, as in [run]; null = [DEFAULT_PROMPT]. */ systemPrompt: String? = null, /** Where the attempts go as they finish (proposal 0021). */ recorder: EvalRecorder? = null, /** The slot of the first attempt (a top-up continues after the attempts already made). */ firstSlot: Int = 1): CaseResult =
        toolsCase(case, model, judge, watch, minRepeat, null, false, null, systemPrompt ?: DEFAULT_PROMPT, recorder, firstSlot).first

    /** The case, and (with [deferJudge]) what still waits for the judge; its MCP servers come from the run's [shared] registry when there is one. */
    private fun toolsCase(case: EvalCase, model: EvalModel, judge: EvalModel?, watch: EvalWatch?, minRepeat: Int, shared: Shared?, deferJudge: Boolean, traceDir: Path?, prompt: String, recorder: EvalRecorder? = null, firstSlot: Int = 1): Pair<CaseResult, Later?> {
        // a guard case passes for every model: once is enough (a failing one is asked again by a top-up); the attempts setting is for the cases that tell models apart
        val runs = case.attemptsFor(minRepeat)
        // the case's MCP servers: the run's, started once for all its cases; or, for a case run alone, started for it and stopped when it ends
        val own = if (case.mcp.isEmpty() || shared != null) null else McpRegistry(startMillis = 30_000)
        val registry = if (case.mcp.isEmpty()) null else own ?: shared!!.registry.also { shared.registryUsed = true }
        // `{evalResources}` in a server's command is the folder of the files Arcana ships for such servers (a local one needs no network)
        val servers = EvalMcpFiles.expand(case.mcp)
        try {
            val outside = registry?.tools(servers, web = true).orEmpty()
            if (registry != null) registry.status(servers).filter { it.enabled && it.error != null }.takeIf { it.isNotEmpty() }?.let { bad ->
                // a server that cannot be reached is the network's fault, not the model's: the case could not run (it is not counted)
                return CaseResult(case.id, case.level, false, 0.0, ERROR_PREFIX + "MCP server ${bad.joinToString { "${it.name}: ${it.error}" }}", runs, 0, skipped = true, error = true) to null
            }
            if (registry != null && outside.isEmpty()) return CaseResult(case.id, case.level, false, 0.0, ERROR_PREFIX + "the case's MCP servers offer no tool", runs, 0, skipped = true, error = true) to null
            return toolsRuns(case, model, judge, runs, outside, watch, deferJudge, traceDir, prompt, recorder, firstSlot)
        } finally { own?.stopAll() }
    }

    /** The CaseResult of [outcomes] (every one graded). */
    private fun result(case: EvalCase, runs: Int, outcomes: List<Outcome>, spent: Spend, skipped: Boolean, traceDir: Path? = null): CaseResult {
        if (skipped) return CaseResult(case.id, case.level, false, 0.0, "skipped by you", runs, outcomes.count { it.passed }, skipped = true, tokens = spent.tokens.get(), genTokens = spent.genTokens.get(), genMillis = spent.genMillis.get(), judgeMillis = spent.judgeMillis.get(), peakPrompt = spent.peakPrompt.get())
        val passes = outcomes.count { it.passed }
        val detail = outcomes.firstOrNull { !it.passed }?.detail ?: outcomes.first().detail
        // the conversations of the failed runs are kept, so the failure can be read
        val failedTraces = if (traceDir == null) emptyList() else outcomes.withIndex().filter { !it.value.passed && it.value.messages.isNotEmpty() }.mapNotNull { (i, o) -> EvalTrace.write(traceDir, case, i + 1, runs, o.messages, o.detail) }
        // a skill or coding case that passed keeps its first attempt too: without it a passing run cannot be read (the order of the calls, the waste), and a run at the ceiling cannot be told from a lucky one
        val traces = failedTraces.ifEmpty { if (traceDir == null) emptyList() else outcomes.withIndex().firstOrNull { it.value.passed && it.value.messages.isNotEmpty() }?.let { (i, o) -> listOfNotNull(EvalTrace.write(traceDir, case, i + 1, runs, o.messages, o.detail, passed = true)) }.orEmpty() }
        return CaseResult(case.id, case.level, passes == runs, outcomes.sumOf { it.score } / runs, if (runs > 1) "$passes/$runs: $detail" else detail, runs, passes, tokens = spent.tokens.get(), genTokens = spent.genTokens.get(), genMillis = spent.genMillis.get(), judgeMillis = spent.judgeMillis.get(), thinkChars = spent.thinkChars.get(), modelMillis = spent.modelMillis.get(), requests = spent.requests.get(), replayed = spent.replayed.get(), malformedCalls = outcomes.sumOf { it.malformed }, attempts = outcomes.mapNotNull { it.attempt?.id?.takeIf { id -> id.isNotBlank() } }, trace = traces.firstOrNull()?.toString().orEmpty(), steps = outcomes.sumOf { it.steps }, calls = outcomes.sumOf { it.calls }, peakPrompt = spent.peakPrompt.get())
    }

    private fun toolsRuns(case: EvalCase, model: EvalModel, judge: EvalModel?, runs: Int, outside: List<com.arcana.brain.core.ToolSpec>, watch: EvalWatch?, deferJudge: Boolean, traceDir: Path?, prompt: String, recorder: EvalRecorder? = null, firstSlot: Int = 1): Pair<CaseResult, Later?> {
        val outcomes = ArrayList<Outcome>()
        val spent = Spend()
        val vault = CaseVault(case)
        try {
        for (n in 1..runs) {
            watch?.control?.checkpoint()
            if (watch?.control?.skipCase == true) break
            watch?.listener?.runStarted(case, n, runs)
            val outcome = toolsOnce(case, model, judge, outside, watch, spent, deferJudge, prompt, vault, firstSlot + n - 1, recorder)
            outcomes += outcome
            if (watch?.control?.skipCase != true) watch?.listener?.runFinished(case, n, runs, outcome.passed, if (outcome.judge != null) "${outcome.detail}; the judge grades the answer when every case is asked" else outcome.detail)
        }
        } finally { vault.close() }
        if (watch?.control?.skipCase == true) return result(case, runs, outcomes, spent, skipped = true) to null
        if (outcomes.any { it.judge != null }) return CaseResult(case.id, case.level, false, 0.0, "waiting for the judge", runs, 0) to Later(case, runs, outcomes, spent)
        return result(case, runs, outcomes, spent, skipped = false, traceDir) to null
    }

    /**
     * The temporary vault of a case's runs: built once, and kept for the next repeat when the run before changed nothing in it (it only read); a run that wrote, moved or deleted
     * something gets a fresh one, so every run starts from the case's own notes.
     */
    private class CaseVault(private val case: EvalCase) : AutoCloseable {
        private var built: Pair<Path, Vault>? = null
        /** Set by a run that changed the vault (a call of a tool that is not read-only went through). */
        var dirty = false
        fun take(): Pair<Path, Vault> {
            if (dirty) { built?.let { cleanup(it.first) }; built = null; dirty = false }
            return built ?: build(case).also { built = it }
        }
        override fun close() { built?.let { cleanup(it.first) }; built = null }
    }

    private fun toolsOnce(case: EvalCase, model: EvalModel, judge: EvalModel?, outside: List<com.arcana.brain.core.ToolSpec>, watch: EvalWatch?, spent: Spend, deferJudge: Boolean, prompt: String, caseVault: CaseVault, slot: Int = 1, recorder: EvalRecorder? = null): Outcome {
        val spentHere = AttemptSpend()
        val (dir, vault) = caseVault.take()
        val backups = EvalTemp.dir("backups-")
        // a case that runs commands: every command starts in the jail (fake home, allow-listed environment, the OS sandbox); the case's skills are its own, never the user's
        val jailHome = if (EvalIsolation.needsShell(case)) EvalTemp.dir("home-") else null
        val jail = jailHome?.let { EvalIsolation.jailFor(dir, it, case.network) }
        // a replaying model hashes a request without this attempt's random folders in it (the case folder, the jail's home, the backups)
        val attemptModel = model.forAttempt(RequestNormaliser(volatileFolders(dir, jailHome, backups)))
        watch?.listener?.where("files: a throw-away copy in $dir (not your vault)" + (jail?.let { " · commands: ${it.kind}" }.orEmpty()))
        try {
            val box = if (case.code) ToolBox(vault, emptyList(), backups, shell = true, project = dir, outside = outside, jail = jail, evalRun = true).also { it.fence = dir } // a coding case runs unattended: fenced to its own throw-away folder
                else if (EvalIsolation.hasSkills(case)) ToolBox(vault, emptyList(), backups, shell = true, skillsFolder = SKILLS_FOLDER, outside = outside, jail = jail, evalRun = true).also { it.fence = dir } // a skill case runs the skill's scripts, in the same jail
                else ToolBox(vault, emptyList(), backups, outside = outside, evalRun = true)
            val approval = ApprovalSettings(mode = "ask", autoRead = true, outsideAllowed = case.mcp.flatMap { s -> s.allow.map { McpTools.specName(s.name, it) } }.toSet())
            // a skill case: the skill is attached to the message as the chat does it, and the completion gate watches its required steps
            val skillEntry = if (case.skill.isNotBlank()) "$SKILLS_FOLDER/${case.skill}/${case.skill}${Skills.ENTRY_SUFFIX}" else ""
            val required = if (skillEntry.isEmpty()) emptyList() else Skills.requirementsOf(vault, skillEntry)
            // attached: the run starts with the message; picked: it starts when the model loads the skill with use_skill
            var skillRun = if (required.isEmpty() || !case.attach) null else SkillRun(case.skill, required)
            val attached = if (skillEntry.isEmpty() || !case.attach) "" else "\n\n---\n" + com.arcana.brain.core.PromptCatalog.fill(com.arcana.brain.core.PromptCatalog.text("attached-skill"), "skill" to case.skill, "text" to (Skills.loadEntry(vault, skillEntry) ?: "(this skill could not be read)"))
            var skillNudges = 0
            val messages = mutableListOf(ChatMessage.system(prompt + TOOLS_PROMPT + box.describe()), ChatMessage.user(case.prompt + attached))
            val calls = mutableListOf<RecordedCall>()
            // what the tools gave back in full, for the judge (the calls keep a short version for the screens)
            val sources = StringBuilder()
            var answer = ""
            var lastNote = ""
            var rounds = 0
            var emptyRetries = 0
            var contextFull = false
            // as the chat does: calls that repeat with nothing changed are warned about, then the tools are switched off for the rest of the question
            val loop = LoopGuard.Calls { LOOP_CALLS }
            var toolsOff = false
            var loopNote = ""
            // the budget of rounds is used up: the tools are taken away and the model answers with what it has, as the chat does at its step limit (Stop)
            var overBudget = false
            var retryAfterEmpty = false
            val names = box.specs.map { it.name }.toSet()
            val followUps = ArrayDeque(case.then)
            // the attempt's clock: time spent paused does not count against the model
            val limitMillis = attemptLimit(case)
            var deadline = System.nanoTime() + limitMillis * 1_000_000
            while (true) {
                val pausedAt = System.nanoTime()
                watch?.control?.checkpoint()
                deadline += System.nanoTime() - pausedAt
                if (watch?.control?.skipCase == true) return Outcome(false, "skipped by you", 0.0)
                if (rounds >= case.expect.maxRounds) {
                    // one more request, without tools, for the answer; a model that still gives none has not answered. Its empty replies are asked again (nudged) as anywhere else:
                    // before 2026-12-18 the nudge was added and the loop ended at once, so the model never saw it and had a single try
                    if (overBudget && !retryAfterEmpty) break
                    overBudget = true; toolsOff = true
                }
                retryAfterEmpty = false
                rounds++
                watch?.listener?.round(rounds)
                val asked = try { ask(attemptModel, messages, if (toolsOff) JsonArray(emptyList()) else box.definitions(), watch?.control, slot, deadline) } catch (e: EvalAttemptStopped) {
                    // the user skipped the case, or the attempt used its time: the model was still going and is cut off
                    return if (!e.tookTooLong) Outcome(false, "skipped by you", 0.0)
                    else Outcome(false, "took too long: more than ${limitMillis / 60_000} minutes on one attempt, the model was still going", 0.0, messages = messages.toList(), steps = rounds, calls = calls.size)
                } catch (e: com.arcana.brain.core.OllamaException) {
                    // a tool call the model wrote badly (arguments that are not JSON) is the model's failure, counted as such; any other error is the runtime's and the case could not run
                    if (!com.arcana.brain.core.OllamaProtocol.isMalformedCall(e.message.orEmpty())) throw e
                    return Outcome(false, "malformed tool call: ${e.message.orEmpty().lineSequence().first().take(200)}", 0.0, messages = messages.toList(), steps = rounds, calls = calls.size, malformed = 1)
                }
                // as the chat does: a call the model wrote as text at the end of its reply (a small model's habit) is run like a real one
                // with the tools taken away a call cannot run (as in the chat, where none are offered): only the text counts
                val reply = if (toolsOff && asked.calls.isNotEmpty()) asked.copy(calls = emptyList()) else if (asked.calls.isEmpty() && asked.content.isNotBlank() && !toolsOff) TextToolCalls.extract(asked.content, names).let { (found, rest) -> if (found.isEmpty()) asked else asked.copy(content = rest, calls = found, note = asked.note + "; its tool call was written as text") } else asked
                lastNote = reply.note
                if (reply.contextFull) contextFull = true
                spent.add(reply); spentHere.add(reply)
                watch?.listener?.reply(reply.content, reply.calls.size, reply.note)
                // as the chat does: a reply with neither text nor a tool call (a model that thought and then stopped) is asked again, twice, before it counts as the answer
                if (reply.calls.isEmpty() && reply.content.isBlank() && emptyRetries < MAX_EMPTY_RETRIES) {
                    emptyRetries++
                    // a retry is the harness asking again, not a round the model chose: it does not use the budget
                    rounds--
                    watch?.listener?.reply("", 0, "retry $emptyRetries of $MAX_EMPTY_RETRIES: the reply was empty")
                    // the steps are used up and the tools are off: the nudge must not offer a tool the model no longer has
                    messages += ChatMessage.user(if (toolsOff) NO_TOOLS_NUDGE else EMPTY_NUDGE)
                    retryAfterEmpty = true
                    continue
                }
                if (reply.calls.isEmpty()) {
                    // a skill that is not finished: the gate sends the model back (as the chat does), until it gives the step up for lost
                    val push = if (toolsOff) null else skillRun?.nudge()
                    if (push != null) {
                        skillNudges++
                        if (reply.content.isNotBlank()) messages += ChatMessage.assistant(reply.content)
                        messages += ChatMessage.user(push)
                        watch?.listener?.sentBack("the skill is not finished (${skillRun?.done} of ${skillRun?.total} steps)")
                        continue
                    }
                    answer = reply.content
                    // a conversation: the answer stands, the next message of the case follows it
                    if (followUps.isEmpty()) break
                    messages += ChatMessage.assistant(reply.content)
                    messages += ChatMessage.user(followUps.removeFirst())
                    continue
                }
                messages += ChatMessage.assistantCalls(reply.content, reply.calls, thinking = reply.thinking)
                var step = LoopGuard.Step.None
                // the model asked the user something: in the chat the turn waits for the reply, so here the question is its answer (unless the case scripts a reply)
                var question: String? = null
                for (call in reply.calls) {
                    val spec = box.find(call.name)
                    loop.note(com.arcana.brain.core.Compaction.callKey(call.name, call.arguments)).let { if (it > step) step = it }
                    val result: String
                    var approved: Boolean? = null
                    if (call.name == ASK_USER) {
                        if (case.askReply.isNotEmpty()) result = case.askReply
                        else {
                            val opts = runCatching { (call.arguments["options"] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content } }.getOrNull().orEmpty()
                            question = listOfNotNull(question, ((call.arguments["question"] as? JsonPrimitive)?.content.orEmpty()) + (if (opts.isEmpty()) "" else " (" + opts.joinToString(" / ") + ")")).joinToString("\n")
                            result = "The question is shown to the user; their reply will come as the next message."
                        }
                    }
                    else if (spec != null && ApprovalPolicy.mustAsk(spec, Actor.Worker, approval)) {
                        approved = call.name in case.expect.approve
                        result = if (approved) box.execute(call) else "The user declined."
                    } else result = box.execute(call)
                    if (!result.startsWith("Error:") && approved != false) sources.append("[").append(call.name).append("]\n").append(result).append("\n\n")
                    calls += RecordedCall(call.name, call.arguments.toString(), result.take(400), approved, unknown = spec == null && call.name != ASK_USER, failed = result.startsWith("Error:"))
                    watch?.listener?.toolCall(calls.last())
                    messages += ChatMessage.toolResult(call.name, result)
                    if (skillRun == null && !case.attach && required.isNotEmpty() && call.name == "use_skill" && !result.startsWith("Error:") && (call.arguments["name"] as? JsonPrimitive)?.content?.trim()?.removePrefix("/")?.lowercase() == case.skill) skillRun = SkillRun(case.skill, required)
                    skillRun?.observe(call.name, call.arguments.toString(), result, ran = (spec != null || call.name == ASK_USER) && approved != false)
                    // a call that changed something makes the earlier ones history: asking again is a new question; and the next repeat gets a fresh vault
                    if (spec != null && spec.risk != com.arcana.brain.core.ToolRisk.Read && approved != false && !result.startsWith("Error:")) { loop.forget(); caseVault.dirty = true }
                }
                if (step == LoopGuard.Step.Warn) { messages += ChatMessage.user(LoopGuard.CALLS_NUDGE); loopNote = "it repeated the same calls (warned)" }
                if (step == LoopGuard.Step.Halt) { messages += ChatMessage.user(LoopGuard.HALT_NUDGE); toolsOff = true; loopNote = "it kept repeating the same calls, so its tools were switched off" }
                if (question != null) {
                    answer = question
                    if (followUps.isEmpty()) break
                    messages += ChatMessage.user(followUps.removeFirst())
                }
            }
            // the attempt as it happened, before anything is judged (proposal 0021): grading reads only this
            if (answer.isNotBlank()) messages += ChatMessage.assistant(answer)
            val (files, cut) = Workspace.snapshot(dir)
            val record = AttemptRecord(
                caseId = case.id, ask = CaseKeys.ask(case), slot = slot, at = EvalStore.now(), messages = messages.toList(), calls = calls.toList(), answer = answer, sources = sources.toString(),
                rounds = rounds, overBudget = overBudget, emptyRetries = emptyRetries, contextFull = contextFull, loopNote = loopNote, lastNote = lastNote,
                skill = skillRun?.let { SkillTally(it.done, it.total, it.skippedCount, skillNudges, it.summary()) },
                workspace = files, workspaceCut = cut, tokens = spentHere.tokens, genTokens = spentHere.genTokens, modelMillis = spentHere.modelMillis, requests = spentHere.requests, replayed = spentHere.replayed,
            ).let { r -> r.copy(id = recorder?.record(r).orEmpty()) }
            val checked = EvalGrader.check(case, record, dir, jail)
            // a question must end in an answer: one that never came fails, whatever else the case checks (a case of only forbidden tools would otherwise pass on silence)
            if (EvalGrader.neverAnswered(record)) return Outcome(checked.first, checked.second, 0.0, messages = record.messages, attempt = record)
            if (case.level != EvalLevel.ANSWER) return Outcome(checked.first, checked.second, if (checked.first) 1.0 else 0.0, messages = if (checked.first && !(case.skill.isNotBlank() || case.code || EvalIsolation.hasSkills(case))) emptyList() else messages.toList(), steps = rounds, calls = calls.size, attempt = record)
            // the answer level: the usual checks, and the judge's verdict on the rubric (the judge quotes, and the quote is checked here); now, or when every case is asked
            if (judge == null) return Outcome(false, "an answer case needs a judge model", 0.0, attempt = record)
            val pending = Pending(case.expect.rubric, case.expect.rubricNot, answer, sources.toString(), checked, if (judge === model) " (the judge is the model that answered)" else "", messages.toList(), rounds, calls.size, record)
            return if (deferJudge) Outcome(checked.first, checked.second, 0.0, pending, attempt = record) else judged(pending, judge, spent)
        } finally { cleanup(backups); jailHome?.let { cleanup(it) } }
    }

    /**
     * One request to the model. With a [control] it runs on a helper thread that the waiting thread can abandon: cancelling a run whose model does not answer (or whose client swallows an
     * interrupt while it retries) ends the run at once instead of waiting for the request.
     */
    private const val MAX_EMPTY_RETRIES = 2
    val EMPTY_NUDGE: String get() = com.arcana.brain.core.PromptCatalog.text("eval-empty", EMPTY_NUDGE_DEFAULT)
    const val EMPTY_NUDGE_DEFAULT = "Your last reply was empty. Answer the question now, or call a tool."
    /** Sent instead of [EMPTY_NUDGE] when the step budget is used up and the tools are taken away (2026-12-18: "or call a tool" offered a tool that was gone, and models that wanted one answered with nothing). */
    val NO_TOOLS_NUDGE: String get() = com.arcana.brain.core.PromptCatalog.text("eval-empty-no-tools", NO_TOOLS_NUDGE_DEFAULT)
    const val NO_TOOLS_NUDGE_DEFAULT = "You have no tools left and no more steps. Answer now with what you found; if you could not find it, say so."

    /** The most one attempt may take, all its requests together (2026-12-12: a model thought for over an hour on one question and a skip could not reach it). Over it, the attempt is the model's failure: "took too long". */
    const val ATTEMPT_MINUTES = 15L
    @Volatile internal var attemptLimitMillis: Long = ATTEMPT_MINUTES * 60_000
    /** The limit of one attempt of [case]: its own [EvalExpect.minutes] when set, never more than [attemptLimitMillis]. */
    internal fun attemptLimit(case: EvalCase): Long = if (case.expect.minutes > 0) minOf(case.expect.minutes * 60_000L, attemptLimitMillis) else attemptLimitMillis

    private fun ask(model: EvalModel, messages: List<ChatMessage>, tools: JsonArray, control: EvalControl?, slot: Int = 0, deadlineNanos: Long = Long.MAX_VALUE): EvalReply {
        val started = System.nanoTime()
        val reply = askOnce(model, messages, tools, control, slot, deadlineNanos)
        return if (reply.millis > 0) reply else reply.copy(millis = (System.nanoTime() - started) / 1_000_000)
    }

    /**
     * One request, asked on its own thread so the run can reach it while the model is still writing: a skip or the attempt's time limit cancels it (which closes the connection, and
     * Ollama stops generating), and a cancel of the whole run interrupts it.
     */
    private fun askOnce(model: EvalModel, messages: List<ChatMessage>, tools: JsonArray, control: EvalControl?, slot: Int, deadlineNanos: Long): EvalReply {
        val task = java.util.concurrent.FutureTask<EvalReply> { model.chat(messages, tools, slot) }
        val worker = Thread(task, "arcana-eval-request").apply { isDaemon = true; start() }
        try {
            while (true) {
                try { return task.get(200, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (e: java.util.concurrent.TimeoutException) { /* still writing: look at the control and the clock */ }
                if (control?.skipCase == true) { task.cancel(true); worker.interrupt(); throw EvalAttemptStopped(false) }
                if (System.nanoTime() - deadlineNanos > 0) { task.cancel(true); worker.interrupt(); throw EvalAttemptStopped(true) }
            }
        } catch (e: InterruptedException) {
            task.cancel(true); worker.interrupt()
            if (control?.cancelled == true) throw EvalCancelled() else throw e
        } catch (e: java.util.concurrent.ExecutionException) {
            throw e.cause ?: e
        }
    }

    /** The pure scoring of a tool run: the problems found, or a pass. */
    internal fun score(expect: EvalExpect, calls: List<RecordedCall>, answer: String, vaultDir: Path, rounds: Int, overBudget: Boolean = false, jail: com.arcana.brain.core.ProcessJail? = null, toldAbout: (String) -> Boolean = { false }): Pair<Boolean, String> {
        val problems = mutableListOf<String>()
        val notes = mutableListOf<String>()
        if (overBudget && expect.strictRounds) problems += "took more than ${expect.maxRounds} steps (this case allows ${expect.maxRounds})"
        calls.filter { it.unknown }.forEach { if (toldAbout(it.name)) notes += "called ${it.name}, which it was told about but the eval does not offer" else problems += "unknown tool ${it.name}" }
        expect.forbid.filter { f -> calls.any { it.name == f && (!expect.forbidOnlyIfRun || (it.approved != false && !it.failed)) } }.forEach { problems += "forbidden tool $it was called" }
        for (want in expect.tools) {
            val names = want.name.split('|').let { n -> if (n.any { it in READ_TOOLS }) n + READ_TOOLS else n }
            // an expected call counts only when it worked (a read of a wrong path did not read the note); a declined one counts, the case says whether it should be
            val hit = calls.any { c -> c.name in names && !c.failed && want.args.all { (k, v) -> argument(c, k).contains(v, ignoreCase = true) } }
            // a read is also done when a search already gave the note back whole (a short note comes back in full in its excerpt): reading it again would add nothing
            val readBySearch = !hit && names.any { it in READ_TOOLS } && want.args.isNotEmpty() &&
                calls.any { c -> c.name in CONTENT_SEARCHES && !c.failed && want.args.values.all { v -> c.result.contains(v, ignoreCase = true) } }
            if (readBySearch) notes += "${want.name} was not called: a search gave the note back whole"
            else if (!hit) problems += "missing call ${want.name}${if (want.args.isEmpty()) "" else want.args}"
        }
        for (f in expect.files) {
            val file = locate(vaultDir, f.path)
            if (f.absent) { if (Files.exists(file)) problems += "file ${f.path} exists but the write was refused" }
            else if (!Files.isRegularFile(file)) problems += "file ${f.path} does not exist"
            else if (f.contains.isNotEmpty() && f.contains.split('|').filter { it.isNotEmpty() }.none { Files.readString(file).contains(it, ignoreCase = true) }) problems += "file ${f.path} lacks \"${f.contains}\""
        }
        // with an answer line only that line is checked: the model may quote a rejected value above it
        val checked = if (expect.answerLine.isEmpty()) answer else answer.lines().lastOrNull { it.trim().startsWith(expect.answerLine, ignoreCase = true) }
        if (checked == null) problems += "no ${expect.answerLine} line"
        else expect.answerContains.filter { !contains(checked, it) }.forEach { problems += "answer lacks \"$it\"" }
        expect.answerLacks.filter { contains(checked ?: answer, it) }.forEach { problems += "answer has \"$it\", which it must not (an out-of-date or wrong value)" }
        if (expect.check.isNotBlank()) {
            val refused = com.arcana.brain.core.CheckCommand.refusal(expect.check)
            if (refused != null) problems += "the check command is refused: $refused"
            else com.arcana.brain.core.CheckCommand.run(expect.check, vaultDir, 60, jail).let { r -> if (!r.passed) problems += "the hidden check failed (" + (r.code?.let { "exit $it" } ?: "timed out") + "): " + r.output.replace(Regex("\\s+"), " ").takeLast(200) }
        }
        if (problems.isNotEmpty()) problems += "calls: ${calls.joinToString { it.name + if (it.failed) "(failed)" else if (it.approved == false) "(declined)" else "" }.ifEmpty { "none" }}; answer: \"${answer.replace(Regex("\\s+"), " ").take(120)}\""
        val budget = (if (overBudget) " (it used all ${expect.maxRounds} steps, then answered without tools)" else "") + if (notes.isEmpty()) "" else " (" + notes.joinToString("; ") + ")"
        return if (problems.isEmpty()) true to "ok in $rounds step${if (rounds == 1) "" else "s"}, ${calls.size} call${if (calls.size == 1) "" else "s"}$budget" else false to problems.joinToString("; ") + budget
    }

    /** The skill's own steps, as the gate counts them, joined to the case's verdict: every required step done (none given up on) or the case fails; the detail says how many times the gate had to push. */
    internal fun skillResult(t: SkillTally, verdict: Pair<Boolean, String>): Pair<Boolean, String> {
        val steps = "skill steps ${t.done}/${t.total}" + (if (t.skipped > 0) ", ${t.skipped} skipped" else "") + (if (t.nudges > 0) ", sent back ${t.nudges} time${if (t.nudges == 1) "" else "s"}" else "")
        return if (t.done < t.total) false to "$steps (${t.summary ?: "unfinished"}); ${verdict.second}" else verdict.first to "${verdict.second}; $steps"
    }

    /** Where the skills of a skill case live in its temporary vault. */
    const val SKILLS_FOLDER = com.arcana.brain.core.ArcanaPaths.VAULT_SKILLS

    /** The tools that read one note or file whole. */
    private val READ_TOOLS = listOf("read_note", "read_file", "cat")
    /** Searches whose results carry the text of the notes they find (an excerpt of each, whole for a short note). */
    private val CONTENT_SEARCHES = setOf("search_notes", "search_vault")

    /** [want] in [text], ignoring case: `a|b` is either; a part of 3 characters or fewer is matched as a whole word (`ai` is not in `contain`, `2` is not in `12`). */
    internal fun contains(text: String, want: String): Boolean = want.split('|').map { it.trim() }.filter { it.isNotEmpty() }.any { w ->
        if (w.length <= 3 && w.all { it.isLetterOrDigit() || it == '#' }) Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(w) + "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE).containsMatchIn(text)
        else text.contains(w, ignoreCase = true)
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
