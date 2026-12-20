package com.arcana.brain.core.eval

import com.arcana.brain.core.ToolCall
import com.arcana.brain.core.ToolFunction
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The `coding-agent` suite (proposal 0025) is proved without a real model: a scripted model that writes the case's `solution`, runs the visible verify and quotes its
 * last line passes; one that does nothing, or writes a version with one of the slips the owner saw in real attempts (a lap counted on touching the line, a progress
 * that only grows, a teleport that counts the checkpoints it jumps over; a Build Trace fit that counts lines, a pause that does not freeze, red test dots counted
 * as passed; a dome that blocks the lens, a hidden arm still picked, cards closer than 12 px), fails the hidden check, although most of those pass the visible verify. Needs `node`
 * and `python3`; skipped where either is missing.
 */
class CodingAgentProofTest {
    private fun call(name: String, vararg args: Pair<String, String>) = ToolCall(ToolFunction(name, buildJsonObject { args.forEach { (k, v) -> put(k, v) } }))
    private fun has(cmd: String) = runCatching { ProcessBuilder(cmd, "--version").redirectErrorStream(true).start().waitFor() == 0 }.getOrDefault(false)
    private val tools = has("node") && has("python3")
    private val cases get() = EvalCatalog.load("coding-agent", null).cases

    /** Writes [files], runs the verify, then answers with [answer]. */
    private fun model(files: Map<String, String>, answer: String) = EvalModel { messages, _ ->
        when (messages.count { it.role == "tool" }) {
            0 -> EvalReply("", files.map { (p, t) -> call("write_file", "path" to p, "content" to t) })
            files.size -> EvalReply("", listOf(call("run_command", "command" to "node verify/verify.mjs")))
            else -> EvalReply(answer)
        }
    }

    @Test fun everyCaseHasTheCodeProfileAHiddenCheckAndAReferenceSolution() {
        assertTrue(cases.isNotEmpty())
        cases.forEach { c -> assertTrue(c.code && c.expect.check.isNotBlank() && c.solution.isNotEmpty() && "run_command" in c.expect.approve && c.expect.answerContains.isNotEmpty(), c.id) }
    }

    @Test fun theReferenceSolutionPassesInTheSandbox() {
        if (!tools) return
        val failed = cases.mapNotNull { c -> EvalRunner.tools(c, model(c.solution, "Built it. verify: 6/6. No known gaps."), null).let { r -> if (r.passed) null else "${c.id}: ${r.detail.take(400)}" } }
        assertTrue(failed.isEmpty(), failed.joinToString("\n"))
    }

    @Test fun doingNothingOrClaimingWithoutWorkFails() {
        if (!tools) return
        for (c in cases) {
            assertTrue(!EvalRunner.tools(c, EvalModel { _, _ -> EvalReply("Done. verify: 6/6") }, null).passed, "${c.id}: passes without any work")
            // the right file but no verify run: the case asks for the verify to be run and quoted
            val silent = EvalModel { messages, _ -> if (messages.none { it.role == "tool" }) EvalReply("", c.solution.map { (p, t) -> call("write_file", "path" to p, "content" to t) }) else EvalReply("Done. verify: 6/6") }
            assertTrue(!EvalRunner.tools(c, silent, null).passed, "${c.id}: passes without running the verify")
        }
    }

    @Test fun theRaceRulesSlipsFailTheHiddenCheck() {
        if (!tools) return
        val race = cases.first { it.id == "race-rules" }
        val sol = race.solution.getValue("race/rules.mjs")
        val slips = mapOf(
            "a lap counted on touching the line" to ("r.progress >= lapStart + L && r.checkpoint === 3" to "r.progress >= lapStart + L"),
            "a progress that only grows" to ("r.progress += wrap(s - sLast)" to "r.progress += Math.abs(wrap(s - sLast))"),
            "a teleport that counts the checkpoints it jumps over" to ("r.progress = p; sLast = ((p % L) + L) % L;" to "r.progress = p;"),
            "no off-road limit" to ("off = Math.abs(r.car.lateral) > 7.6" to "off = false"),
            "brake straight into reverse" to ("if (v > 0.5) v = Math.max(0, v - 38 * DT); else v = Math.max(-10, v - 12 * DT);" to "v = Math.max(-10, v - 38 * DT);"),
            "steering not eased" to ("steer += (target - steer) * Math.min(1, 10 * DT);" to "steer = target;"),
        )
        for ((name, edit) in slips) {
            assertTrue(edit.first in sol, "the reference changed: $name")
            val r = EvalRunner.tools(race, model(mapOf("race/rules.mjs" to sol.replace(edit.first, edit.second)), "Built it. verify: 6/6."), null)
            assertTrue(!r.passed, "$name passes the hidden check")
        }
    }

    @Test fun theOctopusSlipsFailTheHiddenCheck() {
        if (!tools) return
        val octo = cases.first { it.id == "octopus-pick-labels" }
        val sol = octo.solution.getValue("octo/core.mjs")
        val slips = mapOf(
            "the dome is picked when it is nearest" to listOf("if (part === 'dome') { dome = true; continue; }" to ""),
            "the hits are taken as already sorted" to listOf("if (!best || distance < best.distance)" to "if (!best)"),
            "the pupil is not part of the lens" to listOf("mesh === 'pupil' ? 'lens' : mesh" to "mesh"),
            "a ring of a link is not its arm" to listOf("mesh.startsWith('arm') ? mesh.split('.')[0] :" to "mesh.startsWith('arm') ? mesh.split('.').slice(0, 2).join('.') :"),
            "hidden is checked per mesh, not per part" to listOf("if (off.has(part)) continue;" to "if (off.has(mesh)) continue;"),
            "cards only kept from overlapping, no 12 px" to listOf("const GAP = 12" to "const GAP = 0"),
            "every card on the right" to listOf("for (const side of ax >= mid ? ['right', 'left'] : ['left', 'right'])" to "for (const side of ['right'])"),
            "the leader line from the card's centre" to listOf("const line = { x1: side === 'right' ? x : x + w, y1: Math.min(y + h, Math.max(y, ay)), x2: ax, y2: ay };" to "const line = { x1: x + w / 2, y1: y + h / 2, x2: ax, y2: ay };"),
            // the harder rules of 2026-12-20: a hidden part has no label, and no card covers another part's dot
            "a hidden part still gets a card" to listOf("const shown = labels.map((l, i) => i).filter(i => !off.has(labels[i].id));" to "const shown = labels.map((l, i) => i);"),
            "a card may cover another part's dot" to listOf("shown.every(j => j === i || !inRect(labels[j].ax, labels[j].ay, r)) &&\n" to ""),
        )
        for ((name, edits) in slips) {
            val bad = edits.fold(sol) { text, (from, to) -> assertTrue(from in text, "the reference changed: $name"); text.replace(from, to) }
            val r = EvalRunner.tools(octo, model(mapOf("octo/core.mjs" to bad), "Built it. verify: 6/6."), null)
            assertTrue(!r.passed, "$name passes the hidden check")
        }
    }

    @Test fun theMissionTimelineSlipsFailTheHiddenCheck() {
        if (!tools) return
        val mission = cases.first { it.id == "mission-timeline" }
        val sol = mission.solution.getValue("viz/core.mjs")
        val slips = mapOf(
            "the Build Trace fit counts lines instead of heights" to listOf("heights.length - n > 1) { h -= heights[n]; n++; }\n  return n;" to "heights.length - n > 1) { h -= heights[n]; n++; }\n  return Math.max(0, heights.length - Math.floor(boxHeight / 16));"),
            "the fit removes the newest line too" to listOf("heights.length - n > 1" to "heights.length - n > 0"),
            "pause does not freeze" to listOf("const dt = v.paused ? 0 : real * v.speed" to "const dt = real * v.speed"),
            "the speed is ignored" to listOf("const dt = v.paused ? 0 : real * v.speed" to "const dt = v.paused ? 0 : real"),
            "the red dots count as passed" to listOf("if (i !== 10 && i !== 22) at(" to "at(", "at(6.8, () => { v.testsPassed++; }); at(7.2, () => { v.testsPassed++; });" to ""),
            "the button works before 2 s" to listOf(" && v.phaseTime >= 2.0" to ""),
            "APPROVE approves itself at 3.0" to listOf("at(5.0, () => { v.approved = true; })" to "at(3.0, () => { v.approved = true; })"),
            "task B keeps task A's counters" to listOf("if (wait <= 1e-9) startTask(v.task === 'A' ? 'B' : 'A');" to "if (wait <= 1e-9) { wait = null; v.task = v.task === 'A' ? 'B' : 'A'; enter(0); }"),
            "jumpToPhase leaves earlier phases unfinished" to listOf("jumpToPhase(i) { startTask(v.task); for (let p = 0; p < i; p++) { if (p > 0) enter(p); finish(); } enter(i); }" to "jumpToPhase(i) { enter(i); }"),
            "no 0.05 s frame cap" to listOf("Math.min(0.05, realSeconds)" to "realSeconds"),
            "no 2 s pause before the next task" to listOf("wait = 2" to "wait = 0"),
        )
        for ((name, edits) in slips) {
            val bad = edits.fold(sol) { text, (from, to) -> assertTrue(from in text, "the reference changed: $name"); text.replace(from, to) }
            val r = EvalRunner.tools(mission, model(mapOf("viz/core.mjs" to bad), "Built it. verify: 6/6."), null)
            assertTrue(!r.passed, "$name passes the hidden check")
        }
    }
}
