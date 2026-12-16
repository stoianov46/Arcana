package com.arcana.brain.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Prompt templates: `.md` files in Arcana's templates folder with `{{blanks}}`. */
class PromptTemplatesTest {
    /** A templates folder of its own (never the user's `~/.config/arcana/templates`). */
    private fun dir() = Files.createTempDirectory("templates").resolve("templates")

    @Test
    fun blanksAreFoundOnceInOrderAndFilledWhereGiven() {
        val body = "Research {{ topic }} for {{audience}}. Again {{topic}}. Code: {\"a\": 1}"
        assertEquals(listOf("topic", "audience"), PromptTemplates.placeholders(body))
        assertEquals("Research DeFi for me. Again DeFi. Code: {\"a\": 1}", PromptTemplates.fill(body, mapOf("topic" to "DeFi", "audience" to "me")))
        assertEquals("Hi {{x}}", PromptTemplates.fill("Hi {{x}}", emptyMap()), "a blank without a value stays")
        assertTrue(PromptTemplates.placeholders("no blanks {single} here").isEmpty())
    }

    @Test
    fun aTemplateIsAFileInTheTemplatesFolder() {
        val d = dir()
        val path = PromptTemplates.create(d, "Weekly review", "Summarise {{week}} in 5 bullets.", "A weekly summary")
        assertEquals(d.resolve("Weekly review.md").toString(), path)
        val second = PromptTemplates.create(d, "Weekly review", "Other")
        assertEquals(d.resolve("Weekly review 2.md").toString(), second, "a taken name gets a number")
        Files.writeString(d.parent.resolve("elsewhere.md"), "not a template")
        Files.createDirectories(d.resolve(".hidden")); Files.writeString(d.resolve(".hidden/x.md"), "hidden")
        val list = PromptTemplates.list(d)
        assertEquals(listOf("Weekly review", "Weekly review 2"), list.map { it.name })
        val first = list.first()
        assertEquals("A weekly summary", first.description)
        assertEquals("Summarise {{week}} in 5 bullets.", first.body)
        assertEquals(listOf("week"), first.placeholders)
        assertEquals("Other", list[1].description, "no description property: the first line of the prompt")
        assertTrue(PromptTemplates.read(path).startsWith("---\ntype: prompt\n"))
        assertFailsWith<IllegalArgumentException> { PromptTemplates.create(d, "  ") }
        assertTrue(PromptTemplates.list(d.resolveSibling("missing")).isEmpty(), "no folder yet: no templates")
    }

    @Test
    fun aTemplateCanNameASkillThatIsAttachedWhenItRuns() {
        val d = dir()
        val path = PromptTemplates.create(d, "Deep dive", "Research {{topic}}.", "A deep dive", skill = "/research")
        assertEquals("research", PromptTemplates.list(d).single().skill, "the leading slash is dropped")
        assertTrue("skill: research" in PromptTemplates.read(path))
        PromptTemplates.setSkill(path, "analyse")
        val changed = PromptTemplates.list(d).single()
        assertEquals("analyse", changed.skill)
        assertEquals("Research {{topic}}.", changed.body, "the prompt and the description stay")
        assertEquals("A deep dive", changed.description)
        PromptTemplates.setSkill(path, "")
        assertEquals("", PromptTemplates.list(d).single().skill, "a blank name removes the skill")
        assertEquals("", PromptTemplates.create(d, "Plain", "Hello").let { p -> PromptTemplates.parse(p, PromptTemplates.read(p)).skill })
    }

    @Test
    fun theEditorTextTakesASkillAndNotesWithoutLosingThePrompt() {
        val start = PromptTemplates.noteText("")
        var text = PromptTemplates.withSkill(start, "/research")
        text = PromptTemplates.withNote(text, "Notes/A.md")
        text = PromptTemplates.withNote(text, "Notes/B.md")
        text = PromptTemplates.withNote(text, "Notes/A.md")
        val t = PromptTemplates.parse("Prompts/x.md", text + "Do {{it}}.")
        assertEquals("research", t.skill)
        assertEquals(listOf("Notes/A.md", "Notes/B.md"), t.notes, "each note once, in order")
        assertEquals("prompt", Skills.frontmatter(text)["type"], "the other properties stay")
        assertEquals(listOf("Notes/A.md", "Notes/B.md"), PromptTemplates.parseNotes("[[[Notes/A]].md, \"Notes/B.md\"]".replace("[[[Notes/A]].md", "Notes/A.md")))
        val cleared = PromptTemplates.parse("Prompts/x.md", PromptTemplates.withoutAttachments(text) + "Do it.")
        assertEquals("", cleared.skill); assertTrue(cleared.notes.isEmpty())
        assertEquals("Do it.", cleared.body)
        val d = dir()
        val path = PromptTemplates.create(d, "Mix", "Body")
        PromptTemplates.addNote(path, "Notes/A.md"); PromptTemplates.setSkill(path, "research")
        val saved = PromptTemplates.list(d).single()
        assertEquals(listOf("Notes/A.md"), saved.notes); assertEquals("research", saved.skill); assertEquals("Body", saved.body)
        PromptTemplates.clearAttachments(path)
        assertTrue(PromptTemplates.list(d).single().let { it.notes.isEmpty() && it.skill.isEmpty() && it.body == "Body" })
    }

    @Test
    fun aVaultThatIsNotTheUsersKeepsItsOwnPromptsFolderAndATrashedTemplateGoesBesideIt() {
        val root = Files.createTempDirectory("vault")
        // not the vault named in the user's settings: its own Prompts folder, never ~/.config/arcana/templates
        assertEquals(root.resolve(PromptTemplates.FOLDER), PromptTemplates.dir(root))
        val d = PromptTemplates.dir(root)
        val path = PromptTemplates.create(d, "Old", "Body")
        val to = PromptTemplates.trash(d, path)
        assertEquals(root.resolve(".trash/Old.md"), to)
        assertTrue(PromptTemplates.list(d).isEmpty())
        val again = PromptTemplates.trash(d, PromptTemplates.create(d, "Old", "Body 2"))
        assertEquals(root.resolve(".trash/Old 2.md"), again, "a name taken in the trash gets a number")
        assertEquals(ArcanaPaths.trash().resolve("templates"), PromptTemplates.trashDir(Files.createTempDirectory("cfg").resolve("templates")), "the config folder's templates go to Arcana's trash")
    }

    @Test
    fun modelAndEffortBlanksGiveTheRunFolderName() {
        val t = PromptTemplates.parse("Prompts/R.md", "Work in `Arcana Workdir/{{run}}/Octopus` with {{model}} at {{effort}} about {{topic}}")
        assertEquals(listOf("model", "effort", "topic"), t.asked.filter { it != "run" }.let { listOf("model", "effort", "topic").filter { n -> n in it } })
        assertTrue("run" in t.placeholders && "run" !in t.asked)
        assertEquals("inkling-2-mini_26b_off", PromptTemplates.runName("inkling-2-mini:26b", "off"))
        assertEquals("qwen4_35b-a3b-iq2_xs_high", PromptTemplates.runName("qwen4:35b-a3b-iq2_xs", "high"))
        assertEquals("Work in `Arcana Workdir/m_x_high/Octopus` with m:x at high about {{topic}}", PromptTemplates.fillRun(t.body, mapOf("model" to "m:x", "effort" to "high")))
        assertEquals("{{run}}", PromptTemplates.fillRun("{{run}}", mapOf("topic" to "x")))
    }

    @Test
    fun aBlankWithChoicesIsPickedFromAList() {
        val b = "level: easy | hard"
        assertEquals(listOf("easy", "hard"), PromptTemplates.options(b)); assertEquals("level", PromptTemplates.label(b))
        assertTrue(PromptTemplates.isPicked(b) && PromptTemplates.isPicked("model") && !PromptTemplates.isPicked("topic"))
        assertEquals("Do hard", PromptTemplates.fill("Do {{level: easy | hard}}", mapOf(b to "hard")))
    }

    @Test
    fun aTemplateFolderIsReadAndItsBlanksAreAsked() {
        val t = PromptTemplates.parse("Prompts/R.md", "---\ntype: prompt\nfolder: Arcana Workdir/{{run}}/Octopus/{{part}}\n---\nDo {{model}} {{effort}}")
        assertEquals("Arcana Workdir/{{run}}/Octopus/{{part}}", t.folder)
        assertEquals(listOf("model", "effort", "part"), t.asked)
        assertEquals("Arcana Workdir/m_high/Octopus/x", PromptTemplates.fillRun(t.folder, mapOf("model" to "m", "effort" to "high", "part" to "x")))
        assertEquals("", PromptTemplates.parse("Prompts/Q.md", "Body").folder)
    }
}

class TemplateSamplingTest {
    private fun note(props: String) = "---\ntype: prompt\n$props\n---\nWrite {{topic}}.\n"

    @kotlin.test.Test
    fun aTemplateDeclaresItsSamplingAndOnlyWhatItNames() {
        val t = PromptTemplates.parse("Prompts/Bench.md", note("temperature: 0.7\ntop_k: 20\nmin_p: 0.05"))
        kotlin.test.assertEquals(mapOf("temperature" to 0.7, "top_k" to 20.0, "min_p" to 0.05), t.sampling)
        kotlin.test.assertTrue(t.samplingProblems.isEmpty())
        kotlin.test.assertTrue(PromptTemplates.parse("Prompts/Plain.md", note("description: x")).sampling.isEmpty())
    }

    @kotlin.test.Test
    fun aBadValueIsLeftOutAndSaid() {
        val t = PromptTemplates.parse("Prompts/Bad.md", note("temperature: hot\ntop_p: 3\ntop_k: 20.5\nrepeat_penalty: 1.1"))
        kotlin.test.assertEquals(mapOf("repeat_penalty" to 1.1), t.sampling)
        kotlin.test.assertEquals(3, t.samplingProblems.size, t.samplingProblems.toString())
    }

    @kotlin.test.Test
    fun theChatGetsExactlyTheTemplatesOptionsAndTheModelsOwnTemperatureOtherwise() {
        val base = AppConfig(temperature = 0.2, topP = 0.5, repeatPenalty = 1.3)
        val own = mapOf("temperature" to "1", "top_k" to "20")
        val c = Sampling.forTemplate(base, own, mapOf("top_p" to 0.9))
        kotlin.test.assertEquals(Sampling.CUSTOM, c.samplingMode)
        kotlin.test.assertEquals(1.0, c.temperature, "the model's own temperature, not the stored 0.2")
        kotlin.test.assertEquals(0.9, c.topP); kotlin.test.assertNull(c.repeatPenalty, "an option the template does not name is the model's own again")
        kotlin.test.assertEquals(base, Sampling.forTemplate(base, own, emptyMap()), "no sampling in the template, nothing changes")
        kotlin.test.assertEquals(0.7, Sampling.forTemplate(base, own, mapOf("temperature" to 0.7)).temperature)
    }

    @kotlin.test.Test
    fun theRunNameCarriesTheTemperatureAfterTheEffort() {
        kotlin.test.assertEquals("qwen4_xhigh_T0.7", PromptTemplates.runName("qwen4", "xhigh", 0.7))
        kotlin.test.assertEquals("inkling-2-mini_26b_off_T1", PromptTemplates.runName("inkling-2-mini:26b", "off", 1.0))
        kotlin.test.assertEquals("inkling-2-mini_26b_off", PromptTemplates.runName("inkling-2-mini:26b", "off"), "no temperature set, the name is as before")
        kotlin.test.assertEquals("Run qwen4_xhigh_T0.7", PromptTemplates.fillRun("Run {{run}}", mapOf("model" to "qwen4", "effort" to "xhigh"), temperature = 0.7))
    }
}
