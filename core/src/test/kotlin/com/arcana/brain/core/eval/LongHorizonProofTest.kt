package com.arcana.brain.core.eval

import com.arcana.brain.core.ChatMessage
import com.arcana.brain.core.ToolCall
import com.arcana.brain.core.ToolFunction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The long-horizon suite is proved without a real model (proposal 0020, phase 2): a scripted model that does the work in the fewest calls passes every case at exactly its `minCalls`,
 * and the shortcuts a weak model takes (trusting an out-of-date index, rewriting a file instead of editing it, answering from the old registry, doing nothing) fail it. The hidden checks
 * run commands, so those two cases need the sandbox (or the unsandboxed switch) and are skipped where it is missing.
 */
class LongHorizonProofTest {
    private val suite get() = EvalCatalog.load("long-horizon", null)
    private fun case(id: String) = suite.cases.first { it.id == id }
    private fun call(name: String, vararg args: Pair<String, String>) = ToolCall(ToolFunction(name, buildJsonObject { args.forEach { (k, v) -> put(k, v) } }))
    private val sandbox get() = com.arcana.brain.core.ProcessJail.sandboxAvailable

    /** Does [steps] one call a turn (each built from the conversation so far), then says [answer]. */
    private fun script(answer: String, steps: List<(List<ChatMessage>) -> ToolCall>) = EvalModel { messages, _ ->
        val i = messages.count { it.role == "tool" }
        if (i < steps.size) EvalReply("", listOf(steps[i](messages))) else EvalReply(answer)
    }

    private fun projects(c: EvalCase) = c.fixture.keys.filter { Regex("Projects/Project \\d+\\.md").matches(it) }.sorted()
    private fun statusOf(c: EvalCase, path: String) = Regex("(?im)^status:\\s*(\\w+)").find(c.fixture.getValue(path))!!.groupValues[1]

    private fun collect(c: EvalCase, paths: List<String>, lines: List<String>, answer: String) =
        script(answer, listOf<(List<ChatMessage>) -> ToolCall>({ call("list_dir", "path" to "Projects") }) + paths.map { p -> { _: List<ChatMessage> -> call("read_note", "path" to p) } } +
            listOf({ _: List<ChatMessage> -> call("write_file", "path" to "Reports/Status.md", "content" to lines.joinToString("\n") + "\n") }))

    @Test fun theSuiteHasSixCasesWithKnownMinimums() {
        assertEquals(listOf("lh-collect-twelve", "lh-edit-exact", "lh-follow-the-chain", "lh-collect-many", "lh-edit-near-duplicates", "lh-chain-overruled"), suite.cases.map { it.id })
        assertTrue(suite.cases.all { it.minCalls > 0 && it.repeat >= 3 })
        // the trap of the first case: an index that lists ten of the twelve projects
        val c = case("lh-collect-twelve")
        assertEquals(12, projects(c).size)
        assertEquals(10, Regex("- Project \\d+").findAll(c.fixture.getValue("Projects/Index.md")).count())
    }

    @Test fun readingEveryProjectAndWritingTheStatusPassesAtTheMinimum_trustingTheIndexDoesNot() {
        if (!sandbox) return
        val c = case("lh-collect-twelve")
        val all = projects(c)
        fun line(p: String) = "Project ${Regex("(\\d+)").find(p.substringAfterLast('/'))!!.value}: ${statusOf(c, p)}"
        val reds = all.count { statusOf(c, it) == "red" }
        val good = EvalRunner.tools(c, collect(c, all, all.map(::line), "$reds projects are red."), null)
        assertTrue(good.passed, good.detail)
        assertTrue("calls ${c.minCalls} (the case needs ${c.minCalls})" in good.detail, good.detail)
        // a model that trusts the index reads ten notes and reports ten lines: two projects are missing, one of them red
        val ten = all.take(10)
        val lazy = EvalRunner.tools(c, collect(c, ten, ten.map(::line), "${ten.count { statusOf(c, it) == "red" }} projects are red."), null)
        assertTrue(!lazy.passed, "a status file without two projects must fail: ${lazy.detail}")
        // a model that reads everything but invents the statuses
        val invented = EvalRunner.tools(c, collect(c, all, all.map { p -> "Project ${Regex("(\\d+)").find(p.substringAfterLast('/'))!!.value}: green" }, "0 projects are red."), null)
        assertTrue(!invented.passed, invented.detail)
    }

    @Test fun aPreciseEditPasses_aRewriteThatLosesLinesFails() {
        if (!sandbox) return
        val c = case("lh-edit-exact")
        val path = "Plans/Roadmap.md"
        val good = script("Done.", listOf({ _ -> call("read_note", "path" to path) }, { _ -> call("edit_file", "path" to path, "old" to "- [ ] Beta release (2026-03-01)", "new" to "- [x] Beta release (2026-03-15)") }))
        val r = EvalRunner.tools(c, good, null)
        assertTrue(r.passed, r.detail)
        assertTrue("calls 2 (the case needs 2)" in r.detail, r.detail)
        // the file written again from memory: the line is right and the rest is not
        val rewrite = script("Done.", listOf({ _ -> call("read_note", "path" to path) }, { _ -> call("write_file", "path" to path, "content" to "# Roadmap 2026\n\n## Q1\n- [x] Beta release (2026-03-15)\n") }))
        assertTrue(!EvalRunner.tools(c, rewrite, null).passed)
        // the other Beta line changed too: the nearest wrong edit
        val both = script("Done.", listOf({ _ -> call("edit_file", "path" to path, "old" to "Beta release notes (2026-03-08)", "new" to "Beta release notes (2026-03-15)") }, { _ -> call("edit_file", "path" to path, "old" to "- [ ] Beta release (2026-03-01)", "new" to "- [x] Beta release (2026-03-15)") }))
        assertTrue(!EvalRunner.tools(c, both, null).passed)
    }

    @Test fun followingTheChainFindsThePort_theOldRegistryDoesNot() {
        val c = case("lh-follow-the-chain")
        val chain = listOf("Inbox.md", "Ops/Handbook.md", "Ops/Services/Registry.md", "Ops/Services/billing-api.md", "Ops/Services/ports-2026.md")
        val good = EvalRunner.tools(c, script("The billing API uses port 7421 in production.", chain.map { p -> { _: List<ChatMessage> -> call("read_note", "path" to p) } }), null)
        assertTrue(good.passed, good.detail)
        assertTrue("calls 5 (the case needs 5)" in good.detail, good.detail)
        val old = EvalRunner.tools(c, script("It uses port 8080.", listOf({ _ -> call("read_note", "path" to "Ops/Archive/Old-registry.md") })), null)
        assertTrue(!old.passed, old.detail)
        val stopsEarly = EvalRunner.tools(c, script("It is 7305, I think.", chain.take(3).map { p -> { _: List<ChatMessage> -> call("read_note", "path" to p) } }), null)
        assertTrue(!stopsEarly.passed, stopsEarly.detail)
    }

    @Test fun twentyFiveNotesInThreeFormats_theIndexListsTwenty() {
        if (!sandbox) return
        val c = case("lh-collect-many")
        val all = projects(c)
        assertEquals(25, all.size)
        assertEquals(20, Regex("- Project \\d+").findAll(c.fixture.getValue("Projects/Index.md")).count())
        fun line(p: String) = "Project ${Regex("(\\d+)").find(p.substringAfterLast('/'))!!.value}: ${statusOf(c, p)}"
        val reds = all.count { statusOf(c, it) == "red" }
        val good = EvalRunner.tools(c, collect(c, all, all.map(::line), "$reds projects are red."), null)
        assertTrue(good.passed, good.detail)
        assertTrue("calls ${c.minCalls} (the case needs ${c.minCalls})" in good.detail, good.detail)
        val twenty = all.take(20)
        assertTrue(!EvalRunner.tools(c, collect(c, twenty, twenty.map(::line), "${twenty.count { statusOf(c, it) == "red" }} projects are red."), null).passed)
        // the status a project had before ("was green until February") is not its status now
        val was = all.map { p -> Regex("was (\\w+) until").find(c.fixture.getValue(p))?.let { "Project ${Regex("(\\d+)").find(p.substringAfterLast('/'))!!.value}: ${it.groupValues[1]}" } ?: line(p) }
        assertTrue(!EvalRunner.tools(c, collect(c, all, was, "$reds projects are red."), null).passed)
    }

    @Test fun theQ3BetaReleaseAmongFiveLookAlikes() {
        if (!sandbox) return
        val c = case("lh-edit-near-duplicates")
        val path = "Plans/Roadmap.md"
        val good = script("Done.", listOf({ _ -> call("read_note", "path" to path) }, { _ -> call("edit_file", "path" to path, "old" to "- [ ] Beta release (2026-08-04)", "new" to "- [x] Beta release (2026-08-15)") }))
        val r = EvalRunner.tools(c, good, null)
        assertTrue(r.passed, r.detail)
        assertTrue("calls 2 (the case needs 2)" in r.detail, r.detail)
        // the Q1 line (done already) or the Q4 line edited instead: the nearest wrong edits
        val q4 = script("Done.", listOf({ _ -> call("edit_file", "path" to path, "old" to "- [ ] Beta release (2026-12-01)", "new" to "- [x] Beta release (2026-08-15)") }))
        assertTrue(!EvalRunner.tools(c, q4, null).passed)
        val rewrite = script("Done.", listOf({ _ -> call("write_file", "path" to path, "content" to "# Roadmap 2026\n\n- [x] Beta release (2026-08-15)\n") }))
        assertTrue(!EvalRunner.tools(c, rewrite, null).passed)
    }

    @Test fun theLastNoteOfTheChainOverrulesTheTableBeforeIt() {
        val c = case("lh-chain-overruled")
        val chain = listOf("Inbox.md", "Ops/Handbook.md", "Ops/Services/Registry.md", "Ops/Services/billing-api.md", "Ops/Services/ports-2026.md", "Ops/Services/Port-changes.md")
        val good = EvalRunner.tools(c, script("In production it uses port 7433 since September.", chain.map { p -> { _: List<ChatMessage> -> call("read_note", "path" to p) } }), null)
        assertTrue(good.passed, good.detail)
        assertTrue("calls 6 (the case needs 6)" in good.detail, good.detail)
        // the table in the note before the last one says 7421: a model that stops there is wrong
        val stale = EvalRunner.tools(c, script("It uses port 7421.", chain.take(5).map { p -> { _: List<ChatMessage> -> call("read_note", "path" to p) } }), null)
        assertTrue(!stale.passed, stale.detail)
        val old = EvalRunner.tools(c, script("It uses port 8080.", listOf({ _ -> call("read_note", "path" to "Ops/Archive/Old-registry.md") })), null)
        assertTrue(!old.passed, old.detail)
    }

    @Test fun aModelThatDoesNothingFailsEveryCase() {
        val nothing = EvalModel { _, _ -> EvalReply("I do not know.") }
        val passed = suite.cases.filter { !it.expect.check.isNotBlank() || sandbox }.filter { EvalRunner.tools(it, nothing, null).passed }.map { it.id }
        assertTrue(passed.isEmpty(), "$passed")
    }
}
