package com.arcana.brain.app

import com.arcana.brain.core.ChatStore
import com.arcana.brain.core.ConfigStore
import com.arcana.brain.core.EventStore
import com.arcana.brain.core.ToolUseStore
import com.arcana.brain.core.UsageStore
import com.arcana.brain.core.eval.EvalCase
import com.arcana.brain.core.eval.EvalCatalog
import com.arcana.brain.core.eval.EvalExpect
import com.arcana.brain.core.eval.EvalLevel
import com.arcana.brain.core.eval.EvalSuite
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** An eval run is in the foreground: made ready, started only by the user, watched step by step, and saved only when the user says so. */
class EvalSessionTest {
    private val fixture = mapOf("G.md" to "# Gradle\n\nThe wrapper script is gradlew.\n")
    private fun app(url: String = "http://127.0.0.1:9"): AppContext {
        val dir = Files.createTempDirectory("eval-session")
        val a = AppContext(ConfigStore(dir.resolve("config.json")), UsageStore(dir.resolve("usage.jsonl")), ToolUseStore(dir.resolve("tool-usage.jsonl")), ChatStore(dir.resolve("chats")), EventStore(dir.resolve("events.jsonl")))
        a.update(a.config.copy(ollamaUrl = url))
        return a
    }
    private val retrieval = EvalSuite("s", listOf(EvalCase("find", EvalLevel.RETRIEVAL, "gradlew wrapper", fixture, EvalExpect(notes = listOf("G.md")))))

    private fun waitFor(session: EvalSession, vararg phases: EvalSession.Phase) {
        val end = System.currentTimeMillis() + 20_000
        while (session.phase !in phases && System.currentTimeMillis() < end) Thread.sleep(50)
        assertTrue(session.phase in phases, "phase ${session.phase}: ${session.error}")
    }

    @Test fun aSessionNeverStartsByItself_andShowsWhatItWillAsk() {
        val vault = Files.createTempDirectory("vault")
        val s = EvalSession(app(), retrieval, null, vault, save = true)
        Thread.sleep(300)
        assertEquals(EvalSession.Phase.Ready, s.phase); assertTrue(s.log.isEmpty() && s.results.isEmpty() && s.startedAt == 0L)
        assertEquals(1, s.cases.size); assertEquals(1, s.runCount); assertFalse(s.needsModel)
        assertFalse(s.saveRun(), "nothing finished yet: nothing to save")
    }

    @Test fun aRunIsWatchedAndSavedOnlyWhenTheUserSaysSo() {
        val vault = Files.createTempDirectory("vault")
        val s = EvalSession(app(), retrieval, null, vault, save = true)
        s.start(); waitFor(s, EvalSession.Phase.Done)
        assertEquals(listOf(true), s.results.map { it.passed })
        assertTrue(s.log.first().startsWith("■ [1/1] find: gradlew wrapper") && s.log.any { it.startsWith("✓ find") }, s.log.toString())
        assertEquals(null, EvalCatalog.store(vault)!!.runs("s").lastOrNull(), "finished, but not saved: the user decides")
        assertTrue(s.saveRun() && s.saved)
        assertFalse(s.saveRun(), "saved once")
        assertEquals(1, EvalCatalog.store(vault)!!.runs("s").size)
    }

    @Test fun aPartOfASuiteIsNeverSavedAsARun() {
        val vault = Files.createTempDirectory("vault")
        val s = EvalSession(app(), retrieval, null, vault, save = false)
        s.start(); waitFor(s, EvalSession.Phase.Done)
        assertFalse(s.saveRun()); assertEquals(null, EvalCatalog.store(vault)!!.runs("s").lastOrNull())
    }

    @Test fun aModelThatCannotBeReachedFailsTheCasesAndTheRunSaysSo() {
        val tools = EvalSuite("t", listOf(EvalCase("ask", EvalLevel.TOOLS, "What is gradlew?", fixture, EvalExpect(answerContains = listOf("wrapper")))))
        val s = EvalSession(app(), tools, null, null, save = true)
        assertTrue(s.needsModel)
        s.start(); waitFor(s, EvalSession.Phase.Done, EvalSession.Phase.Failed)
        // the unreachable server is an error of the request: it ends the run with the reason, never silently
        assertTrue(s.phase == EvalSession.Phase.Failed && s.error != null || s.results.any { !it.passed }, "${s.phase} ${s.error} ${s.results}")
    }

    @Test fun aRunCanBeCancelledAndNothingIsSaved() {
        val vault = Files.createTempDirectory("vault")
        // a server that never answers: the request is waiting when the user cancels
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0).apply { createContext("/") { Thread.sleep(30_000) }; start() }
        try {
            val tools = EvalSuite("t", listOf(EvalCase("ask", EvalLevel.TOOLS, "What is gradlew?", fixture, EvalExpect(answerContains = listOf("wrapper")))))
            val s = EvalSession(app("http://127.0.0.1:${server.address.port}"), tools, null, vault, save = true)
            s.start()
            Thread.sleep(800)
            assertEquals(EvalSession.Phase.Running, s.phase)
            val t0 = System.currentTimeMillis(); s.cancel()
            waitFor(s, EvalSession.Phase.Cancelled)
            assertTrue(System.currentTimeMillis() - t0 < 5_000, "the waiting request was interrupted")
            assertFalse(s.saveRun()); assertNotNull(s.log.lastOrNull { it.contains("cancelling") })
        } finally { server.stop(0) }
    }

    @Test fun aRerunKeepsThePassedCasesAsTheyWereAsksTheRestAndSaysWhatItIsARerunOf() {
        val vault = Files.createTempDirectory("vault")
        val two = EvalSuite("s", listOf(
            EvalCase("find", EvalLevel.RETRIEVAL, "gradlew wrapper", fixture, EvalExpect(notes = listOf("G.md"))),
            EvalCase("again", EvalLevel.RETRIEVAL, "gradlew wrapper", fixture, EvalExpect(notes = listOf("G.md"))),
        ))
        // the first run passed "find" (carried as it was, with its own detail) and failed "again"
        val kept = com.arcana.brain.core.eval.CaseResult("find", EvalLevel.RETRIEVAL, true, 1.0, "carried from the first run", millis = 777)
        val s = EvalSession(app(), two, null, vault, save = true, resume = listOf(kept), rerunOf = "2026-12-08T10-00-00")
        s.start(); waitFor(s, EvalSession.Phase.Done)
        assertTrue(s.log.any { it.startsWith("↻ rerun of the run from 2026-12-08 10:00") && "1 case is kept as it was" in it }, s.log.toString())
        assertTrue(s.saveRun())
        val saved = EvalCatalog.store(vault)!!.runs("s").single()
        assertEquals("2026-12-08T10-00-00", saved.rerunOf)
        assertEquals(listOf("find", "again"), saved.results.map { it.id })
        assertEquals("carried from the first run", saved.results.first { it.id == "find" }.detail, "the passed case is not asked again")
        assertEquals(777L, saved.results.first { it.id == "find" }.millis)
        assertTrue(saved.results.first { it.id == "again" }.passed, "the other one was asked now")
    }
}
