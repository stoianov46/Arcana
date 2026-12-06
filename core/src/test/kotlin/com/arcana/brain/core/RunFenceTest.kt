package com.arcana.brain.core

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The fence round a run folder (proposal 0014, phase 5): what the real run did, and what a run needs, against [RunFence] and a fenced [ToolBox]. */
class RunFenceTest {
    private val home = System.getProperty("user.home")
    private val root = Path.of(home, "Arcana Workdir")
    private val folder = root.resolve("inkling_off/Octopus")

    private fun blocked(command: String) = RunFence.command(command, folder, root)

    @Test
    fun theLooksTheRealRunMadeAreRefused() {
        assertNotNull(blocked("find $home -name \"chunk5.tmp\" -not -path \"*/node_modules/*\" 2>/dev/null | head"))
        assertNotNull(blocked("find \"$home/Arcana Workdir\" -name \"chunk6.tmp\""))
        assertNotNull(blocked("ls -la \"$home/Arcana Workdir/src/\" 2>&1 | head"))
        assertNotNull(blocked("cat ../x"))
        assertNotNull(blocked("cd .. && ls"))
        assertNotNull(blocked("ls ~"))
        assertNotNull(blocked("ls \$HOME"))
        assertNotNull(blocked("cat \"$home/Arcana Workdir/Sonnet/Octopus/index.html\""))
        assertNotNull(blocked("grep -r octo --exclude-dir=\"$home/Arcana Workdir\""))
    }

    @Test
    fun workInsideTheFolderAndTheSystemIsAllowed() {
        for (ok in listOf("npm run build", "cat src/a.ts", "node verify/verify.mjs", "cd src && ls", "ls -la", "mkdir -p verify",
            "cat > src/a.ts <<'EOF'\nimport x from '../lib'\nEOF", "/usr/bin/env node -v", "ls /tmp", "ls \"$home/Arcana Workdir/inkling_off/Octopus/src\"", "npx vite build --outDir=dist",
            "cd \"$home/Arcana Workdir/inkling_off/Octopus\" && npm install", "echo \"a/b\" | wc -c")) {
            assertNull(blocked(ok), ok)
        }
    }

    @Test
    fun aFencedToolBoxKeepsFileToolsAndShellInsideTheFolder() {
        val tmp = Files.createTempDirectory("arcana-fence")
        val vaultDir = Files.createDirectories(tmp.resolve("vault"))
        val project = Files.createDirectories(tmp.resolve("work"))
        val mine = Files.createDirectories(project.resolve("a_off/Octopus"))
        val other = Files.createDirectories(project.resolve("Sonnet/Octopus"))
        Files.writeString(other.resolve("index.html"), "secret solution")
        val box = ToolBox(Vault(vaultDir), listOf(project), tmp.resolve("b"), project = project, shell = true)
        box.fence = mine
        // a relative path starts in the run folder
        assertTrue(box.execute(call("write_file", "path" to "src/a.ts", "content" to "x")).startsWith("Created"), "write")
        assertTrue(Files.exists(mine.resolve("src/a.ts")))
        // the other attempt cannot be read, listed or searched, by path, by `..` or by the shell
        for (bad in listOf(
            call("read_file", "path" to other.resolve("index.html").toString()),
            call("read_file", "path" to "../../Sonnet/Octopus/index.html"),
            call("list_dir", "path" to project.toString()),
            call("run_command", "command" to "cat ${other.resolve("index.html")}"),
            call("run_command", "command" to "ls ..", "cwd" to project.toString()),
            call("run_command", "command" to "find ${project} -name index.html"),
        )) {
            val r = box.execute(bad)
            assertTrue(r.startsWith("Error: blocked: the run is fenced"), "${bad.name}: $r")
        }
        // without a fence the same read works
        box.fence = null
        assertEquals("secret solution", box.execute(call("read_file", "path" to other.resolve("index.html").toString())))
        // a run_command in the fence starts in the run folder
        box.fence = mine
        assertTrue(box.execute(call("run_command", "command" to "pwd")).trim().endsWith("a_off/Octopus"))
    }

    @org.junit.jupiter.api.Test
    fun aProjectRelativeRunFolderIsNotDoubledInsideTheFence() {
        val f = java.nio.file.Path.of("/w/Arcana Workdir/m_off/Task")
        kotlin.test.assertEquals("/w/Arcana Workdir/m_off/Task/index.html", RunFence.rebase("Arcana Workdir/m_off/Task/index.html", f))
        kotlin.test.assertEquals("/w/Arcana Workdir/m_off/Task", RunFence.rebase("Arcana Workdir/m_off/Task", f))
        kotlin.test.assertEquals("src/main.ts", RunFence.rebase("src/main.ts", f))
        kotlin.test.assertEquals("Task/x", RunFence.rebase("Task/x", f), "one segment is a real subfolder")
        kotlin.test.assertEquals("ls \"/w/Arcana Workdir/m_off/Task/verify\"", RunFence.rebaseCommand("ls \"Arcana Workdir/m_off/Task/verify\"", f))
        kotlin.test.assertEquals("cat /w/Arcana Workdir/m_off/Task/a", RunFence.rebaseCommand("cat /w/Arcana Workdir/m_off/Task/a", f), "absolute stays")
    }
}
