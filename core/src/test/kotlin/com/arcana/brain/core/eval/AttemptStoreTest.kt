package com.arcana.brain.core.eval

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AttemptStoreTest {
    @Test fun everyAttemptIsKeptAndListedOnItsResult() {
        val vault = java.nio.file.Files.createTempDirectory("vault")
        val store = AttemptStore(AttemptStore.folder(vault), "v1", "h1", "s")
        val case = EvalCase("c", EvalLevel.TOOLS, "Say hi", expect = EvalExpect(answerContains = listOf("hi")), repeat = 3)
        val result = EvalRunner.run(EvalSuite("s", listOf(case)), EvalModel { _, _ -> EvalReply("hi") }, recorder = store).single()
        assertEquals(3, result.attempts.size)
        assertEquals(listOf(1, 2, 3), result.attempts.map { AttemptStore.load(vault, it)!!.slot })
        assertTrue(AttemptStore.load(vault, result.attempts.first())!!.messages.last().content == "hi")
    }

    @Test fun noDigestMeansNoVariant() { assertNull(EvalVariant.key("m", "", "setup", "think=false")) }

    @Test fun parallelDoesNotChangeTheVariant() {
        assertEquals(EvalVariant.key("m", "abc", "reasoning default · prompt aa", ""), EvalVariant.key("m", "abc", "reasoning default · prompt aa · parallel 4", ""))
    }

    @Test fun pruneKeepsWhatARunOrAJournalRefersTo() {
        val vault = java.nio.file.Files.createTempDirectory("vault")
        val store = AttemptStore(AttemptStore.folder(vault), "v1", "h1", "s")
        fun rec(slot: Int) = store.record(AttemptRecord(caseId = "c", ask = "a1", slot = slot, at = "t", messages = emptyList(), calls = emptyList(), answer = "x", rounds = 1))
        val ids = (1..3).map(::rec)
        val runs = EvalCatalog.store(vault)!!
        runs.save(EvalRun("s", "m", "2026-12-12T10-00-00", listOf(CaseResult("c", EvalLevel.TOOLS, true, 1.0, "ok", attempts = listOf(ids[0])))))
        val journal = EvalCatalog.journal(vault)!!
        val file = journal.begin(JournalHead("s", "m", "setup", "2026-12-12T10-05-00", suiteHash = "x", judge = ""))
        journal.append(file, CaseResult("c", EvalLevel.TOOLS, true, 1.0, "ok", attempts = listOf(ids[1])))
        val (files, bytes) = AttemptStore.prune(vault)
        assertEquals(1, files); assertTrue(bytes > 0)
        assertNotNull(AttemptStore.load(vault, ids[0])); assertNotNull(AttemptStore.load(vault, ids[1])); assertNull(AttemptStore.load(vault, ids[2]))
    }

    @Test fun aTopUpKeepsItsAttemptsInTheNextSlots() {
        val vault = java.nio.file.Files.createTempDirectory("vault")
        val store = AttemptStore(AttemptStore.folder(vault), "v1", "h1", "s")
        val case = EvalCase("c", EvalLevel.TOOLS, "Say hi", expect = EvalExpect(answerContains = listOf("hi")), repeat = 3)
        val model = EvalModel { _, _ -> EvalReply("hi") }
        val first = EvalRunner.run(EvalSuite("s", listOf(case)), model, recorder = store)
        val topped = EvalTopUp.apply(first, listOf(case), 5, model, recorder = store).single()
        assertEquals(5, topped.runs)
        assertEquals(listOf(1, 2, 3, 4, 5), topped.attempts.map { AttemptStore.load(vault, it)!!.slot })
    }

    @Test fun aSweepOfAnOldVaultHappensBeforeTheFirstAttemptIsKept_notAfter() {
        val vault = java.nio.file.Files.createTempDirectory("vault")
        val evals = EvalCatalog.userFolder(vault); java.nio.file.Files.createDirectories(evals.resolve("runs"))
        java.nio.file.Files.writeString(evals.resolve("scoring"), "2"); java.nio.file.Files.writeString(evals.resolve("runs/old.json"), "{}")
        val id = AttemptStore(AttemptStore.folder(vault), "v1", "h1", "s").record(AttemptRecord(caseId = "c", ask = "a", slot = 1, at = "t", messages = emptyList(), calls = emptyList(), answer = "x", rounds = 1))
        EvalCatalog.store(vault)   // what a run does at its end: the sweep must not take the attempt that was just kept
        assertNotNull(AttemptStore.load(vault, id)); assertTrue(!java.nio.file.Files.exists(evals.resolve("runs/old.json")))
    }
}
