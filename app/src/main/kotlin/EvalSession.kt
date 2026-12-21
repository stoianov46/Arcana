package com.arcana.brain.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.arcana.brain.core.Embedder
import com.arcana.brain.core.OllamaClient
import com.arcana.brain.core.eval.attemptsFor
import com.arcana.brain.core.eval.CaseResult
import com.arcana.brain.core.eval.EvalCancelled
import com.arcana.brain.core.eval.EvalCase
import com.arcana.brain.core.eval.EvalTopUp
import com.arcana.brain.core.eval.JudgeCheck
import com.arcana.brain.core.eval.EvalStats
import com.arcana.brain.core.eval.EvalPrepare
import com.arcana.brain.core.eval.JournalHead
import com.arcana.brain.core.eval.EvalCatalog
import com.arcana.brain.core.eval.EvalControl
import com.arcana.brain.core.eval.EvalLevel
import com.arcana.brain.core.eval.EvalJudges
import com.arcana.brain.core.eval.EvalListener
import com.arcana.brain.core.eval.EvalRun
import com.arcana.brain.core.eval.EvalRunner
import com.arcana.brain.core.eval.EvalSetup
import com.arcana.brain.core.eval.EvalStore
import com.arcana.brain.core.eval.EvalSuite
import com.arcana.brain.core.eval.EvalWatch
import com.arcana.brain.core.eval.OllamaEvalModel
import com.arcana.brain.core.eval.RecordedCall
import java.nio.file.Path

/** What the user asked for, to be shown on the Evals page and started only by the user: a suite (all of it, or one case) and the level. */
class EvalRequest(val suite: String, val level: String? = null, val caseId: String? = null)

/**
 * One eval run that the user watches and steers, in the foreground (proposal 0010): it is made ready, started by the user, shows what it is doing step by step, can be paused, have a case
 * skipped, be stopped after the case or cancelled, and ends by asking whether to save. It is never started by itself, and closing its page cancels it. [save] false (a single case) never
 * writes a run.
 */
/** A run that follows in a sequence: its suite, model (null: the chat model) and reasoning (null: as the Chat). */
data class NextRun(val suite: String, val model: String?, val thinking: String?, val needsModel: Boolean, /** The cases the run will ask, when it asks only some (a rerun, a run that completes a saved one); null: the whole suite. */ val asks: Set<String>? = null)

class EvalSession(
    private val app: AppContext, val suite: EvalSuite, val level: String?, private val vaultRoot: Path?, val save: Boolean,
    /** The model for this run only (the chat model is not changed); null = the chat model. */ private val modelOverride: String? = null,
    /** The reasoning for this run only (`default`, `off`, `on`, `low`, `medium`, `high`); null = as set for the chat. */ private val thinkingOverride: String? = null,
    /** The sampling and context of this run ([com.arcana.brain.core.eval.EvalModelChoice]); null = the model's last choice, or the defaults. Never the Chat's. */ private val choice: com.arcana.brain.core.eval.EvalModelChoice? = null,
    /** The runs that follow this one in a sequence (`model › suite`). */ val upNext: List<String> = emptyList(),
    /** The same runs as [upNext], as what they will run (to estimate their time from earlier runs of the same model at the same reasoning). */ private val upNextRuns: List<NextRun> = emptyList(),
    /** Which run of a sequence this is (`run 3 of 24 · model › suite`), or null for a run on its own. */ val sequence: String? = null,
    /** In a sequence: the cases of the runs before this one, and of all the runs together (0 = not a sequence), for the progress of the whole. */ val casesBefore: Int = 0, val casesAll: Int = 0,
    /** In a sequence: the suites the model of this run goes through, which of them this is (0-based) and the model's name, for the middle progress bar. */ val modelSuites: Int = 1, val modelSuiteAt: Int = 0, val modelName: String = "",
    /** In a sequence: every run of it (label and number of cases) and how the finished ones went, for the chart of the whole. */ val stepPlan: List<StepTally> = emptyList(), val finished: List<StepTally> = emptyList(),
    /** In a sequence: the next run starts by itself when this one is saved. */ val sequenceAuto: Boolean = false,
    /** Attempts per case for this run only (at least that many); null = Settings → Evals → Attempts per case. */ repeatOverride: Int? = null,
    /** Cases asked at the same time (1 = one after another). */ val parallel: Int = 1,
    /** The sequence this run belongs to, saved with it ([EvalRun.sequence]); blank for a run on its own. */ private val sequenceId: String = "", /** The plan this run is a step of, written to the journal so a continued run goes on with the rest of it. */ private val journalPlan: com.arcana.brain.core.eval.JournalPlan? = null,
    /** Continuing an unfinished run: the cases it already finished (they are not asked again) and its journal, which goes on being written. */ val resume: List<CaseResult> = emptyList(), private val resumeFile: java.nio.file.Path? = null,
    /** A rerun of the cases a saved run did not pass: the setup text of that run (the model, reasoning, sampling and context are set exactly as it had them) and its time. [resume] then holds the cases it passed. */
    val setupFrom: String? = null, val rerunOf: String = "",
    /** More attempts for a saved run (not a new run): the run, the attempts every case should end with, whether only the cases that passed some attempts and failed others are asked, and which cases (empty: all of the run). The run is saved again, as it was, with the new attempts added. */
    val topUp: EvalRun? = null, val topUpTarget: Int = 0, val topUpSettle: Boolean = false, val topUpOnly: Set<String> = emptySet(),
    /** Completing the set of cases ([com.arcana.brain.core.eval.EvalFill]): [suite] holds every case; only those this model has no result for in its saved run are asked, and they are added to that run. */
    val fillMissing: Boolean = false,
) {
    enum class Phase { Ready, Running, Paused, Done, Cancelled, Failed }

    companion object {
        /** The setup text a run of [model] at [thinking] with [choice] would be saved with (null choice: the model's last one, or the defaults): the Run page uses it to see which saved runs a plan may complete. */
        fun setupOf(config: com.arcana.brain.core.AppConfig, model: String?, thinking: String?, choice: com.arcana.brain.core.eval.EvalModelChoice?): String =
            (model ?: config.model).let { m -> EvalSetup.describe(com.arcana.brain.core.eval.EvalProfile.config(config, m, thinking, choice ?: com.arcana.brain.core.eval.EvalProfile.choice(config, m))) }
    }

    /** What Arcana is now ([com.arcana.brain.core.eval.HarnessPrint]); a run keeps it, so a later comparison knows which runs were made under which harness. */
    private val harnessNow: String by lazy { com.arcana.brain.core.eval.HarnessPrint.current().encode() }
    /**
     * The settings of this run: Ollama's address and the like from the app, and everything that changes what the model does from the run itself (its reasoning, sampling and
     * context, and the eval system prompt), never from the Chat; a rerun takes them from the saved run.
     */
    private val runConfig = (modelOverride ?: app.config.model).let { m ->
        val own = com.arcana.brain.core.eval.EvalProfile.config(app.config, m, thinkingOverride, choice ?: com.arcana.brain.core.eval.EvalProfile.choice(app.config, m))
        if (setupFrom != null) EvalSetup.restore(own, setupFrom) else own
    }
    val model: String = runConfig.model
    val setup: String = EvalSetup.describe(runConfig) + (if (parallel > 1) " · parallel $parallel" else "")
    /** The cases of [suite] this run is about, whatever the model has (the level of the run applies). */
    private val wanted: List<EvalCase> = suite.cases.filter { level == null || it.level == level }
    /** With [fillMissing]: the saved run this one completes and the cases it asks (see [com.arcana.brain.core.eval.EvalFill]). */
    val fillPlan: com.arcana.brain.core.eval.EvalFill.Plan? = if (!fillMissing) null else {
        val noModel = wanted.none { it.level != EvalLevel.RETRIEVAL }
        com.arcana.brain.core.eval.EvalFill.plan(EvalCatalog.store(vaultRoot)?.runs(suite.name).orEmpty(), suite.name, wanted, if (noModel) "none" else model, if (noModel) "" else setup, harnessNow)
    }
    val cases: List<EvalCase> = fillPlan?.missing ?: wanted.let { c -> if (topUp != null && topUpOnly.isNotEmpty()) c.filter { it.id in topUpOnly } else c }
    val setupChosen: Boolean = setupFrom != null || modelOverride != null || thinkingOverride != null || choice != null
    val modelChosen: Boolean = modelOverride != null
    private val judgePick = EvalJudges.pick(app.config.evalJudge, app.config.evalJudgeBackup, runConfig.model)
    val judge: String = judgePick.model
    /** The judge says what it is, for the Ready screen: set in Settings → Evals, the backup that took over, or the tested model itself (which flatters it). */
    val judgeNote: Pair<String, Boolean> = when {
        judgePick.self -> "the tested model grades itself, which flatters it. Set another model as the Eval judge in Settings → Evals." to true
        app.config.evalJudge.isNotBlank() && judgePick.model != app.config.evalJudge.trim() -> "the backup judge: ${app.config.evalJudge.trim()} is the model being tested, and a model does not grade itself." to false
        else -> "from Settings → Evals; a different model than the one tested." to false
    }
    /** How the run records its judge: the model and its fixed settings, or the tested model grading itself. */
    val judgeLabel: String = if (judgePick.self) "${judgePick.model} (the tested model itself)" else EvalJudges.describe(judgePick.model)
    val minRepeat: Int = repeatOverride ?: app.config.evalRepeats
    /** The attempts every tools and answer case should end with: [minRepeat] at the start, raised with `+` while the run goes: when the run ends, every case with fewer attempts is asked again for the missing ones (see [EvalTopUp]). */
    @Volatile var targetRepeat: Int = minRepeat; private set
    fun moreAttempts(by: Int) {
        if (!running || !needsModel) return
        val next = (targetRepeat + by).coerceIn(maxOf(minRepeat, 1), 10)
        if (next == targetRepeat) { note(if (by < 0) "attempts per case: back at the $minRepeat this run began with" else "attempts per case: 10 is the most"); return }
        targetRepeat = next
        note("attempts per case: at least $next. The missing attempts are asked when the run ends, before it is saved.")
    }
    val embeddingModel: String = app.config.embedModel.trim()
    val needsModel: Boolean = (if (fillMissing) wanted else cases).any { it.level != EvalLevel.RETRIEVAL }
    val runCount: Int = cases.sumOf { c -> c.attemptsFor(minRepeat) }
    /** The saved runs of [suite] by [model] at this run's reasoning, oldest first: a run is only compared with these (reasoning changes the score and the time). */
    private fun likeThis(suite: String, model: String): List<EvalRun> =
        EvalCatalog.store(vaultRoot)?.runs(suite).orEmpty().let { EvalStats.sameVariant(it, suite, model, if (needsModel) setup else "") }
    /** When the sequence this run belongs to started (its id is that moment, [EvalStore.now]), in epoch milliseconds; null for a run on its own. */
    val sequenceStartedAt: Long? = runCatching {
        java.time.LocalDateTime.parse(sequenceId, java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH-mm-ss")).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    }.getOrNull()
    /** What this run is, model and reasoning, as the run screen names it: `qwen3:8b · off`, `qwen3:8b · default (medium)`; `search only` when no chat model is used. */
    val runLabel: String get() = if (!needsModel) "search only" else "$model · ${com.arcana.brain.app.screens.levelLabel(model, EvalSetup.reasoning(setup))}"
    /** What this run is, as the comparisons name it: `qwen3:8b · reasoning high` (the model's default reasoning is the plain name). */
    private val variantName: String = if (!needsModel) "search only" else model + EvalStats.variantLevel(setup).let { if (it.isBlank()) "" else " · reasoning $it" }

    /** How long the last saved run of this suite by the same model at the same reasoning took, to say what to expect, with how much of the suite it covered (an earlier run may have been a part of it). */
    val lastRunNote: String? = likeThis(suite.name, if (needsModel) model else EvalStats.SEARCH_ONLY).lastOrNull()?.let { r ->
        val s = r.millis / 1000
        "the last saved run of $variantName (${if (r.results.size == suite.cases.size) "all ${r.results.size} cases" else "${r.results.size} cases"}) took ${s / 60}:${"%02d".format(s % 60)}"
    }

    /** The time of each case in the last saved run of this suite by this model at this reasoning, to say how long the rest should take. */
    private val expected: Map<String, Long> = if (!needsModel) emptyMap() else likeThis(suite.name, model).lastOrNull()?.results?.filter { !it.skipped && it.millis > 0 }?.associate { r -> r.id to r.millis * (suite.cases.firstOrNull { it.id == r.id }?.attemptsFor(minRepeat) ?: r.runs).coerceAtLeast(1) / r.runs.coerceAtLeast(1) }.orEmpty()
    /** The time the runs after this one in a sequence took last time (`model › suite` from the store); the second is how many of them have no earlier run. */
    val upNextEstimate: Pair<Long, Int> by lazy {
        var total = 0L; var unknown = 0
        upNextRuns.forEach { n ->
            val cfg = app.config.copy(model = n.model ?: app.config.model, thinking = n.thinking ?: app.config.thinking)
            val (model, setup) = if (n.needsModel) cfg.model to EvalSetup.describe(cfg) else EvalStats.SEARCH_ONLY to ""
            val lastRun = EvalStats.sameVariant(EvalCatalog.store(vaultRoot)?.runs(n.suite).orEmpty(), n.suite, model, setup).lastOrNull()
            // the last run's time was for the attempts it had; a plan set to more attempts takes that many times as long
            val had = lastRun?.results?.takeIf { it.isNotEmpty() }?.let { r -> r.sumOf { x -> x.runs.coerceAtLeast(1) }.toDouble() / r.size } ?: 1.0
            // a run that asks only some cases takes the time those cases took (a case the last run did not have: their mean), not the whole run's
            val whole = n.asks?.let { ids -> lastRun?.results?.takeIf { it.isNotEmpty() }?.let { r -> val mean = r.sumOf { it.millis } / r.size; ids.sumOf { id -> r.firstOrNull { it.id == id }?.millis ?: mean } } } ?: lastRun?.millis ?: 0L
            val ms = (whole * maxOf(1.0, minRepeat / had)).toLong()
            if (ms > 0) total += ms else unknown++
        }
        total to unknown
    }
    /** The last saved run of this model gives an estimate of the time left. */
    val hasEstimate: Boolean get() = expected.isNotEmpty()
    /** More attempts for a saved run: how many attempts are to be asked in all, how many have ended, and what one takes (from the run itself); the progress counts attempts, not cases. */
    val topUpTotal: Int = if (topUp == null) 0 else cases.sumOf { c -> maxOf(0, topUpTarget - (topUp.results.firstOrNull { it.id == c.id }?.runs ?: 0)) }
    var topUpDone by mutableIntStateOf(0); private set
    /** More attempts: the new attempts that have ended per case, and how many each case is to get (for the Cases panel). */
    val topUpNew = androidx.compose.runtime.mutableStateMapOf<String, Int>()
    fun topUpNeed(c: EvalCase): Int = if (topUp == null) 0 else maxOf(0, topUpTarget - (topUp.results.firstOrNull { it.id == c.id }?.runs ?: 0))
    private var attemptStartedAt = 0L
    private val topUpPerAttempt: Long = topUp?.results?.filter { r -> cases.any { it.id == r.id } }?.mapNotNull { r -> r.modelMillis.takeIf { it > 0 && r.runs > 0 }?.let { it / r.runs } }?.average()?.takeIf { !it.isNaN() }?.toLong() ?: 60_000L
    fun topUpRemainingMillis(now: Long = System.currentTimeMillis()): Long? = if (topUp == null || topUpTotal == 0 || (phase != Phase.Running && phase != Phase.Paused)) null else maxOf(0L, (topUpTotal - topUpDone) * topUpPerAttempt - (if (attemptStartedAt > 0) now - attemptStartedAt else 0L))

    /** How long this run still needs, by the last run of the same model (null when there is none, or the run has not started). */
    fun remainingMillis(now: Long = System.currentTimeMillis()): Long? = if (phase != Phase.Running && phase != Phase.Paused) null else cases.drop(caseIndex).let { left ->
        // the cases a rerun carries over are not asked: they take no time
        val inCase = if (left.firstOrNull()?.id in resumedIds) 0L else now - caseStartedAt
        EvalStats.remainingMillis(expected, left.filter { it.id !in resumedIds }.map { it.id }, 0, inCase)
    }

    var phase by mutableStateOf(Phase.Ready); private set
    var current by mutableStateOf<EvalCase?>(null); private set
    var caseIndex by mutableIntStateOf(0); private set
    /** Tool calls made so far in the attempt under way (for the bar of the case being asked). */
    var callsNow by mutableIntStateOf(0); private set
    var runNo by mutableIntStateOf(0); private set
    var runsOfCase by mutableIntStateOf(0); private set
    var round by mutableIntStateOf(0); private set
    /** When the request of the current round went out, and what has streamed back since: tells a model that is thinking from one that is stuck. */
    var roundStartedAt by mutableStateOf(0L); private set
    var thoughtChars by mutableIntStateOf(0); private set
    var answerChars by mutableIntStateOf(0); private set
    /** Pieces (about tokens) streamed this round, and when the first came: the live speed. */
    var pieces by mutableIntStateOf(0); private set
    var firstPieceAt by mutableStateOf(0L); private set
    /** What Ollama measured for the last finished round of this run: the context in use (prompt + answer) and the speed, 0 before the first. */
    var ctxUsed by mutableIntStateOf(0); private set
    var lastSpeed by mutableStateOf(0.0); private set
    var lastRoundTokens by mutableStateOf(""); private set
    /** The context the model was loaded with (0 = unknown). */
    var contextLimit by mutableIntStateOf(0); private set
    /** When the last piece of the reply arrived (0 = nothing yet this round). */
    var lastChunkAt by mutableStateOf(0L); private set
    var stopRequested by mutableStateOf(false); private set
    var confirmCancel by mutableStateOf(false)
    /** Settings asks before a finished, unsaved run is thrown away (`d` or Esc): a run takes long to make again. */
    var confirmDiscard by mutableStateOf(false)
    var startedAt = 0L; private set
    /** How much of the model ran on the CPU, as Ollama said once it was loaded (-1 = not known). */
    var cpuPercent = -1; private set
    var finishedAt = 0L; private set
    var runResult: EvalRun? = null; private set
    var error: String? = null; private set
    var saved by mutableStateOf(false); private set
    var caseStartedAt by mutableStateOf(0L); private set

    /** How this run stands (or ended), as a row of the sequence chart. */
    /** How many of this step's own cases have a result (a run that completes a saved one also holds that run's earlier results). */
    val doneHere: Int get() = cases.map { it.id }.toSet().let { ids -> results.count { it.id in ids } }
    /** The step's tally counts only the cases this step asked: a run that completes a saved one holds that run's earlier results too, which are not part of this step ("5 passed · 1 failed of 5" otherwise). */
    /** In a rerun, the cases carried over from the saved run: they are shown but not asked, so they are no part of the progress or of this batch's totals. */
    val carried: Int get() = if (rerunOf.isEmpty()) 0 else cases.count { it.id in resumedIds }
    fun tally(label: String): StepTally {
        val ids = cases.map { it.id }.toSet() - (if (rerunOf.isEmpty()) emptySet() else resumedIds)
        val mine = results.filter { it.id in ids }
        return StepTally(label, ids.size, mine.count { it.passed }, mine.count { !it.passed && !it.skipped }, mine.filter { !it.passed && !it.skipped }.map { it.id },
            mine.filter { it.error }.map { it.id to it.detail.removePrefix(EvalRunner.ERROR_PREFIX) }, mine.filter { it.skipped && !it.error }.map { it.id })
    }

    val log = mutableStateListOf<String>()
    /** With cases asked at once: the ones under way now. */
    val inFlight = mutableStateListOf<String>()
    /** The cases already asked whose answers wait for the judge at the end of the run (no result yet, but not waiting to be asked). */
    val awaitingJudge = mutableStateListOf<String>()
    val results = mutableStateListOf<CaseResult>()
    private val control = EvalControl()
    /** What was really sent for the reasoning (see [com.arcana.brain.core.ThinkLevels.sent]), known once the run starts; kept with the saved run. */
    var thinkSent: String = ""; private set
    /** The weights, sampling and context the model really ran with, known once it is loaded; kept with the saved run. */
    var applied: String = ""; private set
    /** The reasoning chosen for this run, kept in the journal so a continued run asks the same way. */
    private val thinkingChosen: String? = thinkingOverride
    private val journal = EvalCatalog.journal(vaultRoot)
    /** Where the cases of this run are written as they finish (only for a run that is saved: a whole suite, and a vault); null otherwise. */
    var journalFile: java.nio.file.Path? = resumeFile; private set
    /** The harness the run is saved under: now, unless it was continued after Arcana changed (then [com.arcana.brain.core.eval.HarnessPrint.MIXED]). A rerun asks only some cases again and says so with [rerunOf], so it is the harness of now. */
    private fun harnessOfRun(): String {
        if (resumeFile == null || rerunOf.isNotEmpty()) return harnessNow
        val started = journal?.read(resumeFile)?.head?.harness.orEmpty()
        return if (started == harnessNow) harnessNow else com.arcana.brain.core.eval.HarnessPrint.MIXED
    }
    /** Where the conversations of this run's failed cases are kept ([com.arcana.brain.core.eval.EvalTrace]); null without a vault. */
    val traceDir: java.nio.file.Path? = vaultRoot?.let { EvalCatalog.userFolder(it).resolve("traces").resolve("${EvalStore.now()}-${model.replace(Regex("[^A-Za-z0-9._-]+"), "_")}-${suite.name}") }
    private val resumedIds = resume.map { it.id }.toSet()
    /** Why the run stopped by itself before its end (several cases in a row could not run), or null. */
    var stoppedEarly by mutableStateOf<String?>(null); private set
    /** While the judge grades the answers at the end of the run: `3 of 16`; null otherwise. */
    var judgingNow by mutableStateOf<String?>(null); private set
    /** Done, and the sequence saves it and starts the next run by itself in a moment: nothing for the user to do. */
    val autoNext: Boolean get() = phase == Phase.Done && save && sequenceAuto && upNext.isNotEmpty() && stoppedEarly == null && !stopsHere

    /** Finished, worth saving, and not saved yet: closing Arcana or throwing it away loses it. */
    val unsaved: Boolean get() = phase == Phase.Done && save && !saved

    val running: Boolean get() = phase == Phase.Running || phase == Phase.Paused

    private fun note(line: String) { log.add(line); while (log.size > 300) log.removeAt(0) }

    private fun brief(text: String, n: Int = 110) = text.replace(Regex("\\s+"), " ").trim().let { if (it.length > n) it.take(n - 1) + "…" else it }

    private val listener = object : EvalListener {
        override fun caseStarted(case: EvalCase, index: Int, total: Int) { if (parallel > 1) inFlight.add(case.id); current = case; caseIndex = cases.indexOfFirst { it.id == case.id }.let { if (it >= 0) it else index }; caseStartedAt = System.currentTimeMillis(); runNo = 0; round = 0; note("■ [${index + 1}/$total] ${case.id}: ${brief(case.prompt, 90)}") }
        override fun where(text: String) { note("  $text") }
        override fun runStarted(case: EvalCase, run: Int, runs: Int) { attemptStartedAt = System.currentTimeMillis(); if (topUp != null && current?.id != case.id) { current = case; caseIndex = cases.indexOfFirst { it.id == case.id }.coerceAtLeast(0); caseStartedAt = attemptStartedAt }; val had = topUp?.results?.firstOrNull { it.id == case.id }?.runs ?: 0; runNo = had + run; runsOfCase = had + runs; round = 0; callsNow = 0; ctxUsed = 0; if (runs > 1 || had > 0) note("  attempt ${had + run} of ${had + runs}") }
        override fun round(round: Int) { this@EvalSession.round = round; roundStartedAt = System.currentTimeMillis(); lastChunkAt = 0; thoughtChars = 0; answerChars = 0; pieces = 0; firstPieceAt = 0; note("    step $round: asking $model…") }
        override fun reply(text: String, calls: Int, note: String) { note(if (calls > 0) "    the model asked for $calls tool call${if (calls == 1) "" else "s"}" else "    the model answered: ${brief(text.ifBlank { "(nothing: $note)" })}") }
        override fun sentBack(why: String) { note("    sent back: $why") }
        override fun toolCall(call: RecordedCall) { callsNow++; note("    → ${call.name}(${brief(call.arguments.removePrefix("{").removeSuffix("}"), 70)})  ${if (call.approved == false) "refused (the case does not approve it)" else if (call.unknown) "no such tool" else if (call.failed) "failed" else "ok"}: ${brief(call.result, 60)}") }
        override fun runFinished(case: EvalCase, run: Int, runs: Int, passed: Boolean, detail: String) { if (topUp != null) { topUpDone++; topUpNew[case.id] = (topUpNew[case.id] ?: 0) + 1; attemptStartedAt = 0 }; note("  ${if (passed) "✓" else "✕"} ${if (runs > 1 || topUp != null) "attempt ${(topUp?.results?.firstOrNull { it.id == case.id }?.runs ?: 0) + run}: " else ""}${brief(detail, 120)}") }
        override fun judging(case: EvalCase, n: Int, total: Int) { if (n == 1 && !judgePick.self) EvalPrepare.makeRoom(app.client, judgePick.model, setOfNotNull(embeddingModel.takeIf { it.isNotEmpty() })) { note("  $it") }; judgingNow = "$n of $total"; current = case; caseStartedAt = System.currentTimeMillis(); round = 0; roundStartedAt = 0; lastChunkAt = 0; thoughtChars = 0; answerChars = 0; pieces = 0; firstPieceAt = 0; note("⚖ the judge grades the answer of ${case.id} ($n of $total)") }
        override fun stopped(reason: String) { stoppedEarly = reason; note("■ $reason") }
        override fun awaitingJudge(case: EvalCase) { awaitingJudge.add(case.id) }
        override fun retrying(case: EvalCase, why: String) { note("↻ ${case.id} could not run the first time (${brief(why, 90)}): asking it once more") }
        override fun caseFinished(result: CaseResult) { inFlight.remove(result.id); awaitingJudge.remove(result.id); results.removeAll { it.id == result.id }; results.add(result); if (result.id !in resumedIds) journalFile?.let { f -> journal?.append(f, result) }; note("${if (result.error) "⚠" else if (result.skipped) "↷" else if (result.passed) "✓" else "✕"} ${result.id}: ${if (result.error) brief(result.detail, 160) else if (result.skipped) "skipped" else brief(result.detail, 120)}") }
    }

    /** Starts the run on its own thread (the screen stays responsive and shows what it does). Only from the Ready phase, and only because the user pressed the key. */
    fun start() {
        if (phase != Phase.Ready) return
        phase = Phase.Running
        startedAt = System.currentTimeMillis()
        val cfg = runConfig
        traceDir?.parent?.let { runCatching { com.arcana.brain.core.eval.EvalTrace.prune(it) } }
        if (journalFile == null && save && journal != null && topUp == null) journalFile = runCatching { journal!!.begin(JournalHead(suite.name, if (needsModel) model else "none", if (needsModel) setup else "", EvalStore.now(), thinkingChosen, EvalSuite.fingerprint(cases), judgeLabel, harnessOfRun(), journalPlan)) }.getOrNull()
        // a rerun writes the cases it carries over into its own journal first, so a run that is killed can be continued with them
        if (rerunOf.isNotEmpty() && resumeFile == null) journalFile?.let { f -> resume.forEach { journal?.append(f, it) } }
        fillPlan?.let { f -> val base = f.from; note(if (base != null) "➕ completing the run of ${base.at.take(10)} ${base.at.drop(11).take(5).replace('-', ':')}: ${cases.size} case${if (cases.size == 1) "" else "s"} it has no result for. The cases it has stay as they are; the new results are added to that run." else "▶ a fresh run of every case (${cases.size})" + (if (f.why.isNotEmpty()) ": ${f.why}, so adding to it would mix two setups" else ": this model has no saved run of ${suite.name} yet")) }
        if (topUp != null) note("↻ more attempts for the run of ${topUp.at.take(10)} ${topUp.at.drop(11).take(5).replace('-', ':')}: ${cases.size} case${if (cases.size == 1) "" else "s"}, to $topUpTarget attempts each. The old attempts stay and the new ones are added.")
        else if (rerunOf.isNotEmpty()) note("↻ rerun of the run from ${rerunOf.take(10)} ${rerunOf.drop(11).take(5).replace('-', ':')}: ${resume.size} case${if (resume.size == 1) " is" else "s are"} kept as ${if (resume.size == 1) "it was" else "they were"}, the others are asked again with Arcana as it is now")
        else if (resume.isNotEmpty()) note("↻ continuing: ${resume.size} case${if (resume.size == 1) "" else "s"} finished before are kept, the rest is asked now")
        val thread = Thread({
            try {
                val client = OllamaClient { cfg }
                val chat = if (needsModel) OllamaEvalModel(client) else null
                // the reasoning is checked against what the model itself lists before anything is asked: a level it does not take would be dropped and the run would carry a label it never had
                if (needsModel) {
                    val values = kotlinx.coroutines.runBlocking { client.show(model) }.thinkingValues
                    val level = EvalSetup.reasoning(setup).ifBlank { "default" }
                    thinkSent = com.arcana.brain.core.ThinkLevels.sent(level, values)
                        ?: throw IllegalStateException("$model does not take reasoning \"$level\" (it takes: ${com.arcana.brain.core.thinkOptions(values).joinToString()}). Nothing was run: the level would be left out and the run would only look as if it had it.")
                    note("  reasoning $level → sent to Ollama: $thinkSent")
                }
                // the model is loaded before the first case is timed, with nothing else in the memory; what Ollama then says about it is kept with the run
                if (chat != null) { control.checkpoint(); EvalPrepare.warm(client, model, setOfNotNull(embeddingModel.takeIf { it.isNotEmpty() })) { note("  $it") }.let { r -> cpuPercent = r.cpuPercent; chat.contextLimit = r.context; contextLimit = r.context }
                chat?.progress = { t, a, p -> thoughtChars = t; answerChars = a; pieces = p; lastChunkAt = System.currentTimeMillis(); if (firstPieceAt == 0L) firstPieceAt = lastChunkAt }
                chat?.finished = { pr, co, ms -> ctxUsed = pr + co; lastSpeed = if (ms > 0) co * 1000.0 / ms else 0.0; lastRoundTokens = "$pr read, $co written" } }
                // the conditions the model really ran under, written down once it is loaded: its weights, the sampling that applies (the Modelfile's own values when none is sent) and the window Ollama gave it
                if (needsModel) {
                    val profile = app.profiles[model]
                    val sampling = if (cfg.samplingMode == com.arcana.brain.core.Sampling.MODEL) (profile?.samplingText() ?: "the model's own (its profile was not read)") else com.arcana.brain.core.Sampling.options(cfg).entries.joinToString(" ") { "${it.key} ${it.value}" }
                    val context = if (cfg.contextTokens > 0) "${cfg.contextTokens} tokens asked" else if (contextLimit > 0) "$contextLimit tokens loaded by Ollama" else "the model's default"
                    applied = listOfNotNull(profile?.shortDigest?.takeIf { it.isNotEmpty() }?.let { "weights $it" }, "sampling $sampling", "context $context").joinToString(" · ")
                    note("  conditions: $applied")
                }
                val mainJudge = if (judgePick.self) chat else OllamaEvalModel(OllamaClient { EvalJudges.config(cfg, judgePick.model) })
                // the judge checked: the backup judge grades too, only to count the disagreements (never the score); it must be another model than the judge and the tested one
                val checkName = app.config.evalJudgeBackup.trim().takeIf { app.config.evalJudgeCheck && it.isNotEmpty() && it != judgePick.model && it != model }
                val judgeCheck = if (mainJudge != null && checkName != null) JudgeCheck(mainJudge, OllamaEvalModel(OllamaClient { EvalJudges.config(cfg, checkName) })) else null
                if (app.config.evalJudgeCheck && judgeCheck == null) note("  judge check is on, but needs an Eval judge backup that is neither the judge nor the tested model: not checked")
                val judgeModel = judgeCheck ?: mainJudge
                val embedding = embeddingModel.takeIf { it.isNotEmpty() }?.let { n -> Embedder { t -> app.client.embedBlocking(n, t) } to n }
                // commands of a case run in a jail; the tripwire watches the real vault
                com.arcana.brain.core.eval.EvalIsolation.allowUnsandboxed = app.config.evalUnsandboxed
                com.arcana.brain.core.eval.EvalIsolation.watchedVault = vaultRoot
                com.arcana.brain.core.eval.EvalIsolation.protect = listOfNotNull(vaultRoot)
                // every attempt is kept (proposal 0021); nothing is kept when the weights are not known
                val digest = if (needsModel) app.profiles[model]?.shortDigest.orEmpty() else ""
                val variant = if (needsModel) com.arcana.brain.core.eval.EvalVariant.key(model, digest, setup, thinkSent) else null
                val recorder = if (variant != null && vaultRoot != null) com.arcana.brain.core.eval.AttemptStore(com.arcana.brain.core.eval.AttemptStore.folder(vaultRoot), variant, com.arcana.brain.core.eval.AttemptStore.harnessKey(harnessOfRun()), suite.name) else null
                if (needsModel && variant == null) note("  the weights of $model are not known (no digest): attempts are not kept for this run")
                // a request already answered (same weights and setup, same attempt slot) is given back from disk instead of asked again
                val replay = if (chat != null && variant != null && vaultRoot != null) com.arcana.brain.core.eval.ReplayModel(chat, com.arcana.brain.core.eval.ReplayModel.folder(vaultRoot, variant)) else null
                val askModel = replay ?: chat
                // a run that completes a saved one asks only the cases that run lacks: the whole suite went to the runner before (2026-12-19), and the cases it already had were replayed when
                // their requests matched, or asked the model again when not (a temp path in a tool result), and replaced the saved results
                val asked = if (fillPlan?.from != null) suite.copy(cases = cases) else suite
                val done = if (topUp != null) topUp.results else EvalRunner.run(asked, askModel, level, judgeModel, embedding, vaultRoot, watch = EvalWatch(listener, control), minRepeat = targetRepeat, recorder = recorder, already = resume, traceDir = traceDir, systemPrompt = cfg.systemPrompt, parallel = parallel)
                // attempts added while the run went (`+`): the cases done with fewer are asked again now, and the new attempts are added to theirs
                val final = if (topUp != null) {
                    // only under the conditions the run was made under, and with the weights it was made with: otherwise the attempts would mix two models
                    val ranWith = Regex("weights (\\w+)").find(topUp.applied)?.groupValues?.get(1).orEmpty()
                    if (ranWith.isNotEmpty() && digest.isNotEmpty() && ranWith != digest) throw IllegalStateException("The weights of $model changed since that run ($ranWith, now $digest): more attempts would mix two models.")
                    EvalTopUp.mismatch(topUp, model, setup, EvalSuite.fingerprint(suite.cases.filter { c -> topUp.results.any { it.id == c.id } }), harnessNow)?.let { throw IllegalStateException("More attempts would not be like for like: $it. Run that suite again for this model instead (Run page).") }
                    EvalTopUp.apply(done, cases, topUpTarget, askModel!!, judgeModel, cfg.systemPrompt, EvalWatch(listener, control), onlyFlaky = topUpSettle, passedGuards = !topUpSettle, recorder = recorder) { note("  ${if (it.passes * 2 >= it.runs) "✓" else "✕"} ${it.id}: ${it.passes}/${it.runs} passed") }
                } else if (chat != null && targetRepeat > minRepeat) { note("↻ topping up: every case to at least $targetRepeat attempts"); EvalTopUp.apply(done, cases, targetRepeat, askModel!!, judgeModel, cfg.systemPrompt, EvalWatch(listener, control), recorder = recorder) { note("  ${it.id}: ${it.passes}/${it.runs}") } } else done
                runResult = if (topUp != null) topUp.copy(results = final) else EvalRun(suite.name, if (needsModel) model else "none", EvalStore.now(), final, setup = if (needsModel) setup else "", think = if (needsModel) thinkSent else "", applied = if (needsModel) applied else "", judge = if (final.any { it.level == EvalLevel.ANSWER }) judgeLabel + (judgeCheck?.summary(checkName.orEmpty())?.takeIf { it.isNotEmpty() }?.let { " · $it" } ?: "") else "", suiteHash = EvalSuite.fingerprint(cases), cpuPercent = if (needsModel) cpuPercent else -1, sequence = sequenceId, rerunOf = rerunOf, harness = harnessOfRun(), carried = if (rerunOf.isNotEmpty()) resume.map { it.id } else emptyList())
                fillPlan?.from?.let { from -> runResult = runResult?.let { r -> com.arcana.brain.core.eval.EvalFill.merge(from, r.copy(harness = harnessOfRun()), wanted).copy(replayed = r.replayed.ifBlank { from.replayed }) } }
                if (topUp == null && fillPlan?.from == null) runResult = runResult?.copy(isolation = com.arcana.brain.core.eval.EvalIsolation.kindOf(cases), replayed = replay?.takeIf { it.asked.get() + it.replayed.get() > 0 }?.hitRate().orEmpty())
                // more attempts are saved as soon as they are in: the question was asked before it started, and there is nothing to compare or discard
                if (topUp != null) saveRun()
                phase = Phase.Done
            } catch (e: EvalCancelled) { phase = Phase.Cancelled
            } catch (e: Exception) { if (control.cancelled) phase = Phase.Cancelled else { error = e.message ?: e.javaClass.simpleName; phase = Phase.Failed }
            } finally { finishedAt = System.currentTimeMillis(); current = null }
        }, "arcana-eval").apply { isDaemon = true }
        control.thread = thread
        thread.start()
    }

    fun togglePause() { if (!running) return; control.paused = !control.paused; phase = if (control.paused) Phase.Paused else Phase.Running; note(if (control.paused) "‖ paused: it holds at the next step" else "▶ resumed") }
    fun skipCase() { if (running && parallel > 1) { note("↷ skipping one case is not offered while ${parallel} cases run at once (x stops after them, c cancels)"); return }; if (running) { control.skipCase = true; control.paused = false; phase = Phase.Running; note("↷ skipping this case…") } }
    /** The user ended the sequence: this run is the last, the runs after it are not started (they are dropped when the run is closed). */
    var halted by mutableStateOf(false); private set
    /** x: stops this run after the case under way, and the runs that follow it in a sequence are not started either; the partly finished run waits for the user (Enter saves it, d discards it). */
    fun stopAfterCase() { if (running) { control.stopAfterCase = true; stopRequested = true; halted = true; stoppedEarly = "you stopped it after a case${if (upNext.isNotEmpty()) "; the other ${upNext.size} run${if (upNext.size == 1) "" else "s"} of the batch will not start" else ""}"; note("■ it will stop when this case is done${if (upNext.isNotEmpty()) ", and the rest of the batch will not start" else ""}") } }
    /** f: this model goes on through all its runs (its other suites too), each saved as usual; when the next run would be another model (or the same model at another reasoning) the sequence stops. */
    var finishModelOnly by mutableStateOf(false); private set
    fun finishThisRunOnly() { if (running && upNext.isNotEmpty() && !halted && !finishModelOnly) { finishModelOnly = true; note("⏭ this model finishes all its runs and they are saved; the runs of the other models will not start") } }
    /** No run follows this one: the user stopped everything, or the model is finished and the next run is another model. */
    val stopsHere: Boolean get() = halted || (finishModelOnly && upNextRuns.firstOrNull()?.let { it.needsModel && (it.model != modelOverride || it.thinking != thinkingOverride) } == true)
    fun cancel() { if (running) { control.cancel(); note("✕ cancelling…") } }

    /** Writes the run to the vault; false when there is none to write (nothing finished, a single case, or no vault). */
    fun saveRun(): Boolean {
        val run = runResult ?: return false
        if (!save || saved) return false
        val store = EvalCatalog.store(vaultRoot) ?: return false
        store.save(run); saved = true
        journalFile?.let { journal?.delete(it) }
        return true
    }

    /** The run is thrown away: its journal goes too, so it is not offered to be continued. */
    fun discard() { journalFile?.let { journal?.delete(it) }; traceDir?.let { com.arcana.brain.core.eval.EvalTrace.delete(it) } }

    /** The run before this one on the same model, to say what changed. */
    /** The run before this one of the same suite, model and reasoning (a run at another level is not "the run before"). */
    fun before(): EvalRun? = runResult?.let { r -> EvalStats.sameVariant(EvalCatalog.store(vaultRoot)?.runs(suite.name).orEmpty(), suite.name, r.model, r.setup).lastOrNull { it.at != r.at } }
}

/** One run of a sequence for the chart: [passed] and [failed] cases of [total]; the rest is skipped or still to come. */
data class StepTally(val label: String, val total: Int, val passed: Int = 0, val failed: Int = 0, /** The ids of the cases that failed. */ val failedIds: List<String> = emptyList(),
    /** The cases that could not run (Ollama stalled, a time-out, the judge failed), with why: not the model's fault, and not counted. */ val notRun: List<Pair<String, String>> = emptyList(),
    /** The cases the user skipped. */ val skippedIds: List<String> = emptyList())
