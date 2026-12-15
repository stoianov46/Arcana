package com.arcana.brain.app.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.arcana.brain.app.Cli
import com.arcana.brain.app.design.*
import com.arcana.brain.core.AppConfig
import com.arcana.brain.core.ConfigStore
import com.idea.ink.theme.*
import com.idea.ink.ui.*
import com.jakewharton.mosaic.ui.Row
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A task of the Evals screen that is not a run you watch step by step: more attempts for a close result, the check after a change, cleaning up (proposal 0021). It does what the command of the same
 * name does (it calls it), on its own thread, and shows what the command prints. [cancel] interrupts the thread, which closes the open request to Ollama; what finished is kept.
 */
internal class EvalJob(val title: String, /** What the user is told when it is over, e.g. where to look next. */ val after: String = "") {
    enum class State { Running, Done, Failed, Cancelled }

    val lines = CopyOnWriteArrayList<String>()
    @Volatile var state = State.Running
        private set
    /** Bumped on every new line, so a screen that reads it draws again. */
    var version by mutableIntStateOf(0)
        private set
    @Volatile private var thread: Thread? = null

    /** When it started, and what the command said about its steps: `[2/3] id: asking 3 more attempts…` is the step now running, `✓ id` / `✗ id` a step that finished (their lines are the results). */
    val startedAt = System.currentTimeMillis()
    @Volatile var step = 0
        private set
    @Volatile var steps = 0
        private set
    @Volatile var stepText = ""
        private set
    @Volatile private var stepStart = startedAt
    private val stepMillis = CopyOnWriteArrayList<Long>()
    val finished get() = stepMillis.size
    val stepsKnown get() = steps > 0
    /** The time the running step has taken so far, and about what is left (the mean of the finished steps times the steps to go); null until a step has finished. */
    fun stepElapsed(now: Long = System.currentTimeMillis()) = (now - stepStart).coerceAtLeast(0)
    fun remainingMillis(now: Long = System.currentTimeMillis()): Long? = if (stepMillis.isEmpty() || steps == 0) null else (stepMillis.average() * (steps - stepMillis.size)).toLong() - stepElapsed(now).coerceAtMost(stepMillis.average().toLong())

    /** Starts [block] on its own thread; it gets a function that adds a line and returns the exit code (0 = fine). */
    fun start(block: ((String) -> Unit) -> Int): EvalJob {
        thread = Thread({
            val code = try { block { add(it) } } catch (e: InterruptedException) { state = State.Cancelled; add("Stopped by you; what finished is kept."); return@Thread } catch (e: Throwable) { add("Failed: ${e.message ?: e::class.simpleName}"); 1 }
            if (state == State.Running) state = if (code == 0) State.Done else State.Failed
            version++
        }, "arcana-eval-job").apply { isDaemon = true; start() }
        return this
    }

    private fun add(text: String) {
        text.lines().forEach { line ->
            lines += line
            STEP.matchEntire(line)?.let { m -> step = m.groupValues[1].toInt(); steps = m.groupValues[2].toInt(); stepText = m.groupValues[3]; stepStart = System.currentTimeMillis() }
            if (DONE.containsMatchIn(line)) { val now = System.currentTimeMillis(); stepMillis += now - stepStart; stepStart = now }
        }
        version++
    }

    fun cancel() { if (state == State.Running) { state = State.Cancelled; thread?.interrupt(); add("Stopping…") } }

    /** Waits for the thread to end (tests). */
    fun join(millis: Long = 10_000) { thread?.join(millis) }

    companion object {
        private val STEP = Regex("""\s*\[(\d+)/(\d+)] (.+)""")
        private val DONE = Regex("""^\s*[✓✗] """)

        /**
         * Runs the command [args] of [Cli] as if the settings were [config]: a saved run is only topped up under the conditions it was made under, so the screen gives the command the setup
         * of the run (reasoning, sampling, context), not whatever the settings hold now. The settings of the user are never written.
         */
        fun cli(config: AppConfig, args: List<String>, out: (String) -> Unit): Int {
            val dir = Files.createTempDirectory("arcana-job")
            try {
                val store = ConfigStore(dir.resolve("config.json")).also { it.save(config) }
                return Cli.run(args.toTypedArray(), store, out) ?: 2
            } finally { runCatching { dir.toFile().deleteRecursively() } }
        }
    }
}

/** A time as `1m 12s`. */
internal fun jobClock(millis: Long): String { val s = millis / 1000; return if (s >= 3600) "${s / 3600}h ${s % 3600 / 60}m" else if (s >= 60) "${s / 60}m ${"%02d".format(s % 60)}s" else "${s}s" }

/** The job as a screen: where it is (the step, a bar, the clock and what is left), what each finished step gave (✓ / ✗), the rest of what the command printed, and what the keys do. */
@Composable
internal fun EvalJobView(job: EvalJob, confirmCancel: Boolean, height: Int) {
    @Suppress("UNUSED_VARIABLE") val seen = job.version
    var now by androidx.compose.runtime.mutableLongStateOf(System.currentTimeMillis())
    androidx.compose.runtime.LaunchedEffect(job.state) { while (job.state == EvalJob.State.Running) { now = System.currentTimeMillis(); kotlinx.coroutines.delay(1000) } }
    val running = job.state == EvalJob.State.Running
    Stack {
        ScreenHeader("Evals › ${job.title}", when (job.state) {
            EvalJob.State.Running -> "Working. A request to the model can take minutes; nothing is lost if you stop it."
            EvalJob.State.Done -> "Finished. The results are saved; close this to see them."
            EvalJob.State.Failed -> "It did not finish as asked. What it printed is below."
            EvalJob.State.Cancelled -> "Stopped. What finished is saved."
        })
        VGap()
        if (confirmCancel) AlertDialog("Stop this job?", listOf(ActionItem("y", "Stop it", accent = Palette.Orange), ActionItem("any other key", "Keep going")), style = DialogStyle.Warning, message = "What finished is kept.")
        val spin = "◐◓◑◒"[((now / 1000) % 4).toInt()]
        val took = jobClock((if (running) now else System.currentTimeMillis()) - job.startedAt)
        Panel(job.title + when (job.state) { EvalJob.State.Running -> " · running"; EvalJob.State.Done -> " · done"; EvalJob.State.Failed -> " · failed"; EvalJob.State.Cancelled -> " · stopped" }) {
            val color = when (job.state) { EvalJob.State.Running -> Palette.Accent; EvalJob.State.Done -> Palette.Green; EvalJob.State.Failed -> Palette.Orange; EvalJob.State.Cancelled -> Palette.Muted }
            Row {
                Label(if (running) "$spin " else if (job.state == EvalJob.State.Done) "✓ " else "■ ", color = color, textStyle = com.jakewharton.mosaic.ui.TextStyle.Bold)
                Label(if (running) "running for $took" else "took $took", color = color, textStyle = com.jakewharton.mosaic.ui.TextStyle.Bold)
                if (running) Label(job.remainingMillis(now)?.let { "   about ${jobClock(it.coerceAtLeast(0))} left" } ?: if (job.stepsKnown) "   (the time left shows once a step has finished)" else "", color = Palette.Muted)
            }
            if (job.stepsKnown) {
                val share = if (job.steps == 0) 0.0 else job.finished.toDouble() / job.steps
                Row { rateBar(share, 30, Palette.Accent).forEach { Label(it.text, color = it.color) }; Label("  ${job.finished} of ${job.steps} done", color = Palette.Text) }
                if (running) Label("now: ${job.stepText}  (${jobClock(job.stepElapsed(now))})", color = Palette.Muted, wrap = true)
            } else if (running) Label("Preparing… (loading the model can take a minute)", color = Palette.Dim)
        }
        val shown = job.lines.toList().takeLast((height - 14).coerceAtLeast(4))
        Panel(if (job.stepsKnown) "Results so far · ✓ passed most attempts · ✗ failed most" else "What it printed") {
            if (shown.isEmpty()) Label("Nothing yet.", color = Palette.Dim)
            shown.forEach { Label(it, color = when {
                it.trimStart().startsWith("✓") -> Palette.Green
                it.trimStart().startsWith("✗") || it.startsWith("Failed") || it.contains("could not run") -> Palette.Orange
                it.trimStart().startsWith("[") -> Palette.Muted
                else -> Palette.Text
            }) }
        }
        if (!confirmCancel && job.state != EvalJob.State.Running && job.after.isNotEmpty()) Label(job.after, color = Palette.Muted, wrap = true)
    }
}
