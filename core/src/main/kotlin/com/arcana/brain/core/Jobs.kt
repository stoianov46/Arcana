package com.arcana.brain.core

import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Commands that outlive one tool call (proposal 0016, phase 2): a dev server, a watcher, a long build. `run_command(background: true)` starts one and answers at once with its id; `job_output` reads what it
 * printed since the last read (and can wait for more); `job_stop` ends it. The chat owns the registry (a toolbox is made for each message), stops every job when the chat is cleared or Arcana exits, and
 * shows the running ones in the status bar. [liveLine] is the last line of the foreground command under way, for the same bar.
 */
class Jobs {
    class Job(val id: Int, val command: String, val cwd: Path, internal val process: Process, val startedAt: Long, val tag: String = "") {
        private val buffer = StringBuilder()
        private var dropped = 0L          // characters thrown away from the start of the buffer (the buffer keeps the last [CAP])
        private var consumed = 0L         // absolute offset the model has read up to
        @Volatile var lastLine: String = ""
        @Volatile var endedAt: Long = 0

        @Synchronized internal fun append(line: String) {
            buffer.append(line).append('\n')
            lastLine = line.trim().take(160)
            if (buffer.length > CAP) { val cut = buffer.length - CAP; buffer.delete(0, cut); dropped += cut }
        }

        /** Everything printed since the last call, and whether the start of it was lost. */
        @Synchronized internal fun take(all: Boolean = false): Pair<String, Boolean> {
            val from = if (all) dropped else consumed
            val skip = (from - dropped).coerceAtLeast(0).toInt()
            val lost = from < dropped || (all && dropped > 0)
            val text = buffer.substring(skip.coerceAtMost(buffer.length))
            consumed = dropped + buffer.length
            return text to lost
        }

        @Synchronized internal fun unread(): Boolean = consumed < dropped + buffer.length
        val running: Boolean get() = process.isAlive
        val exitCode: Int? get() = if (process.isAlive) null else runCatching { process.exitValue() }.getOrNull()
        fun seconds(now: Long = System.currentTimeMillis()): Long = ((if (endedAt > 0) endedAt else now) - startedAt) / 1000
    }

    private val jobs = ConcurrentHashMap<Int, Job>()
    private var next = 1

    /** The last output line of the foreground command under way ("" when none): shown in the status bar while a command runs. */
    @Volatile var liveLine: String = ""
    @Volatile var liveCommand: String = ""

    /** Called when a job starts, ends or stops, and (at most every 250 ms) when the foreground line changes: the chat redraws its bar. */
    @Volatile var onChange: (() -> Unit)? = null
    private var lastNotify = 0L

    /** The foreground command [command] printed [line] (blank line and command = it ended). */
    fun live(command: String, line: String) {
        liveCommand = command; liveLine = line
        val now = System.currentTimeMillis()
        if (line.isEmpty() || now - lastNotify > 250) { lastNotify = now; onChange?.invoke() }
    }

    init { Runtime.getRuntime().addShutdownHook(Thread { stopAll() }) }

    /** Starts [command] in [cwd]; at most [MAX_RUNNING] at once. */
    @Synchronized fun start(command: String, cwd: Path, jail: ProcessJail? = null, tag: String = ""): Job {
        require(jobs.values.count { it.running } < MAX_RUNNING) { "$MAX_RUNNING background jobs are already running: stop one with job_stop first." }
        val process = (if (jail != null) jail.prepare(ProcessBuilder(jail.shell(command))) else withArcanaEnv(ProcessBuilder(shellFor(), if (shellFor() == "/bin/sh") "-c" else "-lc", command)))
            .directory(cwd.toFile()).redirectErrorStream(true).redirectInput(ProcessBuilder.Redirect.from(java.io.File("/dev/null"))).start()
        val job = Job(next++, command, cwd, process, System.currentTimeMillis(), tag)
        jobs[job.id] = job
        onChange?.invoke()
        Thread {
            runCatching { process.inputStream.bufferedReader().forEachLine { job.append(it) } }
            runCatching { process.waitFor() }
            job.endedAt = System.currentTimeMillis()
            onChange?.invoke()
        }.apply { isDaemon = true; name = "job-${job.id}"; start() }
        return job
    }

    fun find(id: Int): Job? = jobs[id]
    fun all(): List<Job> = jobs.values.sortedBy { it.id }
    val runningCount: Int get() = jobs.values.count { it.running }

    /** Ends the job and what it started. Returns false when there is no such job. */
    fun stop(id: Int): Boolean {
        val job = jobs[id] ?: return false
        if (job.running) { job.process.descendants().forEach { it.destroyForcibly() }; job.process.destroyForcibly(); runCatching { job.process.waitFor(3, TimeUnit.SECONDS) } }
        return true
    }

    fun stopAll() { jobs.keys.toList().forEach { stop(it) } }

    /** Forgets finished jobs and stops the running ones (a new chat). */
    fun clear() { stopAll(); jobs.clear(); next = 1 }

    /** What the model reads for job [id]: its state, and the output since the last read (waiting up to [waitSeconds] for some when there is none). */
    fun output(id: Int, waitSeconds: Int = 0, all: Boolean = false): String {
        val job = jobs[id] ?: return "Error: there is no job $id. Running jobs: ${all().filter { it.running }.joinToString { "${it.id} (${it.command.take(40)})" }.ifEmpty { "none" }}."
        val until = System.currentTimeMillis() + waitSeconds.coerceIn(0, 30) * 1000L
        while (job.running && !job.unread() && System.currentTimeMillis() < until) Thread.sleep(100)
        if (!job.running) runCatching { job.process.waitFor(500, TimeUnit.MILLISECONDS); Thread.sleep(150) } // let the reader finish the last lines
        val (text, lost) = job.take(all)
        val state = if (job.running) "running for ${job.seconds()}s" else "exited with code ${job.exitCode} after ${job.seconds()}s"
        val body = OutputDigest.cut(text.trimEnd(), ShellPolicy.OUTPUT_LIMIT)
        val digest = if (!job.running && job.exitCode != 0) OutputDigest.digest(text) else null
        return "job $id${if (job.tag.isEmpty()) "" else " [${job.tag}]"}: $state" + (if (digest != null) "\n$digest" else "") +
            (if (lost) "\n(the start of the output was dropped: only the last $CAP characters are kept)" else "") +
            if (body.isBlank()) "\n(no new output)" else "\n$body"
    }

    companion object {
        const val CAP = 200_000
        const val MAX_RUNNING = 4
    }
}
