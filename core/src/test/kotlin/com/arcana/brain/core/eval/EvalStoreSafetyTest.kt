package com.arcana.brain.core.eval

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A saved run is the user's data: reading it must never lose it, whatever version of Arcana saved it. */
class EvalStoreSafetyTest {
    private val oldRun = """{"suite":"coding","model":"m","at":"2026-12-08T10-00-00","results":[{"id":"a","level":"tools","passed":true,"score":1.0,"detail":"ok","millis":1,"rank":0,"tokens":1,"genTokens":1,"genMillis":1,"judgeMillis":0}],"setup":"reasoning default","judge":"","suiteHash":"abc","cpuPercent":-1}"""

    @Test fun aRunSavedBeforeANewFieldWasAddedStillReads() {
        val dir = Files.createTempDirectory("runs")
        val file = dir.resolve("2026-12-08T10-00-00-m-coding.json")
        Files.writeString(file, oldRun)
        val runs = EvalStore(dir).all()
        assertEquals(1, runs.size)
        assertEquals("", runs[0].rerunOf)
        assertTrue(Files.exists(file))
    }

    @Test fun aFileThatDoesNotReadIsMovedAsideAndNeverDeleted() {
        val dir = Files.createTempDirectory("runs")
        val file = dir.resolve("2026-12-08T10-00-00-m-coding.json")
        Files.writeString(file, "{ this is not a run")
        assertEquals(0, EvalStore(dir).all().size)
        assertTrue(Files.exists(dir.resolve("unreadable").resolve(file.fileName)), "an unreadable run file is moved aside, never deleted")
    }
}
