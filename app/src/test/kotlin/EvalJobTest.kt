package com.arcana.brain.app

import com.arcana.brain.app.Cli
import com.arcana.brain.app.screens.EvalJob
import com.arcana.brain.app.screens.jobClock
import com.arcana.brain.app.screens.healthLines
import com.arcana.brain.app.screens.defaultLevel
import com.arcana.brain.app.screens.spellDefault
import com.arcana.brain.app.screens.spellDefaultWith
import com.arcana.brain.core.AppConfig
import com.arcana.brain.core.eval.Advice
import com.arcana.brain.core.eval.CaseResult
import com.arcana.brain.core.eval.EvalCase
import com.arcana.brain.core.eval.EvalLevel
import com.arcana.brain.core.eval.EvalRun
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The tasks of the Evals screen that are not a watched run (proposal 0021): they call the command of the same name and show what it prints. */
class EvalJobTest {
    @Test fun aJobShowsWhatTheCommandPrintsAndEndsDoneOrFailedByItsExitCode() {
        val ok = EvalJob("t").start { out -> out("one"); out("two\nthree"); 0 }; ok.join()
        assertEquals(listOf("one", "two", "three"), ok.lines.toList()); assertEquals(EvalJob.State.Done, ok.state)
        val bad = EvalJob("t").start { out -> out("no"); 1 }; bad.join()
        assertEquals(EvalJob.State.Failed, bad.state)
        val boom = EvalJob("t").start { _ -> error("broke") }; boom.join()
        assertEquals(EvalJob.State.Failed, boom.state); assertTrue(boom.lines.any { it.startsWith("Failed: broke") })
    }

    @Test fun cancellingInterruptsTheThreadAndKeepsWhatWasSaid() {
        val started = java.util.concurrent.CountDownLatch(1)
        val job = EvalJob("t").start { out -> out("working"); started.countDown(); Thread.sleep(60_000); 0 }
        started.await(); job.cancel(); job.join()
        assertEquals(EvalJob.State.Cancelled, job.state)
        assertTrue(job.lines.first() == "working" && job.lines.any { it.startsWith("Stopped") }, job.lines.toString())
    }

    @Test fun aCommandRunsWithTheSettingsGivenAndNeverWritesTheUsersOwn() {
        val vault = Files.createTempDirectory("arcana-job-vault")
        val lines = ArrayList<String>()
        val code = EvalJob.cli(AppConfig().copy(vaultPath = vault.toString()), listOf("--eval-prune"), lines::add)
        assertEquals(0, code); assertTrue(lines.single().startsWith("Removed 0 attempts"), lines.toString())
        val none = ArrayList<String>()
        assertEquals(2, EvalJob.cli(AppConfig(), listOf("--no-such-option"), none::add)); assertTrue(none.first().startsWith("Unknown option"))
        vault.toFile().deleteRecursively()
    }

    @Test fun theHealthPageStartsWithWhatToDoAndThenSaysWhatTheRunsSayAboutTheCases() {
        val cases = listOf(EvalCase("a", EvalLevel.TOOLS, "p"))
        val r = EvalRun("s", "m", "2026-12-01T10-00-00", listOf(CaseResult("a", EvalLevel.TOOLS, true, 1.0, "3/3", 3, 3, millis = 1000)), setup = "reasoning default")
        val text = healthLines(listOf(r), mapOf("s" to cases), listOf(Advice("Do the first thing.", "k", urgent = true), Advice("Nothing else.")), 100).joinToString("\n") { l -> l.joinToString("") { it.text } }
        assertTrue(text.startsWith("What to do next"), text)
        assertTrue("  k  Do the first thing." in text && "What the saved runs say about the cases" in text, text)
        assertTrue("No saved runs yet" in healthLines(emptyList(), emptyMap(), emptyList(), 100).joinToString("\n") { l -> l.joinToString("") { it.text } })
    }
}

class HealthActionsTest {
    @Test fun theActionsThatAreNeededComeFirst_andEachExplainsItself() {
        val acts = com.arcana.brain.app.screens.healthActions(listOf(Advice("Arcana changed.", "k", urgent = true), Advice("Close.", "t")), "ref:7b", "ladders · m", "judge:9b")
        assertEquals(listOf("check", "more"), acts.take(2).map { it.id })
        assertEquals("needed", acts[0].state); assertEquals("suggested", acts[1].state)
        assertTrue(acts.all { it.does.isNotBlank() && it.why.isNotBlank() && it.takes.isNotBlank() && it.after.isNotBlank() })
        assertTrue("ref:7b" in acts[0].does && "ladders · m" in acts[1].does && "judge:9b" in acts.first { it.id == "regrade" }.does)
        assertEquals(listOf("", "", ""), acts.takeLast(3).map { it.state })
    }
}

class SpellDefaultTest {
    @kotlin.test.Test fun aVariantWithSamplingSpellsTheDefaultLikeAPlainOne() {
        val w = mapOf("m" to "high")
        kotlin.test.assertEquals("default (high)", defaultLevel("m", w))
        kotlin.test.assertEquals("m · default (high) · T0.5", spellDefaultWith("m · default · T0.5", w))
        kotlin.test.assertEquals("m · off · T0.5", spellDefault("m · off · T0.5"))
        kotlin.test.assertEquals("m", spellDefault("m"))
    }
}

class JobProgressTest {
    @kotlin.test.Test fun theStepLinesOfACommandBecomeProgress() {
        val job = EvalJob("t").start { out ->
            out("Topping up 2 cases…"); out("  [1/2] a: asking 3 more attempts…"); out("  ✓ a: 4/5 passed (before: 2/3)"); out("  [2/2] b: asking 2 more attempts…"); 0
        }
        job.join()
        kotlin.test.assertEquals(2, job.steps)
        kotlin.test.assertEquals(2, job.step)
        kotlin.test.assertEquals(1, job.finished)
        kotlin.test.assertEquals("b: asking 2 more attempts…", job.stepText)
        kotlin.test.assertEquals("1m 05s", com.arcana.brain.app.screens.jobClock(65_000))
    }
}

class CheckProgressTest {
    @Test fun innerStepsAreDetail_notStepsOfTheCheck() {
        assertEquals("    more attempts, case 2 of 5: x: asking 3 more attempts…", Cli.asDetail("  [2/5] x: asking 3 more attempts…"))
        assertEquals("    ok x: 4/5 passed", Cli.asDetail("  ✓ x: 4/5 passed"))
        val job = EvalJob("Check")
        job.start { out -> out("  [1/3] tool-choice: the headline cases twice with m…"); out(Cli.asDetail("  [2/5] x: asking…")); out("  ✓ tool-choice: done"); 0 }
        job.join()
        assertEquals(3, job.steps); assertEquals(1, job.step); assertEquals(1, job.finished)
    }
}
