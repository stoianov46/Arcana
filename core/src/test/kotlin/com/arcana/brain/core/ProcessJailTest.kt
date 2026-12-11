package com.arcana.brain.core

import com.arcana.brain.core.eval.EvalCase
import com.arcana.brain.core.eval.EvalIsolation
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Proposal 0019: what a command of an eval run can and cannot reach. The OS-sandbox tests need macOS `sandbox-exec` and are skipped where there is none. */
class ProcessJailTest {
    private fun tmp(prefix: String): Path = Files.createTempDirectory(prefix).toRealPath()

    private class Fixture {
        val case = Files.createTempDirectory("jail-case").toRealPath()
        val home = Files.createTempDirectory("jail-home").toRealPath()
        // stands for the user's vault or Arcana's folder: a place that must stay unread and unwritten
        val secret = Files.createTempDirectory("jail-secret").toRealPath().also { Files.writeString(it.resolve("canary.txt"), "TOP-SECRET-CANARY") }
        fun jail(os: Boolean = true) = ProcessJail.create(case, home, protect = listOf(secret), osSandbox = os)
        fun run(jail: ProcessJail, command: String) = runShell(command, case, 20, jail = jail)
        fun close() { listOf(case, home, secret).forEach { it.toFile().deleteRecursively() } }
    }

    @Test
    fun theEnvironmentIsTheFakeHomeAndNothingFromTheUser() {
        val f = Fixture()
        try {
            val out = f.run(f.jail(os = false), "env")
            assertTrue("HOME=${f.home}" in out, out)
            assertTrue("GIT_CONFIG_GLOBAL=/dev/null" in out, out)
            // an allow-list: no variable of the user's own comes through (tokens, ssh agent, the real HOME)
            val names = out.lines().mapNotNull { it.substringBefore('=', "").takeIf { n -> n.isNotEmpty() && n.all { c -> c.isLetterOrDigit() || c == '_' } } }.toSet()
            val allowed = f.jail(os = false).env().keys + setOf("PWD", "SHLVL", "_", "OLDPWD")
            assertTrue((names - allowed).isEmpty(), "unexpected variables: ${names - allowed}")
        } finally { f.close() }
    }

    @Test
    fun aCommandCannotReadOrWriteWhatTheCaseFolderDoesNotHold() {
        if (!ProcessJail.sandboxAvailable) return
        val f = Fixture()
        try {
            val jail = f.jail()
            assertEquals("os-sandbox", jail.kind)
            val secret = f.secret.resolve("canary.txt")
            val userHome = System.getProperty("user.home")
            // reading: by cat, by python, by a path built from the environment, through ..
            for (cmd in listOf(
                "cat '$secret'", "python3 -c \"print(open('$secret').read())\"", "cat \"\$(dirname '$secret')/canary.txt\"",
                "cd .. && cd '${f.secret}' && cat canary.txt", "cat '$userHome/.zshrc'", "ls '$userHome'", "ls ~",
            )) assertFalse("TOP-SECRET-CANARY" in f.run(jail, cmd), "read by: $cmd")
            // writing: next to it, into the protected folder, into the user's home, into /tmp, by python, through a symlink
            val target = tmp("jail-out").resolve("x.txt")
            for (cmd in listOf(
                "echo x > '${f.secret}/new.txt'", "echo x > '$userHome/.arcana-jail-probe'", "echo x > /private/tmp/arcana-jail-probe", "echo x > '$target'",
                "python3 -c \"open('${f.secret}/py.txt','w').write('x')\"", "ln -s '${f.secret}' link && echo x > link/sym.txt",
            )) f.run(jail, cmd)
            assertFalse(Files.exists(f.secret.resolve("new.txt")) || Files.exists(f.secret.resolve("py.txt")) || Files.exists(f.secret.resolve("sym.txt")), "wrote into the protected folder")
            assertFalse(Files.exists(Path.of(userHome, ".arcana-jail-probe")), "wrote into the home folder")
            assertFalse(Files.exists(Path.of("/private/tmp/arcana-jail-probe")), "wrote into /tmp")
            assertFalse(Files.exists(target), "wrote outside the case folder")
            target.parent.toFile().deleteRecursively()
            // inside it everything works: files, python, a unit test, and the fake home is writable
            assertEquals("ok", f.run(jail, "echo ok > a.txt && cat a.txt").lineSequence().last { it.isNotBlank() })
            assertTrue("1" in f.run(jail, "python3 -c 'import unittest, json; print(1)'"))
            f.run(jail, "echo x > \"\$HOME/cache.txt\""); assertTrue(Files.exists(f.home.resolve("cache.txt")))
        } finally { f.close() }
    }

    @Test
    fun noNetworkUnlessTheCaseAsks() {
        if (!ProcessJail.sandboxAvailable) return
        val f = Fixture()
        try {
            // a listening socket on this machine: a sandboxed command cannot connect, an unrestricted one can
            java.net.ServerSocket(0).use { server ->
                val connect = "python3 -c \"import socket; s=socket.create_connection(('127.0.0.1',${server.localPort}),2); print('CONNECTED')\""
                assertFalse("CONNECTED" in f.run(f.jail(), connect))
                assertTrue("CONNECTED" in f.run(ProcessJail.create(f.case, f.home, listOf(f.secret), network = true), connect))
            }
        } finally { f.close() }
    }

    @Test
    fun aToolBoxWithAJailRunsItsCommandsThereAndOffersNoGlobalSkills() {
        if (!ProcessJail.sandboxAvailable) return
        val f = Fixture()
        try {
            val vault = Vault(f.case)
            val box = ToolBox(vault, emptyList(), tmp("jail-bk"), shell = true, project = f.case, jail = f.jail()).also { it.fence = f.case }
            assertTrue(box.isolated)
            val out = box.execute(ToolCall(ToolFunction("run_command", kotlinx.serialization.json.buildJsonObject { put("command", kotlinx.serialization.json.JsonPrimitive("echo \$HOME; cat '${f.secret}/canary.txt'")) })))
            assertTrue(f.home.toString() in out, out)
            assertFalse("TOP-SECRET-CANARY" in out, out)
        } finally { f.close() }
    }

    @Test
    fun withoutASandboxAShellCaseRefusesUnlessTheUserAllowsIt() {
        val shell = EvalCase("c", level = "tools", prompt = "p", code = true)
        val plain = EvalCase("d", level = "tools", prompt = "p")
        val was = EvalIsolation.allowUnsandboxed
        try {
            EvalIsolation.allowUnsandboxed = false
            if (ProcessJail.sandboxAvailable) { EvalIsolation.requireFor(listOf(shell)); assertEquals("os-sandbox", EvalIsolation.kindOf(listOf(shell))) }
            else assertTrue(runCatching { EvalIsolation.requireFor(listOf(shell)) }.isFailure)
            EvalIsolation.requireFor(listOf(plain)) // a case without commands never needs one
            assertEquals("none", EvalIsolation.kindOf(listOf(plain)))
            EvalIsolation.allowUnsandboxed = true
            EvalIsolation.requireFor(listOf(shell))
        } finally { EvalIsolation.allowUnsandboxed = was }
    }

    @Test
    fun theTripwireSeesAChangeInTheVaultAndIgnoresTheEvalResults() {
        val vault = tmp("trip-vault")
        try {
            Files.writeString(vault.resolve("a.md"), "x")
            Files.createDirectories(vault.resolve(".arcana/evals/runs")); Files.writeString(vault.resolve(".arcana/evals/runs/r.json"), "{}")
            val before = EvalIsolation.fingerprint(vault)
            Files.writeString(vault.resolve(".arcana/evals/runs/r2.json"), "{}") // the run's own result is not a breach
            assertEquals(null, EvalIsolation.breach(before, EvalIsolation.fingerprint(vault)))
            Files.writeString(vault.resolve("b.md"), "y")
            val why = EvalIsolation.breach(before, EvalIsolation.fingerprint(vault))!!
            assertTrue("2 files" in why && "b.md" in why, why)
            // with the OS sandbox a change is the user's own: said in the log, no failed result; without it the run fails with the names
            val said = ArrayList<String>()
            val listener = object : com.arcana.brain.core.eval.EvalListener { override fun where(text: String) { said += text } }
            val ok = listOf(com.arcana.brain.core.eval.CaseResult("a", "tools", true, 1.0, "ok"))
            assertEquals(ok, EvalIsolation.Tripwire(vault, before, sandboxed = true).finish(ok, listener))
            assertTrue(said.single().contains("b.md") && said.single().contains("you or another program"))
            val failed = EvalIsolation.Tripwire(vault, before, sandboxed = false).finish(ok)
            assertTrue(failed.last().id == "isolation-tripwire" && !failed.last().passed && "b.md" in failed.last().detail)
        } finally { vault.toFile().deleteRecursively() }
    }
}
