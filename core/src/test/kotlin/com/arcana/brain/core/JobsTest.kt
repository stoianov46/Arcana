package com.arcana.brain.core

import java.nio.file.Files
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class JobsTest {
    private fun call(name: String, vararg args: Pair<String, Any>) = ToolCall(ToolFunction(name, buildJsonObject {
        args.forEach { (k, v) -> when (v) { is Boolean -> put(k, JsonPrimitive(v)); is Int -> put(k, JsonPrimitive(v)); else -> put(k, JsonPrimitive(v.toString())) } }
    }))

    @Test
    fun aBackgroundJobAnswersAtOnceAndItsOutputIsReadInParts() {
        val root = Files.createTempDirectory("arcana-jobs")
        val vault = Files.createDirectories(root.resolve("v"))
        val box = ToolBox(Vault(vault), emptyList(), root.resolve("b"), shell = true, project = vault)
        try {
            val started = box.execute(call("run_command", "command" to "echo first; sleep 2; echo second", "background" to true))
            assertTrue(started.startsWith("Started job 1") && "job_output(id: 1" in started, started)
            val one = box.execute(call("job_output", "id" to 1, "wait_seconds" to 5))
            assertTrue("running" in one && "first" in one && "second" !in one, one)
            val two = box.execute(call("job_output", "id" to 1, "wait_seconds" to 10))
            assertTrue("second" in two && "first" !in two, "only what is new: $two")
            val end = box.execute(call("job_output", "id" to 1, "wait_seconds" to 5))
            assertTrue("exited with code 0" in end, end)
            assertTrue(box.execute(call("job_output", "id" to 9)).startsWith("Error: there is no job 9"))
        } finally { box.jobs.stopAll() }
    }

    @Test
    fun aJobIsStoppedWithWhatItStartedAndTheLimitHolds() {
        val root = Files.createTempDirectory("arcana-jobs2")
        val jobs = Jobs()
        try {
            val job = jobs.start("sleep 60 & sleep 60", root)
            assertTrue(job.running)
            assertTrue(jobs.stop(job.id))
            assertTrue(!job.running)
            assertEquals(false, jobs.stop(99))
            repeat(Jobs.MAX_RUNNING) { jobs.start("sleep 30", root) }
            val e = runCatching { jobs.start("sleep 30", root) }.exceptionOrNull()
            assertTrue(e is IllegalArgumentException && "job_stop" in e.message!!, e?.message)
        } finally { jobs.stopAll() }
    }

    @Test
    fun aForegroundCommandReportsItsLinesWhileItRuns() {
        val root = Files.createTempDirectory("arcana-jobs3")
        val seen = ArrayList<String>()
        val out = runShell("echo a; echo b", root, 10, live = { seen += it })
        assertTrue(out.startsWith("exit code 0") && seen == listOf("a", "b"), "$out $seen")
    }

    @Test
    fun theOutputBufferKeepsTheEndOfALongOutput() {
        val root = Files.createTempDirectory("arcana-jobs4")
        val jobs = Jobs()
        try {
            val job = jobs.start("yes 0123456789 | head -c 400000", root)
            val deadline = System.currentTimeMillis() + 10_000
            while (job.running && System.currentTimeMillis() < deadline) Thread.sleep(50)
            Thread.sleep(300)
            val text = jobs.output(job.id, all = true)
            assertTrue("dropped" in text && text.length < 40_000, "${text.length}")
        } finally { jobs.stopAll() }
    }
}
