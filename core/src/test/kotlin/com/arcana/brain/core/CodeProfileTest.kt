package com.arcana.brain.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The Code profile (proposal 0016): project commands found in the files, command allow rules, the coding note and the tool set. */
class CodeProfileTest {
    @Test
    fun commandsAreFoundFromTheProjectsOwnFiles() {
        val npm = Files.createTempDirectory("arcana-proj-npm")
        Files.writeString(npm.resolve("package.json"), """{"scripts": {"test": "vitest run", "build": "tsc -p .", "lint": "eslint ."}}""")
        assertEquals(mapOf("test" to "npm test", "build" to "npm run build", "lint" to "npm run lint"), ProjectCommands.detect(npm))
        Files.writeString(npm.resolve("pnpm-lock.yaml"), "")
        assertEquals("pnpm run build", ProjectCommands.detect(npm)["build"])
        val gradle = Files.createTempDirectory("arcana-proj-gradle")
        Files.writeString(gradle.resolve("gradlew"), "")
        assertEquals("./gradlew test", ProjectCommands.detect(gradle)["test"])
        val make = Files.createTempDirectory("arcana-proj-make")
        Files.writeString(make.resolve("Makefile"), "build:\n\tcc x.c\n\ntest: build\n\t./a.out\n")
        assertEquals("test: `make test`; build: `make build`", ProjectCommands.describe(ProjectCommands.detect(make)).let { it.split("; ").sortedBy { s -> if (s.startsWith("test")) 0 else 1 }.joinToString("; ") })
        assertTrue(ProjectCommands.detect(Files.createTempDirectory("arcana-proj-none")).isEmpty())
    }

    @Test
    fun anAllowRuleLetsOneSimpleCommandRunWithoutAsking() {
        val rules = listOf("./gradlew test*", "npm test", "git status*")
        assertTrue(ShellPolicy.allowedByRule("./gradlew test", rules))
        assertTrue(ShellPolicy.allowedByRule("./gradlew test --tests '*Edit*'", rules))
        assertTrue(ShellPolicy.allowedByRule("  npm   test ", rules))
        assertFalse(ShellPolicy.allowedByRule("npm test -- --watch", rules), "an exact rule matches only itself")
        assertFalse(ShellPolicy.allowedByRule("./gradlew testClasses && rm -rf build", rules), "a chain never matches")
        assertFalse(ShellPolicy.allowedByRule("npm test > /etc/x", rules))
        assertFalse(ShellPolicy.allowedByRule("git status \$(rm x)", rules))
        assertFalse(ShellPolicy.allowedByRule("./gradlew build", rules))
        assertFalse(ShellPolicy.allowedByRule("sudo ls", listOf("sudo*")), "what Arcana never runs stays blocked")
        assertFalse(ShellPolicy.allowedByRule("ls", listOf("*")), "a bare * matches nothing")
        val spec = ToolSpec("run_command", "", ToolBox.schema(), ToolRisk.Shell, { "" })  { "" }
        assertFalse(ApprovalPolicy.mustAsk(spec, Actor.Worker, ApprovalSettings(commandAllow = rules), command = "npm test"))
        assertTrue(ApprovalPolicy.mustAsk(spec, Actor.Worker, ApprovalSettings(commandAllow = rules), command = "npm install"))
        assertTrue(ApprovalPolicy.mustAsk(spec, Actor.Worker, ApprovalSettings(commandAllow = rules), tainted = true, command = "npm test"), "after a web page everything asks")
    }

    @Test
    fun aWorkingFolderGetsTheCodingNoteAndTheCommands_andNoToolIsHidden() {
        val root = Files.createTempDirectory("arcana-code")
        val vault = Files.createDirectories(root.resolve("vault"))
        val project = Files.createDirectories(root.resolve("proj"))
        Files.writeString(project.resolve("package.json"), """{"scripts": {"test": "jest"}}""")
        val plain = ToolBox(Vault(vault), emptyList(), root.resolve("b"), shell = true)
        val code = ToolBox(Vault(vault), emptyList(), root.resolve("b"), shell = true, project = project)
        assertTrue(plain.find("create_note") != null && code.find("create_note") != null && code.find("search_vault") != null, "no tool is hidden")
        assertTrue("CODING:" !in plain.describe(), "no Working folder: the prompt is as before")
        val note = code.describe()
        assertTrue("CODING:" in note && "Commands for this project: test: `npm test`" in note, note)
        PromptCatalog.overrides = mapOf("tools-code" to " CODE RULES.")
        try { assertTrue(" CODE RULES." in code.describe() && "CODING:" !in code.describe()) } finally { PromptCatalog.overrides = emptyMap() }
    }

    @Test
    fun theStepLimitIs40ForAWorkingFolderUntilYouChangeIt() {
        assertEquals(8, AppConfig().toolStepsEffective)
        assertEquals(40, AppConfig(projectFolder = "/x").toolStepLimit)
        assertEquals(15, AppConfig(projectFolder = "/x", toolSteps = 15).toolStepLimit)
        assertEquals(Int.MAX_VALUE, AppConfig(projectFolder = "/x", toolSteps = 0).toolStepLimit)
    }
}

class CodeCompactionTest {
    @kotlin.test.Test
    fun aCodingSessionIsSummarisedForAHandover() {
        val plain = Compaction.pieceRequest("PART", "").first().content
        val code = Compaction.pieceRequest("PART", "", coding = true).first().content
        kotlin.test.assertTrue(code.startsWith(plain) && "FILES CHANGED" in code && "COMMANDS AND RESULTS" in code && "OPEN FAILURES" in code)
        kotlin.test.assertTrue("FILES CHANGED" !in plain)
        kotlin.test.assertEquals("compaction-code", PromptCatalog.entry("compaction-code").id)
    }
}
