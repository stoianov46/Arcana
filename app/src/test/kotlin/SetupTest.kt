package com.arcana.brain.app

import com.arcana.brain.core.ConfigStore
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** `arcana --init`: sets a vault up without a screen, and remembers it. */
class SetupTest {
    private fun run(vararg args: String, store: ConfigStore): Pair<Int?, String> {
        val out = StringBuilder()
        return Cli.run(arrayOf(*args), store) { out.appendLine(it) } to out.toString()
    }

    @Test
    fun noArgumentsStartTheAppAndHelpIsPrinted() {
        val store = ConfigStore(Files.createTempDirectory("arcana-cli").resolve("config.json"))
        assertNull(Cli.run(emptyArray(), store))
        val (code, text) = run("--help", store = store)
        assertEquals(0, code); assertTrue("arcana --init <vault>" in text)
        assertEquals(2, run("--nope", store = store).first)
    }

    @Test
    fun initCreatesWhatIsMissingRemembersTheVaultAndNeverOverwrites() {
        val root = Files.createTempDirectory("arcana-cli")
        val vault = Files.createDirectories(root.resolve("vault"))
        Files.writeString(vault.resolve("ARCANA.md"), "mine")
        val store = ConfigStore(root.resolve("config.json"))
        val (code, text) = run("--init", vault.toString(), store = store)
        assertEquals(0, code, text)
        assertEquals("mine", Files.readString(vault.resolve("ARCANA.md")))
        assertTrue(Files.exists(vault.resolve(".arcana/skills/decompose/decompose.skill.md")) && Files.exists(vault.resolve(".arcana/skills/Skills Guide.md")), text)
        assertEquals(vault.toRealPath().toString(), java.nio.file.Path.of(store.load().vaultPath).toRealPath().toString())
        assertTrue(store.load().setupDone)
        assertTrue("Nothing to create" in run("--init", vault.toString(), store = store).second)
    }

    @Test
    fun migrateMovesTheOldLayoutIntoTheHiddenFolder() {
        val root = Files.createTempDirectory("arcana-cli")
        val vault = Files.createDirectories(root.resolve("vault"))
        Files.createDirectories(vault.resolve("Skills/x")); Files.writeString(vault.resolve("Skills/x/x.skill.md"), "---\ndescription: d\n---\n")
        Files.writeString(vault.resolve("ARCANA.md"), "mine")
        val store = ConfigStore(root.resolve("config.json"))
        assertEquals(1, run("--migrate", store = store).first, "no vault chosen yet")
        store.save(store.load().copy(vaultPath = vault.toString(), skillsFolder = "Skills"))
        val (code, text) = run("--migrate", store = store)
        assertEquals(0, code, text)
        // the old layout first goes into .arcana, then out of the vault beside the settings (proposal 0022): the vault keeps only notes
        assertTrue(Files.exists(root.resolve("skills/x/x.skill.md")) && Files.readString(root.resolve("ARCANA.md")) == "mine", text)
        assertTrue(!Files.exists(vault.resolve("Skills")) && !Files.exists(vault.resolve(".arcana")), text)
        assertEquals("", store.load().skillsFolder)
        run("--migrate", store = store).second.let { assertTrue("Nothing to move" in it, it) }
    }

    @Test
    fun skipLeavesPartsOutAndBadInputIsRefused() {
        val root = Files.createTempDirectory("arcana-cli")
        val vault = Files.createDirectories(root.resolve("vault"))
        val store = ConfigStore(root.resolve("config.json"))
        assertEquals(0, run("--init", vault.toString(), "--skip", "skills", store = store).first)
        assertTrue(Files.exists(vault.resolve(".arcana/ARCANA.md")) && !Files.exists(vault.resolve(".arcana/skills")) && !Files.exists(vault.resolve("Skills")))
        assertEquals(2, run("--init", store = store).first, "no vault given")
        assertEquals(2, run("--init", vault.toString(), "--skip", "nonsense", store = store).first)
        assertEquals(1, run("--init", root.resolve("missing").toString(), store = store).first)
    }
}

/** `arcana --eval`: a retrieval suite runs without a model, is kept in the vault, and the next run can be compared with it. */
class EvalCliTest {
    private fun run(vararg args: String, store: ConfigStore): Pair<Int?, String> {
        val out = StringBuilder()
        return Cli.run(arrayOf(*args), store) { out.appendLine(it) } to out.toString()
    }

    @Test
    fun aRetrievalSuiteRunsIsSavedAndCompared() {
        val dir = Files.createTempDirectory("arcana-eval-cli")
        val vault = Files.createDirectories(dir.resolve("vault"))
        val store = ConfigStore(dir.resolve("config.json"))
        store.save(store.load().copy(vaultPath = vault.toString()))
        val suite = dir.resolve("s.json")
        Files.writeString(suite, """{"name":"s","cases":[{"id":"rice","prompt":"arborio rice","fixture":{"R.md":"# Risotto\n\nToast the arborio rice.\n","K.md":"# Kotlin\n\nCoroutines.\n"},"expect":{"notes":["R.md"]}}]}""")
        val (code, text) = run("--eval", suite.toString(), "--level", "retrieval", store = store)
        assertEquals(0, code); assertTrue("pass" in text && "pass@1 1.00 (1 of 1 cases passed every attempt)" in text && "Saved:" in text, text)
        val (_, again) = run("--eval", suite.toString(), "--level", "retrieval", "--compare", store = store)
        assertTrue("Compared with" in again && "passed 1/1 → 1/1" in again, again)
        assertEquals(2, run("--eval", "--level", "nope", store = store).first)
    }
}

/** `arcana --mcp`: says what to do with no servers, and reports a server that cannot start. */
class McpCliTest {
    private fun run(store: ConfigStore): Pair<Int?, String> {
        val out = StringBuilder()
        return Cli.run(arrayOf("--mcp"), store) { out.appendLine(it) } to out.toString()
    }

    @Test
    fun noServersAndABrokenServer() {
        val store = ConfigStore(Files.createTempDirectory("arcana-mcp-cli").resolve("config.json"))
        val (none, text) = run(store)
        assertEquals(1, none); assertTrue("mcpServers" in text, text)
        store.save(store.load().copy(mcpServers = listOf(com.arcana.brain.core.mcp.McpServerConfig("ghost", "/no/such/program"))))
        val (code, broken) = run(store)
        assertEquals(1, code); assertTrue("ghost: FAILED: cannot start" in broken, broken)
    }
}
