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

    /** Starts [block] on its own thread; it gets a function that adds a line and returns the exit code (0 = fine). */
    fun start(block: ((String) -> Unit) -> Int): EvalJob {
        thread = Thread({
            val code = try { block { add(it) } } catch (e: InterruptedException) { state = State.Cancelled; add("Stopped by you; what finished is kept."); return@Thread } catch (e: Throwable) { add("Failed: ${e.message ?: e::class.simpleName}"); 1 }
            if (state == State.Running) state = if (code == 0) State.Done else State.Failed
            version++
        }, "arcana-eval-job").apply { isDaemon = true; start() }
        return this
    }

    private fun add(text: String) { text.lines().forEach { lines += it }; version++ }

    fun cancel() { if (state == State.Running) { state = State.Cancelled; thread?.interrupt(); add("Stopping…") } }

    /** Waits for the thread to end (tests). */
    fun join(millis: Long = 10_000) { thread?.join(millis) }

    companion object {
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

/** The job as a screen: what the command prints (the last lines that fit), and what the keys do. */
@Composable
internal fun EvalJobView(job: EvalJob, confirmCancel: Boolean, height: Int) {
    @Suppress("UNUSED_VARIABLE") val seen = job.version
    Stack {
        ScreenHeader("Evals › ${job.title}", when (job.state) {
            EvalJob.State.Running -> "Working. A request to the model can take minutes; nothing is lost if you stop it."
            EvalJob.State.Done -> "Finished. The results are saved; close this to see them."
            EvalJob.State.Failed -> "It did not finish as asked. What it printed is below."
            EvalJob.State.Cancelled -> "Stopped. What finished is saved."
        })
        VGap()
        val shown = job.lines.toList().takeLast((height - 9).coerceAtLeast(5))
        Panel(job.title + when (job.state) { EvalJob.State.Running -> " · running…"; EvalJob.State.Done -> " · done"; EvalJob.State.Failed -> " · failed"; EvalJob.State.Cancelled -> " · stopped" }) {
            if (shown.isEmpty()) Label("Starting…", color = Palette.Dim)
            shown.forEach { Label(it, color = if (it.startsWith("Failed") || it.contains("could not run")) Palette.Orange else Palette.Text) }
        }
        if (confirmCancel) { Label("Stop it? What finished is kept.", color = Palette.Orange, textStyle = com.jakewharton.mosaic.ui.TextStyle.Bold); ConfirmButtons("y", "STOP it", Palette.Orange, "any other key", "keep going") }
        else if (job.state != EvalJob.State.Running && job.after.isNotEmpty()) Label(job.after, color = Palette.Muted, wrap = true)
    }
}
