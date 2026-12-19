package com.arcana.brain.core.eval

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.assertNull

class EvalDriftTest {
    private val setup = "reasoning default · sampling model defaults · context 8192 tokens · prompt aaaaaa"
    private fun print(tools: String = "t1", build: String = "b1") = HarnessPrint(tools, "p1", "l1", build).encode()
    private fun now(tools: String = "t1", build: String = "b1") = mapOf("tools" to tools, "prompts" to "p1", "limits" to "l1", "system prompt" to "aaaaaa", "build" to build)
    private fun res(id: String, passes: Int, runs: Int = 3, level: String = EvalLevel.TOOLS) = CaseResult(id, level, passes == runs, passes.toDouble() / runs, "$passes/$runs", runs, passes, millis = 1000, tokens = 1)
    private fun run(at: String, harness: String, vararg cases: Pair<String, Int>, rerunOf: String = "", setup: String = this.setup, suite: String = "s") =
        EvalRun(suite, "m", at, cases.map { res(it.first, it.second) }, setup = setup, suiteHash = "h", harness = harness, rerunOf = rerunOf)

    private val ids = (1..8).map { "c$it" }

    @Test fun anExactTestSaysWhenAMoveIsMoreThanLuck() {
        assertEquals(0.1, EvalDrift.fisher(0, 3, 3, 3), 1e-9)
        assertEquals(1.0, EvalDrift.fisher(3, 3, 3, 3), 1e-9)
        assertTrue(EvalDrift.fisher(2, 3, 3, 3) > 0.5)
    }

    @Test fun clearGainsAfterAChangeOfTheToolsAreNamedAndTheChangedPartIsSaid() {
        val before = print("t1"); val after = print("t2")
        val runs = listOf(
            run("2026-12-01T10-00-00", before, *ids.map { it to 3 }.toTypedArray().let { arr -> arr.also { arr[0] = "c1" to 0; arr[1] = "c2" to 0 } }),
            run("2026-12-02T10-00-00", after, *ids.map { it to 3 }.toTypedArray()),
        )
        val report = EvalDrift.analyse(runs, now("t2"))
        val change = report.series.single().changes.single()
        assertEquals(listOf("tools"), change.changed)
        assertEquals(EvalDrift.Verdict.IMPROVED, change.verdict)
        assertEquals(listOf("c1", "c2"), change.of(EvalDrift.Kind.FIXED).map { it.id })
        assertEquals(EvalDrift.State.CURRENT, report.series.single().status.state)
    }

    @Test fun aNewBuildWithTheSameHarnessChangesNothing() {
        val runs = listOf(run("2026-12-01T10-00-00", print(build = "b1"), *ids.map { it to 3 }.toTypedArray()), run("2026-12-02T10-00-00", print(build = "b2"), *ids.map { it to 3 }.toTypedArray()))
        val report = EvalDrift.analyse(runs, now(build = "b3"))
        assertEquals(EvalDrift.State.CURRENT, report.series.single().status.state)
        assertTrue(report.series.single().changes.isEmpty())
        assertEquals(emptyList(), EvalDrift.changedParts(now(build = "b1"), now(build = "b2")))
    }

    @Test fun noMovementIsWithinTheNoise_andAChangeIsJudgedAgainstTheMeasuredNoise() {
        val h = print("t1")
        val same = listOf(run("2026-12-01T10-00-00", h, *ids.map { it to 3 }.toTypedArray()), run("2026-12-01T11-00-00", h, *ids.map { it to 3 }.toTypedArray()))
        val noise = EvalDrift.analyse(same, now()).noise
        assertNotNull(noise); assertEquals(1, noise.pairs); assertEquals(0.0, noise.movedRate, 1e-9)
        val moved = same + run("2026-12-02T10-00-00", print("t2"), *ids.map { it to 3 }.toTypedArray())
        assertEquals(EvalDrift.Verdict.WITHIN_NOISE, EvalDrift.analyse(moved, now("t2")).series.single().changes.single().verdict)
    }

    @Test fun aSingleSlipIsNotProvenWhenItIsNotDecisive() {
        val a = run("2026-12-01T10-00-00", print("t1"), *ids.map { it to 3 }.toTypedArray())
        val b = run("2026-12-02T10-00-00", print("t2"), *ids.map { it to if (it == "c1") 2 else 3 }.toTypedArray())
        val change = EvalDrift.analyse(listOf(a, b), now("t2")).series.single().changes.single()
        assertEquals(EvalDrift.Verdict.UNCLEAR, change.verdict)
        assertEquals(listOf("c1"), change.toSettle.map { it.id })
    }

    @Test fun mixedFindingsAreSaidAsMixed() {
        val a = run("2026-12-01T10-00-00", print("t1"), *ids.map { it to 3 }.toTypedArray().also { it[0] = "c1" to 0 })
        val b = run("2026-12-02T10-00-00", print("t2"), *ids.map { it to 3 }.toTypedArray().also { it[1] = "c2" to 0 })
        assertEquals(EvalDrift.Verdict.MIXED, EvalDrift.analyse(listOf(a, b), now("t2")).series.single().changes.single().verdict)
    }

    @Test fun aRunMadeUnderAnOlderHarnessIsOutdated_andAnOldRunWithoutTheHarnessIsNotRecorded() {
        val old = run("2026-12-01T10-00-00", print("t1"), *ids.map { it to 3 }.toTypedArray())
        val outdated = EvalDrift.analyse(listOf(old), now("t2")).series.single()
        assertEquals(EvalDrift.State.OUTDATED, outdated.status.state); assertEquals(listOf("tools"), outdated.status.changed)
        val legacy = run("2026-12-01T10-00-00", "", *ids.map { it to 3 }.toTypedArray())
        assertEquals(EvalDrift.State.NOT_RECORDED, EvalDrift.analyse(listOf(legacy), now()).series.single().status.state)
        val changedPrompt = legacy.copy(setup = setup.replace("aaaaaa", "bbbbbb"))
        val s = EvalDrift.analyse(listOf(changedPrompt), now()).series.single()
        assertEquals(EvalDrift.State.OUTDATED, s.status.state); assertEquals(listOf("system prompt"), s.status.changed)
    }

    @Test fun aRerunsCarriedOverCasesAreNotCountedTwice_andTheRecheckIsWhatIsNotSolid() {
        val first = run("2026-12-01T10-00-00", print(), *ids.map { it to if (it == "c1") 1 else 3 }.toTypedArray())
        val rerun = run("2026-12-01T12-00-00", print(), *ids.map { it to 3 }.toTypedArray(), rerunOf = first.at)
        val s = EvalDrift.analyse(listOf(first, rerun), now("t2")).series.single()
        assertEquals(1, s.versions.size)
        assertEquals(3 + 3, s.latest.cases.getValue("c1").runs)       // its first attempts and the rerun's
        assertEquals(3, s.latest.cases.getValue("c2").runs)           // carried over: counted once
        assertEquals(8, s.stale.size)                                  // all made under t1, the harness is t2 now
        assertEquals(listOf("c1"), s.recheck.map { it.id })           // 4 of 6 attempts: not solid
        assertEquals(listOf("c1"), s.flaky.map { it.id })
    }

    @Test fun searchRunsMixedRunsAndRunsWithoutASetupAreLeftOut() {
        val r = run("2026-12-01T10-00-00", print(), *ids.map { it to 3 }.toTypedArray())
        val report = EvalDrift.analyse(listOf(r, r.copy(at = "2026-12-01T11-00-00", harness = HarnessPrint.MIXED), r.copy(at = "2026-12-01T12-00-00", setup = ""), r.copy(model = "none", at = "2026-12-01T13-00-00")), now())
        assertEquals(1, report.series.single().latest.runs.size)
        assertEquals(2, report.ignored.size)
        assertNull(report.noise)
    }

    @Test fun searchCasesDoNotDependOnTheHarnessAndAreNotCounted() {
        val r = EvalRun("s", "m", "2026-12-01T10-00-00", listOf(res("find", 3, level = EvalLevel.RETRIEVAL), res("c1", 3)), setup = setup, suiteHash = "h", harness = print())
        assertEquals(setOf("c1"), EvalDrift.analyse(listOf(r), now()).series.single().latest.cases.keys)
    }

    @Test fun aRerunUnderTheNewHarnessChecksOnlyWhatItAsked_theRestStaysStaleAndIsSaidSo() {
        val old = run("2026-12-01T10-00-00", print("t1"), *ids.map { it to if (it == "c1") 0 else 3 }.toTypedArray())
        val rerun = run("2026-12-02T10-00-00", print("t2"), *ids.map { it to 3 }.toTypedArray(), rerunOf = old.at)   // asked c1 only, the others were carried over
        val s = EvalDrift.analyse(listOf(old, rerun), now("t2")).series.single()
        assertEquals(EvalDrift.State.OUTDATED, s.status.state)
        assertEquals(listOf("tools"), s.status.changed)
        assertEquals(7, s.stale.size)                                  // c2..c8 were seen only under t1
        assertTrue(s.stale.none { it.id == "c1" })
        assertEquals(emptyList(), s.recheck.map { it.id })             // nothing stale failed: the cheap recheck has nothing, the full check has seven cases
        assertEquals(7 * 1000L, s.verifyMillis)
        val change = s.changes.single()                                // only c1 is common: too few cases to judge
        assertEquals(EvalDrift.Verdict.NOT_COMPARABLE, change.verdict)
    }
}
