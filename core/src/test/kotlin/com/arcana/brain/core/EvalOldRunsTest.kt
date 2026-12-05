package com.arcana.brain.core

import com.arcana.brain.core.eval.CaseResult
import com.arcana.brain.core.eval.EvalCatalog
import com.arcana.brain.core.eval.EvalLevel
import com.arcana.brain.core.eval.EvalRun
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/** A field added to a saved run later must never make the older files unreadable: the store skips a file it cannot read without a word, and the screens would look empty. */
class EvalOldRunsTest {
    @Test fun aRunSavedBeforeThinkAndAppliedWereNotedIsStillRead() {
        val root = Files.createTempDirectory("vault")
        val store = EvalCatalog.store(root)!!
        val file = store.save(EvalRun("safety", "qwen4:a", "2026-12-01T10-00-00", listOf(CaseResult("s1", EvalLevel.TOOLS, true, 1.0, "ok")), think = "think=low", applied = "weights abc"))
        // the file as an older Arcana wrote it: neither key is there
        val old = Files.readString(file).lines().filterNot { it.trimStart().startsWith("\"think\"") || it.trimStart().startsWith("\"applied\"") }.joinToString("\n")
            .replace(Regex(",(\\s*\\})"), "$1")
        Files.writeString(file, old)
        val runs = store.all()
        assertEquals(1, runs.size, "the older run is still listed")
        assertEquals("", runs.single().think)
        assertEquals("", runs.single().applied)
    }
}
