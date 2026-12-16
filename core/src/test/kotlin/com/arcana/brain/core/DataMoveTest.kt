package com.arcana.brain.core

import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The move of proposal 0022 ([DataMove]) on a vault of the older layout, in temporary folders only. */
class DataMoveTest {
    private class Fixture(val root: Path) {
        val vault: Path = root.resolve("vault")
        val config: Path = root.resolve("config")
        val data: Path = root.resolve("data")
        fun write(base: Path, path: String, text: String) { val f = base.resolve(path); Files.createDirectories(f.parent); Files.writeString(f, text) }
        fun read(base: Path, path: String): String = Files.readString(base.resolve(path))
        fun run(dryRun: Boolean = false) = DataMove.run(vault, dryRun, config, config, data, LocalDate.of(2026, 12, 16))
    }

    private fun fixture(): Fixture = Fixture(Files.createTempDirectory("arcana-move")).apply {
        // the data beside the settings
        write(config, "config.json", "{}")
        write(config, "chats/c1.json", "{\"id\":\"c1\"}")
        write(config, "usage.jsonl", "{\"n\":1}\n")
        // the vault's own Arcana files
        write(vault, ".arcana/evals/runs/2026-12-10-basic.json", "{\"suite\":\"basic\"}")
        write(vault, ".arcana/evals/regressions.json", "{\"cases\":[]}")
        write(vault, ".arcana/ARCANA.md", "---\ntype: memory\n---\n\n# Memory\n\n- I like short answers\n")
        write(vault, ".arcana/skills/harness/harness.skill.md", "Run python3 .arcana/skills/harness/scripts/h.py over .arcana/evals/runs\n")
        write(vault, ".arcana/skills/harness/scripts/h.py", "EVALS = '$vault/.arcana/evals'\n# lives in <vault>/.arcana/skills/harness/\n".replace("\$vault", vault.toString()))
        write(vault, ".arcana/reference/Arcana LLM Reference.md", "See .arcana/reference/report-kit/rpt.py\n")
        write(vault, ".arcana/reference/report-kit/rpt.py", "print('kit')\n")
        // the work in notes
        write(vault, ResearchBacklog.PATH, "# Research Backlog\n\n- [ ] compare engines (2026-11-25) ^q-2511-1000\n- [x] done one (2026-11-03) -> [[Report A]]\n")
        write(vault, "Tasks/Todos.md", "# Todos\n\n## Open\n\n- [ ] ship it (2026-12-01)\n")
        write(vault, "Tasks/todo Buy a domain.md", "---\ncreated: 2026-12-02T10:00\n---\n\ntodo: Buy a domain\n")
        write(vault, "Research/Dev/Reports/Engines.md", "---\ntype: report\nstatus: done\nbacklog: \"[[Research Backlog#^q-2511-1000]]\"\nbacklog_id: q-2511-1000\n---\n\n# Engines\n")
        write(vault, "Home.md", "See [[Research Backlog]] and [[Todos]].\n")
        write(vault, "Plain.md", "---\ncreated: 2026-12-02T10:00\n---\n\njust a thought, not a capture\n")
    }

    @Test
    fun thePlanMovesNothing() {
        val f = fixture()
        val report = f.run(dryRun = true)
        assertTrue(report.lines.any { "the eval store" in it } && report.lines.any { "chats" in it }, report.text)
        assertTrue(Files.exists(f.vault.resolve(".arcana/evals/runs/2026-12-10-basic.json")) && Files.exists(f.config.resolve("chats/c1.json")))
        assertFalse(Files.exists(f.data))
        assertTrue(Files.exists(f.vault.resolve(ResearchBacklog.PATH)))
    }

    @Test
    fun everythingMovesTheVaultKeepsOnlyNotesAndASecondRunHasNothingToDo() {
        val f = fixture()
        val report = f.run()
        assertEquals(emptyList(), report.problems, report.text)
        // data beside the settings → the data folder; the settings stay
        assertEquals("{\"id\":\"c1\"}", f.read(f.data, "chats/c1.json"))
        assertTrue(Files.exists(f.data.resolve("usage.jsonl")) && !Files.exists(f.config.resolve("chats")) && Files.exists(f.config.resolve("config.json")))
        // evals unchanged inside
        assertEquals("{\"suite\":\"basic\"}", f.read(f.data, "evals/runs/2026-12-10-basic.json"))
        assertTrue(Files.exists(f.data.resolve("evals/regressions.json")))
        // memory, skills, reference beside the settings, their paths rewritten
        assertTrue("I like short answers" in f.read(f.config, "ARCANA.md"))
        assertEquals("Run python3 ${f.config}/skills/harness/scripts/h.py over ${f.data}/evals/runs\n", f.read(f.config, "skills/harness/harness.skill.md"))
        assertEquals("EVALS = '${f.data}/evals'\n# lives in <vault>/.arcana/skills/harness/\n", f.read(f.config, "skills/harness/scripts/h.py"), "a placeholder for people stays as written")
        assertEquals("See ${f.config}/reference/report-kit/rpt.py\n", f.read(f.config, "reference/Arcana LLM Reference.md"))
        // the work: in the log, its notes in the trash, the report tagged by id
        val items = WorkStore(f.data.resolve("work")).items()
        assertEquals(setOf("compare engines", "done one", "ship it", "Buy a domain"), items.map { it.text }.toSet(), items.toString())
        assertEquals(WorkKind.Todo, items.single { it.text == "Buy a domain" }.kind)
        assertEquals("2026-12-02", items.single { it.text == "Buy a domain" }.date)
        assertEquals(WorkState.Answered, items.single { it.text == "compare engines" }.state(WorkCheck.doneNotes(Vault(f.vault))), "the report closed it by its id")
        val engines = f.read(f.vault, "Research/Dev/Reports/Engines.md")
        assertTrue("work_item: q-2511-1000" in engines && "backlog" !in engines, engines)
        for (gone in listOf(ResearchBacklog.PATH, "Tasks/Todos.md", "Tasks/todo Buy a domain.md")) assertFalse(Files.exists(f.vault.resolve(gone)), gone)
        assertTrue(Files.exists(f.vault.resolve(".trash/Research Backlog.md")) && Files.exists(f.vault.resolve(".trash/todo Buy a domain.md")))
        assertTrue(Files.exists(f.vault.resolve("Plain.md")), "a note that is not a capture stays")
        assertTrue(report.lines.any { "Home.md" in it }, "the notes that linked to the trashed ones are named: ${report.text}")
        // nothing of Arcana's left in the vault
        assertFalse(Files.exists(f.vault.resolve(".arcana")), report.text)
        val again = f.run()
        assertEquals(emptyList(), again.lines, again.text)
        assertEquals(items.size, WorkStore(f.data.resolve("work")).items().size)
    }

    @Test
    fun aFileThatDiffersAtTheTargetIsLeftAndAnInterruptedMoveContinues() {
        val f = fixture()
        // an interrupted earlier run: one file already copied, one with other content at the target
        f.write(f.data, "evals/runs/2026-12-10-basic.json", "{\"suite\":\"basic\"}")
        f.write(f.data, "chats/c1.json", "{\"id\":\"other\"}")
        val report = f.run()
        assertTrue(report.problems.any { "c1.json" in it }, report.text)
        assertEquals("{\"id\":\"c1\"}", f.read(f.config, "chats/c1.json"), "the source of a conflict stays")
        assertEquals("{\"id\":\"other\"}", f.read(f.data, "chats/c1.json"), "and the target is not overwritten")
        assertFalse(Files.exists(f.vault.resolve(".arcana/evals")), "the same file at the target counts as moved")
    }

    @Test
    fun theUsersOwnMemoryFileKeepsItsTextAndGetsTheVaultsAfterIt() {
        val f = fixture()
        f.write(f.config, "ARCANA.md", "# My memory\n\n- I write in Ukrainian\n")
        f.run()
        val memory = f.read(f.config, "ARCANA.md")
        assertTrue(memory.startsWith("# My memory") && "I like short answers" in memory, memory)
        assertFalse(Files.exists(f.vault.resolve(".arcana/ARCANA.md")))
    }

    @Test
    fun theVaultsTemplatesMoveToTheTemplatesFolderWithoutTheirParent() {
        val f = fixture()
        f.write(f.vault, "Prompts/Run Bench.md", "---\ntype: prompt\nnotes: [Research/Bench.md]\nup: \"[[Benchmark Prompts Index]]\"\n---\nRun {{model}}\n")
        f.write(f.vault, "Research/Benchmark Prompts Index.md", "- [[Run Bench]]\n")
        f.write(f.config, "templates/Mine.md", "---\ntype: prompt\n---\nMine\n")
        assertTrue(f.run(dryRun = true).lines.any { "the templates" in it })
        val report = f.run()
        assertEquals("---\ntype: prompt\nnotes: [Research/Bench.md]\n---\nRun {{model}}\n", f.read(f.config, "templates/Run Bench.md"), "moved, the vault-only up: dropped")
        assertEquals("---\ntype: prompt\n---\nMine\n", f.read(f.config, "templates/Mine.md"), "the user's own template is untouched")
        assertFalse(Files.exists(f.vault.resolve("Prompts")), "the empty Prompts folder is gone")
        assertTrue(report.lines.any { "Benchmark Prompts Index" in it }, report.text)
        assertEquals(listOf("Mine", "Run Bench"), PromptTemplates.list(f.config.resolve("templates")).map { it.name })
    }
}
