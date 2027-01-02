package com.arcana.brain.core

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The Python scripts of the starter skills and the report kit, as the setup writes them into an empty vault. Offline; skipped where there is no `python3`. */
class ShippedScriptsTest {
    private val vault = Vault(Files.createTempDirectory("arcana-scripts").toRealPath())

    private fun python(vararg args: String): String {
        val log = Files.createTempFile("arcana-script", ".txt").toFile()
        val run = ProcessBuilder("python3", *args).redirectErrorStream(true).redirectOutput(log).apply {
            environment() += mapOf("ARCANA_VAULT" to "${vault.root}", "ARCANA_DATA" to "${vault.root.resolve("data")}", "PYTHONDONTWRITEBYTECODE" to "1")
        }.start()
        assertTrue(run.waitFor(60, TimeUnit.SECONDS), args.joinToString(" "))
        return log.readText().also { assertEquals(0, run.exitValue(), "${args.joinToString(" ")}\n$it") }
    }

    @Test
    fun theScriptsRunWhereTheSetupPutsThem() {
        if (runCatching { ProcessBuilder("python3", "--version").start().waitFor() }.getOrNull() != 0) return
        Bootstrap.create(vault, AppConfig(), setOf(Bootstrap.STARTER_SKILLS))
        val skills = vault.root.resolve(".arcana/skills")
        StarterSkills.all.forEach { s -> s.files.keys.filter { it.endsWith(".py") }.forEach { assertTrue("usage" in python("${skills.resolve(s.name).resolve(it)}", "--help"), "${s.name}/$it") } }

        val rpt = "${vault.root.resolve(".arcana/reference/report-kit/rpt.py")}"
        assertTrue("█" in python(rpt, "bars", "--data", "a=3,b=5"))
        val title = Regex("(?m)^TITLE=(.+)$").find(python(rpt, "new", "--folder", "Research/Dev/Reports", "--title", "Kotlin news"))!!.groupValues[1].trim()
        val note: Path = vault.root.resolve("Research/Dev/Reports/$title.md")
        Files.createDirectories(note.parent)
        Files.writeString(note, "---\ntype: report\nkind: digest\ndate: 2027-01-02\nstatus: done\nsummary: \"News.\"\n---\n\n# News\n")
        assertTrue("INDEX_OK=yes" in python(rpt, "index", "--folder", "Research/Dev/Reports"))
        assertTrue(title in Files.readString(vault.root.resolve("Research/Dev/Dev Reports Index.md")) && "Dev Reports Index" in Files.readString(note))
        // the harness skill finds the kit beside its own skills folder
        assertTrue("INDEX_OK=yes" in python("${skills.resolve("create-harness-findings-report/scripts/harness.py")}", "index"))
    }
}
