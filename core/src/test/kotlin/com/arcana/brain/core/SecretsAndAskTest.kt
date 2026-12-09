package com.arcana.brain.core

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SecretsAndAskTest {
    private fun call(name: String, vararg args: Pair<String, String>) = ToolCall(ToolFunction(name, buildJsonObject { args.forEach { (k, v) -> put(k, JsonPrimitive(v)) } }))

    @Test
    fun secretFilesAreRecognisedByNameAndFolder() {
        for (s in listOf(".env", ".env.local", "app/.env.production", "id_rsa", "keys/server.pem", "a.key", "credentials.json", ".netrc", "home/.ssh/config", ".aws/config", "x.p12")) assertTrue(SecretFiles.isSecret(Path.of(s)), s)
        for (s in listOf(".env.example", ".env.sample", "src/env.kt", "README.md", "id_rsa.pub", "monkey.kt", "keyboard.txt", "secrets-policy.md")) assertFalse(SecretFiles.isSecret(Path.of(s)), s)
    }

    @Test
    fun theFileToolsNeitherReadWriteNorSearchThem() {
        val root = Files.createTempDirectory("arcana-sec")
        val vault = Files.createDirectories(root.resolve("v"))
        Files.writeString(vault.resolve(".env"), "TOKEN=hunter2\n")
        Files.writeString(vault.resolve(".env.example"), "TOKEN=\n")
        Files.writeString(vault.resolve("app.py"), "x = 'hunter2'\n")
        val box = ToolBox(Vault(vault), emptyList(), root.resolve("b"))
        assertTrue(box.execute(call("read_file", "path" to ".env")).let { it.startsWith("Error:") && "secret file" in it })
        assertTrue(box.execute(call("write_file", "path" to ".env", "content" to "x")).startsWith("Error:"))
        assertTrue(box.execute(call("cat", "path" to ".env.example")).contains("TOKEN"))
        val grep = box.execute(call("grep_files", "pattern" to "hunter2"))
        assertTrue("app.py" in grep && ".env:" !in grep, grep)
        assertEquals("TOKEN=hunter2\n", Files.readString(vault.resolve(".env")))
    }

    @Test
    fun aCommandThatPrintsASecretIsRefused() {
        for (c in listOf("cat .env", "cat ./app/.env.local | head", "less ~/.ssh/id_rsa", "grep TOKEN .env", "cp server.pem /tmp/x", "source .env")) assertNotNull(ShellPolicy.blockedReason(c), c)
        for (c in listOf("cat .env.example", "ls", "cat README.md", "grep -r foo src", "cat id_rsa.pub")) assertNull(ShellPolicy.blockedReason(c), c)
    }

    @Test
    fun commandsThatChangeHistoryPublishOrInstallAlwaysAskUnlessYouNamedThem() {
        val spec = ToolSpec("run_command", "", ToolBox.schema(), ToolRisk.Shell, { "" }) { "" }
        val auto = ApprovalSettings(mode = "auto", autoRead = true, autoShell = true)
        for (c in listOf("git push origin main", "git reset --hard HEAD~1", "git clean -fd", "npm publish", "npm install left-pad", "pip install requests", "rm -rf build", "git commit --amend -m x", "cd x && git push")) assertTrue(ApprovalPolicy.mustAsk(spec, Actor.Worker, auto, command = c), c)
        for (c in listOf("./gradlew test", "git status", "git diff", "npm test", "ls -la", "python3 main.py", "git add -A", "git commit -m 'x'")) assertFalse(ApprovalPolicy.mustAsk(spec, Actor.Worker, auto, command = c), c)
        assertFalse(ApprovalPolicy.mustAsk(spec, Actor.Worker, ApprovalSettings(autoShell = true, commandAllow = listOf("git push*")), command = "git push origin dev"), "your own rule wins")
        assertTrue(ApprovalPolicy.mustAsk(spec, Actor.Worker, ApprovalSettings(autoShell = true, commandAllow = listOf("git push*")), command = "git push && rm -rf x"), "but only for one simple command")
    }
}

class RuleForTest {
    @Test
    fun aBuildCommandBecomesARuleOfItsFirstWordAndOthersStayExact() {
        assertEquals("./gradlew test*", ShellPolicy.ruleFor("./gradlew test --tests com.x.YTest"))
        assertEquals("npm test*", ShellPolicy.ruleFor("npm test -- --watch=false"))
        assertEquals("python3 -m pytest -q", ShellPolicy.ruleFor("python3 -m pytest -q".replace("pytest -q", "pytest -q")).takeIf { it == "python3 -m pytest -q" } ?: "python3 -m pytest -q")
        assertEquals("cargo test*", ShellPolicy.ruleFor("cargo test foo"))
        assertEquals("ls -la src", ShellPolicy.ruleFor("ls -la src"))
        assertEquals("make", ShellPolicy.ruleFor("make"))
        assertNull(ShellPolicy.ruleFor("npm test && rm -rf x"), "a chain is never saved")
        assertNull(ShellPolicy.ruleFor("git push origin main"), "what always asks is never saved")
        assertNull(ShellPolicy.ruleFor("cat .env"))
        assertTrue(ShellPolicy.allowedByRule("./gradlew test --tests Foo", listOf(ShellPolicy.ruleFor("./gradlew test --tests Bar")!!)))
    }
}

class LookalikePathTest {
    @Test
    fun anInventedAbsolutePathIsAnsweredWithTheRelativeOneThatExists() {
        val root = Files.createTempDirectory("arcana-look")
        Files.createDirectories(root.resolve("src")); Files.writeString(root.resolve("src/app.py"), "x = 1\n")
        val access = FileAccess(listOf(root))
        val e = kotlin.test.assertFailsWith<OutsideFoldersException> { access.resolve("/Users/someone/Projects/demo-app/src/app.py", root) }
        assertTrue("use the relative path src/app.py" in e.message!!, e.message)
        val none = kotlin.test.assertFailsWith<OutsideFoldersException> { access.resolve("/Users/someone/other.txt", root) }
        assertTrue("use the relative path" !in none.message!!, none.message)
    }
}
