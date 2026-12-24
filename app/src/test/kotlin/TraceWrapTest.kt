package com.arcana.brain.app

import com.arcana.brain.app.screens.traceRowLines
import com.arcana.brain.core.TraceKind
import com.arcana.brain.core.TraceRow
import com.arcana.brain.core.TraceStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A step whose detail does not fit the pane: the detail goes on its own indented lines, so a narrow pane still shows the important words. */
class TraceWrapTest {
    private val detail = "Error processing question: Repository not found. Visit https://deepwiki.com to index it. Requested repos: stoianov46/Arcana"
    private val failed = TraceRow(1, "mcp:deepwiki › ask_wiki_question  1.0s (+3.8s waiting for you)  error  $detail", TraceStatus.ERROR, TraceKind.TOOL, "m", detail)
    private fun text(lines: List<List<com.idea.ink.ui.Run>>) = lines.map { l -> l.joinToString("") { it.text } }

    @Test fun aRowThatFitsStaysOneLine_aRowWithoutDetailToo() {
        val short = TraceRow(0, "round 1  8.8s  10.7k→177  1 call", TraceStatus.OK, TraceKind.ROUND, "m", "1 call")
        assertEquals(1, traceRowLines(short, 60, false).size)
        assertEquals(1, traceRowLines(failed, 400, false).size, "wide enough for all of it")
        assertEquals(1, traceRowLines(failed.copy(text = "x  1s", detail = ""), 10, false).size)
    }

    @Test fun aNarrowPaneGetsTheDetailOnItsOwnLinesUnderTheStep() {
        val lines = text(traceRowLines(failed, 52, false))
        assertTrue(lines.size in 3..6, lines.toString())
        assertTrue(lines.first().contains("mcp:deepwiki › ask_wiki_question") && "Repository" !in lines.first(), "the first line is the step: ${lines.first()}")
        assertTrue(lines.any { "error" in it && "Repository" !in it }, "its time and outcome are not lost in a narrow pane: $lines")
        assertTrue(lines.drop(1).all { it.length <= 52 && it.startsWith("      ") }, "everything under the step is wrapped to the width and indented under its name: $lines")
        assertTrue(lines.drop(1).joinToString(" ") { it.trim() }.contains("Repository not found. Visit https://deepwiki.com"), "the important words are all there: $lines")
        // wide enough for the step but not for its detail: the step stays on one line
        val medium = text(traceRowLines(failed, 90, false))
        assertTrue(medium.first().contains("error") && medium.size >= 2 && "Repository" !in medium.first(), medium.toString())
    }

    @Test fun aVeryLongDetailIsCutWithAnEllipsis_afterEightLinesForAFailedStep_threeForAnOrdinaryOne() {
        val words = "word ".repeat(80).trim()
        val long = failed.copy(detail = words, text = "t  1s  error  $words")
        val lines = text(traceRowLines(long, 40, false))
        assertTrue(lines.last().endsWith("…") && lines.size in 8..10, lines.toString())
        val ok = text(traceRowLines(TraceRow(0, "t  1s  $words", TraceStatus.OK, TraceKind.TOOL, "m", words), 40, false))
        assertTrue(ok.last().endsWith("…") && ok.size <= 5, ok.toString())
        // the failed step of the deepwiki example fits in eight lines at the pane's real width
        val real = text(traceRowLines(failed, 26, false)).drop(2).joinToString(" ") { it.trim() }
        assertTrue("Requested repos: stoianov46/Arcana" in real, real)
    }

    @Test fun theArgumentIsMarkedAndTheTimeIsNot() {
        val path = "Research/Travel/Reports/Flight Price History - All routes 2026-12-24.md"
        val row = TraceRow(1, "set_properties  1ms  $path", TraceStatus.OK, TraceKind.TOOL, "m", path)
        val wrapped = text(traceRowLines(row, 60, false))
        assertTrue("›" !in wrapped.first() && wrapped[1].trim().startsWith("› Research"), wrapped.toString())
        val whole = text(traceRowLines(row, 200, false)).single()
        assertTrue("› Research" in whole && "› 1ms" !in whole, whole)
    }

    @Test fun aLongPathIsBrokenIntoLines_notCutOff() {
        val path = "/Users/stoianovk/ArcanaRuns/qwen4_35b-a3b-iq3_xxs_default/AgentMissionControl/index.html"
        val row = TraceRow(1, "write_file  20ms  $path", TraceStatus.OK, TraceKind.TOOL, "m", path)
        val lines = text(traceRowLines(row, 40, false))
        assertTrue(lines.size >= 3, lines.toString())
        assertTrue(lines.joinToString("") { it.trim() }.endsWith("AgentMissionControl/index.html"), lines.toString())
        assertTrue(lines.all { it.length <= 40 }, lines.toString())
    }
}
