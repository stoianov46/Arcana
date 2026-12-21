package com.arcana.brain.core.eval

import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One run of a suite: kept as a file so the next run can be compared with it. */
@Serializable
data class EvalRun(val suite: String, val model: String, val at: String, val results: List<CaseResult>, /** How the model was set up (reasoning, sampling, context, prompt): see [EvalSetup]; blank for a search-only run. */ @kotlinx.serialization.Required val setup: String = "",
    /** Which model graded the answers and how (`EvalJudges.describe`); blank when no case needed a judge. */ @kotlinx.serialization.Required val judge: String = "",
    /** The fingerprint of the cases that were run ([EvalSuite.fingerprint]). */ @kotlinx.serialization.Required val suiteHash: String = "",
    /** The share of the tested model that ran on the CPU (did not fit in the graphics memory), in percent: its times are slower than they could be; -1 = Ollama did not say (or no model was asked). */ @kotlinx.serialization.Required val cpuPercent: Int = -1,
    /** The sequence this run was a part of (several suites or models run one after another): the time it started ([EvalStore.now]); blank for a run on its own. */ val sequence: String = "",
    /** What was really sent to Ollama for the reasoning: `think=low`, `think=false`, `nothing (the model decides)`; blank on a run saved before Arcana noted it (its level was not checked then). */ val think: String = "",
    /** The conditions the model really ran under, beyond the reasoning: its weights (digest), the sampling that applied (the Modelfile's own values when none was sent), the context Ollama loaded. Blank on a run saved before this was noted. */ val applied: String = "",
    /** Set when this run is a rerun of the cases another run failed: the time of that run ([EvalRun.at]). The cases that passed there are carried over as they were; only the others were asked again. */ val rerunOf: String = "",
    /** What Arcana put between the model and the task: [HarnessPrint.encode] (tools, prompts, limits, build). Blank on a run saved before it was kept; [HarnessPrint.MIXED] when a run was continued after Arcana changed, so its cases were asked under two harnesses. Not required: older files read without it. */
    val harness: String = "",
    /** How many of the model's requests were answered from the replay store (`412 of 497 requests (83%)`); blank when none was kept or asked ([ReplayModel]). */
    val replayed: String = "",
    /** The ids of the cases a rerun or a recheck carried over from [rerunOf] as they were, not asked again (so they were not seen under this run's harness); blank on a run saved before it was kept. */
    val carried: List<String> = emptyList(),
    /** How the commands of this run were isolated ([EvalIsolation]): `os-sandbox`, `env-only` or `none` (no case ran commands); blank on a run saved before it was kept. Not required, so older runs still read. */
    val isolation: String = "",
    /** The model as saved, when [model] was turned into a variant for the screens (`qwen3:8b · high`, see `EvalStats.byVariant`); blank otherwise. Not saved. */ @kotlinx.serialization.Transient val baseModel: String = "",
) {
    val passed: Int get() = results.count { it.passed }
    /** Cases the model failed (a case skipped by the user is neither passed nor failed). */
    val failed: Int get() = results.count { !it.passed && !it.skipped }
    val skipped: Int get() = results.count { it.skipped && !it.error }
    /** Cases that could not be run (Ollama gone, the judge failing): not counted either way. */
    val errors: Int get() = results.count { it.error }
    /** Every number in words, so `13/16` is never read as three missing: `13 passed · 3 failed` (and `· 1 skipped`, `· 1 could not run`). */
    fun tally(): String = "$passed passed · $failed failed" + (if (skipped > 0) " · $skipped skipped" else "") + (if (errors > 0) " · $errors could not run" else "")
    val score: Double get() = if (results.isEmpty()) 0.0 else results.sumOf { it.score } / results.size
    val millis: Long get() = results.sumOf { it.millis }
    /** The time this run costs the model and the judge ([CaseResult.costMillis]): what screens show, so a run that mostly replayed does not look quick. */
    val costMillis: Long get() = results.sumOf { it.costMillis }
    /** The part of [millis] the judge spent grading. */
    val judgeMillis: Long get() = results.sumOf { it.judgeMillis }
}

/** The runs of [folder] (`<data>/evals/runs`, or any folder): one JSON file per run, and the comparison of two runs. */
class EvalStore(private val folder: Path) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    private fun fileOf(run: EvalRun): Path {
        val safe = { s: String -> s.replace(Regex("[^A-Za-z0-9._-]+"), "_") }
        return folder.resolve("${run.at.replace(':', '-')}-${safe(run.baseModel.ifEmpty { run.model })}-${safe(run.suite)}.json")
    }

    /** Removes a saved run; false when its file is not there. */
    fun delete(run: EvalRun): Boolean = runCatching { Files.deleteIfExists(fileOf(run)) }.getOrDefault(false)

    fun save(run: EvalRun): Path {
        Files.createDirectories(folder)
        val file = fileOf(run)
        // written next to it first and then moved in one step: a save cut off half-way never leaves a broken file that would be skipped without a word
        val part = file.resolveSibling(file.fileName.toString() + ".part")
        Files.writeString(part, json.encodeToString(EvalRun.serializer(), if (run.baseModel.isEmpty()) run else run.copy(model = run.baseModel, baseModel = "")))
        try { Files.move(part, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE) }
        catch (e: java.nio.file.AtomicMoveNotSupportedException) { Files.move(part, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING) }
        return file
    }

    /** Every saved run of every suite, oldest first. A file is decoded again only when it changed (its size or time), so the screens can ask often. */
    fun all(): List<EvalRun> {
        if (!Files.isDirectory(folder)) return emptyList()
        val files = Files.list(folder).use { s -> s.filter { it.toString().endsWith(".json") }.toList() }
        return files.mapNotNull { f ->
            val key = f.toAbsolutePath().toString()
            val stamp = runCatching { Files.getLastModifiedTime(f).toMillis() to Files.size(f) }.getOrNull() ?: return@mapNotNull null
            val hit = CACHE[key]
            if (hit != null && hit.first == stamp) hit.second
            else runCatching { json.decodeFromString(EvalRun.serializer(), Files.readString(f)) }.getOrNull()?.let { CaseRenames.run(it) }?.also { CACHE[key] = stamp to it }
                // a file that does not read is the user's data: it is moved aside into `unreadable/` (never deleted), so a run saved by another version of Arcana can still be recovered
                ?: run { quarantine(f); null }
        }.sortedBy { it.at }
    }

    /** Moves a file that cannot be read out of the way without losing it (`<runs>/unreadable/`); the screens then skip it instead of failing on it every time. */
    private fun quarantine(f: Path) {
        runCatching {
            val aside = folder.resolve("unreadable")
            Files.createDirectories(aside)
            Files.move(f, aside.resolve(f.fileName.toString()), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }
    }

    /** Every saved run of [suite] (and [model] when given), oldest first. */
    fun runs(suite: String, model: String? = null): List<EvalRun> = all().filter { it.suite == suite && (model == null || it.model == model) }

    companion object {
        /** The decoded runs by file, with the time and size they were read at. */
        private val CACHE = java.util.concurrent.ConcurrentHashMap<String, Pair<Pair<Long, Long>, EvalRun>>()

        fun now(): String = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH-mm-ss"))

        /** The table of a run: one line per case, then the totals. */
        fun table(run: EvalRun): List<String> = buildList {
            add("${run.suite} · ${run.model} · ${run.at}")
            if (run.setup.isNotBlank()) add("  setup: ${run.setup}")
            if (run.isolation.isNotBlank() && run.isolation != "none") add("  isolation: ${run.isolation}")
            run.results.forEach { add("  ${if (it.passed) "pass" else "FAIL"}  ${it.id.padEnd(28)} ${"%.2f".format(java.util.Locale.ROOT, it.score)}  ${it.detail}") }
            add("  ${EvalStore.tally(run)} · mean score ${"%.2f".format(java.util.Locale.ROOT, run.score)} · ${run.costMillis / 1000.0}s")
            reliabilityLine(run, leadWithPassAt1 = false)?.let { add("  $it") }
            EvalInsight.ladders(run).forEach { add("  ${it.line()}") }
        }

        /** `pass@1 0.81 (13 of 16 cases passed every attempt)`: the tally of a run, led by pass@1 (proposal 0021, 5.1). */
        fun tally(run: EvalRun): String {
            val counted = run.results.filter { !it.skipped && !it.error && it.runs > 0 }
            val rate = if (counted.isEmpty()) 0.0 else counted.map { EvalInsight.rate(it) }.average()
            return "pass@1 ${"%.2f".format(java.util.Locale.ROOT, rate)} (${run.passed} of ${run.results.size} cases passed every attempt)"
        }

        /** `pass@1 0.81 · pass^3 0.67 (inconsistency 0.14) · 12.3 steps and 10.1 calls per attempt · 4.2 min`: how reliable the run was and what it cost, beside the pass count; null when no case counted. */
        fun reliabilityLine(run: EvalRun, leadWithPassAt1: Boolean = true): String? {
            val r = EvalInsight.reliability(run)
            if (r.cases == 0) return null
            val f = { x: Double -> "%.2f".format(java.util.Locale.ROOT, x) }
            val g = { x: Double -> "%.1f".format(java.util.Locale.ROOT, x) }
            val parts = listOfNotNull(
                if (leadWithPassAt1) "pass@1 ${f(r.passAt1)}" else null,
                r.passK?.let { "pass^${r.k} ${f(it)} over ${r.kCases} case${if (r.kCases == 1) "" else "s"}" + (r.inconsistency?.let { d -> " (inconsistency ${f(d)}, ${r.flaky} flaky)" } ?: "") },
                if (r.steps > 0) "${g(r.steps)} steps and ${g(r.calls)} calls per attempt" else null,
                run.results.sumOf { it.malformedCalls }.takeIf { it > 0 }?.let { "$it malformed tool call${if (it == 1) "" else "s"}" },
                "${g(run.costMillis / 60000.0)} min",
                r.minutesPerSuccess?.takeIf { it >= 0.05 }?.let { "${g(it)} min per success" + if (r.thinkPerAttempt > 0) " · ${thinking(r.thinkPerAttempt)} thinking characters per attempt" else "" },
            )
            return parts.joinToString(" · ")
        }

        /** 150, 2,600: whole characters with a thousands separator. */
        private fun thinking(x: Double): String = "%,d".format(java.util.Locale.ROOT, Math.round(x))

        /** What got better or worse from [before] to [after], by case; empty lines mean nothing changed. */
        fun compare(before: EvalRun, after: EvalRun): List<String> = buildList {
            val old = before.results.associateBy { it.id }
            for (now in after.results) {
                val was = old[now.id]
                when {
                    was == null -> add("  new      ${now.id}: ${if (now.passed) "pass" else "FAIL"}")
                    was.passed && !now.passed -> add("  WORSE    ${now.id}: ${now.detail}")
                    !was.passed && now.passed -> add("  better   ${now.id}")
                    kotlin.math.abs(was.score - now.score) > 1e-9 -> add("  ${if (now.score > was.score) "better" else "WORSE "}   ${now.id}: score ${"%.2f".format(java.util.Locale.ROOT, was.score)} → ${"%.2f".format(java.util.Locale.ROOT, now.score)}")
                }
            }
            after.results.map { it.id }.toSet().let { ids -> before.results.filter { it.id !in ids }.forEach { add("  removed  ${it.id}") } }
            // the same two runs, case by case: a gap inside the noise is a tie, not a win
            EvalInsight.paired(after, before).let { p -> add("  paired over ${p.n} cases: ${"%+.2f".format(java.util.Locale.ROOT, p.mean)} (95% ${"%+.2f".format(java.util.Locale.ROOT, p.low)} to ${"%+.2f".format(java.util.Locale.ROOT, p.high)}): ${p.call.words.replace("the first", "the new run").replace("the second", "the old run")}") }
            add("  passed ${before.passed}/${before.results.size} → ${after.passed}/${after.results.size}; mean score ${"%.2f".format(java.util.Locale.ROOT, before.score)} → ${"%.2f".format(java.util.Locale.ROOT, after.score)}")
        }
    }
}

/** The sequence a journal's run belongs to (the Run page's plan), so a continued run goes on with the other models and suites too, not alone. [at] is the step the run is. */
@Serializable
data class JournalPlan(val suites: List<String>, val caseIds: List<String>, val level: String? = null, val models: List<String>, val thinkings: List<String?>, val auto: Boolean, val at: Int, val repeat: Int = 0, val parallel: Int = 1, val sequenceId: String = "", /** Read only from a journal written before 21 December 2026 (one sampling for every model); [choices] says it now. */ val sampling: String = "chat", val omit: List<String> = emptyList(), val rounds: Int = 1, /** The sampling and context of each model's runs. */ val choices: Map<String, EvalModelChoice> = emptyMap())

/** What a journal says about its run, on its first line. [thinking] is the reasoning chosen for the run (null = as in Chat). */
@Serializable
data class JournalHead(val suite: String, val model: String, val setup: String, val at: String, val thinking: String? = null, /** The cases' fingerprint and the judge, so a run saved from its journal keeps them. */ val suiteHash: String, val judge: String, /** The harness the run started under ([EvalRun.harness]); blank in a journal written before it was kept. */ val harness: String = "", /** The plan the run is a step of; null for a run on its own or a journal written before it was kept. */ val plan: JournalPlan? = null)

/**
 * The cases of a run as they finish, one JSON line each after a [JournalHead] line (`<data>/evals/journal`): a run that is not saved yet (Arcana closed, the Mac slept, the run was
 * cancelled) is not lost; it can be continued from where it stopped, or saved as it is. The file goes when the run is saved or thrown away.
 */
class EvalJournal(private val folder: Path) {
    private val json = Json { ignoreUnknownKeys = true }

    class Entry(val file: Path, val head: JournalHead, val results: List<CaseResult>)

    fun begin(head: JournalHead): Path {
        Files.createDirectories(folder)
        val safe = { s: String -> s.replace(Regex("[^A-Za-z0-9._-]+"), "_") }
        val file = folder.resolve("${head.at}-${safe(head.model)}-${safe(head.suite)}.jsonl")
        Files.writeString(file, json.encodeToString(JournalHead.serializer(), head) + "\n")
        return file
    }

    @Synchronized fun append(file: Path, result: CaseResult) {
        runCatching { Files.writeString(file, json.encodeToString(CaseResult.serializer(), result) + "\n", java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND) }
    }

    /** The journal in [file]; a last line cut off half-way is left out. Null when the file cannot be read. */
    fun read(file: Path): Entry? = runCatching {
        val lines = Files.readAllLines(file).filter { it.isNotBlank() }
        val head = json.decodeFromString(JournalHead.serializer(), lines.first())
        // a case asked again (it could not run the first time) has a later line: that one counts, in the place of the first
        val results = lines.drop(1).mapNotNull { l -> runCatching { json.decodeFromString(CaseResult.serializer(), l) }.getOrNull() }
        Entry(file, head, results.map { r -> if (r.id in CaseRenames.OLD_TO_NEW) r.copy(id = CaseRenames.id(r.id)) else r }.groupBy { it.id }.values.map { it.last() })
    }.getOrNull()

    /** Every journal, newest first. */
    fun all(): List<Entry> {
        if (!Files.isDirectory(folder)) return emptyList()
        return Files.list(folder).use { s -> s.filter { it.toString().endsWith(".jsonl") }.toList() }.mapNotNull { read(it) }.sortedByDescending { it.head.at }
    }

    fun delete(file: Path) { runCatching { Files.deleteIfExists(file) } }

    /** The run as it stands, to be saved as it is (a part of the suite). */
    fun asRun(entry: Entry): EvalRun = EvalRun(entry.head.suite, entry.head.model, entry.head.at, entry.results, setup = entry.head.setup, judge = if (entry.results.any { it.level == EvalLevel.ANSWER }) entry.head.judge else "", suiteHash = entry.head.suiteHash, harness = entry.head.harness)
}
