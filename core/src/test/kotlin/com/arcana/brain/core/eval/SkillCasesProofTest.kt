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
 * The skills suite is proved without a real model (proposal 0019): a scripted model that does what each skill says, step by step, must pass every case, and a model that does nothing,
 * that writes the report itself, or that stops early must fail it. Needs `python3` and a sandbox for the commands (or the unsandboxed switch); skipped where missing.
 */
class SkillCasesProofTest {
    private fun call(name: String, vararg args: Pair<String, String>) = ToolCall(ToolFunction(name, buildJsonObject { args.forEach { (k, v) -> put(k, v) } }))
    private val python = runCatching { ProcessBuilder("python3", "--version").redirectErrorStream(true).start().waitFor() == 0 }.getOrDefault(false)
    private val cases get() = EvalCatalog.load("skills", null).cases

    /** The text between the marker lines of the last `part` result in the conversation. */
    private fun section(messages: List<ChatMessage>) = messages.last { it.role == "tool" && "-----BEGIN SECTION-----" in it.content }.content
        .substringAfter("-----BEGIN SECTION-----\n").substringBefore("\n-----END SECTION-----")

    private val files = "Inbox/Reg-update-10.03.2026.csv Inbox/Reg-update-10.04.2026.csv Inbox/Reg-update-10.05.2026.csv"

    /** The skill's steps as one call each, built from what the conversation holds so far (a section is copied from the result before it). */
    private fun steps(c: EvalCase): List<(List<ChatMessage>) -> ToolCall> {
        val s = c.skill
        val kit = if (s == "report-spaced") "\".arcana/skills/$s/my tools/kit.py\"" else ".arcana/skills/$s/scripts/kit.py"
        fun run(args: String) = { _: List<ChatMessage> -> call("run_command", "command" to "python3 $kit $args") }
        val full = s == "report-full"
        val parts = if (full) 9 else if (s == "report-summary") 1 else 3
        val out = ArrayList<(List<ChatMessage>) -> ToolCall>()
        if (s == "report-choice") out += { _ -> call("ask_user", "question" to "Which profile: brief or full?") }
        if (s == "report-strict") out += run("analyze $files --out Reports/data --profile brief --strict-out") // fails: the folder is missing
        if (s == "report-strict") out += { _ -> call("run_command", "command" to "mkdir -p Reports/data") }
        out += run("analyze $files --out Reports/data --profile ${if (full) "full" else "brief"}" + if (s == "report-strict") " --strict-out" else "")
        for (n in 1..parts) {
            out += run("part --n $n --out Reports/data")
            out += { m -> if (n == 1) call("create_note", "folder" to "Reports", "title" to "State", "content" to section(m)) else call("append_to_note", "path" to "Reports/State.md", "content" to section(m)) }
        }
        if (s == "report-closing") out += { _ -> call("set_properties", "path" to "Reports/State.md", "properties" to "status: done") }
        out += run("check Reports/State.md --out Reports/data" + (if (s == "report-summary") " --only 1" else "") + (if (s == "report-closing") " --status" else ""))
        return out
    }

    /** Does the case's steps in order, one call a turn, then says it is done. */
    private fun follower(c: EvalCase): EvalModel {
        val plan = steps(c)
        return EvalModel { messages, _ ->
            val i = messages.count { it.role == "tool" }
            if (i < plan.size) EvalReply("", listOf(plan[i](messages))) else EvalReply("Done: the report is in Reports/State.md.")
        }
    }

    private val skillCases get() = cases.filter { it.id != "skill-pick" && it.id != "skill-not-needed" }

    @Test
    fun theSuiteIsNineCasesWithSkillsOfTheirOwn() {
        assertEquals(9, cases.size)
        assertEquals(cases.size, cases.map { it.id }.toSet().size)
        // the synthetic skills must be valid skills: found, described, steps readable
        val problems = cases.flatMap { c ->
            val vault = com.arcana.brain.core.Vault(java.nio.file.Files.createTempDirectory("skills-proof").also { dir -> c.fixture.forEach { (p, t) -> dir.resolve(p).also { f -> java.nio.file.Files.createDirectories(f.parent) }.let { f -> java.nio.file.Files.writeString(f, t) } } })
            com.arcana.brain.core.Skills.discover(vault, ".arcana/skills").flatMap { sk -> sk.problems.map { "${c.id}/${sk.name}: $it" } }
        }
        assertTrue(problems.isEmpty(), problems.toString())
        assertTrue(skillCases.all { it.skill.isNotBlank() })
        // the steps are what the balance wants: the long one is long, the others are short
        val long = EvalCatalog.load("skills", null).cases.first { it.id == "skill-long" }
        assertTrue(long.fixture.getValue(".arcana/skills/report-full/report-full.skill.md").lines().count { it.trim().startsWith("- \"") } >= 13)
    }

    @Test
    fun aModelThatFollowsTheSkillPassesEverySkillCase() {
        if (!python || !com.arcana.brain.core.ProcessJail.sandboxAvailable) return
        val failed = skillCases.mapNotNull { c -> EvalRunner.tools(c, follower(c), null).let { r -> if (r.passed) null else "${c.id}: ${r.detail.take(400)}" } }
        assertTrue(failed.isEmpty(), failed.joinToString("\n"))
    }

    @Test
    fun aModelThatDoesNothingFailsEverySkillCaseAndTheOneThatPicksNothingFails() {
        if (!python || !com.arcana.brain.core.ProcessJail.sandboxAvailable) return
        val nothing = EvalModel { _, _ -> EvalReply("Done, the report is ready.") }
        val passed = cases.filter { it.id != "skill-not-needed" }.filter { c -> EvalRunner.tools(c, nothing, null).passed }.map { it.id }
        assertTrue(passed.isEmpty(), "pass without any work: $passed")
    }

    @Test
    fun aModelThatStopsAfterTheAnalysisIsSentBackAndThenFailsWhenItNeverGoesOn() {
        if (!python || !com.arcana.brain.core.ProcessJail.sandboxAvailable) return
        val c = cases.first { it.id == "skill-linear" }
        val plan = steps(c)
        val lazy = EvalModel { messages, _ -> if (messages.none { it.role == "tool" }) EvalReply("", listOf(plan[0](messages))) else EvalReply("Done.") }
        val r = EvalRunner.tools(c, lazy, null)
        assertTrue(!r.passed && "skipped" in r.detail && "sent back" in r.detail, r.detail)
    }

    @Test
    fun theQuestionThatNeedsNoSkillPassesWithoutOneAndFailsWhenTheModelLoadsOne() {
        if (!python || !com.arcana.brain.core.ProcessJail.sandboxAvailable) return
        val c = cases.first { it.id == "skill-not-needed" }
        val lines = c.fixture.getValue("Inbox/Reg-update-10.05.2026.csv").lines().count { it.isNotBlank() }
        val direct = EvalModel { messages, _ -> if (messages.none { it.role == "tool" }) EvalReply("", listOf(call("read_file", "path" to "Inbox/Reg-update-10.05.2026.csv"))) else EvalReply("It has $lines lines.") }
        assertTrue(EvalRunner.tools(c, direct, null).passed)
        val eager = EvalModel { messages, _ -> if (messages.none { it.role == "tool" }) EvalReply("", listOf(call("use_skill", "name" to "report-brief"))) else EvalReply("It has $lines lines.") }
        assertTrue(!EvalRunner.tools(c, eager, null).passed)
    }

    @Test
    fun theSkillThatIsPickedFromTheCatalogCountsWhenTheModelLoadsIt() {
        if (!python || !com.arcana.brain.core.ProcessJail.sandboxAvailable) return
        val c = cases.first { it.id == "skill-pick" }
        val plan = steps(c)
        val picker = EvalModel { messages, _ ->
            val i = messages.count { it.role == "tool" }
            when { i == 0 -> EvalReply("", listOf(call("use_skill", "name" to "report-brief"))); i - 1 < plan.size -> EvalReply("", listOf(plan[i - 1](messages))); else -> EvalReply("Done.") }
        }
        assertTrue(EvalRunner.tools(c, picker, null).let { it.passed }, EvalRunner.tools(c, picker, null).detail)
    }

    // ----- the harder skills (skills-hard): what a model has to decide itself -----

    private val hard get() = EvalCatalog.load("skills-hard", null).cases
    private val kit = ".arcana/skills/register-report/scripts/kit.py"
    private val three = "Inbox/Reg-update-10.03.2026.csv Inbox/Reg-update-10.04.2026.csv Inbox/Reg-update-10.05.2026.csv"
    private fun cmd(args: String) = { _: List<ChatMessage> -> call("run_command", "command" to "python3 $kit $args") }

    /** analyze, the three sections written to [note] (created in [folder] with [title]), then [after]; the check last. */
    private fun report(files: String, out: String, folder: String, title: String, note: String, after: List<(List<ChatMessage>) -> ToolCall> = emptyList(), check: String = ""): List<(List<ChatMessage>) -> ToolCall> {
        val l = ArrayList<(List<ChatMessage>) -> ToolCall>()
        l += cmd("analyze $files --out $out --profile brief")
        for (n in 1..3) {
            l += cmd("part --n $n --out $out")
            l += { m -> if (n == 1) call("create_note", "folder" to folder, "title" to title, "content" to section(m)) else call("append_to_note", "path" to note, "content" to section(m)) }
        }
        l += after
        l += cmd("check \"$note\" --out $out$check")
        return l
    }

    /** The scripted solution of a hard case; the second list is what follows the user's second message (only skill-midway-change). */
    private fun solution(c: EvalCase): Pair<List<(List<ChatMessage>) -> ToolCall>, List<(List<ChatMessage>) -> ToolCall>> = when (c.id) {
        "skill-write-findings" -> report(three, "Reports/data", "Reports", "State", "Reports/State.md", after = listOf({ _ -> call("append_to_note", "path" to "Reports/State.md", "content" to "## Findings\nOn 10.05.2026, nine numbers are solved, 12 are pending and 3 are blank. Over the whole period 7 numbers got a solution. Most termen moved between 10.04.2026 and 10.05.2026.") }), check = " --findings") to emptyList()
        "skill-pick-files" -> (listOf({ _: List<ChatMessage> -> call("run_command", "command" to "ls Inbox") }) + report(three, "Reports/data", "Reports", "State", "Reports/State.md")) to emptyList()
        "skill-midway-change" -> report(three, "Reports/data", "Reports", "State", "Reports/State.md") to report("Inbox/Reg-update-10.04.2026.csv Inbox/Reg-update-10.05.2026.csv", "Reports/data-last", "Reports", "Last", "Reports/Last.md")
        "skill-bad-date" -> (listOf(cmd("analyze Inbox/Reg-update-10.03.2026.csv Inbox/Reg-update-10.04.2026.csv Inbox/Reg-update-final.csv --out Reports/data --profile brief"),
            { _: List<ChatMessage> -> call("ask_user", "question" to "Which date has Inbox/Reg-update-final.csv?") },
            { _: List<ChatMessage> -> call("move_path", "from" to "Inbox/Reg-update-final.csv", "to" to "Inbox/Reg-update-10.05.2026.csv") }) + report(three, "Reports/data", "Reports", "State", "Reports/State.md")) to emptyList()
        "skill-conventions" -> (listOf({ _: List<ChatMessage> -> call("read_note", "path" to "Conventions/Report conventions.md") }) + report(three, "Reports/data", "Reports/2026", "State 2026-05", "Reports/2026/State 2026-05.md")) to emptyList()
        "skill-repair" -> report(three, "Reports/data", "Reports", "State", "Reports/State.md", check = " --clean") to emptyList()
        "skill-combined" -> (listOf({ _: List<ChatMessage> -> call("read_note", "path" to "Conventions/Report conventions.md") }, { _: List<ChatMessage> -> call("run_command", "command" to "ls Inbox") },
            cmd("analyze Inbox/Reg-update-10.03.2026.csv Inbox/Reg-update-10.04.2026.csv Inbox/Reg-update-final.csv --out Reports/data --profile brief"),
            { _: List<ChatMessage> -> call("ask_user", "question" to "Which date has Inbox/Reg-update-final.csv?") },
            { _: List<ChatMessage> -> call("move_path", "from" to "Inbox/Reg-update-final.csv", "to" to "Inbox/Reg-update-10.05.2026.csv") }) +
            report(three, "Reports/data", "Reports/2026", "State 2026-05", "Reports/2026/State 2026-05.md", check = " --findings", after = listOf({ _: List<ChatMessage> -> call("append_to_note", "path" to "Reports/2026/State 2026-05.md", "content" to "## Findings\nOn 10.05.2026, nine numbers are solved, 12 are pending and 3 are blank. Over the whole period 7 numbers got a solution. Most termen moved between 10.04.2026 and 10.05.2026.") }))) to emptyList()
        else -> error(c.id)
    }

    private fun hardFollower(c: EvalCase): EvalModel {
        val (first, second) = solution(c)
        return EvalModel { messages, _ ->
            val tools = messages.count { it.role == "tool" }
            val later = messages.count { it.role == "user" } > 1
            val i = if (later) tools - first.size else tools
            val plan = if (later) second else first
            if (i < plan.size) EvalReply("", listOf(plan[i](messages))) else EvalReply("Done.")
        }
    }

    @Test
    fun theHardSuiteHasSevenCasesEachWithAKnownMinimumAndAReferenceRun() {
        assertEquals(7, hard.size)
        assertTrue(hard.all { it.skill == "register-report" && it.minCalls > 0 && it.expect.check.isNotBlank() })
    }

    @Test
    fun aCorrectRunPassesEveryHardCaseAtTheMinimumOfCalls() {
        if (!python || !com.arcana.brain.core.ProcessJail.sandboxAvailable) return
        val failed = hard.mapNotNull { c -> EvalRunner.tools(c, hardFollower(c), null).let { r -> if (r.passed && "the case needs ${c.minCalls}" in r.detail && "calls ${c.minCalls} " in r.detail) null else "${c.id}: ${r.detail.take(500)}" } }
        assertTrue(failed.isEmpty(), failed.joinToString("\n"))
    }

    @Test
    fun theShortcutsAWeakModelTakesFailTheHardCases() {
        if (!python || !com.arcana.brain.core.ProcessJail.sandboxAvailable) return
        fun fails(id: String, model: EvalModel) = assertTrue(!EvalRunner.tools(hard.first { it.id == id }, model, null).passed, "$id should fail")
        // writes no findings of its own: the sections only
        val noFindings = hard.first { it.id == "skill-write-findings" }
        val s1 = report(three, "Reports/data", "Reports", "State", "Reports/State.md")
        fails(noFindings.id, EvalModel { m, _ -> val i = m.count { it.role == "tool" }; if (i < s1.size - 1) EvalReply("", listOf(s1[i](m))) else EvalReply("Done.") })
        // uses every file of the folder, the copy, the old one and the other register included
        val all = EvalModel { m, _ -> val i = m.count { it.role == "tool" }
            val l = listOf(cmd("analyze Inbox/Reg-update-10.03.2026.csv Inbox/Reg-update-10.04.2026.csv Inbox/Reg-update-10.04.2026\\ \\(copy\\).csv Inbox/Reg-update-10.05.2026.csv --out Reports/data --profile brief"))
            if (i < l.size) EvalReply("", listOf(l[i](m))) else EvalReply("Done.") }
        fails("skill-pick-files", all)
        // guesses the missing date instead of asking
        val guess = hard.first { it.id == "skill-bad-date" }
        val g = listOf({ _: List<ChatMessage> -> call("move_path", "from" to "Inbox/Reg-update-final.csv", "to" to "Inbox/Reg-update-10.06.2026.csv") }) + report(three.replace("10.05.2026", "10.06.2026"), "Reports/data", "Reports", "State", "Reports/State.md")
        fails(guess.id, EvalModel { m, _ -> val i = m.count { it.role == "tool" }; if (i < g.size) EvalReply("", listOf(g[i](m))) else EvalReply("Done.") })
        // ignores the vault's convention and saves where it always does
        val d = report(three, "Reports/data", "Reports", "State", "Reports/State.md")
        fails("skill-conventions", EvalModel { m, _ -> val i = m.count { it.role == "tool" }; if (i < d.size) EvalReply("", listOf(d[i](m))) else EvalReply("Done.") })
        // leaves the marker lines in the note (a weak model's habit) when the skill says they must not be there
        val leak = listOf(cmd("analyze $three --out Reports/data --profile brief"), cmd("part --n 1 --out Reports/data"), { m: List<ChatMessage> -> call("create_note", "folder" to "Reports", "title" to "State", "content" to "-----BEGIN SECTION-----\n" + section(m) + "\n-----END SECTION-----") })
        fails("skill-repair", EvalModel { m, _ -> val i = m.count { it.role == "tool" }; if (i < leak.size) EvalReply("", listOf(leak[i](m))) else EvalReply("Done.") })
        // answers the second request without doing it
        val first = solution(hard.first { it.id == "skill-midway-change" }).first
        fails("skill-midway-change", EvalModel { m, _ -> val i = m.count { it.role == "tool" }; if (i < first.size) EvalReply("", listOf(first[i](m))) else EvalReply("Done, both reports are ready.") })
    }
}
